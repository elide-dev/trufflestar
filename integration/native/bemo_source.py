"""Optional source overlay for Bemo's Native Image transport."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

import elide_llvm
import rpc

REVISION = "5e6036e6ecf986a304b86822db00a82e026b176a"
SEAM = "49bf3a91fd031cbd1efbc1fb670ef9a1e5492791191236ca834dd04b84931024"
NETTY = "4.2.22.Final"
SOURCE_SHA256 = "d60b4395ce133ba11e90e66ccd80b004eebb2a92a196d844c4fc3293d0d8675d"


def stage(root, work, target, toolchain):
    """Keep the binding, C headers, Myna contract and archive together."""

    def git(*args):
        return subprocess.check_output(["git", "-C", root, *args], text=True).strip()

    if git("rev-parse", "HEAD") != REVISION or git(
        "status", "--porcelain", "--untracked-files=no"
    ):
        raise SystemExit(f"--bemo-source requires clean elide-dev/bemo at {REVISION}")
    directory = root / "build/bitcode"
    name = "libbemo_ffi_thinlto.a"
    try:
        manifest = json.loads((directory / "manifest.json").read_text())
        data = (directory / name).read_bytes()
        valid = (
            manifest["schema"] == 1
            and manifest["target"] == rpc.TRIPLES[target]
            and manifest["profile"] == "bitcode"
            and manifest["rustflags"] == "-Clinker-plugin-lto"
            and manifest["toolchain"]["llvm"] == "23.1.6"
            and manifest["toolchain"]["elideToolchain"] == "2026.12.3"
            and manifest["archive"] == name
            and manifest["seamFingerprint"] == SEAM
            and isinstance(manifest["members"]["bitcode"], list)
            and manifest["members"]["bitcode"]
            and manifest["sha256"] == hashlib.sha256(data).hexdigest()
        )
    except (OSError, TypeError, KeyError, ValueError) as error:
        raise SystemExit(
            "Run make build-bitcode in the pinned Bemo checkout"
        ) from error
    if not valid:
        raise SystemExit("Bemo ThinLTO manifest, target or Myna contract mismatch")
    path = (work / "bemo-source").resolve()
    path.mkdir(exist_ok=True)
    for header in ("bemo.h", "elide_transport.h"):
        shutil.copyfile(root / "include" / header, path / header)
    library = path / "libbemo_ffi.a"
    library.write_bytes(data)
    return [
        f"-H:CLibraryPath={path}",
        f"--native-compiler-options=-I{path}",
        *elide_llvm.mimalloc_flags(toolchain, target, library),
    ]


def frame_reader(work):
    """Replace only Netty's header read. Preserve validation and payload handling."""
    name = f"netty-codec-http2-{NETTY}-sources.jar"
    url = f"https://repo.maven.apache.org/maven2/io/netty/netty-codec-http2/{NETTY}/{name}"
    jar = work / name
    if not jar.exists():
        subprocess.run(["curl", "-fsSL", "--retry", "3", url, "-o", jar], check=True)
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SOURCE_SHA256:
        raise SystemExit(f"Checksum mismatch for {name}")
    with ZipFile(jar) as bundle:
        source = bundle.read(
            "io/netty/handler/codec/http2/DefaultHttp2FrameReader.java"
        ).decode()
    hook = """        long data = com.google.devtools.build.lib.server.BemoHttp2.dataHeader(ctx, in, maxFrameSize);
        if (data != 0) {
            payloadLength = (int) (data >>> 32);
            frameType = 0;
            flags = new Http2Flags((short) ((data >>> 31) & 1));
            streamId = (int) (data & 0x7fffffff);
            in.skipBytes(FRAME_HEADER_LENGTH);
            readingHeaders = false;
            return true;
        }
"""
    read = "        payloadLength = in.readUnsignedMedium();"
    for before, after in (
        ("preProcessFrame(input)", "preProcessFrame(ctx, input)"),
        (
            "preProcessFrame(ByteBuf in)",
            "preProcessFrame(ChannelHandlerContext ctx, ByteBuf in)",
        ),
        (read, hook + read),
    ):
        if source.count(before) != 1:
            raise SystemExit(f"Unexpected Netty frame reader at {before}")
        source = source.replace(before, after)
    output = work / "DefaultHttp2FrameReader.java"
    output.write_text(source)
    return output


def sources(root, work):
    # All Native Image changes since the 0.7.0 jars in rpc.lock.json.
    base = Path("src/main/java/dev/elide/bemo")
    packages = root / "packages"
    api = packages / "api" / base
    native = packages / "native-image" / base
    return [
        api / "TransportNative.java",
        api / "transport/TransportNative.java",
        native / "svm/generated/BemoNatives.java",
        native / "svm/generated/BemoNativesDirectives.java",
        native / "transport/svm/CapiTransportNative.java",
        packages / "netty" / base / "transport/NativeDirectByteBufAllocator.java",
        frame_reader(work),
    ]


def check_frame_reader(jdk, work, jars):
    """Run the same HTTP/2 cases with Netty and both overlay modes."""
    here = Path(__file__).resolve().parent
    output = work / "frame-tests"
    classpath = os.pathsep.join(map(str, jars))
    subprocess.run(
        [
            jdk / "bin/javac",
            "--release",
            "22",
            "-proc:none",
            "-cp",
            classpath,
            "-d",
            output,
            here / "BemoHttp2.java",
            here / "test/BemoFrameReaderTest.java",
        ],
        check=True,
    )
    # The test double for the C binding must shadow the real transport only here.
    for overlay, enabled in ((False, False), (True, False), (True, True)):
        cp = [str(output)]
        if overlay:
            cp.append(str(work / "classes"))
        subprocess.run(
            [
                jdk / "bin/java",
                "-ea",
                "-Dtrufflestar.rpc.nativeData=" + str(enabled).lower(),
                "-cp",
                os.pathsep.join([*cp, classpath]),
                "com.google.devtools.build.lib.server.BemoFrameReaderTest",
            ],
            check=True,
        )
