# Native Bazel toolchain checks

Run these independent fixtures with a native Bazel binary and stock Bazel 9.3.3 or Bazelisk. The runner creates a separate Bzlmod workspace for each language, registers its host toolchain and builds with fresh output bases. All three modes ignore Bazel rc files and request sandboxed local execution.

```sh
integration/native/toolchains/check /path/to/bazel-native
integration/native/toolchains/check /path/to/bazel-native --only android
```

The actions use the installed JDK, Rust toolchain, Go distribution and Swift compiler. On macOS, Swift uses the SDK selected by `xcrun`. The Android fixture downloads checksummed [AAPT2](https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/8.13.2-14304508/aapt2-8.13.2-14304508.pom), [D8](https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.13.25/r8-8.13.25.pom) and [Android API 16 classes and resources](https://repo.maven.apache.org/maven2/com/google/android/android/4.1.1.4/android-4.1.1.4.pom) into the temporary directory. This path uses `curl` with its normal TLS verification and supports macOS and Linux x86-64. It requires no Android SDK installation or license prompt.

Each mode must resolve the declared toolchain, expose its compiler action in the action graph and report a sandboxed build. The runner executes the Java JAR and the Rust, Go and Swift binaries and checks their output. For Android, it checks the linked manifest and resource table with AAPT2 and verifies the Activity descriptor in the packaged DEX. That fixture exercises unsigned APK production and inspection. These are focused Bazel toolchain registration and action checks with real compilers, using small fixture-specific rules.

Toolchain discovery, download, analysis, compiler action and artifact failures carry their own phase labels. Recognized native-image registration failures found in the native client diagnostic or server log carry the `native image metadata` label. The runner continues with the other fixtures and modes after a failure.

## Recorded run

The run used macOS arm64 (macOS 26.6.2), stock Bazel 9.3.3 and native Bazel 9.3.3 from [973f6d9](https://github.com/elide-dev/trufflestar/commit/973f6d911161b304e6d0877d0842ceb2a21b33d7). The native executable SHA-256 was `75082ccba59c27bde4cf74de7401409fa64bc2b2d6deb445f717e8628fe167ff`.

| Fixture | Tools used | Stock | Native | Native workspace mode |
| --- | --- | --- | --- | --- |
| Java | javac 21.0.2, Java 17 class target | `java:5` | `java:5` | `java:5` |
| Rust | rustc 1.101.0-nightly (a30aa9064) | `rust:5` | `rust:5` | `rust:5` |
| Go | Go 1.26.4 | `go:5` | `go:5` | `go:5` |
| Swift | Apple Swift 6.4.2, macOS SDK 27.2 | `swift:5` | `swift:5` | `swift:5` |
| Android | javac 21.0.2, AAPT2 2.20-14304508, D8 8.13.25, API 16 | APK verified | APK verified | APK verified |

All 15 builds ran in the Darwin sandbox. Workspace mode emitted the fixture rule trace. All artifact checks passed. The final run reported zero toolchain failures and zero native-image metadata failures.
