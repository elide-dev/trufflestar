"""Use pkg.st during batch fetch without changing upstream Maven repositories."""

from contextlib import contextmanager
import os
from pathlib import Path
import shlex
import subprocess
import sys

CENTRAL = ("repo1.maven.org", "repo.maven.apache.org")
PROXY = "maven.pkg.st"


@contextmanager
def fetch_flags(work, jdk, name):
    """Give only the unpinned Coursier fetches a temporary Java launcher."""
    if name not in ("guice", "closure-compiler"):
        yield []
        return

    # rules_jvm_external derives the origin from the paths in Coursier’s JSON.
    # A direct mirror setting leaves those paths outside the declared repositories.
    home = work / "fetch-jdk"
    (home / "bin").mkdir(parents=True)
    for parent in (jdk, jdk / "bin"):
        for src in parent.iterdir():
            if src not in (jdk / "bin", jdk / "bin/java"):
                (home / src.relative_to(jdk)).symlink_to(src)
    java = home / "bin/java"
    command = shlex.join([sys.executable, "-I", "-B", __file__, str(jdk / "bin/java")])
    java.write_text(f'#!/bin/sh\nexec {command} "$@"\n')
    java.chmod(0o755)
    try:
        yield [
            "--repo_env=RJE_COURSIER_USE_JAVA_HOME=1",
            f"--repo_env=JAVA_HOME={home}",
        ]
    finally:
        # No wrapper or mirror participates in any timed invocation, including
        # tools that might have retained the JDK path discovered during fetch.
        java.unlink()
        java.symlink_to(jdk / "bin/java")


def origin(args, directory):
    """Recognize the repository-local cache used by the pinned JVM rules."""
    if len(args) != 1 or not args[0].startswith("@"):
        return None
    params = Path(args[0][1:])
    if params != directory / "java_argsfile" or params.is_symlink():
        return None
    argv = shlex.split(params.read_text())
    if "fetch" not in argv or "--credentials" in argv:
        return None
    caches = [b for a, b in zip(argv, argv[1:]) if a == "--cache"]
    if caches != ["v1"]:
        return None
    repositories = {b for a, b in zip(argv, argv[1:]) if a == "--repository"}
    # Closure Compiler also declares Google Maven. Leave its URLs and cache
    # untouched and mirror only the accompanying Central repository.
    repositories.discard("https://maven.google.com")
    return next(
        (host for host in CENTRAL if repositories == {f"https://{host}/maven2"}), None
    )


def warm(java, args, directory):
    host = origin(args, directory)
    if not host:
        return
    base = directory / "v1/https"
    dest = base / host / "maven2"
    if dest.exists():
        return
    config = directory / "pkgst.properties"
    config.write_text(
        f"pkg.from=https://{host}/maven2\npkg.to=https://{PROXY}\npkg.type=maven\n"
    )
    # Resolve with the very same jar, coordinates, exclusions, and checksum
    # requirements. Then let Coursier generate the real report from its cache.
    subprocess.run(
        [java, *args],
        env=dict(os.environ, COURSIER_MIRRORS=str(config)),
        cwd=directory,
        check=True,
    )
    dest.parent.mkdir(parents=True, exist_ok=True)
    (base / PROXY).rename(dest)


if __name__ == "__main__":
    executable, *arguments = sys.argv[1:]
    warm(executable, arguments, Path.cwd())
    os.execv(executable, [executable, *arguments])
