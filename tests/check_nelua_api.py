"""Validate the offline NeLua API resource without importing or running project code."""
import json
from pathlib import Path
import re
import sys


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "Duplicate JSON object member")
    return obj


def task_signatures(root):
    source = root / "language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt"
    declarations = source.read_text(encoding="utf-8").split("companion object")[0]
    result = {}
    for line in declarations.splitlines():
        if not re.match(r"^\s+[A-Z_]+\(", line):
            continue
        match = re.match(r'^\s+[A-Z_]+\("(\w+)", ("(?:\\.|[^"\\])*")', line)
        require(match, f"Unrecognized TaskApi entry: {line}")
        namespace = re.search(r'namespace\s*=\s*"(\w+)"', line)
        prefix = namespace[1] if namespace else "Task"
        signature = prefix + "." + json.loads(match[2])
        require(signature.startswith(prefix + "." + match[1] + "("), signature)
        cold = not re.search(r",\s*false\s*\)", line)
        result[signature] = cold, bool(re.search(r"nativeOnly\s*=\s*true", line))
    require(result, "No TaskApi declarations found")
    return result


def view_signatures(root):
    source = root / "core/host-contract/src/main/java/com/nekolaska/layout/ViewMethod.java"
    members = re.findall(r'^\s+(\w+)\("(\w*)",', source.read_text(encoding="utf-8"), re.M)
    require(members, "Missing ViewMethod declarations")
    return {f"widget.{name}({arg})" for name, arg in members}


def check_ui(entry, sources):
    name = entry["id"].split(".")[-1]
    signature = entry["signature"]
    # Only public LuaUi methods on the class itself, not nested Commands adapters.
    methods = re.findall(r"^    public (?:synchronized )?\w+ " + re.escape(name) +
                         r"\(([^)]*)\)", sources["ui"], re.M)
    require(len(methods) == 1 and entry["source"] == "ui", signature)
    parameters = [p.split()[-1] for p in methods[0].split(",") if p.strip()]
    require(signature == f"ui.{name}({', '.join(parameters)})", signature)
    if name in {"loadlayout", "drawable", "themeColor"}:
        require(entry["contexts"] == ["native"], signature)


def check(root):
    api = json.loads((root / "docs/ai/api.json").read_text(encoding="utf-8"), object_pairs_hook=unique)
    require(api["schemaVersion"] == 1 and api["language"] == "NeLua", "Unsupported API schema")
    for key in ("contexts", "kinds", "sources"):
        require(isinstance(api[key], dict) and api[key] and
                all(isinstance(v, str) and v.strip() for v in api[key].values()), key)
    sources = {}
    for key, path in api["sources"].items():
        location = (root / path).resolve()
        require(not Path(path).is_absolute() and location.is_relative_to(root) and
                location.suffix in (".java", ".kt"), path)
        sources[key] = location.read_text(encoding="utf-8")
    ids, signatures = set(), set()
    tasks = task_signatures(root)
    widgets = view_signatures(root)
    hook_parameters = {
        "onResume": "", "onPause": "", "onDestroy": "", "onBackPressed": "",
        "onCreateOptionsMenu": "menu", "onOptionsItemSelected": "item",
    }
    page_methods = {
        f"{owner}.{method}": "environment" for owner, method in
        re.findall(r'bind\((screen|theme), "(\w+)",', sources["environment"])
    }
    page_methods.update({f"window.{name}": "window" for name in
                         re.findall(r'command\(api, "(\w+)",', sources["window"])})
    require({name.split(".")[0] for name in page_methods} == {"screen", "theme", "window"},
            "Missing native namespace registration")
    for entry in api["apis"]:
        for key in ("id", "signature", "kind", "thread", "returns", "errors", "source", "symbol", "example"):
            require(isinstance(entry.get(key), str) and entry[key].strip(), f"Missing {key}: {entry}")
        ident, signature, kind = entry["id"], entry["signature"], entry["kind"]
        require(re.fullmatch(r"\w+(?:\.\w+)*(?:#\w+)?", ident) and ident not in ids, ident)
        name = ident.split("#")[0]
        require(signature not in signatures and re.split(r"[\[(]", signature)[0] == name, signature)
        ids.add(ident)
        signatures.add(signature)
        contexts = entry["contexts"]
        require(isinstance(contexts, list) and contexts and len(contexts) == len(set(contexts))
                and set(contexts) <= api["contexts"].keys(), ident)
        require(kind in api["kinds"], ident)
        require(entry["symbol"] in sources[entry["source"]], f"{ident}: source symbol not found")
        if name.startswith("ui."):
            check_ui(entry, sources)
        if name.startswith(("screen.", "theme.", "window.")):
            require(page_methods.get(name) == entry["source"] and contexts == ["native"] and kind == "sync"
                    and entry["symbol"] == f'"{name.split(".")[-1]}"', ident)
        if name.startswith("widget.") or kind == "widget":
            require(kind == "widget" and signature in widgets and entry["source"] == "widget", signature)
        if name.startswith("res.") or kind == "resource":
            require(kind == "resource" and signature == name + "[key]" and entry["source"] == "res"
                    and entry["symbol"] == f'"{name.split(".")[-1]}"', signature)
        if name in hook_parameters or kind == "hook":
            require(kind == "hook" and ident in hook_parameters
                    and signature == f"{name}({hook_parameters[ident]})" and entry["source"] == "owner"
                    and contexts == ["native"] and entry["symbol"] == f'"{name}"', signature)
        example = entry["example"]
        require(name in example and "\x00" not in example and "~~~" not in example and "\x60\x60\x60" not in example, ident)
        if signature in tasks:
            cold, native_only = tasks[signature]
            require(cold == (kind == "request"), f"{ident}: cold request mismatch")
            if native_only:
                require(contexts == ["native"], f"{ident}: native context required")
        if kind == "request":
            require("await " in example or "Task.launch(" in example, f"{ident}: unused request")
    require(not tasks.keys() - signatures, f"Undocumented TaskApi signatures: {tasks.keys() - signatures}")
    require(not widgets - signatures, f"Undocumented ViewMethod signatures: {widgets - signatures}")
    require(not page_methods.keys() - ids and "screen.show#options" in ids,
            f"Undocumented native page methods: {page_methods.keys() - ids}")
    require({"loadlayout", "ui.render", "ui.update", "json.encode", "json.decode", "xTask",
             "ui.inflate", "ui.click", "ui.onText", "ui.onChecked", "ui.clearChange",
             "ui.row", "ui.keyedRow", "ui.showRows", "ui.pages", "ui.commitRows", "ui.onItem",
             "res.string", "res.color", "res.dimen", "res.drawable", *hook_parameters} <= ids,
            "Missing essential page APIs")
    print(f"NeLua API: {len(ids)} entries, {len(tasks)} TaskApi and {len(widgets)} ViewMethod signatures")


if __name__ == "__main__":
    check(Path(sys.argv[1]).resolve())
