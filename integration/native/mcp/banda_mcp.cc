#include "src/main/cpp/banda_mcp.h"

#include <algorithm>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <deque>
#include <initializer_list>
#include <mutex>
#include <string>
#include <thread>
#include <utility>

#include "google/protobuf/json/json.h"
#include "google/protobuf/struct.pb.h"

namespace blaze {
namespace {

using google::protobuf::Value;
using std::string;
namespace json = google::protobuf::json;

constexpr size_t kMaxLine = 1024 * 1024;
constexpr size_t kStreamLimit = 128 * 1024;
constexpr size_t kMaxPending = 8;

// Tools can execute workspace code. Do not offer a shell, arbitrary command
// dispatch, client-side exec, daemon shutdown or destructive maintenance.
struct Tool {
  const char* command;
  const char* description;
};
constexpr Tool kTools[] = {
    {"info", "Read Bazel workspace and server information, e.g. server_pid."},
    {"version", "Show the Bazel version."},
    {"help", "Read command help, e.g. build or query."},
    {"query",
     "Query the dependency graph. Pass the expression as one argument."},
    {"cquery", "Query configured targets and transitions."},
    {"aquery", "Inspect actions and artifacts for configured targets."},
    {"build", "Build targets, e.g. //app:binary."},
    {"test", "Build and execute tests in the workspace."},
    {"coverage", "Run tests with coverage collection."},
    {"fetch", "Fetch external dependencies for targets."},
    {"mod", "Inspect the module graph, e.g. graph or explain."},
    {"license", "Read Bazel license information."},
    {"canonicalize-flags", "Canonicalize command flags."},
    {"vendor", "Copy external dependencies into a specified vendor directory."},
    {"print_action", "Print the action producing an output file."},
};

Value Text(const string& text) {
  Value v;
  v.set_string_value(text);
  return v;
}

Value Number(int n) {
  Value v;
  v.set_number_value(n);
  return v;
}

Value Boolean(bool b) {
  Value v;
  v.set_bool_value(b);
  return v;
}

Value Object(std::initializer_list<std::pair<const char*, Value>> fields) {
  Value v;
  auto* map = v.mutable_struct_value()->mutable_fields();
  for (const auto& field : fields) (*map)[field.first] = field.second;
  return v;
}

const Value& Field(const Value& v, const char* name) {
  const auto& fields = v.struct_value().fields();
  auto it = fields.find(name);
  return it == fields.end() ? Value::default_instance() : it->second;
}

bool ValidId(const Value& id) {
  // Struct represents numbers as doubles. Never round an ID into another ID.
  return id.has_string_value() ||
         (id.has_number_value() &&
          std::abs(id.number_value()) <= 9007199254740991.0 &&
          std::trunc(id.number_value()) == id.number_value());
}

bool SameId(const Value& a, const Value& b) {
  return a.kind_case() == b.kind_case() &&
         a.string_value() == b.string_value() &&
         a.number_value() == b.number_value();
}

Value Catalog() {
  Value tools;
  const auto args =
      Object({{"type", Text("array")},
              {"items", Object({{"type", Text("string")}})},
              {"description", Text("Bazel arguments in order, one string per "
                                   "argument. No shell or startup options.")}});
  const auto schema = Object({{"type", Text("object")},
                              {"properties", Object({{"args", args}})},
                              {"additionalProperties", Boolean(false)}});
  for (const auto& tool : kTools) {
    *tools.mutable_list_value()->add_values() =
        Object({{"name", Text(string("bazel_") + tool.command)},
                {"description", Text(tool.description)},
                {"inputSchema", schema}});
  }
  return Object({{"tools", tools}});
}

struct Output {
  string out;
  string err;
  int exit_code = 0;
  bool truncated = false;

  void Append(string* stream, const string& bytes) {
    size_t room = kStreamLimit - stream->size();
    if (bytes.size() > room) truncated = true;
    stream->append(bytes, 0, room);
  }

  Value Result() const {
    string summary = out;
    if (!err.empty()) {
      if (!summary.empty() && summary.back() != '\n') summary += '\n';
      summary += err;
    }
    if (truncated) summary += "\n[output truncated]";
    if (summary.empty() || exit_code != 0)
      summary += "\nBazel exit code " + std::to_string(exit_code);
    Value content;
    *content.mutable_list_value()->add_values() =
        Object({{"type", Text("text")}, {"text", Text(summary)}});
    return Object(
        {{"content", content},
         {"isError", Boolean(exit_code != 0)},
         {"structuredContent", Object({{"stdout", Text(out)},
                                       {"stderr", Text(err)},
                                       {"exitCode", Number(exit_code)},
                                       {"truncated", Boolean(truncated)}})}});
  }
};

struct Call {
  Value id;
  command_server::RunRequest request;
};

class Session {
 public:
  Session(command_server::CommandServer::Stub* stub,
          const command_server::RunRequest& prototype, const string& cookie,
          const string& version)
      : stub_(stub),
        prototype_(prototype),
        cookie_(cookie),
        version_(version) {}

  int Serve() {
    // Keep reading cancellation and ping messages while Bazel runs a command.
    std::thread worker([this] { Work(); });
    string line;
    bool too_long = false;
    int c;
    // Optimized glibc headers may define getc as a function-like macro.
    while ((c = (std::getc)(stdin)) != EOF) {
      if (c != '\n') {
        if (line.size() == kMaxLine) too_long = true;
        if (!too_long) line.push_back(static_cast<char>(c));
        continue;
      }
      if (too_long) {
        Error({}, -32600, "Request exceeds one MiB");
      } else if (!line.empty()) {
        Dispatch(line);
      }
      line.clear();
      too_long = false;
    }
    {
      std::lock_guard<std::mutex> guard(mu_);
      stopping_ = true;
    }
    available_.notify_one();
    worker.join();
    return std::ferror(stdin) || std::ferror(stdout) ? 1 : 0;
  }

 private:
  void Send(const Value& id, const char* key, const Value& value) {
    auto response =
        Object({{"jsonrpc", Text("2.0")}, {"id", id}, {key, value}});
    if (!ValidId(id)) {
      (*response.mutable_struct_value()->mutable_fields())["id"].set_null_value(
          google::protobuf::NULL_VALUE);
    }
    string wire;
    if (!json::MessageToJsonString(response, &wire).ok()) {
      std::fputs("Cannot encode MCP response\n", stderr);
      return;
    }
    wire.push_back('\n');
    std::lock_guard<std::mutex> guard(output_mu_);
    std::fwrite(wire.data(), 1, wire.size(), stdout);
    std::fflush(stdout);
  }

  void Error(const Value& id, int code, const char* message) {
    Send(id, "error",
         Object({{"code", Number(code)}, {"message", Text(message)}}));
  }

  void Dispatch(const string& line) {
    Value message;
    if (!json::JsonStringToMessage(line, &message).ok()) {
      return Error({}, -32700, "Parse error");
    }
    const Value& id = Field(message, "id");
    const Value& params = Field(message, "params");
    const auto& method = Field(message, "method");
    if (Field(message, "jsonrpc").string_value() != "2.0" ||
        !method.has_string_value()) {
      return Error({}, -32600, "Invalid Request");
    }
    const auto& name = method.string_value();
    if (id.kind_case() == Value::KIND_NOT_SET) {
      if (name == "notifications/initialized" && initialized_) ready_ = true;
      if (name == "notifications/cancelled") Cancel(Field(params, "requestId"));
      return;
    }
    if (!ValidId(id))
      return Error({}, -32600, "Expected a string or safe integer id");
    if (params.kind_case() != Value::KIND_NOT_SET && !params.has_struct_value())
      return Error(id, -32602, "Expected object parameters");
    if (name == "ping") return Send(id, "result", Object({}));
    if (name == "initialize") {
      if (initialized_) return Error(id, -32600, "Already initialized");
      const auto& requested = Field(params, "protocolVersion");
      if (!requested.has_string_value())
        return Error(id, -32602, "Missing protocolVersion");
      string protocol = requested.string_value();
      if (protocol != "2025-06-18" && protocol != "2025-03-26" &&
          protocol != "2024-11-05")
        protocol = "2025-11-25";
      initialized_ = true;
      return Send(
          id, "result",
          Object({{"protocolVersion", Text(protocol)},
                  {"capabilities", Object({{"tools", Object({})}})},
                  {"serverInfo", Object({{"name", Text("banda")},
                                         {"version", Text(version_)}})}}));
    }
    if (!ready_) return Error(id, -32002, "Server not initialized");
    if (name == "tools/list") return Send(id, "result", Catalog());
    if (name != "tools/call") return Error(id, -32601, "Method not found");
    const string& tool = Field(params, "name").string_value();
    const auto& arguments = Field(params, "arguments");
    const auto& args = Field(arguments, "args");
    if ((arguments.kind_case() != Value::KIND_NOT_SET &&
         !arguments.has_struct_value()) ||
        (args.kind_case() != Value::KIND_NOT_SET && !args.has_list_value()) ||
        arguments.struct_value().fields_size() !=
            (args.has_list_value() ? 1 : 0)) {
      return Error(id, -32602,
                   "Expected arguments with an optional args array");
    }
    const Tool* selected = nullptr;
    for (const auto& item : kTools) {
      if (tool == string("bazel_") + item.command) selected = &item;
    }
    if (!selected) return Error(id, -32602, "Unknown Bazel tool");
    Call call{id, prototype_};
    call.request.set_arg(0, selected->command);
    for (const auto& arg : args.list_value().values()) {
      if (!arg.has_string_value() ||
          arg.string_value().find('\0') != string::npos)
        return Error(id, -32602, "Expected string arguments without NUL");
      call.request.add_arg(arg.string_value());
    }
    {
      std::unique_lock<std::mutex> guard(mu_);
      if (pending_.size() >= kMaxPending) {
        guard.unlock();
        return Error(id, -32000, "Command queue full");
      }
      if ((active_ && SameId(id, active_id_)) ||
          std::any_of(pending_.begin(), pending_.end(), [&](const Call& other) {
            return SameId(id, other.id);
          })) {
        guard.unlock();
        return Error(id, -32600, "Duplicate pending request ID");
      }
      pending_.push_back(std::move(call));
    }
    available_.notify_one();
  }

  void Cancel(const Value& id) {
    if (!ValidId(id)) return;
    std::lock_guard<std::mutex> guard(mu_);
    if (active_ && SameId(active_id_, id)) {
      active_->TryCancel();
      return;
    }
    for (auto it = pending_.begin(); it != pending_.end(); ++it) {
      if (SameId(id, it->id)) {
        pending_.erase(it);
        return;
      }
    }
  }

  void Work() {
    for (;;) {
      grpc::ClientContext context;
      Call call;
      {
        std::unique_lock<std::mutex> guard(mu_);
        available_.wait(guard,
                        [this] { return stopping_ || !pending_.empty(); });
        if (pending_.empty()) return;
        call = std::move(pending_.front());
        pending_.pop_front();
        active_id_ = call.id;
        active_ = &context;
      }
      Output output;
      auto reader = stub_->Run(&context, call.request);
      command_server::RunResponse response;
      bool finished = false;
      bool valid = true;
      while (reader->Read(&response)) {
        if (finished || response.cookie() != cookie_ ||
            response.has_exec_request()) {
          valid = false;
          context.TryCancel();
          break;
        }
        output.Append(&output.out, response.standard_output());
        output.Append(&output.err, response.standard_error());
        if (response.finished()) {
          output.exit_code = response.exit_code();
          finished = true;
        }
      }
      const grpc::Status status = reader->Finish();
      {
        std::lock_guard<std::mutex> guard(mu_);
        active_ = nullptr;
      }
      if (!valid) {
        Error(call.id, -32603, "Invalid or unsupported server response");
      } else if (status.error_code() == grpc::StatusCode::CANCELLED) {
        Error(call.id, -32800, "Command cancelled");
      } else if (!status.ok() || !finished) {
        // A blind retry could execute a test or action twice.
        Error(call.id, -32603,
              "Bazel daemon disconnected. Restart the MCP session.");
      } else {
        Send(call.id, "result", output.Result());
      }
    }
  }

  command_server::CommandServer::Stub* stub_;
  const command_server::RunRequest& prototype_;
  const string& cookie_;
  const string& version_;
  bool initialized_ = false;
  bool ready_ = false;
  std::mutex output_mu_;
  std::mutex mu_;
  std::condition_variable available_;
  std::deque<Call> pending_;
  grpc::ClientContext* active_ = nullptr;
  Value active_id_;
  bool stopping_ = false;
};

}  // namespace

int ServeMcp(command_server::CommandServer::Stub* stub,
             const command_server::RunRequest& prototype,
             const string& response_cookie, const string& version) {
  return Session(stub, prototype, response_cookie, version).Serve();
}

}  // namespace blaze
