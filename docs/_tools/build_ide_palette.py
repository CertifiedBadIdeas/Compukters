#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Project the in-game IDE's color roles into Jekyll's syntax palette."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import re


REPOSITORY = Path(__file__).resolve().parents[2]
SOURCE = REPOSITORY / "modules/minecraft/shared/common/src/main/kotlin/ru/lazyhat/compukters/impl/ide/IdeColors.kt"
OUTPUT = REPOSITORY / "docs/_data/ide_palette.json"
ROLES = {
    "background": "EDITOR",
    "text": "EDITOR_TEXT",
    "keyword": "KEYWORD",
    "string": "STRING",
    "escape": "STRING_ESCAPE",
    "number": "NUMBER",
    "comment": "COMMENT",
    "type": "TYPE",
    "peripheral_provider": "PERIPHERAL_PROVIDER",
    "type_parameter": "TYPE_PARAMETER",
    "annotation": "ANNOTATION",
    "function": "FUNCTION",
    "property": "PROPERTY",
    "error": "ERROR",
}


def resolve_color(name: str, declarations: dict[str, str]) -> str:
    current = name
    seen = set()
    while current in declarations:
        if current in seen:
            raise SystemExit(f"IDE color {name} has a circular reference through {current}")
        seen.add(current)
        value = declarations[current]
        literal = re.fullmatch(r"0x[Ff]{2}([0-9A-Fa-f]{6})\.toInt\(\)", value)
        if literal:
            return "#" + literal[1].lower()
        if not value.isidentifier():
            break
        current = value
    raise SystemExit(f"IDE color {name} must resolve to an opaque ARGB constant (at {current})")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify the committed palette against the IDE source")
    args = parser.parse_args()
    declarations = {
        name: value.partition("//")[0].strip()
        for name, value in re.findall(r"^[ \t]*const val (\w+)[ \t]*=(.*)$", SOURCE.read_text(), re.MULTILINE)
    }
    palette = {"_source": str(SOURCE.relative_to(REPOSITORY))}
    for role, name in ROLES.items():
        palette[role] = resolve_color(name, declarations)
    expected = json.dumps(palette, indent=2) + "\n"
    if args.check:
        if not OUTPUT.is_file() or OUTPUT.read_text() != expected:
            raise SystemExit("IDE syntax palette is stale; run python3 docs/_tools/build_ide_palette.py")
        print(f"Verified {len(ROLES)} IDE syntax color roles")
        return
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(expected)
    print(f"Staged {len(ROLES)} IDE syntax color roles")


if __name__ == "__main__":
    main()
