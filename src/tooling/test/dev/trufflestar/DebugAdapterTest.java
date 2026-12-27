package dev.trufflestar;

import static org.junit.Assert.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Drive a real adapter process over stdio, never calling guest or debugger methods directly. */
public final class DebugAdapterTest {
  private static final Map<String, Integer> THREAD = Map.of("threadId", 1);

  @Rule public TemporaryFolder files = new TemporaryFolder();
  private Process adapter;
  private FramedJson wire;
  private int requestSeq;
  private int receivedSeq;

  @Before
  public void start() throws IOException {
    adapter =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED",
                "--sun-misc-unsafe-memory-access=allow",
                "-cp",
                System.getProperty("java.class.path"),
                DebugAdapter.class.getName(),
                "--stdio")
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    wire = new FramedJson(adapter.getInputStream(), adapter.getOutputStream());
  }

  @After
  public void close() throws InterruptedException {
    if (adapter != null) adapter.destroyForcibly().waitFor();
  }

  private JsonObject read() throws IOException {
    var frame = wire.read();
    assertNotNull("Adapter closed the stream", frame);
    var message = frame.getAsJsonObject();
    assertEquals(++receivedSeq, message.get("seq").getAsInt());
    return message;
  }

  private JsonObject request(String command, Object args, boolean success) throws IOException {
    wire.send(
        Map.of("seq", ++requestSeq, "type", "request", "command", command, "arguments", args));
    var message = read();
    assertEquals(message.toString(), "response", message.get("type").getAsString());
    assertEquals(command, message.get("command").getAsString());
    assertEquals(requestSeq, message.get("request_seq").getAsInt());
    assertEquals(message.toString(), success, message.get("success").getAsBoolean());
    return message.getAsJsonObject("body");
  }

  private JsonObject request(String command, Object args) throws IOException {
    return request(command, args, true);
  }

  private JsonObject event(String name) throws IOException {
    var message = read();
    assertEquals(message.toString(), "event", message.get("type").getAsString());
    assertEquals(message.toString(), name, message.get("event").getAsString());
    return message.getAsJsonObject("body");
  }

  private Path file(String name, String code) throws IOException {
    return Files.writeString(files.newFile(name).toPath(), code);
  }

  private void initialize(Object args) throws IOException {
    var init = request("initialize", args);
    assertTrue(init.get("supportsConfigurationDoneRequest").getAsBoolean());
    assertTrue(init.get("supportsTerminateRequest").getAsBoolean());
    event("initialized");
  }

  private void run() throws IOException {
    request("configurationDone", Map.of());
    assertEquals("started", event("thread").get("reason").getAsString());
  }

  private JsonArray stack(String reason) throws IOException {
    var stop = event("stopped");
    assertEquals(reason, stop.get("reason").getAsString());
    assertEquals(1, stop.get("threadId").getAsInt());
    return request("stackTrace", THREAD).getAsJsonArray("stackFrames");
  }

  private void resume(String mode) throws IOException {
    request(mode, THREAD);
    assertTrue(event("continued").get("allThreadsContinued").getAsBoolean());
  }

  private void finish(int exitCode) throws Exception {
    assertEquals("exited", event("thread").get("reason").getAsString());
    assertEquals(exitCode, event("exited").get("exitCode").getAsInt());
    event("terminated");
    request("disconnect", Map.of());
    assertTrue(adapter.waitFor(5, TimeUnit.SECONDS));
    assertEquals(0, adapter.exitValue());
  }

  private JsonArray variables(JsonObject frame) throws IOException {
    var scopes = request("scopes", Map.of("frameId", frame.get("id"))).getAsJsonArray("scopes");
    var reference = scopes.get(0).getAsJsonObject().get("variablesReference");
    return request("variables", Map.of("variablesReference", reference))
        .getAsJsonArray("variables");
  }

  @Test(timeout = 20000)
  public void loadedModuleBreakpointSeesCallerAndLocals() throws Exception {
    var build =
        file("BUILD", "load(':helpers.bzl', 'emit')\nname = '🌟'\nemit(name)\ndone = True\n");
    var helper =
        file(
            "helpers.bzl",
            """
            def emit(name):
                values = [i for i in range(3)]
                native.filegroup(name=name, srcs=[str(values[1])])
            """);
    initialize(Map.of());
    request("launch", Map.of("program", build.toString(), "cwd", files.getRoot().toString()));
    var source = Map.of("path", helper.toString());
    var pending =
        request(
                "setBreakpoints",
                Map.of("source", source, "breakpoints", List.of(Map.of("line", 2))))
            .getAsJsonArray("breakpoints")
            .get(0)
            .getAsJsonObject();
    assertFalse(pending.get("verified").getAsBoolean());
    run();
    var verified = event("breakpoint").getAsJsonObject("breakpoint");
    assertTrue(verified.get("verified").getAsBoolean());
    assertEquals(pending.get("id"), verified.get("id"));
    var frames = stack("breakpoint");
    assertEquals(2, frames.size());
    var top = frames.get(0).getAsJsonObject();
    assertEquals("emit", top.get("name").getAsString());
    assertEquals(helper.toString(), top.getAsJsonObject("source").get("path").getAsString());
    assertEquals(2, top.get("line").getAsInt());
    assertEquals(5, top.get("column").getAsInt());
    assertEquals(3, frames.get(1).getAsJsonObject().get("line").getAsInt());
    assertEquals(1, variables(top).size());
    assertTrue(variables(top).get(0).getAsJsonObject().get("value").getAsString().contains("🌟"));
    request("setBreakpoints", Map.of("source", source, "breakpoints", List.of()));
    resume("next");
    var next = stack("step").get(0).getAsJsonObject();
    assertEquals(3, next.get("line").getAsInt());
    var locals = variables(next);
    assertEquals("Temporary comprehension slots must remain hidden", 2, locals.size());
    assertEquals("list(3)", locals.get(1).getAsJsonObject().get("value").getAsString());
    request("scopes", Map.of("frameId", top.get("id")), false);
    resume("stepOut");
    var caller = stack("step");
    assertEquals(1, caller.size());
    assertEquals(4, caller.get(0).getAsJsonObject().get("line").getAsInt());
    resume("continue");
    finish(0);
  }

  @Test(timeout = 20000)
  public void previewsSetsStructsAndDepsetsWithoutWalkingTheGraph() throws Exception {
    var build =
        file(
            "BUILD.bazel",
            """
            files = set(["a", "b", "a"])
            group = struct(files = files)
            items = depset(["c"], order = "preorder", transitive = [depset(list(group.files))])
            value = items.to_list()
            """);
    initialize(Map.of());
    request("launch", Map.of("program", build.toString()));
    request(
        "setBreakpoints",
        Map.of(
            "source", Map.of("path", build.toString()), "breakpoints", List.of(Map.of("line", 4))));
    run();
    assertTrue(event("breakpoint").getAsJsonObject("breakpoint").get("verified").getAsBoolean());
    var locals = variables(stack("breakpoint").get(0).getAsJsonObject());
    assertEquals("set(2)", locals.get(0).getAsJsonObject().get("value").getAsString());
    assertEquals("struct(1)", locals.get(1).getAsJsonObject().get("value").getAsString());
    assertEquals(
        "depset(order=preorder, direct=1, transitive=1)",
        locals.get(2).getAsJsonObject().get("value").getAsString());
    resume("continue");
    finish(0);
  }

  @Test(timeout = 20000)
  public void typeSyntaxIsOptInForLoadedModulesAndPreservesBreakpoints() throws Exception {
    var build = file("BUILD.bazel", "load(':defs.bzl', 'label')\nname = label('test')\n");
    var defs =
        file(
            "defs.bzl",
            """
            def label(name: str) -> str:
                result: str = name + "_data"
                return result
            """);
    initialize(Map.of());
    request("launch", Map.of("program", build.toString(), "typeSyntax", "true"), false);
    request("launch", Map.of("program", build.toString(), "typeSyntax", true));
    request(
        "setBreakpoints",
        Map.of(
            "source", Map.of("path", defs.toString()), "breakpoints", List.of(Map.of("line", 3))));
    run();
    assertTrue(event("breakpoint").getAsJsonObject("breakpoint").get("verified").getAsBoolean());
    var frame = stack("breakpoint").get(0).getAsJsonObject();
    assertEquals("label", frame.get("name").getAsString());
    assertEquals(3, frame.get("line").getAsInt());
    assertTrue(
        variables(frame).get(1).getAsJsonObject().get("value").getAsString().contains("test_data"));
    resume("continue");
    finish(0);
  }

  @Test(timeout = 20000)
  public void defaultLaunchRejectsTypeAnnotationsInLoadedModules() throws Exception {
    var build = file("BUILD", "load(':defs.bzl', 'label')\nname = label('test')\n");
    file("defs.bzl", "def label(name: str): return name\n");
    initialize(Map.of());
    request("launch", Map.of("program", build.toString()));
    run();
    var output = event("output");
    assertEquals("stderr", output.get("category").getAsString());
    assertTrue(output.toString(), output.get("output").getAsString().contains("defs.bzl:1:"));
    finish(1);
  }

  @Test(timeout = 20000)
  public void zeroBasedEntryAndDepthAwareStepsUseRealFunctionFrames() throws Exception {
    var script =
        file(
            "test.star",
            """
            def twice(x):
                return x * 2
            first = twice(4)
            second = twice(first)
            result = second
            """);
    initialize(Map.of("linesStartAt1", false, "columnsStartAt1", false));
    request("launch", Map.of("program", script.toString(), "stopOnEntry", true));
    run();
    assertEquals(0, stack("entry").get(0).getAsJsonObject().get("line").getAsInt());
    resume("next");
    assertEquals(2, stack("step").get(0).getAsJsonObject().get("line").getAsInt());
    resume("next");
    assertEquals(3, stack("step").get(0).getAsJsonObject().get("line").getAsInt());
    resume("stepIn");
    var top = stack("step").get(0).getAsJsonObject();
    assertEquals("twice", top.get("name").getAsString());
    assertEquals(1, top.get("line").getAsInt());
    assertEquals(4, top.get("column").getAsInt());
    assertEquals("8", variables(top).get(0).getAsJsonObject().get("value").getAsString());
    resume("continue");
    finish(0);
  }

  @Test(timeout = 20000)
  public void terminatedWhileSuspendedNeverExecutesTheStatement() throws Exception {
    var script = file("cancel.star", "fail('must not run')\n");
    initialize(Map.of());
    request("launch", Map.of("program", script.toString(), "stopOnEntry", true));
    run();
    stack("entry");
    request("terminate", Map.of());
    finish(130);
  }

  @Test(timeout = 20000)
  public void printUsesFramedStdoutInPackageLaunch() throws Exception {
    var script =
        file(
            "BUILD",
            """
            x = struct(files = depset(["🌟", "🌟"]))
            print("result", x.files.to_list(), sep = " -> ")
            print()
            """);
    initialize(Map.of());
    request("launch", Map.of("program", script.toString(), "cwd", files.getRoot().toString()));
    run();
    var output = event("output");
    assertEquals("stdout", output.get("category").getAsString());
    assertEquals("result -> [\"🌟\"]\n", output.get("output").getAsString());
    assertEquals("\n", event("output").get("output").getAsString());
    finish(0);
  }

  @Test(timeout = 20000)
  public void errorsRemainOnTheProtocolAndInvalidRequestsDoNotStartExecution() throws Exception {
    var script = file("error.star", "fail('expected error')\n");
    request("launch", Map.of("program", script.toString()), false);
    initialize(Map.of());
    request("continue", THREAD, false);
    request("configurationDone", Map.of());
    request("configurationDone", Map.of(), false);
    request("launch", Map.of("program", script.toString()));
    assertEquals("started", event("thread").get("reason").getAsString());
    var output = event("output");
    assertEquals("stderr", output.get("category").getAsString());
    String message = output.get("output").getAsString();
    assertTrue(message, message.contains("error.star:1:"));
    assertTrue(message, message.contains("expected error"));
    finish(1);
  }
}
