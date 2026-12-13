load("@rules_cc//cc:cc_static_library.bzl", "cc_static_library")

cc_library(
    name = "unix_jni_objects",
    srcs = [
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
        ":common",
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
