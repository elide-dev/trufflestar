# Third-party components

The [license choice](LICENSE) covers original TruffleStar code and documentation. Upstream material retains its own terms, including context in patch files. This is a source map. Check the contents of each binary separately before redistribution.

| Component | Source and use |
| --- | --- |
| [Bazel 9.4.0](https://github.com/bazelbuild/bazel/tree/ae695b6c4615882b8eb53c87ee9f324028f11776) | The patches in [integration/bazel](integration/bazel) and [integration/native](integration/native) modify Bazel. Preserve its [Apache license](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/LICENSE) and the notices for embedded tools. |
| [GraalPy parser](https://github.com/elide-dev/graalpython/tree/23ef5824c8fed29d91145a3caf0f7aa77905685d/graalpython/com.oracle.graal.python.pegparser) | [Parser build](BUILD.bazel) specializes the downloaded sources. Retain upstream source headers and license files. |
| GraalVM, Truffle and JVM libraries | [MODULE.bazel](MODULE.bazel) pins the SDK archives and [maven_install.json](maven_install.json) records JAR checksums. CE and EE are separate builder choices. Review the selected distribution's terms and third-party notices. |
| [Gson 2.15.0](https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.15.0/) | The optional JVM language server uses Gson for JSON-RPC. Copyright 2008 Google LLC. Preserve the [Apache 2.0 license](LICENSE-APACHE) when redistributing its JAR. |
| Static Unix JNI | The optimized Banda server builds Bazel's native bindings and [zstd-jni 1.5.6-9](https://github.com/luben/zstd-jni/tree/v1.5.6-9) from [pinned sources](integration/native/unix_zstd.py). The [binding and Zstandard notices](integration/native/zstd-jni.LICENSE) ship in `rpc-notices.txt`. |
| Local provider benchmarks | The [TLS](integration/native/tls) and [gzip](integration/native/gzip) probes use Bemo's static archive. The [digest probe](integration/native/hashing) links [AWS-LC](https://github.com/aws/aws-lc) from Elide LLVM. These benchmark executables are local only. |
| Native transport and serialization | [Bemo](https://github.com/elide-dev/bemo/tree/v0.7.0), Netty and [TruffleData](https://github.com/elide-dev/truffledata/tree/v0.30.0) use [RPC](integration/native/rpc.lock.json) and [JSON](integration/native/json/lock.json) pins. The JSON archive includes native parsing code. Check simdjson, simdutf, libc++ and libc++abi notices when distributing static code. [Packaging](integration/native/build-bazel) embeds `rpc-notices.txt`. |
| Experimental command transport | [Bemo source](https://github.com/elide-dev/bemo/tree/5e6036e6ecf986a304b86822db00a82e026b176a) and a modified [Netty HTTP/2 frame reader](https://github.com/netty/netty/tree/netty-4.2.22.Final/codec-http2) use the [source pins](integration/native/bemo_source.py). The experimental image includes the [mimalloc MIT license](integration/native/mimalloc.LICENSE). |
| Experimental Banda launcher | [Cosmopolitan](https://github.com/jart/cosmopolitan) supplies the loader, runtime and tools in the [Elide Cosmocc add-on](tools/banda/cosmo/README.md). Preserve the upstream notices for the launcher and each payload. |
| Test and build dependencies | See [Bzlmod](MODULE.bazel.lock) and the [Go comparison tools](tools/oracle/go.mod). |

For [Banda](https://github.com/elide-dev/banda), keep the executable, upstream license bundle, runtime notices, checksums and matching source revision together. The project license does not relicense bundled dependencies.
