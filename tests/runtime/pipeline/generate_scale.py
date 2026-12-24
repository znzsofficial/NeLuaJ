"""Generate offline Probe26-style projects and individual Android import ZIPs."""

import argparse
import json
from pathlib import Path
from zipfile import ZipFile, ZipInfo


# Lua modules (including entry and layout), 64 KiB assets, longest module in KiB.
SIZES = {"Medium": (32, 8, 64), "Large": (120, 64, 120), "Over": (129, 64, 120)}

MAIN = '''local validate = require("validate")
local total = require("total")
local views = {}
activity.setContentView(loadlayout(require("res.layout.main"), views))
views.submit.onClick = function()
    local result = validate(views.name.getText().toString())
    if result == "Accepted" then
        result = result .. " " .. total
    end
    views.result.text = result
end
'''

LAYOUT = '''return {
    "Column", padding=16, gap=4,
    {"Text", text="@string/title"},
    {"Input", id="name", hint="Name", singleLine=true},
    {"Button", id="submit", text="Check"},
    {"Text", id="result", text="Ready"}
}
'''


def json_bytes(value):
    return (json.dumps(value, indent=2, sort_keys=True) + "\n").encode()


def rows(prefix, kib):
    # Fixed-width ASCII records keep byte sizes independent of host line endings.
    return b"".join(f"{prefix} record {i:05d} {'0123456789' * 5}"[:63].encode() + b"\n"
                    for i in range(kib * 16))


def project(size, mode):
    count, assets, longest = SIZES[size]
    title = "Scale" + size + mode
    config = {"appName": title, "packageName": "com.example." + title.lower(),
              "trustedJava": True, "experimentalSyncUi": True}
    if mode == "Vm":
        config["jvmModules"] = []
    yield "nelua.json", json_bytes(config)
    yield "res/values/strings.json", json_bytes({"title": title})
    yield "res/layout/main.lua", LAYOUT.encode()
    yield "main.lua", MAIN.encode()
    validate = Path(__file__).with_name("Probe26") / "validate.lua"
    yield "validate.lua", validate.read_text(encoding="utf-8-sig").encode()

    # Each branch contributes its stock exactly once. Keep the graph shallow.
    sums = ["local total = 0"]
    for i in range(1, count - 3):
        branch = f"shop{i:03d}"
        sums.append(f'total = total + require("stock.{branch}")')
        kib = longest if i == 1 else 12
        data = rows("-- " + branch, kib)
        yield f"stock/{branch}.lua", data[:-64] + f"return {i}\n".encode()
    yield "total.lua", ("\n".join(sums) + "\nreturn total\n").encode()
    for i in range(1, assets + 1):
        yield f"assets/data/batch{i:03d}.txt", rows(f"batch{i:03d}", 64)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="new directory; must not exist")
    args = parser.parse_args()
    try:
        args.output.mkdir(parents=True)
    except FileExistsError:
        parser.error(f"output already exists: {args.output}")
    for size in SIZES:
        for mode in ("Auto", "Vm"):
            root = args.output / ("Scale" + size + mode)
            root.mkdir()
            modules = source = resources = 0
            with ZipFile(root.with_suffix(".zip"), "x") as archive:
                for name, data in project(size, mode):
                    path = root / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    with path.open("xb") as out:
                        out.write(data)
                    entry = ZipInfo(name, (2026, 1, 1, 0, 0, 0))
                    entry.create_system = 0
                    archive.writestr(entry, data)
                    if name.endswith(".lua"):
                        modules += 1
                        source += len(data)
                    else:
                        resources += len(data)
            print(f"{root.name}: {modules} modules, {source} Lua bytes, {resources} other bytes")


if __name__ == "__main__":
    main()
