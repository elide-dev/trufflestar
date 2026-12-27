"""Check C and C++ builds against executed actions and the requested static archive."""

import hashlib
import json
from pathlib import Path
import subprocess


def _actions(path, spec, row):
    """Match the edited translation unit and its archive, excluding dependencies."""
    compiles = archives = 0
    edited = archived = False
    with path.open() as stream:
        for line in stream:
            action = json.loads(line).get("action", {})
            kind = action.get("type")
            if kind not in ("CppCompile", "CppArchive"):
                continue
            if not action.get("success"):
                raise ValueError(f"{path.stem}: unsuccessful {kind}")
            target = action.get("label") == spec["target"]
            if kind == "CppCompile":
                compiles += 1
                edited |= target and spec["edit"] in action.get("commandLine", [])
            else:
                archives += 1
                uri = action.get("primaryOutput", {}).get("uri", "")
                archived |= target and uri.endswith("/bin/" + spec["archive"])
    row.update(cpp_compile=compiles, cpp_archive=archives)
    if path.stem == "hot":
        if compiles or archives or row["non_status_actions"]:
            raise ValueError("Unexpected work on unchanged native build")
    elif not edited or not archived:
        raise ValueError(f"{path.stem}: missing target compile or archive action")


def _objects(archive, edit):
    # Darwin's ar lists its symbol index. Exclude it and archive header metadata
    # from cross-build comparisons, but preserve object order and boundaries.
    listing = subprocess.check_output(["ar", "t", archive], text=True).splitlines()
    names = [name for name in listing if name not in ("__.SYMDEF", "__.SYMDEF SORTED")]
    if len(set(names)) != len(names) or any(
        not n.endswith(".o") or "/" in n or n.startswith("-") for n in names
    ):
        raise ValueError("Unexpected native archive member")
    stem = Path(edit).stem
    found = False
    payload = hashlib.sha256()
    for name in names:
        data = subprocess.check_output(["ar", "p", archive, name])
        if not data.startswith((b"\x7fELF", b"\xcf\xfa\xed\xfe")):
            raise ValueError(f"Invalid object {name}")
        if name in (stem + ".o", stem + ".pic.o"):
            found |= b"banda_incremental_marker" in data
        payload.update(name.encode() + b"\0" + hashlib.sha256(data).digest())
    if not found:
        raise ValueError(f"Missing edited object for {edit}")
    return dict(
        objects=len(names),
        object_names=hashlib.sha256("\n".join(names).encode()).hexdigest(),
        object_bytes=payload.hexdigest(),
    )


def verify(folder: Path, workspace: Path, spec: dict, rows: dict) -> dict:
    for phase in ("cold", "warm", "hot"):
        _actions(folder / f"{phase}.bep", spec, rows[phase])
    archive = workspace / "bazel-bin" / spec["archive"]
    with archive.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if rows["cold"]["digest"] == rows["warm"]["digest"]:
        raise ValueError("Edit did not change the native archive")
    if not (rows["warm"]["digest"] == rows["hot"]["digest"] == digest):
        raise ValueError("Unchanged rebuild did not preserve the native archive")
    return _objects(archive, spec["edit"])
