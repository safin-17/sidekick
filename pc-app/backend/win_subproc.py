from __future__ import annotations

import subprocess
import sys
from typing import Any


def hidden_subprocess_kwargs() -> dict[str, Any]:
    """Return kwargs that guarantee zero visible CMD/PowerShell windows on Windows.

    Note: NEVER combine DETACHED_PROCESS with CREATE_NO_WINDOW — they are mutually
    exclusive in Win32 CreateProcess and combining them causes flashing consoles.
    """
    if sys.platform != "win32":
        return {}
    si = subprocess.STARTUPINFO()
    si.dwFlags |= subprocess.STARTF_USESHOWWINDOW
    si.wShowWindow = 0  # SW_HIDE
    return {
        "creationflags": getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000),
        "startupinfo": si,
    }
