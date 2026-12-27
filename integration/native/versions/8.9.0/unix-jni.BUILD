# Bazel 8 has a built-in cc_static_library. Its pinned rules_cc 0.1.1 has no
# equivalent .bzl file. Match src/main/native:libunix_jni.so's private sources.
cc_library(
    name = "unix_jni_objects",
    srcs = [
        "macros.h",
        "process.cc",
        "unix_jni.cc",
        "unix_jni.h",
        ":jni.h",
        ":jni_md.h",
        ":jni_os",
    ],
    copts = ["-DBLAZE_JAVA_CPU=\"k8\""],
    includes = ["."],
    deps = [
        ":blake3_jni",
        ":latin1_jni_path",
        "//src/main/cpp/util:logging",
        "//src/main/cpp/util:md5",
        "//src/main/cpp/util:port",
    ],
)

cc_static_library(
    name = "unix_jni",
    deps = [":unix_jni_objects"],
)
