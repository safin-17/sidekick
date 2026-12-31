from __future__ import annotations

import base64
import io
import json
import re
import socket
import subprocess
import sys
from typing import Any

from .config import ConfigManager, get_lan_ip
from .models import PairingPayload

_CGNAT_RE = re.compile(r"\b(100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3})\b")


def _extract_cgnat_ip(ips: list[str]) -> str | None:
    for ip in ips:
        if _CGNAT_RE.fullmatch(ip):
            return ip
    return None


def get_remote_vpn_ip() -> str | None:
    """Detect active Tailscale / NetBird CGNAT IPv4 (100.64.0.0/10) for away-from-home access."""
    try:
        candidates: list[str] = []
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in candidates:
                candidates.append(ip)
        found = _extract_cgnat_ip(candidates)
        if found:
            return found
    except Exception:
        pass

    if sys.platform == "win32":
        try:
            res = subprocess.run(
                ["ipconfig"],
                capture_output=True,
                text=True,
                timeout=2,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            match = _CGNAT_RE.search(res.stdout or "")
            if match:
                return match.group(1)
        except Exception:
            pass
    return None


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
