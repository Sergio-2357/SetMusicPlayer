#!/usr/bin/env python3
"""Generates platform files from design/tokens.json so the phone app and the
PC page share one visual design.

    python3 design/generate.py           # write the files
    python3 design/generate.py --check   # exit 1 if any file is out of date

Outputs (do not edit by hand):
    android/app/src/main/res/values/tokens.xml
    android/app/src/main/res/drawable/ic_<name>.xml
    desktop/web/generated/tokens.css
    desktop/web/generated/icons.js
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOKENS = ROOT / "design" / "tokens.json"
RES = ROOT / "android" / "app" / "src" / "main" / "res"
WEB = ROOT / "desktop" / "web" / "generated"

HEADER = "Generated from design/tokens.json by design/generate.py. Do not edit."


def snake(name: str) -> str:
    return re.sub(r"([A-Z])", r"_\1", name).lower()


def kebab(name: str) -> str:
    return snake(name).replace("_", "-")


def android_color(hex_color: str) -> str:
    return hex_color.upper()


def css_color(hex_color: str) -> str:
    h = hex_color.lstrip("#")
    if len(h) == 8:  # #AARRGGBB (Android order) → rgba()
        a, r, g, b = (int(h[i : i + 2], 16) for i in range(0, 8, 2))
        return f"rgba({r}, {g}, {b}, {round(a / 255, 3)})"
    return "#" + h.upper()


def outputs(t: dict) -> dict[Path, str]:
    files: dict[Path, str] = {}

    # Android values
    lines = ['<?xml version="1.0" encoding="utf-8"?>', f"<!-- {HEADER} -->", "<resources>"]
    for name, value in t["colors"].items():
        lines.append(f'    <color name="{snake(name)}">{android_color(value)}</color>')
    for name, value in t["type"].items():
        lines.append(f'    <dimen name="text_{snake(name)}">{value["size"]}sp</dimen>')
    for group in ("space", "radius", "size"):
        for name, value in t[group].items():
            lines.append(f'    <dimen name="{group}_{snake(name)}">{value}dp</dimen>')
    lines.append("</resources>")
    files[RES / "values" / "tokens.xml"] = "\n".join(lines) + "\n"

    # Android vector drawables
    for name, path in t["icons"].items():
        if name.startswith("_"):
            continue
        files[RES / "drawable" / f"ic_{snake(name)}.xml"] = (
            f"<!-- {HEADER} -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp" android:height="24dp"\n'
            '    android:viewportWidth="24" android:viewportHeight="24"\n'
            '    android:tint="?attr/colorControlNormal">\n'
            f'    <path android:fillColor="@android:color/white" android:pathData="{path}" />\n'
            "</vector>\n"
        )

    # Web CSS variables
    css = [f"/* {HEADER} */", ":root {"]
    for name, value in t["colors"].items():
        css.append(f"  --color-{kebab(name)}: {css_color(value)};")
    for name, value in t["type"].items():
        css.append(f"  --text-{kebab(name)}: {value['size']}px;")
        css.append(f"  --weight-{kebab(name)}: {value['weight']};")
    for group in ("space", "radius", "size"):
        for name, value in t[group].items():
            css.append(f"  --{group}-{kebab(name)}: {value}px;")
    css.append("}")
    files[WEB / "tokens.css"] = "\n".join(css) + "\n"

    # Web icons
    icons = {k: v for k, v in t["icons"].items() if not k.startswith("_")}
    files[WEB / "icons.js"] = (
        f"// {HEADER}\n"
        "/** 24x24 SVG path data, same icons as the Android app. */\n"
        f"export const ICONS = {json.dumps(icons, indent=2)};\n"
    )
    return files


def main() -> int:
    check = "--check" in sys.argv
    tokens = json.loads(TOKENS.read_text(encoding="utf-8"))
    stale = []
    for path, content in outputs(tokens).items():
        current = path.read_text(encoding="utf-8") if path.exists() else None
        if current == content:
            continue
        if check:
            stale.append(str(path.relative_to(ROOT)))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            print("wrote", path.relative_to(ROOT))
    if stale:
        print("Out of date (run python3 design/generate.py):", *stale, sep="\n  ")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
