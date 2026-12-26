# Experimental Banda Cosmo bundle

Build one local `banda.com` with the native Banda client and server for each
available platform. The Cosmopolitan [Actually Portable Executable](https://justine.lol/ape.html)
launcher selects an embedded executable offline. The payloads come unchanged
from [Banda Preview 6](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.6).
They retain that release's Native Image options, runtime libraries and platform
requirements. This experiment produces no new PGO profiles. There is no public
Cosmo release.

| Host | ARM64 | x86-64 |
| --- | --- | --- |
| macOS | Verified locally | Missing native payload |
| Linux with glibc | Verified in an ARM64 container | Verified under emulation |
| Windows | Missing native payload | Missing native payload |

Preview 6 declares a minimum of macOS 11.0 for the ARM64 client and macOS
26.0 for the embedded server in their Mach-O `LC_BUILD_VERSION` records.
Use macOS 26 or later to run both.

The prototype has a PE entry for Windows x64, with native CPU detection for
Windows on ARM under x64 emulation. Neither Windows path has been exercised.
An unbundled target fails without downloading anything or running stock Bazel.
The Linux selection requires glibc. For musl, use the separate x86-64 musl
binary directly.

## Build from verified release assets

Run from the TruffleStar repository root on macOS with Xcode Command Line
Tools and Python 3.11 or newer. Use a checkout path without spaces for
Cosmocc. The Elide add-on below contains the dual-architecture Cosmocc 5.1.0
tools despite its Linux asset name. Apple `cc` compiles its Apple Silicon
loader at packaging time. Allow about 3 GiB of scratch space.

```sh
set -eu
tag=v9.4.0-trufflestar.6
work="$PWD/dist/banda-cosmo"
mkdir -p "$work/payloads"
curl -fL --retry 3 -o "$work/addon.tar.xz" \
  https://github.com/elide-dev/toolchain/releases/download/v2026.12.5/elide-toolchain-2026.12.5-linux-amd64-cosmo.tar.xz
printf '%s  %s\n' dd61497aae3e7e4477f61c2db57a3d5ca91fb4af2300a459b23fa208ba7ac6aa \
  "$work/addon.tar.xz" | shasum -a 256 -c -
tar -xf "$work/addon.tar.xz" -C "$work"

url="https://github.com/elide-dev/banda/releases/download/$tag"
curl -fL --retry 3 -o "$work/SHA256SUMS" "$url/SHA256SUMS"
printf '%s  %s\n' d0827f3c7196c6f6edf8db4fe13d725f34243913c00b94caa9e617b97c73ee48 \
  "$work/SHA256SUMS" | shasum -a 256 -c -
for asset in BAZEL-LICENSES.txt \
  bazel-9.4.0-trufflestar-native-darwin-arm64 \
  bazel-9.4.0-trufflestar-native-linux-arm64 \
  bazel-9.4.0-trufflestar-native-linux-x86_64
do
  curl -fL --retry 3 -o "$work/payloads/$asset" "$url/$asset"
done

python3 tools/banda/cosmo/build.py --tag "$tag" \
  --payloads "$work/payloads" --checksums "$work/SHA256SUMS" \
  --cosmocc "$work/elide-toolchain/libexec/cosmocc/bin/cosmocc" \
  --output "$work/banda.com"
```

With a trusted Banda checkout at `banda/`, omit `--checksums` to use
`banda/releases/<tag>/SHA256SUMS`. The builder verifies each included file's
SHA-256, checks the client and server OS and CPU, confirms the build label and
embeds `BAZEL-LICENSES.txt`. A missing file named by a supported target's
checksum fails the build. Add `--require-all` to reject a manifest missing any
of the six targets. Preview 6 fails that stricter check.

## Run and install

Use an executable, root-owned sticky `/tmp` for the Unix bootstrap. It uses
`/bin/sh`, `/usr/bin/uname`, `/usr/bin/mktemp`, and `dd`, `chmod`, `rm` and
`rmdir` in `/bin`. Preserve the bundle's execute bit when transferring it.
Explicit shell invocation also works without an APE kernel handler.

```sh
chmod +x dist/banda-cosmo/banda.com
/bin/sh dist/banda-cosmo/banda.com --version
mkdir -p "$HOME/.local/bin"
/bin/sh dist/banda-cosmo/banda.com --banda-install "$HOME/.local/bin/banda"
"$HOME/.local/bin/banda" --version
```

The three-platform bundle is about 273 MiB. Direct invocation extracts about
90 MiB each time into a private directory and removes the copy after the
client exits. Forced termination can leave a directory behind. No executable
cache is shared or reused. For everyday builds, use `--banda-install PATH` once
to avoid repeated extraction. Choose a trusted existing parent directory on
a filesystem supporting hard links. Installation publishes an owner-only
executable atomically and refuses to replace any existing destination. Choose
a new filename when upgrading.

The launcher verifies the extracted bytes against a compiled BLAKE2b-256
digest before executing or installing them. This catches damaged payloads.
Verify the entire bundle against a trusted digest before running a copy from
another machine. The loader and its embedded digests travel together.

## Verify

```sh
python3 -m unittest discover -s tools/banda/cosmo
python3 tools/banda/cosmo/check.py --tag v9.4.0-trufflestar.6 dist/banda-cosmo/banda.com
```

The offline tests cover mismatched client and server targets, server filenames,
relative loader paths, mixed versions, bad checksums and incomplete manifests.
Run the second command on each supported host. It queries a real Bazel target
with an isolated output root and missing JDK, requires Shenandoah, compares the
installed bytes and version, checks that installation preserves existing files,
and rejects a corrupted copy.
`--loader PATH` lets an emulator invoke an explicit APE loader. That mode
bypasses the Unix shell bootstrap.
