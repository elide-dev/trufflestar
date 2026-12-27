"""Windows x64 qualification inputs and checks for the native Bazel build."""

import hashlib
import json
from pathlib import Path
import subprocess
from zipfile import ZipFile

ELIDE = "25.7.0-elide.17"
SHA256 = {
    "ce": "4dbcd4ad77c5800cf1bfb07e77632e56047ee34fc028a89c3192ea68f683deda",
    "ee": "6e021fd2a085f1e89f322267fb1d310c5c9d61293efd7759f446bcc612514dd0",
}


def sdk(work, ee):
    edition = "ee" if ee else "ce"
    name = f"graalvm-{edition}-{ELIDE}-windows-amd64.zip"
    url = f"https://maven.elide.dev/gvm-elide/{ELIDE}/dist/{name}"
    archive = work / name
    subprocess.run(
        ["curl.exe", "-fsSL", "--retry", "3", url, "-o", archive], check=True
    )
    checksum = hashlib.sha256()
    with archive.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(chunk)
    if checksum.hexdigest() != SHA256[edition]:
        raise SystemExit(f"Checksum mismatch for {name}")
    root = work / "jdk"
    with ZipFile(archive) as bundle:
        bundle.extractall(root)
    archive.unlink()
    homes = [
        p.parent.parent
        for p in root.rglob("bin/native-image.cmd")
        if p.with_name("javac.exe").is_file()
    ]
    if len(homes) != 1:
        raise SystemExit(f"Expected one Windows Native Image SDK in {name}")
    return homes[0]


def runtime_jars(root, execution_root, *, bazel="bazel"):
    # Windows normally has a runfiles manifest instead of a tree of symlinks.
    # Read the configured runtime closure after building the Java binary.
    expression = (
        r'"\n".join([f.path for f in providers(target)["DefaultInfo"]'
        '.default_runfiles.files.to_list() if f.path.endswith(".jar")])'
    )
    paths = subprocess.check_output(
        [
            bazel,
            "--batch",
            "cquery",
            "--config=local",
            "//:trufflestar",
            "--output=starlark",
            "--starlark:expr=" + expression,
        ],
        cwd=root,
        text=True,
    )
    jars = []
    required = {"libstarlark.jar", "libpegparser.jar"}
    for line in paths.splitlines():
        path = Path(line)
        if path.name in required or "/org/graalvm/" in path.as_posix():
            jars.append(execution_root / path)
    if required.difference(jar.name for jar in jars) or not all(
        jar.is_file() for jar in jars
    ):
        raise SystemExit("Missing built TruffleStar runtime jars")
    return jars


def native_image(jdk, work, args):
    # cmd.exe limits commands to 8191 characters. The Native Image driver reads
    # UTF-8 argument files using the JDK's double-quote and backslash escapes.
    argfile = work / "native-image.args"
    argfile.write_text(
        "".join(json.dumps(str(arg), ensure_ascii=False) + "\n" for arg in args),
        encoding="utf-8",
    )
    subprocess.run(
        [
            "cmd.exe",
            "/d",
            "/c",
            "call",
            jdk / "bin/native-image.cmd",
            "@" + argfile.name,
        ],
        cwd=work,
        check=True,
    )


def verify_amd64(stream, name):
    """Check the DOS header, PE signature and COFF machine before execution."""
    header = stream.read(64)
    if len(header) == 64 and header[:2] == b"MZ":
        offset = int.from_bytes(header[60:], "little")
        stream.seek(offset)
        if stream.read(6) == b"PE\x00\x00\x64\x86":
            return
    raise SystemExit(f"Expected Windows AMD64 executable for {name}")
