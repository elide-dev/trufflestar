# Repeated files in disk-cache trees

On a disk-cache hit, Bazel 9.4.0 updates the modification time of each
referenced file in the content-addressable store. Many output paths can
refer to the same blob. The [native server patch](../disk-cache.patch)
remembers successful updates while walking one REAPI `Tree`, including its root
and children. Bazel still parses the entire tree with the generated protobuf
parser before touching any referenced file.

The lookup holds at most 256 digest references per tree. A slot match requires
full digest equality. A different digest that lands in the same slot replaces
the prior entry only after a successful update. Empty files still need no CAS
lookup. Missing entries still stop an integrity check immediately, and a
best-effort walk retries missing entries on subsequent references.

Each new tree starts with an empty lookup. As with any disk-cache hit, another
process can remove a blob after its timestamp update. Repeated references in
one tree no longer recheck that blob while its successful update remains in
the lookup. To restore the original behavior, pass
`--host_jvm_args=-Dtrufflestar.diskCache.deduplicate=false` before the Bazel
command.

## Build-time check

[build-bazel](../build-bazel) runs [the same test](DiskCacheTreeTest.java)
against the stock server JAR and the patched client before building the image.

The test counts timestamp updates on Bazel's in-memory filesystem. For one
blob referenced by 4,097 files across three directories, stock Bazel makes
4,097 updates to that blob, Banda makes one, and disabling the patch restores
4,097. These counts measure VFS operations. End-to-end latency also depends on
the filesystem and the number and distribution of distinct digests.

Other cases cover unknown fields, a truncated tree, empty files, collisions,
eviction, both integrity policies, missing trees and files, and I/O errors.
