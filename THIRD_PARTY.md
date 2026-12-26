# Third-party components

The [license choice](LICENSE) covers original TruffleStar code and documentation. Upstream material retains its own terms, including context in patch files. This is a source map. Check the contents of each binary separately before redistribution.

| Component | Source and use |
| --- | --- |
| [Bazel 9.4.0](https://github.com/bazelbuild/bazel/tree/ae695b6c4615882b8eb53c87ee9f324028f11776) | The patches in [integration/bazel](integration/bazel) and [integration/native](integration/native) modify Bazel. Preserve its [Apache license](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/LICENSE) and the notices for embedded tools. |
| [GraalPy parser](https://github.com/elide-dev/graalpython/tree/23ef5824c8fed29d91145a3caf0f7aa77905685d/graalpython/com.oracle.graal.python.pegparser) | [Parser build](BUILD.bazel) specializes the downloaded sources. Retain upstream source headers and license files. |
| GraalVM, Truffle and JVM libraries | [MODULE.bazel](MODULE.bazel) pins the SDK archives and [maven_install.json](maven_install.json) records JAR checksums. CE and EE are separate builder choices. Review the selected distribution's terms and third-party notices. |
| Native transport and serialization | [RPC artifacts](integration/native/rpc.lock.json) are pinned by URL and digest. [Packaging](integration/native/build-bazel) embeds `rpc-notices.txt`. |
| Test and build dependencies | See [Bzlmod](MODULE.bazel.lock) and the [Go comparison tools](tools/oracle/go.mod). |

For [Banda](https://github.com/elide-dev/banda), keep the executable, upstream license bundle, runtime notices, checksums and matching source revision together. The project license does not relicense bundled dependencies.
