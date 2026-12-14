# bazel value ["Provider", "struct", "pkg", "x_suffix", True, True, True, True, True, True]
load(":defs.bzl", "BOX", "DATA", "Info", "echo")
new = BOX.create(name = DATA.name, files = DATA.files, run = DATA.run)
capture([type(Info), type(new), new.name, new.run("x"), new == DATA, check_identity("BOX", echo(BOX)), check_identity("DATA", BOX.data), check_identity("Info", BOX.create), check_identity("emit", new.run), check_identity("META", BOX.meta)])
