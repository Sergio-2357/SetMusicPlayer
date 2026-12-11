"""SetMusicPlayer for the PC. Put a shortcut to this file in the Windows Startup
folder (docs/INSTALL.md). Run it by hand with `--open` to open the page."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from setmusicplayer.launcher import main  # noqa: E402

if __name__ == "__main__":
    sys.exit(main())
