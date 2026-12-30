# Experimental Banda Cosmo bundle

[Download `banda.com`](https://github.com/elide-dev/banda/releases/download/cosmo-v9.4.0-trufflestar.10/banda.com) · [Checksums and notices](https://github.com/elide-dev/banda/releases/tag/cosmo-v9.4.0-trufflestar.10)

One 227 MiB file installs [Banda Preview 10](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.10)
on Apple silicon and glibc Linux on x86-64 and ARM64. The Cosmopolitan
[Actually Portable Executable](https://justine.lol/ape.html) selects and
verifies an embedded native binary for the host. Each binary contains its
own C++ client and Native Image server. Installation works offline. Builds
still need their external inputs and toolchains.

Download the file into a fresh directory and run the following there.

```sh
(
  set -eu
  chmod u+rx ./banda.com
  echo 'b01a28f7b0113ca0f54a4844c94bb3b447d996a2f429cc8014436dd0a0a2a216  banda.com' | shasum -a 256 -c -
  /bin/sh ./banda.com --banda-install "$PWD/banda"
  ./banda --version
)
```

Both Bash and APE need to read the bundle. If Bash reports `Permission denied`
and APE reports `open failed w/ errno 13`, check `ls -le@ ./banda.com` on
macOS. For a file you own, `chmod u+rx ./banda.com` restores read and
execute access. Adding execute permission alone leaves an unreadable file
unreadable.

Expect `bazel 9.4.0-trufflestar.10`. Run the installed copy for subsequent
commands to avoid extracting the same payload again. For one online host,
the [5.7 MiB Rhun installer](https://github.com/elide-dev/banda#rhun)
downloads only that host’s binary and notices.

| Host | ARM64 | x86-64 |
| --- | --- | --- |
| macOS | Embedded | Missing native payload |
| Linux with glibc | Embedded | Embedded |
| Windows | Missing native payload | Missing native payload |

The Preview 10 Apple silicon client and server both declare macOS 11.0 in
their Mach-O `LC_BUILD_VERSION` records. Each bundle also contains a
separately compiled Apple silicon loader. Test it on the oldest OS you
deploy to.

The prototype has a PE entry for Windows x64, with native CPU detection for
Windows on ARM under x64 emulation. Neither Windows path has been exercised.
An unbundled target fails without downloading anything or running stock Bazel.
The Linux selection requires glibc. For musl, use the separate x86-64 musl
binary directly.

## Preview 10 launch results

[All three runners](https://github.com/elide-dev/trufflestar/actions/runs/52749763553)
ran the published bundle directly from Bash and verified that installation
produced the exact native release bytes. The first three columns show median
repeat query times on a warm server across six rounds. The last column
shows the median installation time. Direct invocation extracts the native
payload on every command.

| Runner and samples | Native download | Direct APE | Installed copy | Installation |
| --- | ---: | ---: | ---: | ---: |
| [Apple silicon](results/preview-10/darwin-arm64.json) | 33.2 ms | 436.9 ms | 35.0 ms | 438.7 ms |
| [Linux x86-64](results/preview-10/linux-x86_64.json) | 13.7 ms | 330.5 ms | 13.3 ms | 315.7 ms |
| [Linux ARM64](results/preview-10/linux-arm64.json) | 13.1 ms | 301.6 ms | 12.5 ms | 285.9 ms |

## Preview 9 launch results

[The same Preview 9 file](https://github.com/elide-dev/trufflestar/actions/runs/52672513072)
ran on all three hosted runners. Each verified the installed bytes against
the original native release and ran a Bazel query with no JDK available.
Times below are median repeat queries across six rounds on a warm server.
Installation was timed once per host.

| Runner and samples | Native download | Direct APE | Installed copy | One-time install |
| --- | ---: | ---: | ---: | ---: |
| [Apple silicon](results/preview-9/darwin-arm64.json) | 18.9 ms | 293.4 ms | 19.2 ms | 287 ms |
| [Linux x86-64](results/preview-9/linux-x86_64.json) | 11.4 ms | 266.0 ms | 10.6 ms | 251 ms |
| [Linux ARM64](results/preview-9/linux-arm64.json) | 8.3 ms | 345.7 ms | 7.7 ms | 335 ms |

The native download and installed copy are byte-identical. Direct APE
invocation repeats extraction on every query.

### Earlier Preview 7 results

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
tag=v9.4.0-trufflestar.10
work="$PWD/dist/cosmo-preview-10"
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
of the six targets. Preview 10 includes three of those six payloads.

## Run and install

Use an executable, root-owned sticky `/tmp` for the Unix bootstrap. It uses
`/bin/sh`, `/usr/bin/uname`, `/usr/bin/mktemp`, and `dd`, `chmod`, `rm` and
`rmdir` in `/bin`. Preserve the bundle's execute bit when transferring it.
The loader needs execute permission even when launched through `/bin/sh`.

```sh
chmod u+rx dist/cosmo-preview-10/banda.com
/bin/sh dist/cosmo-preview-10/banda.com --version
mkdir -p "$HOME/.local/bin"
/bin/sh dist/cosmo-preview-10/banda.com --banda-install "$HOME/.local/bin/bazel"
"$HOME/.local/bin/bazel" --version
```

The three-platform bundle is about 227 MiB. Direct invocation extracts about
75 MiB each time into a private directory and removes the copy after the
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
python3 tools/banda/cosmo/check.py --tag v9.4.0-trufflestar.10 dist/cosmo-preview-10/banda.com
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
