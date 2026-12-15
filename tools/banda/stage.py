"""Stage only checksum-pinned raw Banda executables for the licensed R2 catalog."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import zipfile

PLATFORMS = ("darwin-arm64", "linux-arm64", "linux-x86_64", "linux-x86_64-musl")


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def stage(tag, source, output, pins=Path(__file__).with_name("pins")):
    match = re.fullmatch(r"v(\d+\.\d+\.\d+)-trufflestar\.\d+", tag, re.ASCII)
    if not match:
        raise ValueError("Invalid Banda tag")
    sums = source / "SHA256SUMS"
    if digest(sums) != (pins / tag).read_text().strip():
        raise ValueError("Unapproved SHA256SUMS digest")
    lines = sums.read_text().splitlines()
    version = tag[1:]
    approvals = {}
    for platform in PLATFORMS:
        name = f"bazel-{match[1]}-trufflestar-native-{platform}"
        binary = source / name
        sha = digest(binary)
        if [line for line in lines if line.endswith("  " + name)] != [f"{sha}  {name}"]:
            raise ValueError(f"Checksum mismatch for {name}")
        with zipfile.ZipFile(binary) as archive:
            if archive.read("build-label.txt") != version.encode():
                raise ValueError(f"Wrong build label for {name}")
        key = f"banda/v1/objects/{sha}/{name}"
        artifact = dict(id=f"banda/{version}/{platform}", platform=platform, filename=name,
                        sha256=sha, size=binary.stat().st_size, objectKey=key,
                        archiveType="raw", executable="bazel")
        manifest = dict(schemaVersion=1, product="banda", version=version, releaseTag=tag,
                        sourceRepository="elide-dev/trufflestar", artifacts=[artifact])
        data = (json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n").encode()
        manifest_key = f"banda/v1/manifests/{tag}/{hashlib.sha256(data).hexdigest()}.json"
        for path in (output / key, output / manifest_key):
            path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(binary, output / key)
        (output / manifest_key).write_bytes(data)
        approvals[artifact["id"]] = manifest_key
    return approvals


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(exist_ok=False)
    print(json.dumps(stage(args.tag, args.source, args.output), sort_keys=True))
