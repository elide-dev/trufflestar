"""Supplement the Native Image agent with Bazel registries and JNI callbacks."""

import json
from pathlib import Path
import re
import sys
from zipfile import ZipFile


def service_names(jars):
    # ServiceLoader locates resources by interface name. EE can rename that
    # interface while leaving the original META-INF/services entry unchanged.
    prefix = "META-INF/services/"
    for path in jars:
        with ZipFile(path) as jar:
            for entry in jar.namelist():
                if entry.startswith(prefix) and not entry.endswith("/"):
                    yield entry.removeprefix(prefix)
                    for line in jar.read(entry).decode().splitlines():
                        provider = line.partition("#")[0].strip()
                        if provider:
                            yield provider


def netty_initializers():
    # Netty 4.2 LeakPresenceDetector checks for a literal <clinit> stack frame.
    # EE preserves that name for classes registered with their declared members.
    for name in ("Http2CodecUtil", "DefaultHttp2FrameWriter"):
        yield {
            "type": "io.netty.handler.codec.http2." + name,
            "allDeclaredMethods": True,
            "allDeclaredFields": True,
            "allDeclaredConstructors": True,
        }


def supplement(
    server: Path,
    output: Path,
    jars=(),
    *,
    static_musl=False,
    static_jni=False,
    bemo=False,
):
    # The agent only sees members accessed by the training commands. Include
    # the options, events and rule implementations for other packages too.
    metadata = json.loads(output.read_text())
    reflection = metadata["reflection"]
    if bemo:
        reflection.extend(netty_initializers())
    reflection.append({"type": {"proxy": ["java.lang.reflect.TypeVariable"]}})
    # The JIT trace identifies a BUILD compilation by the Java root class.
    # Keep both names stable in EE images with advanced obfuscation.
    names = set(service_names([server, *jars]))
    names.update(
        [
            "dev.trufflestar.StarLanguage",
            "dev.trufflestar.Statement",
            "dev.trufflestar.Statement$FileRoot",
        ]
    )
    reflection.extend({"type": name} for name in sorted(names))
    with ZipFile(server) as jar:
        classes = {entry[:-6] for entry in jar.namelist() if entry.endswith(".class")}
        # Generated protobuf enums lack an OrBuilder companion. Detect the
        # descriptor overload in their class files so EE retains the methods
        # used by both starlark_doc_extract and remote execution (Banda #2).
        for cls in sorted(classes):
            signature = (
                b"(Lcom/google/protobuf/Descriptors$EnumValueDescriptor;)L"
                + cls.encode()
                + b";"
            )
            if signature in jar.read(cls + ".class"):
                reflection.append(
                    {"type": cls.replace("/", "."), "allDeclaredMethods": True}
                )
    messages = {c.removesuffix("OrBuilder") for c in classes if c.endswith("OrBuilder")}
    jni_package = "windows" if sys.platform == "win32" else "unix"
    for cls in sorted(classes):
        simple = cls.rpartition("/")[2]
        proto = cls.removesuffix("OrBuilder").removesuffix("$Builder") in messages
        if (
            cls.startswith(
                (
                    "com/google/devtools/build/lib/",
                    "com/google/devtools/common/options/",
                    "net/starlark/java/",
                )
            )
            or proto
            or "GsonTypeAdapter" in simple
            or "Converter" in simple
            or re.fullmatch(r"com/github/benmanes/caffeine/cache/[A-Z0-9]+", cls)
        ):
            reflection.append(
                {
                    "type": cls.replace("/", "."),
                    "allDeclaredFields": True,
                    "allDeclaredMethods": True,
                    "allDeclaredConstructors": True,
                }
            )
        elif cls.startswith(
            ("io/netty/util/internal/shaded/org/jctools/", "io/netty/buffer/")
        ):
            reflection.append(
                {"type": cls.replace("/", "."), "allDeclaredFields": True}
            )
        if cls.startswith(
            ("com/github/luben/zstd/", f"com/google/devtools/build/lib/{jni_package}/")
        ):
            reflection.append(
                {
                    "type": cls.replace("/", "."),
                    "jniAccessible": True,
                    "allDeclaredConstructors": True,
                    "allDeclaredFields": True,
                    "allDeclaredMethods": True,
                }
            )
    # JNI error paths, directory traversal and process management may not be
    # exercised on the same OS and filesystem during every training run.
    for name in (
        "java.io.IOException",
        "java.io.FileNotFoundException",
        "java.net.SocketTimeoutException",
        "java.lang.IllegalArgumentException",
        "java.lang.AssertionError",
        "java.lang.UnsupportedOperationException",
        "java.lang.OutOfMemoryError",
        "java.lang.NullPointerException",
        "java.io.FileDescriptor",
        "com.google.devtools.build.lib.vfs.FileAccessException",
        "com.google.devtools.build.lib.vfs.FileSymlinkLoopException",
    ):
        reflection.append(
            {"type": name, "jniAccessible": True, "allDeclaredConstructors": True}
        )
    # Bazel 10 moved FSEvents' native state from the watcher to its JNI service.
    watcher = "com.google.devtools.build.lib.skyframe.FsEventsNativeDepsServiceImpl"
    if watcher.replace(".", "/") not in classes:
        watcher = "com.google.devtools.build.lib.skyframe.MacOSXFsEventsDiffAwareness"
    for name, field in (
        ("java.io.FileDescriptor", "fd"),
        (watcher, "nativePointer"),
    ):
        reflection.append(
            {"type": name, "jniAccessible": True, "fields": [{"name": field}]}
        )
    # Bazel 10 looks up accept on the callback's concrete class. Its native
    # service overlay supplies a named delegate instead of a synthetic lambda.
    service = "com.google.devtools.build.lib.platform.PlatformNativeDepsServiceImpl"
    if service.replace(".", "/") in classes:
        reflection.append(
            {
                "type": service + "$NativeCallback",
                "jniAccessible": True,
                "methods": [{"name": "accept", "parameterTypes": ["int"]}],
            }
        )
    for name, method, params in [
        ("java.util.concurrent.CountDownLatch", "countDown", []),
        ("java.util.function.IntConsumer", "accept", ["int"]),
        # IOKit sleep/wake and SIGCONT/SIGTSTP arrive after startup, outside training.
        (
            "com.google.devtools.build.lib.platform.SystemSuspensionModule",
            "suspendCallback",
            ["int"],
        ),
        # Darwin delivers pressure events asynchronously, often after training.
        (
            "com.google.devtools.build.lib.platform.SystemMemoryPressureMonitor",
            "memoryPressureCallback",
            ["int"],
        ),
    ]:
        reflection.append(
            {
                "type": name,
                "jniAccessible": True,
                "methods": [{"name": method, "parameterTypes": params}],
            }
        )
    for name in (
        "java.util.ArrayList",
        "java.util.LinkedHashMap",
        "java.util.LinkedHashSet",
        "java.util.TreeMap",
    ):
        reflection.append(
            {"type": name, "methods": [{"name": "<init>", "parameterTypes": []}]}
        )
    if not bemo:
        # Bazel 7's gRPC 1.48 ReflectiveChannelFactory looks up these constructors
        # when opening outbound channels. Training only exercises a local server.
        for name in (
            "io.netty.channel.socket.nio.NioSocketChannel",
            "io.netty.channel.epoll.EpollSocketChannel",
            "io.netty.channel.epoll.EpollDomainSocketChannel",
        ):
            if name.replace(".", "/") in classes:
                reflection.append(
                    {
                        "type": name,
                        "methods": [{"name": "<init>", "parameterTypes": []}],
                    }
                )
    metadata["resources"].extend(
        {"glob": glob}
        for glob in (
            "main/native/**",
            "META-INF/native/**",
            # This resource is named .so even in Bazel's Windows server JAR.
            "libzstd-jni.so",
            "macos/libasyncProfiler.so",
            "com/google/devtools/build/lib/bazel/rules/builtins_bzl.zip",
            "build-data.properties",
            # Only the command documentation is read as data. A recursive glob
            # would also copy Bazel's .class files into the image as resources.
            "com/google/devtools/build/lib/runtime/commands/*.txt",
            "com/google/devtools/build/lib/runtime/commands/license/LICENSE",
            "scripts/**",
        )
    )
    # Exclude both the globs above and exact resources recorded by the training JVM.
    excluded = ()
    if static_jni or static_musl:
        # The static entry point also disables Netty's optional shared transports.
        excluded += ("main/native/", "META-INF/native/", "libzstd-jni.so")
    if static_musl:
        # The tracing JVM runs on glibc. The musl daemon uses NIO instead.
        excluded += ("macos/", "linux-x64/")
    if excluded:
        metadata["resources"] = [
            entry
            for entry in metadata["resources"]
            if not entry.get("glob", "").startswith(excluded)
        ]
    output.write_text(json.dumps(metadata))
