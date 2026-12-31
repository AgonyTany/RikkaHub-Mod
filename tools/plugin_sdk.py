"""Offline scaffolding and deterministic packaging for the native plugin ABI v1.

The limits and fields mirror PluginManifest, PluginPackage and ScriptRuntime.
This is intentionally not a JavaScript evaluator or an installation/permission grant.
"""
import argparse
import io
import json
import os
from pathlib import Path
import re
import stat
import zipfile

MAX_BYTES = 4 * 1024 * 1024
MAX_FILES = 160
TEXT_BYTES = 96 * 1024
PNG_BYTES = 256 * 1024
TEMPLATE = Path(__file__).resolve().parents[1] / "sdk/templates/basic-tool"

IDENTIFIER = re.compile(r"[a-z][a-z0-9_-]*(?:[.][a-z0-9_-]+)*")
VERSION = re.compile(r"(?:0|[1-9][0-9]{0,8})(?:[.](?:0|[1-9][0-9]{0,8})){2}")
SEGMENT = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]*")
WORKSPACE_NAME = re.compile(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,96}")
ACCESS = set("""
    script.run storage.own chat.current chat.history files.read files.write
    network shell model.invoke tools.invoke memory notify background ui.extend
    ui.replace request.modify response.modify hook.install settings.modify service.publish
""".split())
CATEGORIES = ("TOOL", "FUNCTION", "APPEARANCE")
KINDS = ("CHAT_TOOL", "SERVICE", "HOOK", "UI", "SEARCH", "PROVIDER", "SKILL", "MCP", "COMMAND")
INVOCATIONS = ("LOAD", "DIRECT", "WORKFLOW")
HOOKS = ("USER_TEXT", "ASSISTANT_TEXT", "TOOL_INPUT", "TOOL_OUTPUT")
SLOTS = ("INPUT", "PLUS", "EXTENSIONS", "DRAWER", "SETTINGS", "MESSAGE", "THEME")
# Only these root documentation files may remain in the source without entering the ZIP.
SOURCE_DOCS = {"README", "README.md", "README.txt", "LICENSE", "LICENSE.md", "LICENSE.txt"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def identifier(value):
    return isinstance(value, str) and len(value) <= 96 and IDENTIFIER.fullmatch(value) is not None


def length(value):
    # Kotlin String.length counts UTF-16 code units, not Unicode code points.
    return len(value.encode("utf-16-le")) // 2


def version(value):
    return isinstance(value, str) and VERSION.fullmatch(value) is not None


def path_valid(path):
    return isinstance(path, str) and 1 <= len(path) <= 256 and all(
        SEGMENT.fullmatch(part) for part in path.split("/")
    )


def text(raw):
    try:
        return raw.decode("utf-8", errors="strict")
    except UnicodeError as exc:
        raise ValueError("package text must be UTF-8") from exc


def object_fields(obj, required, allowed):
    require(isinstance(obj, dict), "expected a JSON object")
    require(required <= obj.keys() <= allowed, "missing or unsupported manifest fields")


def unique_object(pairs):
    obj = {}
    for key, value in pairs:
        require(key not in obj, "duplicate JSON field: " + key)
        obj[key] = value
    return obj


def invalid_constant(_):
    raise ValueError("invalid JSON number")


def manifest(raw):
    source = text(raw)
    require(length(source) <= 65536, "manifest exceeds 65536 UTF-16 code units")
    try:
        spec = json.loads(source, object_pairs_hook=unique_object, parse_constant=invalid_constant)
    except (ValueError, RecursionError) as exc:
        raise ValueError("invalid manifest JSON: " + str(exc)) from exc
    required = {"id", "name", "version", "category", "api"}
    object_fields(spec, required, required | {
        "description", "icon", "permissions", "dependencies", "contributions",
    })
    require(identifier(spec["id"]) and not spec["id"].startswith(("host.", "compat.")),
            "invalid or reserved plugin id")
    name = spec["name"]
    require(isinstance(name, str) and 1 <= length(name) <= 128 and name == name.strip()
            and all(not (ord(c) < 32 or 127 <= ord(c) <= 159 or 0xE000 <= ord(c) <= 0xF8FF) for c in name), "invalid plugin name")
    require(version(spec["version"]), "invalid version; use three nonnegative decimal components")
    require(type(spec["api"]) is int and spec["api"] == 1, "expected api: 1")
    require(spec["category"] in CATEGORIES, "invalid category")

    def description(value, maximum):
        require(value is None or isinstance(value, str) and length(value) <= maximum, "invalid description")

    description(spec.get("description"), 4096)
    icon = spec.get("icon")
    require(icon is None or path_valid(icon) and icon.endswith(".png"), "invalid icon path")
    permissions = spec.get("permissions", [])
    require(isinstance(permissions, list) and len(permissions) <= 64
            and all(isinstance(p, str) and p in ACCESS for p in permissions)
            and len(set(permissions)) == len(permissions) and "script.run" in permissions,
            "invalid permissions or missing script.run")
    dependencies = spec.get("dependencies", {})
    require(isinstance(dependencies, dict) and len(dependencies) <= 64, "invalid dependencies")
    for key, minimum in dependencies.items():
        require(identifier(key) and key != spec["id"] and not key.startswith("host.")
                and version(minimum), "invalid dependency")

    contributions = spec.get("contributions", [])
    require(isinstance(contributions, list) and 1 <= len(contributions) <= 128, "invalid contribution count")
    keys = set()
    for item in contributions:
        object_fields(item, {"key", "kind"}, {"key", "kind", "invocation", "priority", "hook", "slot", "description"})
        key, kind = item["key"], item["kind"]
        require(identifier(key) and key not in keys, "invalid or duplicate contribution key")
        keys.add(key)
        require(kind in KINDS, "invalid contribution kind")
        invocation, hook, slot = item.get("invocation"), item.get("hook"), item.get("slot")
        require(invocation in INVOCATIONS if kind == "CHAT_TOOL" else invocation is None, "invalid invocation")
        require(hook in HOOKS if kind == "HOOK" else hook is None, "invalid hook point")
        require(slot in SLOTS if kind == "UI" else slot is None, "invalid UI slot")
        priority = item.get("priority", 0)
        require(type(priority) is int and -1000 <= priority <= 1000, "invalid contribution priority")
        description(item.get("description"), 1024)
    return spec


def read_regular(path, limit):
    """Never follow a file symlink, block on a FIFO, or read beyond the size limit."""
    require(stat.S_ISREG(path.lstat().st_mode), "not a regular file: " + str(path))
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
    flags |= getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(path, flags), "rb") as stream:
        info = os.fstat(stream.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_size <= limit, "invalid file or too large: " + str(path))
        data = stream.read(limit + 1)
        require(len(data) <= limit, "file too large: " + str(path))
        return data


def collect(source):
    require(source.is_dir() and not source.is_symlink(), "source must be a real directory")
    def walk_error(exc):
        raise exc

    files = {}
    seen = set()
    remaining = MAX_BYTES
    for parent, dirs, names in os.walk(source, followlinks=False, onerror=walk_error):
        for entry in dirs + names:
            file = Path(parent) / entry
            path = file.relative_to(source).as_posix()
            lower = path.lower()
            require(path_valid(path) and lower not in seen, "invalid or ambiguous path: " + path)
            seen.add(lower)
            mode = file.lstat().st_mode
            if entry in dirs:
                require(stat.S_ISDIR(mode), "directory link is not allowed: " + path)
                continue
            require(stat.S_ISREG(mode), "file link or special file is not allowed: " + path)
            if path in SOURCE_DOCS:
                continue
            require(len(files) < MAX_FILES, "more than 160 files")
            limit = min(remaining, PNG_BYTES if path.endswith(".png") else TEXT_BYTES)
            files[path] = read_regular(file, limit)
            remaining -= len(files[path])
    require("plugin.json" in files, "plugin.json is missing")
    spec = manifest(files["plugin.json"])
    allowed = {"plugin.json"}
    for item in spec["contributions"]:
        path = "scripts/" + item["key"] + ".js"
        require(path in files, "missing handler: " + path)
        require(text(files[path]).strip(), "empty handler: " + path)
        allowed.add(path)
    icon = spec.get("icon")
    if icon is not None:
        require(icon in files, "missing icon: " + icon)
        allowed.add(icon)
    for path, data in files.items():
        if path.startswith("workspace/"):
            require(WORKSPACE_NAME.fullmatch(path.removeprefix("workspace/")), "invalid workspace asset: " + path)
            text(data)
            allowed.add(path)
    require(set(files) == allowed, "undeclared package files: " + ", ".join(sorted(set(files) - allowed)))
    return files


def pack(source: Path, output: Path):
    """Create a native ZIP, never overwrite; do not execute package content."""
    source, output = Path(source), Path(output)
    require(output.suffix == ".zip", "output must end in .zip")
    require(output.parent.is_dir(), "output parent must already exist")
    require(not output.exists() and not output.is_symlink(), "output already exists")
    require(not output.resolve().is_relative_to(source.resolve()), "output must be outside source directory")
    files = collect(source)
    blob = io.BytesIO()
    with zipfile.ZipFile(blob, "w", compression=zipfile.ZIP_DEFLATED, allowZip64=False) as archive:
        for path, data in sorted(files.items()):
            entry = zipfile.ZipInfo(path, date_time=(1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = (stat.S_IFREG | 0o644) << 16
            archive.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    require(blob.tell() <= MAX_BYTES, "compressed package exceeds 4 MiB")
    # All validation and compression happen before exclusive creation.
    with output.open("xb") as stream:
        stream.write(blob.getvalue())


def new(directory: Path, plugin_id: str, name: str):
    """Copy the packaged starter into a new, not previously existing directory."""
    directory = Path(directory)
    files = collect(TEMPLATE)
    spec = manifest(files["plugin.json"])
    spec.update(id=plugin_id, name=name)
    files["plugin.json"] = (json.dumps(spec, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    manifest(files["plugin.json"])
    directory.mkdir()
    for path, data in sorted(files.items()):
        target = directory / path
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open("xb") as stream:
            stream.write(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    scaffold = commands.add_parser("new", help="create a basic-tool starter in a new directory")
    scaffold.add_argument("directory", type=Path)
    scaffold.add_argument("--id", required=True)
    scaffold.add_argument("--name", required=True)
    package = commands.add_parser("pack", help="create a native plugin ZIP")
    package.add_argument("source_directory", type=Path)
    package.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "new":
            new(args.directory, args.id, args.name)
        else:
            pack(args.source_directory, args.output)
    except (OSError, ValueError) as exc:
        parser.exit(1, "plugin_sdk: " + str(exc) + "\n")


if __name__ == "__main__":
    main()
