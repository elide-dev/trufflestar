# Experimental Banda Cosmo bundle

For everyday use, [install Banda with Rhun](https://github.com/elide-dev/banda#rhun).
The published 5.7 MiB Cosmopolitan installer downloads just the native executable
and notices for your host. The [GitHub Action](https://github.com/elide-dev/banda#github-actions)
uses that same installer. Both pay the installation cost only once.

Build one local `banda.com` with the native Banda client and server for each
available platform. The Cosmopolitan [Actually Portable Executable](https://justine.lol/ape.html)
launcher selects an embedded executable offline. The payloads come unchanged
from [Banda Preview 8](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.8).
They retain that release's Native Image options, runtime libraries and platform
requirements. This experiment produces no new PGO profiles. The offline
bundle is available as a CI artifact only.

**Use the bundle as an offline installer.** The Cosmopolitan code selects,
verifies and extracts a native application. Only the launcher is portable.
Bazel’s C++ client and Native Image server still need a build for each
supported OS and CPU. The native download remains the smaller option.

| Host | ARM64 | x86-64 |
| --- | --- | --- |
| macOS | Embedded | Missing native payload |
| Linux with glibc | Embedded | Embedded |
| Windows | Missing native payload | Missing native payload |

The Preview 8 Apple silicon client and server both declare macOS 11.0 in
their Mach-O `LC_BUILD_VERSION` records. Each bundle also contains a
separately compiled Apple silicon loader. Test it on the oldest OS you
deploy to.

The prototype has a PE entry for Windows x64, with native CPU detection for
Windows on ARM under x64 emulation. Neither Windows path has been exercised.
An unbundled target fails without downloading anything or running stock Bazel.
The Linux selection requires glibc. For musl, use the separate x86-64 musl
binary directly.

## Launch results

[Six paired rounds on each hosted runner](https://github.com/elide-dev/trufflestar/actions/runs/52147429780)
used the same Preview 7 bundle on December 27, 2026. Each row gives median
milliseconds for the entire command. The final column gives the median
sampled peak in MiB of the Bazel server alone on a repeat query. The first
query uses a fresh installation root and output base. Its repeat must
reuse the same daemon. Host links open the raw samples.

| Runner | Launch | `--version` | First query | Repeat | Repeat RSS |
| --- | --- | ---: | ---: | ---: | ---: |
| [macOS ARM64](results/darwin-arm64.json) | Native | 12.9 | 1,258.9 | 31.0 | 113.7 |
| [macOS ARM64](results/darwin-arm64.json) | Direct APE | 390.0 | 1,765.5 | 508.2 | 116.4 |
| [macOS ARM64](results/darwin-arm64.json) | Installed | 18.7 | 1,340.5 | 38.0 | 113.7 |
| [Linux AMD64](results/linux-x86_64.json) | Native | 2.5 | 1,741.1 | 11.9 | 127.0 |
| [Linux AMD64](results/linux-x86_64.json) | Direct APE | 219.7 | 2,009.4 | 226.9 | 128.3 |
| [Linux AMD64](results/linux-x86_64.json) | Installed | 2.2 | 1,593.5 | 12.8 | 127.5 |
| [Linux ARM64](results/linux-arm64.json) | Native | 2.4 | 1,485.2 | 15.0 | 129.6 |
| [Linux ARM64](results/linux-arm64.json) | Direct APE | 331.2 | 1,831.7 | 325.1 | 130.3 |
| [Linux ARM64](results/linux-arm64.json) | Installed | 2.1 | 1,474.0 | 13.9 | 129.6 |

The one-time `--banda-install` command took 446 ms on macOS,
211 ms on Linux AMD64 and 325 ms on Linux ARM64. Each installed file
matched the native release SHA-256. Running the APE directly kept that
extraction cost in every command, including queries with a warm server.
Small differences between the two byte-identical executables should be
treated as run-to-run variation.

### Upstream projects

We measured ten Java, Kotlin, C and C++ targets on each runner. Each of
the three paired rounds ran the same native payload directly and through
the offline bundle. The table shows the extra milliseconds per command
across the ten targets. The last column spans the per-target medians.

| Runner | First build | Source edit | Unchanged | Unchanged range |
| --- | ---: | ---: | ---: | ---: |
| [Apple M4 Max](results/upstream-macos-arm64.md) · [samples](results/upstream-macos-arm64.json) | +260 ms | +257 ms | +259 ms | +256 to +281 ms |
| [Threadripper PRO 9965WX](results/upstream-linux-amd64.md) · [samples](results/upstream-linux-amd64.json) | +217 ms | +181 ms | +185 ms | +149 to +206 ms |

The native executable was faster for every unchanged build by paired median.
On the Mac, the offline bundle took 5.31–7.74× as long. On Linux, it took
3.12–14.46× as long. Both copies produced matching class or object bytes.

For each target, subtract native elapsed time from bundle elapsed time in
each round, then take the median of the three differences. Only sampled peak RSS was recorded for these runs. RSS covers
only the Bazel server. The launchers and compilers are excluded. These
measurements concern the offline bundle. Rhun runs during installation
and subsequent builds call the native executable directly.

These tests use a single offline filegroup on GitHub-hosted virtual
machines. They measure launcher costs. The Apple runner reported an
Apple M1 (Virtual), the Linux x86-64 runner an AMD EPYC 9V45 and the
Linux ARM64 runner reported only its architecture. These are different
hosts from the upstream benchmark pool. The Linux payloads use glibc.
The standalone musl build is outside this experiment.

## Build from verified release assets

Run from the TruffleStar repository root on macOS with Xcode Command Line
Tools and Python 3.11 or newer. Use a checkout path without spaces for
Cosmocc. The Elide add-on below contains the dual-architecture Cosmocc 5.1.0
tools despite its Linux asset name. Apple `cc` compiles its Apple Silicon
loader at packaging time. Allow about 3 GiB of scratch space.

```sh
set -eu
tag=v9.4.0-trufflestar.8
work="$PWD/dist/cosmo-preview-8"
python3 tools/banda/cosmo/prepare.py "$work" --tag "$tag"
python3 tools/banda/cosmo/build.py --tag "$tag" \
  --payloads "$work/payloads" --checksums "$work/SHA256SUMS" \
  --cosmocc "$work/elide-toolchain/libexec/cosmocc/bin/cosmocc" \
  --output "$work/banda.com"
```

[prepare.py](prepare.py) pins the upstream toolchain archive and release manifest.
With a trusted Banda checkout at `banda/`, omit `--checksums` to use
`banda/releases/<tag>/SHA256SUMS`. The builder verifies each included file's
SHA-256, checks the client and server OS and CPU, confirms the build label and
embeds `BAZEL-LICENSES.txt`. A missing file named by a supported target's
checksum fails the build. Add `--require-all` to reject a manifest missing any
of the six targets. Preview 8 includes three of those six payloads.

## Run and install

Use an executable, root-owned sticky `/tmp` for the Unix bootstrap. It uses
`/bin/sh`, `/usr/bin/uname`, `/usr/bin/mktemp`, and `dd`, `chmod`, `rm` and
`rmdir` in `/bin`. Preserve the bundle's execute bit when transferring it.
Explicit shell invocation also works without an APE kernel handler.

```sh
chmod +x dist/cosmo-preview-8/banda.com
/bin/sh dist/cosmo-preview-8/banda.com --version
mkdir -p "$HOME/.local/bin"
/bin/sh dist/cosmo-preview-8/banda.com --banda-install "$HOME/.local/bin/bazel"
"$HOME/.local/bin/bazel" --version
```

The three-platform bundle is about 267 MiB. Direct invocation extracts about
90 MiB each time into a private directory and removes the copy after the
client exits. Forced termination can leave a directory behind. No executable
cache is shared or reused. For everyday builds, use `--banda-install PATH` once
to avoid repeated extraction. Choose a trusted existing parent directory on
a filesystem supporting hard links. Installation publishes an owner-only
executable atomically and refuses to replace any existing destination. Choose
a new filename when upgrading. The installed copy runs as `bazel` without
invoking the APE again. It uses the usual Bazel installation and server caches.

The launcher verifies the extracted bytes against a compiled BLAKE2b-256
digest before executing or installing them. This catches damaged payloads.
Verify the entire bundle against a trusted digest before running a copy from
another machine. The loader and its embedded digests travel together.

## Verify

```sh
python3 -m unittest discover -s tools/banda/cosmo
python3 tools/banda/cosmo/check.py --tag v9.4.0-trufflestar.8 dist/cosmo-preview-8/banda.com
```

The offline tests cover mismatched client and server targets, server filenames,
relative loader paths, mixed versions, bad checksums and incomplete manifests.
Run the second command on each supported host. It queries a real Bazel target
with an isolated output root and missing JDK, requires Shenandoah, compares the
installed bytes and version, checks that installation preserves existing files,
and rejects a corrupted copy.
`--loader PATH` lets an emulator invoke an explicit APE loader. That mode
bypasses the Unix shell bootstrap.


## Measure the launch cost

The [manual comparison](../../../.github/workflows/cosmo.yml) builds one APE,
then checks its SHA-256 on a hosted Apple silicon Mac and two hosted Linux
runners, AMD64 and ARM64. Each runner verifies that the embedded host
payload, the installed copy and the native release have identical bytes.
Six rounds cover the six possible orders of the three launch methods.

The [launch benchmark](bench.py) measures `--version`, a query with a fresh
Bazel installation and output base, then a repeat on the same daemon.
Time includes the entire command. The one-time install is timed separately.
RSS covers only the Bazel server and excludes both launchers. A missing
RSS sample stays empty. Use a trusted hash of the bundle you just built.

```sh
chmod +x "$work/payloads/bazel-9.4.0-trufflestar-native-darwin-arm64"
sha=$(shasum -a 256 "$work/banda.com" | cut -d " " -f 1)
python3 tools/banda/cosmo/bench.py --tag "$tag" --rounds 6 \
  --native "$work/payloads/bazel-9.4.0-trufflestar-native-darwin-arm64" \
  --cosmo "$work/banda.com" --cosmo-sha256 "$sha" \
  --checksums "$work/SHA256SUMS" --output "$work/launch.json"
```

Set `upstream=true` in the workflow to profile all ten [project
targets](../../upstream) on the Linux AMD64 benchmark runner. Also set
`macos=true` to opt into the shared Mac CI pool. Each CodSpeed time includes the selected launcher. The control
is the host release executable. Both use the same compilers and must
produce matching class or object bytes. An installed copy of the same
digest is already covered by the native control.
