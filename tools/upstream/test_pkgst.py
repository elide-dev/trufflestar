"""Batch-fetch Coursier protocol tests. No network calls or JDK required."""

from pathlib import Path
import shlex
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import pkgst


class PkgstTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory(prefix="pkgst test ")
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name).resolve()
        self.args = self.work / "java_argsfile"
        self.inputs = ["@" + str(self.args)]
        self.central = "https://repo1.maven.org/maven2"
        self.fetch = [
            "-jar",
            "coursier.jar",
            "fetch",
            "group:name:1",
            "--repository",
            self.central,
            "--cache",
            "v1",
        ]
        self.args.write_text(shlex.join(self.fetch))

    def test_redirect_once_and_keep_the_repository_name(self):
        root = self.work / "v1/https"

        def fetch(argv, *, cwd, env, check):
            self.assertEqual(argv, ["java", *self.inputs])
            self.assertEqual(cwd, self.work)
            self.assertTrue(check)
            config = Path(env["COURSIER_MIRRORS"]).read_text()
            self.assertIn(f"pkg.from={self.central}\n", config)
            self.assertIn("pkg.to=https://maven.pkg.st\n", config)
            target = root / "maven.pkg.st/group/name/1"
            target.mkdir(parents=True)
            (target / "name-1.jar").write_bytes(b"original")

        with patch.object(subprocess, "run", side_effect=fetch) as run:
            for _ in range(2):
                pkgst.warm("java", self.inputs, self.work)
        run.assert_called_once()
        cached = root / "repo1.maven.org/maven2/group/name/1/name-1.jar"
        self.assertEqual(cached.read_bytes(), b"original")
        self.assertEqual(shlex.split(self.args.read_text()), self.fetch)

    def test_only_central_and_fresh_repository_local_caches(self):
        self.assertEqual(pkgst.origin(self.inputs, self.work), "repo1.maven.org")
        closure = ["--repository", "https://maven.google.com", *self.fetch]
        self.args.write_text(shlex.join(closure))
        self.assertEqual(pkgst.origin(self.inputs, self.work), "repo1.maven.org")
        for args in (
            self.fetch[:-2],
            self.fetch[:-1] + ["shared"],
            self.fetch + ["--cache", "extra"],
            self.fetch + ["--repository", "https://maven.elide.dev"],
            self.fetch + ["--credentials", "ignored"],
            ["-version"],
        ):
            self.args.write_text(shlex.join(args))
            self.assertIsNone(pkgst.origin(self.inputs, self.work))
        self.assertIsNone(pkgst.origin(["-version"], self.work))
        self.assertIsNone(pkgst.origin(["@unknown"], self.work))

    def test_failed_fetch_never_becomes_a_cached_artifact(self):
        failure = subprocess.CalledProcessError(1, "java")
        with patch.object(subprocess, "run", side_effect=failure):
            with self.assertRaises(subprocess.CalledProcessError):
                pkgst.warm("java", self.inputs, self.work)
        self.assertFalse((self.work / "v1/https/repo1.maven.org").exists())

    def test_wrapper_lasts_only_for_fetch(self):
        jdk = self.work / "jdk"
        (jdk / "bin").mkdir(parents=True)
        java = jdk / "bin/java"
        java.write_text('#!/bin/sh\necho "original $*"\n')
        java.chmod(0o755)
        (jdk / "release").touch()
        with pkgst.fetch_flags(self.work, jdk, "dagger") as flags:
            self.assertEqual(flags, [])
        with pkgst.fetch_flags(self.work, jdk, "guice") as flags:
            home = Path(flags[-1].split("=", 2)[-1])
            launcher = home / "bin/java"
            self.assertTrue((home / "release").samefile(jdk / "release"))
            self.assertFalse(launcher.samefile(java))
            self.assertEqual(
                subprocess.check_output([launcher, "-version"], text=True),
                "original -version\n",
            )
        self.assertTrue(launcher.samefile(java))
