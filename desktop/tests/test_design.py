"""The generated design files (Android resources, web CSS/icons) must match design/tokens.json."""

import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def test_generated_design_files_are_up_to_date():
    result = subprocess.run(
        [sys.executable, str(ROOT / "design" / "generate.py"), "--check"],
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout
