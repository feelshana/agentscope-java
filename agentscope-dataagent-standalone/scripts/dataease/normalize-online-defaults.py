"""Turns a template capture from export-online-defaults.js into a builder template file.

Usage (repository root):
    python -I scripts/dataease/normalize-online-defaults.py <captured.json> <version>
Writes src/main/resources/dataease/defaults-<version>.json in the same shape as the files
produced by export-defaults.mjs, with editor-instance values (ids, positions) reset.
"""

import json
import pathlib
import sys

REQUIRED = [
    "indicator",
    "table-normal",
    "table-info",
    "bar",
    "bar-horizontal",
    "line",
    "area",
    "pie",
    "pie-donut",
]


def main(source: str, version: str) -> None:
    captured = json.loads(pathlib.Path(source).read_text(encoding="utf-8"))
    types = captured["types"]
    missing = [t for t in REQUIRED if t not in types]
    if missing:
        raise SystemExit(f"capture is missing chart types: {missing}")
    out = {"version": version, "canvasStyle": captured["canvasStyle"], "types": {}}
    for name in REQUIRED:
        component = types[name]["component"]
        view = types[name]["view"]
        old_id = component["id"]
        component.update({"id": "template", "x": 1, "y": 1, "state": "prepare"})
        if "_dragId" in component:
            component["_dragId"] = 0
        view["id"] = "template"
        out["types"][name] = {"component": component, "view": view}
        if old_id in json.dumps(out["types"][name]):
            raise SystemExit(f"{name}: editor id {old_id} still present after normalizing")
    target = pathlib.Path("src/main/resources/dataease") / f"defaults-{version}.json"
    target.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {target} ({', '.join(out['types'])})")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    main(sys.argv[1], sys.argv[2])
