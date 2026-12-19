"""Adds the dashboard layout components (rich-text title, VQuery date filter) to a chart template file.

The chart templates come from the editor's in-memory defaults (export-defaults.mjs /
export-online-defaults.js). Rich text and the query component carry no dataset, so they are taken
from any dashboard saved by the same editor version that contains both, read with
POST /dataVisualization/findById ({"resourceTable":"core","source":"main"}) and saved as JSON.

    python -I scripts/dataease/add-layout-templates.py <findById.json> <defaults.json> [...]

Ids, positions, texts, linked charts and default values are cleared; the platform fills them.
"""

import copy
import json
import sys


def normalize_condition(condition):
    c = copy.deepcopy(condition)
    c["id"] = ""
    c["name"] = ""
    for key in ("checkedFields", "defaultValue", "selectValue", "treeFieldList", "parametersList",
                "parameters", "defaultMapValue", "mapValue", "valueSource"):
        if key in c:
            c[key] = []
    for key in ("checkedFieldsMap", "checkedFieldsMapArr", "checkedFieldsMapArrNum", "checkedFieldsMapStart",
                "checkedFieldsMapStartNum", "checkedFieldsMapEnd", "checkedFieldsMapEndNum", "parametersArr"):
        if key in c:
            c[key] = {}
    c["treeCheckedList"] = []
    return c


def strip_component(component):
    c = copy.deepcopy(component)
    for key in ("id", "x", "y", "sizeX", "sizeY", "_dragId"):
        c.pop(key, None)
    return c


def main():
    source, targets = sys.argv[1], sys.argv[2:]
    data = json.load(open(source, encoding="utf-8"))
    data = data.get("data", data)
    components = json.loads(data["componentData"])
    views = data["canvasViewInfo"]
    rich = next(c for c in components if c.get("innerType") == "rich-text")
    query = next(c for c in components if c.get("component") == "VQuery")

    rich_component = strip_component(rich)
    rich_component["propValue"]["textValue"] = ""
    # The source dashboard may use an uploaded banner image; templates start from a plain card.
    background = rich_component.get("commonBackground", {})
    background.update({"backgroundColorSelect": True, "backgroundImageEnable": False,
                       "backgroundType": "innerImage", "outerImage": None})
    rich_view = copy.deepcopy(views[rich["id"]])
    for key in ("id", "sceneId", "data", "createTime", "updateTime", "createBy", "privileges"):
        rich_view.pop(key, None)
    # Static text must not ask getData; dataFrom "template" makes the editor try.
    rich_view["dataFrom"] = "dataset"

    query_component = strip_component(query)
    condition = normalize_condition(query["propValue"][0])
    query_component["propValue"] = []

    layout = {
        "rich-text": {"component": rich_component, "view": rich_view},
        "VQuery": {"component": query_component, "condition": condition},
    }
    text = json.dumps(layout, ensure_ascii=False)
    for word in ("token", "password", "session"):
        if word in text.lower():
            raise SystemExit(f"layout templates contain credential-like text: {word}")
    for target in targets:
        defaults = json.load(open(target, encoding="utf-8"))
        defaults["layout"] = layout
        with open(target, "w", encoding="utf-8") as out:
            json.dump(defaults, out, ensure_ascii=False, indent=2)
            out.write("\n")
        print("updated", target)


if __name__ == "__main__":
    main()
