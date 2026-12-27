"""Pinned native daemon dependencies, kept out of the Starlark library."""

import hashlib
import json
from pathlib import Path
import platform
import subprocess
from zipfile import ZipFile

import port
from release_matrix import download
from version import verify_file

HERE = Path(__file__).resolve().parent
CENTRAL = "https://repo.maven.apache.org/maven2/"
PKGST = "https://maven.pkg.st/"
MIRROR = "https://maven-central.storage-download.googleapis.com/maven2/"


PLATFORMS = {
    ("Darwin", "arm64"): "osx-aarch64",
    ("Darwin", "aarch64"): "osx-aarch64",
    ("Linux", "x86_64"): "linux-x86_64-gnu",
    ("Linux", "amd64"): "linux-x86_64-gnu",
}
TRIPLES = {
    "osx-aarch64": "aarch64-apple-darwin",
    "linux-x86_64-gnu": "x86_64-unknown-linux-gnu",
}


def classifier(musl):
    if musl or not port.OPTIONS.get("bemo", True):
        return None
    return PLATFORMS.get((platform.system(), platform.machine().lower()))


def _stage_native(jar, directory, target, thinlto):
    prefix = f"META-INF/native/{target}/"
    variant = target + ("-thinlto" if thinlto else "")
    path = (directory / "META-INF/native" / variant).resolve()
    name = "libbemo_ffi_thinlto.a" if thinlto else "libbemo_ffi.a"
    with ZipFile(jar) as bundle:
        library = bundle.read(prefix + name)
        if thinlto:
            # The variant includes both bitcode and required native members.
            try:
                manifest = json.loads(bundle.read(prefix + "manifest.json"))
                members = manifest["members"]["bitcode"]
                valid = (
                    manifest["schema"] == 1
                    and manifest["target"] == TRIPLES[target]
                    and manifest["archive"] == name
                    and manifest["profile"] == "bitcode"
                    and isinstance(members, list)
                    and members
                    and manifest["sha256"] == hashlib.sha256(library).hexdigest()
                )
            except (KeyError, TypeError, ValueError) as error:
                raise SystemExit(f"Invalid ThinLTO manifest in {jar.name}") from error
            if not valid:
                raise SystemExit(f"Invalid ThinLTO manifest in {jar.name}")
        path.mkdir(parents=True, exist_ok=True)
        for header in ("bemo.h", "elide_transport.h"):
            (path / header).write_bytes(bundle.read(prefix + header))
        # Bemo's Native Image binding requests -lbemo_ffi for both variants.
        (path / "libbemo_ffi.a").write_bytes(library)
    return path


def pinned_jar(url, digest, jar):
    """Check every copy against the original lock, including local reuse."""
    if jar.exists():
        verify_file(jar, digest, jar.name)
        return
    # A transport error may try the next source. A checksum failure is final.
    if url.startswith(CENTRAL):
        for mirror in (PKGST, MIRROR):
            try:
                download(mirror + url.removeprefix(CENTRAL), digest, jar)
                return
            except subprocess.CalledProcessError:
                continue
    download(url, digest, jar)


def dependencies(work, target, *, thinlto=False, external_native=False):
    jars = []
    flags = []
    directory = work / "rpc"
    directory.mkdir(exist_ok=True)
    variant = f"-{target}" + ("-thinlto" if thinlto else "")
    for url, digest in json.loads((HERE / "rpc.lock.json").read_text()):
        jar = directory / url.rsplit("/", 1)[1]
        if not target and not jar.name.startswith("truffledata-"):
            continue
        base = jar.stem.removesuffix("-thinlto")
        archive = any(base.endswith("-" + name) for name in PLATFORMS.values())
        if archive and (external_native or not jar.stem.endswith(variant)):
            continue
        pinned_jar(url, digest, jar)
        if archive:
            path = _stage_native(jar, directory, target, thinlto)
            flags = [f"-H:CLibraryPath={path}", f"--native-compiler-options=-I{path}"]
        else:
            jars.append(jar)
    if target and not flags and not external_native:
        raise SystemExit(f"Missing Bemo native dependency for {target}")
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
