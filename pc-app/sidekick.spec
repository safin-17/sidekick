# -*- mode: python ; coding: utf-8 -*-
from PyInstaller.utils.hooks import collect_all

datas = [
    ("frontend/dist", "frontend/dist"),
    ("assets/sidekick.ico", "assets"),
    ("../shared/action-schema.json", "shared"),
]
binaries = []
hiddenimports = [
    "uvicorn.logging",
    "uvicorn.loops",
    "uvicorn.loops.auto",
    "uvicorn.protocols",
    "uvicorn.protocols.http",
    "uvicorn.protocols.http.auto",
    "uvicorn.protocols.websockets",
    "uvicorn.protocols.websockets.auto",
    "uvicorn.lifespan",
    "uvicorn.lifespan.on",
    "websockets",
    "keyring.backends.Windows",
    "zeroconf",
    "zeroconf._utils.ipaddress",
    "zeroconf._handlers.answers",
    "qrcode",
    "PIL",
    "pyperclip",
    "jsonschema",
    "httpx",
    "multipart",
    "python_multipart",
]

for pkg in ("webview", "clr_loader", "pythonnet", "sounddevice", "_sounddevice_data", "faster_whisper", "ctranslate2", "onnxruntime", "tokenizers", "huggingface_hub"):
    try:
        pkg_datas, pkg_binaries, pkg_hidden = collect_all(pkg)
        datas += pkg_datas
        binaries += pkg_binaries
        hiddenimports += pkg_hidden
    except Exception:
        pass

a = Analysis(
    ["launcher.py"],
    pathex=["."],
    binaries=binaries,
    datas=datas,
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[
        "tkinter",
        "matplotlib",
        "scipy",
        "pytest",
        "IPython",
        "notebook",
        "PyQt5",
        "PyQt6",
        "PySide6",
        "PIL.ImageTk",
    ],
    noarchive=False,
)

pyz = PYZ(a.pure)

# --onedir mode: zero temp-folder decompression on launch for instant startup.
exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name="SideKick",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=False,
    disable_windowed_traceback=False,
    icon="assets/sidekick.ico",
)

coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    name="SideKick",
)
