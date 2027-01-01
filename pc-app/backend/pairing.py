from __future__ import annotations

import base64
import ctypes
import io
import json
import re
import socket
import sys
import time
from typing import Any

from .config import ConfigManager, get_lan_ip
from .models import PairingPayload

_CGNAT_RE = re.compile(r"\b(100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3})\b")
_vpn_cache: dict[str, Any] = {"ts": 0.0, "ip": None}


def _extract_cgnat_ip(ips: list[str]) -> str | None:
    for ip in ips:
        if _CGNAT_RE.fullmatch(ip):
            return ip
    return None


def _get_win32_adapter_ipv4s() -> list[str]:
    """Pure Win32 iphlpapi.GetIpAddrTable — zero subprocesses, <1ms, 64-bit safe."""
    if sys.platform != "win32":
        return []
    ips: list[str] = []
    try:
        ERROR_INSUFFICIENT_BUFFER = 122

        class MIB_IPADDRROW(ctypes.Structure):
            _fields_ = [
                ("dwAddr", ctypes.c_uint32),
                ("dwIndex", ctypes.c_uint32),
                ("dwMask", ctypes.c_uint32),
                ("dwBCastAddr", ctypes.c_uint32),
                ("dwReasmSize", ctypes.c_uint32),
                ("unused1", ctypes.c_uint16),
                ("wType", ctypes.c_uint16),
            ]

        iphlpapi = ctypes.windll.iphlpapi
        size = ctypes.c_ulong(0)
        ret = iphlpapi.GetIpAddrTable(None, ctypes.byref(size), False)
        if ret != ERROR_INSUFFICIENT_BUFFER or size.value == 0:
            return []
        buf = ctypes.create_string_buffer(size.value)
        ret = iphlpapi.GetIpAddrTable(buf, ctypes.byref(size), False)
        if ret != 0:
            return []
        count = ctypes.c_uint32.from_buffer(buf, 0).value
        row_size = ctypes.sizeof(MIB_IPADDRROW)
        for i in range(count):
            offset = 4 + i * row_size
            if offset + row_size > len(buf):
                break
            row = MIB_IPADDRROW.from_buffer(buf, offset)
            ip_bytes = row.dwAddr.to_bytes(4, byteorder="little")
            ip_str = socket.inet_ntop(socket.AF_INET, ip_bytes)
            if ip_str and ip_str not in ips:
                ips.append(ip_str)
    except Exception:
        return []
    return ips


def get_remote_vpn_ip() -> str | None:
    """Detect active Tailscale / NetBird CGNAT IPv4 (100.64.0.0/10) with 30s cache & zero subprocesses."""
    now = time.monotonic()
    if (now - _vpn_cache["ts"]) < 30.0:
        return _vpn_cache["ip"]

    found: str | None = None
    try:
        candidates: list[str] = []
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in candidates:
                candidates.append(ip)
        found = _extract_cgnat_ip(candidates)
    except Exception:
        found = None

    if found is None and sys.platform == "win32":
        found = _extract_cgnat_ip(_get_win32_adapter_ipv4s())

    _vpn_cache["ts"] = now
    _vpn_cache["ip"] = found
    return found


def build_pairing_payload(config: ConfigManager) -> PairingPayload:
    return PairingPayload(
        v=1,
        host=get_lan_ip(),
        remote_host=get_remote_vpn_ip(),
        port=int(getattr(config, "runtime_port", config.data.get("port", 18420))),
        token=config.get_pairing_token(),
        device=str(config.data.get("device_name", socket.gethostname())),
    )


def generate_qr_response(config: ConfigManager) -> dict[str, Any]:
    import qrcode

    payload = build_pairing_payload(config)
    raw = json.dumps(payload.model_dump(), separators=(",", ":"))

    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_M,
        box_size=8,
        border=2,
    )
    qr.add_data(raw)
    qr.make(fit=True)
    img = qr.make_image(fill_color="#070B12", back_color="#F8FAFC")

    buf = io.BytesIO()
    img.save(buf, format="PNG")
    data_uri = "data:image/png;base64," + base64.b64encode(buf.getvalue()).decode("ascii")

    return {
        "payload": payload.model_dump(),
        "raw": raw,
        "qr_data_uri": data_uri,
    }


class MdnsBroadcaster:
    """Advertises _sidekick._tcp.local. so Android can rediscover DHCP IP changes."""

    def __init__(self, port: int, device_name: str) -> None:
        self.port = port
        self.device_name = device_name
        self._zeroconf: Any = None
        self._info: Any = None

    def start(self) -> None:
        try:
            from zeroconf import ServiceInfo, Zeroconf

            ip = get_lan_ip()
            safe_name = "".join(ch for ch in self.device_name if ch.isalnum() or ch in ("-", "_")) or "SideKickPC"
            self._info = ServiceInfo(
                "_sidekick._tcp.local.",
                f"{safe_name}._sidekick._tcp.local.",
                addresses=[socket.inet_aton(ip)],
                port=self.port,
                properties={"v": "1", "device": self.device_name},
                server=f"{safe_name}.local.",
            )
            self._zeroconf = Zeroconf()
            self._zeroconf.register_service(self._info)
        except Exception:
            self._zeroconf = None
            self._info = None

    def stop(self) -> None:
        if self._zeroconf and self._info:
            try:
                self._zeroconf.unregister_service(self._info)
                self._zeroconf.close()
            except Exception:
                pass
        self._zeroconf = None
        self._info = None
