#ifndef BANDA_MCP_H_
#define BANDA_MCP_H_

#include <string>

#include "src/main/protobuf/command_server.grpc.pb.h"

namespace blaze {

// Serve a single trusted stdio session over an already verified Bazel channel.
// The first argument of the prototype is reserved for the tool's command.
int ServeMcp(command_server::CommandServer::Stub* stub,
             const command_server::RunRequest& prototype,
             const std::string& response_cookie, const std::string& version);

}  // namespace blaze
#endif
