"""The page's JS ports (web/js/timer.js, search.js) pass the shared spec test cases."""

import json
import shutil
import subprocess
from pathlib import Path

import pytest

SCRIPT = Path(__file__).with_name("web_spec.mjs")


@pytest.mark.skipif(shutil.which("node") is None, reason="node is not installed")
def test_web_ports_follow_the_spec() -> None:
    out = subprocess.run(
        ["node", str(SCRIPT)], capture_output=True, text=True, timeout=60, check=True
    )
    result = json.loads(out.stdout.strip().splitlines()[-1])
    assert result["count"] > 0
    assert result["failures"] == []
