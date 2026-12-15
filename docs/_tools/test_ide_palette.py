# SPDX-License-Identifier: Apache-2.0
"""Check the syntax colors used by the documentation against the IDE."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import build_ide_palette as palette


class IdePaletteTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.source = Path(directory.name) / "IdeColors.kt"
        self.output = Path(directory.name) / "palette.json"
        patches = patch.multiple(
            palette,
            REPOSITORY=self.source.parent,
            SOURCE=self.source,
            OUTPUT=self.output,
            ROLES={"escape": "STRING_ESCAPE"},
        )
        patches.start()
        self.addCleanup(patches.stop)

    def run_tool(self, *args):
        with patch("sys.argv", ["build_ide_palette.py", *args]):
            palette.main()

    def test_resolves_aliases_and_detects_a_changed_target(self):
        source = """const val STRING_ESCAPE = KEYWORD
const val KEYWORD = ACCENT
const val ACCENT = 0xFFaBcDeF.toInt()
"""
        self.source.write_text(source)
        self.run_tool()
        self.assertEqual(json.loads(self.output.read_text())["escape"], "#abcdef")
        self.run_tool("--check")
        self.source.write_text(source.replace("aBcDeF", "102030"))
        with self.assertRaisesRegex(SystemExit, "stale"):
            self.run_tool("--check")

    def test_rejects_invalid_color_references_without_writing(self):
        for target in ("STRING_ESCAPE", "UNKNOWN", "0x44112233.toInt()", "0xFF112233.toInt() + 1"):
            with self.subTest(target=target):
                self.source.write_text(f"const val STRING_ESCAPE = OTHER\nconst val OTHER = {target}\n")
                with self.assertRaisesRegex(SystemExit, "STRING_ESCAPE"):
                    self.run_tool()
                self.assertFalse(self.output.exists())
