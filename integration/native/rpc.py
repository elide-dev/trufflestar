"""Pinned native daemon dependencies, kept out of the Starlark library."""

import hashlib
import json
from pathlib import Path
import platform
import subprocess
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent


PLATFORMS = {
    ("Darwin", "arm64"): "osx-aarch64",
    ("Linux", "x86_64"): "linux-x86_64-gnu",
}


def classifier(musl):
    if musl:
        return None
    return PLATFORMS.get((platform.system(), platform.machine().lower()))


def dependencies(work, target):
    jars = []
    flags = []
    directory = work / "rpc"
    directory.mkdir(exist_ok=True)
    for url, digest in json.loads((HERE / "rpc.lock.json").read_text()):
        jar = directory / url.rsplit("/", 1)[1]
        if not target and not jar.name.startswith("truffledata-"):
            continue
        archive = any(jar.stem.endswith("-" + name) for name in PLATFORMS.values())
        if archive and not jar.stem.endswith("-" + target):
            continue
        if not jar.exists():
            subprocess.run(
                ["curl", "-fsSL", "--retry", "3", url, "-o", jar], check=True
            )
        if hashlib.sha256(jar.read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Checksum mismatch for {jar.name}")
        if archive:
            prefix = f"META-INF/native/{target}/"
            with ZipFile(jar) as bundle:
                for name in ("libbemo_ffi.a", "bemo.h", "elide_transport.h"):
                    bundle.extract(prefix + name, directory)
            path = (directory / prefix).resolve()
            flags = [f"-H:CLibraryPath={path}", f"--native-compiler-options=-I{path}"]
        else:
            jars.append(jar)
    return jars, flags


def without_netty(server, work):
    """Remove the old Netty classes, including its incompatible SVM substitutions."""
    result = work / "server.jar"
    with ZipFile(server) as src, ZipFile(result, "w") as dst:
        for entry in src.infolist():
            if not entry.filename.startswith(
                (
                    "io/netty/",
                    "META-INF/native-image/io.netty/",
                    "META-INF/maven/io.netty/",
                    "META-INF/io.netty.versions.properties",
                    "META-INF/native/libnetty_",
                )
            ):
                dst.writestr(entry.filename, src.read(entry))
    return result


def notices(jars):
    parts = []
    for jar in jars:
        with ZipFile(jar) as src:
            for entry in sorted(src.namelist()):
                if entry.startswith(("META-INF/LICENSE", "META-INF/NOTICE")):
                    parts.append(f"{jar.name} / {entry}\n".encode() + src.read(entry))
    return b"\n".join(parts)
