"""Split symbols before appending Bazel's ZIP. Only export named release files."""

import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile


def image_flags(work):
    # Keep local symbols until the final client and server are split together.
    return [
        # NativeBazel reads this once during build-time class initialization.
        "-J-Dtrufflestar.release=true",
        "--emit",
        f"build-report={work}/image/build-report.html",
        "--enable-sbom=export,hashes",
        "-H:-DeleteLocalSymbols",
        "-H:-StripDebugInfo",
    ]


def output(*cmd):
    return subprocess.check_output(cmd, text=True).strip()


def split(binary, target, symbols):
    target.parent.mkdir(parents=True, exist_ok=True)
    name = target.name
    if sys.platform == "darwin":
        uuid = output("dwarfdump", "--uuid", binary).split()[1]
        table = symbols / (name + ".nm")
        with table.open("w") as f:
            subprocess.run(["nm", "-n", "-U", binary], stdout=f, check=True)
        if not table.stat().st_size:
            raise RuntimeError(f"No local symbols for {name}")
        subprocess.run(["strip", "-x", "-o", target, binary], check=True)
        subprocess.run(["codesign", "--force", "--sign", "-", target], check=True)
        if output("dwarfdump", "--uuid", target).split()[1] != uuid:
            raise RuntimeError("Stripping changed the Mach-O UUID")
        (symbols / (name + ".uuid")).write_text(uuid + "\n")
    else:
        debug = symbols / (name + ".debug")
        subprocess.run(["objcopy", "--only-keep-debug", binary, debug], check=True)
        if ".symtab" not in output("readelf", "-SW", debug):
            raise RuntimeError(f"Missing symbol table for {name}")
        subprocess.run(
            ["objcopy", "--strip-all", f"--add-gnu-debuglink={debug}", binary, target],
            check=True,
        )
        sections = output("readelf", "-SW", target)
        if (
            ".symtab" in sections
            or ".gnu_debuglink" not in sections
            or ".debug_info" in sections
        ):
            raise RuntimeError(f"Failed to split symbols for {name}")
    target.chmod(0o755)
    return target


def prepare(work, client, image, helpers):
    bundle = work / "release-files"
    bundle.mkdir()
    reports = list(image.glob("*.html"))
    if len(reports) != 1:
        raise RuntimeError(f"Expected one Native Image report, got {reports}")
    shutil.copyfile(reports[0], bundle / "build-report.html")
    sbom = image / "bazel-server.sbom.json"
    data = json.loads(sbom.read_bytes())
    if data.get("bomFormat") != "CycloneDX" or not data.get("components"):
        raise RuntimeError("Invalid Native Image SBOM")
    shutil.copyfile(sbom, bundle / "sbom.json")
    symbols = work / "symbols"
    symbols.mkdir()
    stripped = work / "stripped"
    client = split(client, stripped / "bazel", symbols)
    server = split(image / "bazel-server", stripped / "bazel-server", symbols)
    server.replace(image / "bazel-server")
    if helpers:
        for name, path in helpers.items():
            helpers[name] = split(path, stripped / Path(name).name, symbols)
    with tarfile.open(bundle / "symbols.tar.gz", "w:gz") as tar:
        for path in sorted(symbols.iterdir()):
            tar.add(path, arcname=path.name)
    return client, bundle


def publish(binary, bundle):
    # Record the binary digest alongside the sidecars.
    (bundle / "SHA256SUMS").write_text(
        f"{hashlib.sha256(binary.read_bytes()).hexdigest()}  ../{binary.name}\n"
        + "".join(
            f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n"
            for p in sorted(bundle.iterdir())
        )
    )
    shutil.copytree(
        bundle, binary.parent / (binary.name + ".files"), dirs_exist_ok=True
    )
