"""Fetch verified Banda inputs for packaging or one native control."""

import argparse
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "integration/native"))

from release_matrix import download, host_name  # noqa: E402

TARGETS = ("darwin-arm64", "linux-arm64", "linux-x86_64")
MANIFESTS = {
    "v9.4.0-trufflestar.11": "7f7f1f70f57eae314e1eddb34b02f95c5aa82397f6a1da59e5ecc3197ecf9707",
    "v9.4.0-trufflestar.10": "f544d26702380a4a85f91e36841b64c0ed211d8bbe720509609d7053d927b4e3",
    "v9.4.0-trufflestar.7": "369e38152468b7e65d4591ce5315d0f7fe15b8077a418d8250b0cd33122af211",
    "v9.4.0-trufflestar.8": "9090b615d32ab6698152c7692b95769ef20499ed4146134a44c638d6ce7dd7b4",
    "v9.4.0-trufflestar.9": "41cd606985f465c48c1b4ced3b951b0c9e6bb767d0380e2c2b534b66e475e4bc",
}
ADDON = (
    "https://github.com/elide-dev/toolchain/releases/download/v2026.12.5/"
    "elide-toolchain-2026.12.5-linux-amd64-cosmo.tar.xz"
)
ADDON_SHA256 = "dd61497aae3e7e4477f61c2db57a3d5ca91fb4af2300a459b23fa208ba7ac6aa"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work", type=Path)
    parser.add_argument("--tag", required=True, choices=MANIFESTS)
    parser.add_argument(
        "--target", choices=TARGETS, help="Fetch only this runner's native control"
    )
    args = parser.parse_args()
    if args.target and host_name() != args.target:
        parser.error(f"Expected {args.target} runner, got {host_name()}")

    work = args.work.resolve()
    url = f"https://github.com/elide-dev/banda/releases/download/{args.tag}"
    sums = work / "SHA256SUMS"
    download(f"{url}/SHA256SUMS", MANIFESTS[args.tag], sums)
    pins = {}
    for line in sums.read_text().splitlines():
        digest, name = line.split("  ")
        pins[name] = digest

    def native(target):
        return f"bazel-9.4.0-trufflestar-native-{target}"

    if args.target:
        name = native(args.target)
        download(f"{url}/{name}", pins[name], work / "bazel")
        (work / "bazel").chmod(0o755)
        return

    for name in ("BAZEL-LICENSES.txt", *map(native, TARGETS)):
        download(f"{url}/{name}", pins[name], work / "payloads" / name)
    archive = work / "addon.tar.xz"
    download(ADDON, ADDON_SHA256, archive)
    subprocess.run(["tar", "-xf", archive, "-C", work], check=True)


if __name__ == "__main__":
    main()
