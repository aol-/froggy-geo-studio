#!/usr/bin/env python3
"""
Live On-Device ADB Autopilot & Pure-Python Vision Scanner for Froggy's World
===========================================================================
Runs natively inside Pixel 11 Pro's Android Linux Terminal (droid@debian AVF VM)
using 100% Python 3 standard library (zero pip/Pillow/OpenCV required, with
optional Pillow fast-path if present).

Capabilities:
  1. Guided 1-time local Wireless Debugging setup (adb pair / adb connect).
  2. Automatic launch of Google Weather -> Froggy's World via Android Intent +
     UIAutomator XML & visual Play-button detection.
  3. Opening Froggy's World's bottom-left placement grid & owned-items drawer.
  4. Pure-Python PNG RGBA decoder + vision scanner that auto-calibrates Froggy's
     red-capped Mushroom House, detects already-placed island ornamentals, and
     detects occupied owned-item cards in the bottom inventory drawer.
  5. Live automated execution of seed-safe in-place island drags + drawer-to-island
     geometric placement with continuous foreground emergency-stop protection.

License: GPL-3.0-or-later
"""

from __future__ import annotations

import asyncio
import ipaddress
import json
import math
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

import froggy_geo_studio as fgs

CONFIG_DIR = Path.home() / ".config" / "froggy-geo-studio"
ADB_CONFIG_PATH = CONFIG_DIR / "adb.json"

# Foreground packages allowed to receive touch input during autopilot.
# If the user swipes Home, locks the phone, or switches back to Terminal,
# the package leaves this allowlist and autopilot halts immediately.
FROGGY_ALLOWED_PACKAGES = (
    "com.google.android.googlequicksearchbox",
    "com.android.chrome",
    "com.chrome.beta",
    "com.chrome.dev",
    "com.chrome.canary",
    "org.chromium.webview_shell",
    "com.google.android.apps.weather",
    "com.sec.android.app.sbrowser",
    "org.mozilla.firefox",
)


# ---------------------------------------------------------------------------
# Pure-Python RFC-2083 PNG Decoder / Encoder (RGB & RGBA, Filters 0..4)
# ---------------------------------------------------------------------------


def _paeth_predictor(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa = abs(p - a)
    pb = abs(p - b)
    pc = abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    if pb <= pc:
        return b
    return c


class PurePngImage:
    """Compact downsampled RGB image decoded from Android screencap PNG bytes."""

    def __init__(
        self,
        width: int,
        height: int,
        rgb: bytearray,
        orig_width: Optional[int] = None,
        orig_height: Optional[int] = None,
        downsample: int = 1,
    ):
        self.width = width
        self.height = height
        self.rgb = rgb
        self.orig_width = orig_width or width
        self.orig_height = orig_height or height
        self.downsample = max(1, downsample)

    def get_rgb_ds(self, dx: int, dy: int) -> Tuple[int, int, int]:
        x = max(0, min(self.width - 1, dx))
        y = max(0, min(self.height - 1, dy))
        off = (y * self.width + x) * 3
        return (self.rgb[off], self.rgb[off + 1], self.rgb[off + 2])

    def get_rgb(self, orig_x: float, orig_y: float) -> Tuple[int, int, int]:
        dx = int(round(orig_x / self.downsample))
        dy = int(round(orig_y / self.downsample))
        return self.get_rgb_ds(dx, dy)


MAX_PNG_DIM = 8192
MAX_PNG_PIXELS = 24_000_000


def decode_png_rgba(png_bytes: bytes, downsample: int = 4) -> PurePngImage:
    """
    Decode 8-bit RGB (color_type=2) or RGBA (color_type=6) PNG bytes using pure
    Python stdlib (zlib + struct), downsampling by integer stride `downsample`.
    Supports all 5 PNG scanline filters (0=None, 1=Sub, 2=Up, 3=Avg, 4=Paeth).
    """
    if len(png_bytes) < 24 or png_bytes[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("Invalid PNG signature.")

    pos = 8
    orig_w = orig_h = bit_depth = color_type = 0
    idat_parts: List[bytes] = []

    while pos + 8 <= len(png_bytes):
        length, ctype = struct.unpack(">I4s", png_bytes[pos : pos + 8])
        pos += 8
        if pos + length + 4 > len(png_bytes):
            raise ValueError(f"Truncated PNG chunk '{ctype.decode('latin-1', errors='replace')}' (len={length}).")
        chunk_data = png_bytes[pos : pos + length]
        pos += length + 4  # skip CRC
        if ctype == b"IHDR":
            if len(chunk_data) < 13:
                raise ValueError("Truncated PNG IHDR chunk.")
            orig_w, orig_h, bit_depth, color_type, comp, flt, interlace = struct.unpack(
                ">IIBBBBB", chunk_data[:13]
            )
            if bit_depth != 8 or color_type not in (2, 6) or comp != 0 or flt != 0 or interlace != 0:
                raise ValueError(
                    f"Unsupported PNG format (bit_depth={bit_depth}, color_type={color_type}, interlace={interlace})."
                )
            if orig_w > MAX_PNG_DIM or orig_h > MAX_PNG_DIM or orig_w * orig_h > MAX_PNG_PIXELS:
                raise ValueError(f"PNG dimensions {orig_w}x{orig_h} exceed safety limits.")
        elif ctype == b"IDAT":
            idat_parts.append(chunk_data)
        elif ctype == b"IEND":
            break

    if orig_w <= 0 or orig_h <= 0 or not idat_parts:
        raise ValueError("Incomplete PNG data (missing IHDR or IDAT).")

    bpp = 4 if color_type == 6 else 3
    stride = orig_w * bpp
    max_expected = orig_h * (1 + stride)
    decomp = zlib.decompressobj()
    raw = decomp.decompress(b"".join(idat_parts), max_expected + 1)
    if len(raw) > max_expected or decomp.unconsumed_tail:
        raise ValueError("PNG IDAT decompressed payload exceeds expected image size (possible zlib bomb).")
    tail = decomp.flush(max(1, max_expected - len(raw) + 1))
    if len(raw) + len(tail) > max_expected:
        raise ValueError("PNG IDAT decompressed payload exceeds expected image size (possible zlib bomb).")
    if tail:
        raw += tail
    ds = max(1, int(downsample))
    out_w = (orig_w + ds - 1) // ds
    out_h = (orig_h + ds - 1) // ds
    out_rgb = bytearray(out_w * out_h * 3)

    prev = bytearray(stride)
    cur = bytearray(stride)
    src = 0
    out_y = 0

    for y in range(orig_h):
        if src >= len(raw):
            break
        ftype = raw[src]
        src += 1
        row_slice = raw[src : src + stride]
        src += stride

        if ftype == 0:
            cur[:] = row_slice
        elif ftype == 1:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                cur[i] = (row_slice[i] + left) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                cur[i] = (row_slice[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                cur[i] = (row_slice[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                up = prev[i]
                up_left = prev[i - bpp] if i >= bpp else 0
                cur[i] = (row_slice[i] + _paeth_predictor(left, up, up_left)) & 0xFF
        else:
            raise ValueError(f"Unsupported PNG filter type: {ftype}")

        if y % ds == 0:
            base = out_y * out_w * 3
            ox = 0
            for x in range(0, orig_w, ds):
                p = x * bpp
                out_rgb[base + ox] = cur[p]
                out_rgb[base + ox + 1] = cur[p + 1]
                out_rgb[base + ox + 2] = cur[p + 2]
                ox += 3
            out_y += 1

        prev, cur = cur, prev

    return PurePngImage(
        width=out_w,
        height=out_h,
        rgb=out_rgb,
        orig_width=orig_w,
        orig_height=orig_h,
        downsample=ds,
    )


def encode_png_rgba(width: int, height: int, rgba_bytes: bytes, filter_type: int = 0) -> bytes:
    """Pure-Python RGBA PNG encoder supporting filter types 0..4 (for tests & debug snapshots)."""
    if len(rgba_bytes) != width * height * 4:
        raise ValueError("rgba_bytes length must equal width * height * 4")
    bpp = 4
    stride = width * bpp
    raw_out = bytearray()
    prev = bytes(stride)

    for y in range(height):
        cur = rgba_bytes[y * stride : (y + 1) * stride]
        raw_out.append(filter_type)
        if filter_type == 0:
            raw_out.extend(cur)
        elif filter_type == 1:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                raw_out.append((cur[i] - left) & 0xFF)
        elif filter_type == 2:
            for i in range(stride):
                raw_out.append((cur[i] - prev[i]) & 0xFF)
        elif filter_type == 3:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                raw_out.append((cur[i] - ((left + prev[i]) >> 1)) & 0xFF)
        elif filter_type == 4:
            for i in range(stride):
                left = cur[i - bpp] if i >= bpp else 0
                up = prev[i]
                up_left = prev[i - bpp] if i >= bpp else 0
                raw_out.append((cur[i] - _paeth_predictor(left, up, up_left)) & 0xFF)
        else:
            raise ValueError(f"Unsupported filter_type {filter_type}")
        prev = cur

    def _chunk(ctype: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw_out), level=6)
    return b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", idat) + _chunk(b"IEND", b"")


def classify_rgb_family(r: float, g: float, b: float) -> str:
    mx = max(r, g, b)
    mn = min(r, g, b)
    sat = (mx - mn) / max(1.0, mx)
    if mx > 205 and sat < 0.22:
        return "ivory"
    if sat < 0.18:
        return "stone"
    if r >= g and r >= b:
        if g > 175 and b < 110:
            return "gold"
        if g > 110 and b < 95:
            return "amber" if r > 185 else "wood"
        if b > 120:
            return "violet"
        return "crimson"
    if g >= r and g >= b:
        if b > 145:
            return "cyan"
        return "emerald"
    if r > 125:
        return "violet"
    return "cyan"


# ---------------------------------------------------------------------------
# Local Wireless ADB Controller (On-Device Pixel 11 Pro AVF Bridge)
# ---------------------------------------------------------------------------


def load_adb_config() -> Dict[str, Any]:
    if ADB_CONFIG_PATH.is_file():
        try:
            return json.loads(ADB_CONFIG_PATH.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            pass
    return {}


def save_adb_config(data: Dict[str, Any]) -> None:
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    try:
        CONFIG_DIR.chmod(0o700)
    except OSError:
        pass
    fd, tmp_name = tempfile.mkstemp(prefix=".adb.json.", dir=str(CONFIG_DIR))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(json.dumps(data, indent=2) + "\n")
            fh.flush()
            os.fsync(fh.fileno())
        try:
            os.chmod(tmp_name, 0o600)
        except OSError:
            pass
        os.replace(tmp_name, ADB_CONFIG_PATH)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def detect_default_gateway_ip() -> Optional[str]:
    ip_bin = shutil.which("ip")
    if not ip_bin:
        return None
    try:
        proc = subprocess.run(
            [ip_bin, "route", "show", "default"],
            capture_output=True,
            text=True,
            timeout=2,
            check=False,
        )
        m = re.search(r"default\s+via\s+(\d+\.\d+\.\d+\.\d+)", proc.stdout)
        return m.group(1) if m else None
    except OSError:
        return None


def _is_private_ipv4(ip: str) -> bool:
    try:
        addr = ipaddress.IPv4Address(ip)
        return addr.is_private and not addr.is_loopback
    except ValueError:
        return False


def detect_resolv_nameserver_ips() -> List[str]:
    ips: List[str] = []
    resolv = Path("/etc/resolv.conf")
    if resolv.is_file():
        try:
            for line in resolv.read_text(encoding="utf-8", errors="ignore").splitlines():
                m = re.match(r"^\s*nameserver\s+(\d+\.\d+\.\d+\.\d+)", line)
                if m and _is_private_ipv4(m.group(1)) and m.group(1) not in ips:
                    ips.append(m.group(1))
        except OSError:
            pass
    return ips


def _encode_dns_name(name: str) -> bytes:
    out = bytearray()
    for label in name.strip(".").split("."):
        b = label.encode("ascii")
        out.append(len(b))
        out.extend(b)
    out.append(0)
    return bytes(out)


def _decode_dns_name(pkt: bytes, off: int) -> Tuple[str, int]:
    labels: List[str] = []
    jumped = False
    orig_next = off
    seen = 0
    while off < len(pkt) and seen < 64:
        seen += 1
        ln = pkt[off]
        if ln == 0:
            off += 1
            if not jumped:
                orig_next = off
            break
        if (ln & 0xC0) == 0xC0:
            if off + 1 >= len(pkt):
                break
            ptr = ((ln & 0x3F) << 8) | pkt[off + 1]
            if not jumped:
                orig_next = off + 2
                jumped = True
            off = ptr
        else:
            off += 1
            labels.append(pkt[off : off + ln].decode("utf-8", errors="ignore"))
            off += ln
    return (".".join(labels), orig_next)


def _query_raw_mdns_adb(timeout_sec: float = 0.8) -> Dict[str, List[Tuple[str, int, str]]]:
    """Pure-Python UDP multicast DNS-SD query for Android Wireless Debugging services."""
    out: Dict[str, List[Tuple[str, int, str]]] = {"pairing": [], "connect": []}
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.settimeout(0.25)
    except OSError:
        return out

    try:
        # Build DNS-SD query packet with two PTR questions (unicast-response bit set)
        header = struct.pack(">HHHHHH", 0, 0, 2, 0, 0, 0)
        q1 = _encode_dns_name("_adb-tls-pairing._tcp.local") + struct.pack(">HH", 12, 0x8001)
        q2 = _encode_dns_name("_adb-tls-connect._tcp.local") + struct.pack(">HH", 12, 0x8001)
        sock.sendto(header + q1 + q2, ("224.0.0.251", 5353))

        srvs: List[Tuple[str, str, int]] = []  # (svc_name, target_host, port)
        a_recs: Dict[str, str] = {}
        deadline = time.monotonic() + timeout_sec
        while time.monotonic() < deadline:
            try:
                pkt, sender = sock.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError:
                break
            if len(pkt) < 12:
                continue
            _tid, _fl, qd, an, ns, ar = struct.unpack(">HHHHHH", pkt[:12])
            off = 12
            for _ in range(qd):
                _, off = _decode_dns_name(pkt, off)
                off += 4
            for _ in range(an + ns + ar):
                if off >= len(pkt):
                    break
                rname, off = _decode_dns_name(pkt, off)
                if off + 10 > len(pkt):
                    break
                rtype, _rclass, _ttl, rdlen = struct.unpack(">HHIH", pkt[off : off + 10])
                off += 10
                rdata_end = off + rdlen
                if rtype == 33 and rdlen >= 6:  # SRV
                    _prio, _wt, port = struct.unpack(">HHH", pkt[off : off + 6])
                    target, _ = _decode_dns_name(pkt, off + 6)
                    srvs.append((rname, target.lower(), port))
                elif rtype == 1 and rdlen == 4:  # A
                    ip = socket.inet_ntoa(pkt[off : off + 4])
                    a_recs[rname.lower()] = ip
                    a_recs.setdefault("__sender__", sender[0])
                off = rdata_end

        for rname, target, port in srvs:
            ip = a_recs.get(target) or a_recs.get("__sender__")
            if not ip or port <= 0:
                continue
            low = rname.lower()
            if "_adb-tls-pairing" in low:
                item = (ip, port, rname)
                if item not in out["pairing"]:
                    out["pairing"].append(item)
            elif "_adb-tls-connect" in low:
                item = (ip, port, rname)
                if item not in out["connect"]:
                    out["connect"].append(item)
    except OSError:
        pass
    finally:
        try:
            sock.close()
        except OSError:
            pass
    return out


def discover_mdns_adb_services(timeout_sec: float = 0.8) -> Dict[str, List[Tuple[str, int, str]]]:
    """
    Multi-source mDNS discovery combining:
      1) `adb mdns services`
      2) Pure-Python UDP multicast DNS-SD query (224.0.0.251:5353)
      3) `avahi-browse -rtp` (if installed)
    """
    res: Dict[str, List[Tuple[str, int, str]]] = {"pairing": [], "connect": []}

    def _add(bucket: str, ip: str, port: int, name: str) -> None:
        entry = (ip, port, name)
        if entry not in res[bucket]:
            res[bucket].append(entry)

    # 1. Native `adb mdns services`
    if shutil.which("adb"):
        try:
            proc = subprocess.run(
                ["adb", "mdns", "services"],
                capture_output=True,
                text=True,
                timeout=2.5,
                check=False,
            )
            for line in proc.stdout.splitlines():
                m = re.search(
                    r"^(\S+)\s+(_adb-tls-(?:pairing|connect)\._tcp\.?)\s+(\d+\.\d+\.\d+\.\d+):(\d+)",
                    line.strip(),
                )
                if m:
                    name, svc_type, ip, port_s = m.groups()
                    bucket = "pairing" if "pairing" in svc_type else "connect"
                    _add(bucket, ip, int(port_s), name)
        except (OSError, subprocess.SubprocessError):
            pass

    # 2. Pure-Python raw UDP mDNS
    raw_res = _query_raw_mdns_adb(timeout_sec=timeout_sec)
    for bucket in ("pairing", "connect"):
        for ip, port, name in raw_res[bucket]:
            _add(bucket, ip, port, name)

    # 3. Optional avahi-browse
    if shutil.which("avahi-browse"):
        for svc, bucket in (("_adb-tls-pairing._tcp", "pairing"), ("_adb-tls-connect._tcp", "connect")):
            try:
                proc = subprocess.run(
                    ["avahi-browse", "-rtp", svc],
                    capture_output=True,
                    text=True,
                    timeout=1.5,
                    check=False,
                )
                for line in proc.stdout.splitlines():
                    if not line.startswith("="):
                        continue
                    cols = line.split(";")
                    if len(cols) >= 9 and cols[2] == "IPv4" and cols[8].isdigit():
                        _add(bucket, cols[7], int(cols[8]), cols[3])
            except (OSError, subprocess.SubprocessError):
                pass

    return res


def scan_open_tcp_ports(
    host_ip: str,
    port_min: int = 30000,
    port_max: int = 60999,
    concurrency: int = 256,
    timeout_sec: float = 0.06,
    extra_ports: Sequence[int] = (5555,),
) -> List[int]:
    """
    Fast pure-Python asyncio concurrent TCP port probe on `host_ip` across Android's
    ephemeral Wireless Debugging port range. Works even when mDNS multicast is
    blocked across AVF crosvm virtual NAT.
    """
    ports_to_check = list(dict.fromkeys(list(extra_ports) + list(range(port_min, port_max + 1))))

    async def _runner() -> List[int]:
        sem = asyncio.Semaphore(max(16, concurrency))
        open_ports: List[int] = []

        async def _probe(port: int) -> None:
            async with sem:
                try:
                    fut = asyncio.open_connection(host_ip, port)
                    reader, writer = await asyncio.wait_for(fut, timeout=timeout_sec)
                    open_ports.append(port)
                    writer.close()
                    try:
                        await asyncio.wait_for(writer.wait_closed(), timeout=0.02)
                    except Exception:  # noqa: BLE001
                        pass
                    del reader
                except Exception:  # noqa: BLE001
                    pass

        # Chunk tasks to keep peak memory small on phone VM
        chunk_size = 2048
        for start in range(0, len(ports_to_check), chunk_size):
            batch = ports_to_check[start : start + chunk_size]
            await asyncio.gather(*(_probe(p) for p in batch))
        return sorted(open_ports)

    return asyncio.run(_runner())


def detect_candidate_host_ips(extra_host: Optional[str] = None) -> List[str]:
    ips: List[str] = []

    def _push(ip: Optional[str]) -> None:
        if ip and ip not in ips:
            ips.append(ip)

    if extra_host:
        _push(extra_host.split(":")[0].strip())

    cfg = load_adb_config()
    _push(cfg.get("last_ip"))

    # Any mDNS-advertised IP
    mdns = discover_mdns_adb_services(timeout_sec=0.45)
    for bucket in ("pairing", "connect"):
        for ip, _p, _n in mdns[bucket]:
            _push(ip)

    # AVF virtual host gateway IP (direct bridge to Android host 0.0.0.0 sockets)
    _push(detect_default_gateway_ip())
    for ns in detect_resolv_nameserver_ips():
        _push(ns)

    # On Termux (non-VM native Android), loopback hits host adbd directly
    if os.environ.get("TERMUX_VERSION") or Path("/data/data/com.termux").exists():
        _push("127.0.0.1")

    return ips


def _ensure_adb_server_ready(restart: bool = False) -> None:
    android_dir = Path.home() / ".android"
    android_dir.mkdir(parents=True, exist_ok=True)
    try:
        android_dir.chmod(0o700)
    except OSError:
        pass
    if restart:
        subprocess.run(["adb", "kill-server"], capture_output=True, text=True, timeout=5, check=False)
    subprocess.run(["adb", "start-server"], capture_output=True, text=True, timeout=8, check=False)


def robust_adb_pair(ip: str, port: int, password: str) -> Tuple[bool, str]:
    """
    Executes `adb pair <ip>:<port>` robustly:
      - Ensures ~/.android (0700) and fresh adb daemon.
      - Tries positional password first, then stdin fallback.
      - Verifies 'successfully paired' in output (never trusts returncode 0 alone).
      - Retries once after `adb kill-server && adb start-server` on protocol faults.
    """
    addr = f"{ip}:{port}"
    _ensure_adb_server_ready(restart=False)
    last_out = ""

    for attempt in range(2):
        # Try 1: positional argv password (standard Android SDK 30+)
        proc = subprocess.run(
            ["adb", "pair", addr, password],
            capture_output=True,
            text=True,
            timeout=12,
            check=False,
        )
        out = (proc.stdout + "\n" + proc.stderr).strip()
        last_out = out
        if "successfully paired" in out.lower():
            return (True, out)

        # Try 2: stdin password prompt (older/custom Debian adb builds)
        proc2 = subprocess.run(
            ["adb", "pair", addr],
            input=f"{password}\n",
            capture_output=True,
            text=True,
            timeout=12,
            check=False,
        )
        out2 = (proc2.stdout + "\n" + proc2.stderr).strip()
        if out2:
            last_out = out2
        if "successfully paired" in out2.lower():
            return (True, out2)

        # On stale daemon/TLS protocol fault, recycle adb server once and retry
        low = last_out.lower()
        if attempt == 0 and any(k in low for k in ("protocol fault", "unable to start", "daemon", "offline")):
            _ensure_adb_server_ready(restart=True)
            continue
        break

    return (False, last_out)


def auto_discover_and_connect(
    candidate_ips: Sequence[str],
    extra_ports: Optional[Dict[str, Sequence[int]]] = None,
) -> Optional[str]:
    """
    Automatically finds and connects to the Pixel's active dynamic Wireless Debugging
    connect port via mDNS + fast asyncio TCP scan across candidate host IPs.
    """
    ctrl = AdbController()
    existing = ctrl.list_devices()
    if existing:
        serial = existing[0]
        ip_part = serial.rsplit(":", 1)[0] if ":" in serial else ""
        save_adb_config({"last_serial": serial, "last_ip": ip_part})
        return serial

    targets: List[Tuple[str, int]] = []
    # 1. mDNS advertised connect endpoints first
    mdns = discover_mdns_adb_services(timeout_sec=0.6)
    for ip, port, _name in mdns["connect"]:
        targets.append((ip, port))

    # 2. Known baseline/extra ports
    if extra_ports:
        for ip, ports in extra_ports.items():
            for p in ports:
                if (ip, p) not in targets:
                    targets.append((ip, p))

    # 3. Fast asyncio open-port probe across candidate host IPs
    for ip in candidate_ips:
        for p in scan_open_tcp_ports(ip):
            if (ip, p) not in targets:
                targets.append((ip, p))

    for ip, port in targets:
        addr = f"{ip}:{port}"
        proc = subprocess.run(
            ["adb", "connect", addr],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        out = (proc.stdout + proc.stderr).lower()
        if "connected to" in out or "already connected" in out:
            devs = ctrl.list_devices()
            if addr in devs or devs:
                serial = addr if addr in devs else devs[0]
                save_adb_config({"last_serial": serial, "last_ip": ip})
                return serial
    return None


class AdbSafetyAbort(RuntimeError):
    """Raised immediately when the user switches away from Froggy's World."""


class AdbController:
    def __init__(self, serial: Optional[str] = None, host_hint: Optional[str] = None):
        self.serial = serial
        self.host_hint = host_hint

    @staticmethod
    def ensure_adb_installed(auto_install: bool = False) -> str:
        adb_path = shutil.which("adb")
        if adb_path:
            return adb_path
        if auto_install and shutil.which("apt-get"):
            print("Installing Android Debug Bridge (adb) via apt...")
            cmd = ["sudo", "apt-get", "update"] if shutil.which("sudo") else ["apt-get", "update"]
            subprocess.run(cmd, check=True)
            cmd2 = (
                ["sudo", "apt-get", "install", "-y", "adb"]
                if shutil.which("sudo")
                else ["apt-get", "install", "-y", "adb"]
            )
            subprocess.run(cmd2, check=True)
            adb_path = shutil.which("adb")
            if adb_path:
                return adb_path
        raise RuntimeError(
            "adb is not installed yet. Run:\n  sudo apt update && sudo apt install -y adb"
        )

    def _base(self) -> List[str]:
        cmd = ["adb"]
        if self.serial:
            cmd += ["-s", self.serial]
        return cmd

    def list_devices(self) -> List[str]:
        proc = subprocess.run(["adb", "devices"], capture_output=True, text=True, check=True)
        devs: List[str] = []
        for line in proc.stdout.splitlines()[1:]:
            parts = line.strip().split()
            if len(parts) >= 2 and parts[1] == "device":
                devs.append(parts[0])
        return devs

    def ensure_connected(self) -> str:
        self.ensure_adb_installed(auto_install=False)
        _ensure_adb_server_ready(restart=False)
        devs = self.list_devices()
        if self.serial:
            if self.serial in devs:
                return self.serial
            subprocess.run(["adb", "connect", self.serial], capture_output=True, text=True, check=False)
            devs = self.list_devices()
            if self.serial in devs:
                return self.serial
            raise RuntimeError(f"Could not connect to ADB device '{self.serial}'. Run: froggy adb-setup")

        if devs:
            self.serial = devs[0]
            return self.serial

        cfg = load_adb_config()
        saved = cfg.get("last_serial")
        if saved:
            subprocess.run(["adb", "connect", saved], capture_output=True, text=True, check=False)
            devs = self.list_devices()
            if saved in devs:
                self.serial = saved
                return saved

        # Automatic dynamic-port rediscovery (handles randomized Wireless Debugging ports!)
        cand_ips = detect_candidate_host_ips(extra_host=self.host_hint)
        if cand_ips:
            print("Auto-discovering active Pixel Wireless Debugging port...")
            found = auto_discover_and_connect(cand_ips)
            if found:
                self.serial = found
                print(f"Auto-connected to Pixel ({found})!")
                return found

        raise RuntimeError(
            "No connected Pixel ADB device found.\n"
            "Run 'froggy adb-setup --qr' to auto-pair via camera QR (no typing or Split Screen!)."
        )

    def shell(self, command: str, timeout: float = 15.0) -> str:
        proc = subprocess.run(
            self._base() + ["shell", command],
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
        return proc.stdout

    def get_screen_size(self) -> Tuple[int, int]:
        out = self.shell("wm size")
        # Prefer Override size if set, else Physical size
        matches = re.findall(r"(\d+)\s*x\s*(\d+)", out)
        if matches:
            w, h = matches[-1]
            return (int(w), int(h))
        return (1344, 2992)

    def get_foreground_package(self) -> str:
        out = self.shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        # Match patterns like: u0 com.google.android.googlequicksearchbox/...
        for pat in (
            r"mCurrentFocus=Window\{[^\}]*\s+([a-zA-Z0-9._]+)/",
            r"mFocusedApp=ActivityRecord\{[^\}]*\s+([a-zA-Z0-9._]+)/",
            r"u0\s+([a-zA-Z0-9._]+)/",
        ):
            m = re.search(pat, out)
            if m:
                return m.group(1)
        return ""

    def is_froggy_host_foreground(self) -> bool:
        pkg = self.get_foreground_package()
        if not pkg:
            return True  # Unable to read dumpsys on restricted build; do not false-abort
        return any(pkg == allow or pkg.startswith(allow + ".") for allow in FROGGY_ALLOWED_PACKAGES)

    def assert_froggy_foreground(self) -> None:
        pkg = self.get_foreground_package()
        if pkg and not any(pkg == allow or pkg.startswith(allow + ".") for allow in FROGGY_ALLOWED_PACKAGES):
            raise AdbSafetyAbort(
                f"Safety stop: foreground app changed to '{pkg}' (left Froggy's World)."
            )

    def screencap_png(self) -> bytes:
        proc = subprocess.run(
            self._base() + ["exec-out", "screencap", "-p"],
            capture_output=True,
            timeout=15.0,
            check=True,
        )
        return proc.stdout

    def uiautomator_xml(self) -> str:
        out = self.shell("uiautomator dump /sdcard/froggy_ui.xml >/dev/null 2>&1 && cat /sdcard/froggy_ui.xml", timeout=10.0)
        idx = out.find("<hierarchy")
        return out[idx:] if idx >= 0 else ""

    def launch_google_weather(self) -> None:
        # Primary: Google App native "weather" search (where Froggy's World Play badge appears reliably on Pixels)
        res = self.shell(
            'am start -a android.intent.action.WEB_SEARCH --es query "weather" '
            'com.google.android.googlequicksearchbox 2>&1'
        )
        if "Error" in res or "unable to resolve" in res.lower():
            self.shell('am start -a android.intent.action.VIEW -d "https://www.google.com/search?q=weather"')

    def tap(self, x: float, y: float) -> None:
        self.shell(f"input tap {int(round(x))} {int(round(y))}")

    def swipe(self, x1: float, y1: float, x2: float, y2: float, duration_ms: int = 420) -> None:
        self.shell(
            f"input swipe {int(round(x1))} {int(round(y1))} "
            f"{int(round(x2))} {int(round(y2))} {int(duration_ms)}"
        )

    def hold_and_glide(
        self,
        waypoints_px: Sequence[Sequence[float]],
        dwell_ms: int = 220,
        step_ms: int = 35,
        steps_per_seg: int = 6,
    ) -> None:
        """
        Executes a continuous long-press grab -> multi-waypoint glide -> settle -> release
        inside a SINGLE adb shell call to avoid per-step network latency.
        """
        if len(waypoints_px) < 2:
            return
        x0, y0 = int(round(waypoints_px[0][0])), int(round(waypoints_px[0][1]))
        parts: List[str] = [
            f"input motionevent DOWN {x0} {y0}",
            f"sleep {dwell_ms / 1000.0:.3f}",
        ]
        for s in range(len(waypoints_px) - 1):
            ax, ay = waypoints_px[s]
            bx, by = waypoints_px[s + 1]
            for k in range(1, steps_per_seg + 1):
                t = k / steps_per_seg
                mx = int(round(ax + (bx - ax) * t))
                my = int(round(ay + (by - ay) * t))
                parts.append(f"input motionevent MOVE {mx} {my}")
                parts.append(f"sleep {step_ms / 1000.0:.3f}")
        xn, yn = int(round(waypoints_px[-1][0])), int(round(waypoints_px[-1][1]))
        parts.append("sleep 0.080")
        parts.append(f"input motionevent UP {xn} {yn}")
        self.shell(" && ".join(parts), timeout=20.0)


def auto_pair_workflow(
    qr_token: Optional[str] = None,
    host_hint: Optional[str] = None,
    code_mode: bool = False,
    auto_install: bool = True,
    timeout_sec: int = 90,
) -> int:
    """
    Fully automated Wireless ADB pairing & dynamic-port connection workflow:
      - Auto-installs adb if missing.
      - Auto-connects immediately if already paired (no re-pairing needed!).
      - Discovers host IP & open Wireless Debugging ports via mDNS + fast asyncio TCP scan.
      - QR Mode (default): zero-typing background pairing while you scan QR full-screen!
      - 6-Digit Auto-Port Mode (--code-mode): detects pairing port automatically in background,
        asks ONLY for the 6-digit code, then auto-connects the main port.
    """
    if str(fgs.SCRIPT_DIR) not in sys.path:
        sys.path.insert(0, str(fgs.SCRIPT_DIR))
    import froggy_qr as fqr

    print("+--------------------------------------------+")
    print("|   AUTOMATED PIXEL WIRELESS ADB PAIRING     |")
    print("+--------------------------------------------+")

    if not shutil.which("adb"):
        if auto_install:
            AdbController.ensure_adb_installed(auto_install=True)
        else:
            ans = fgs.clean_input("adb not installed. Install via apt? [Y/n]: ").lower()
            if ans in ("", "y", "yes"):
                AdbController.ensure_adb_installed(auto_install=True)
            else:
                return 1

    _ensure_adb_server_ready(restart=False)
    cand_ips = detect_candidate_host_ips(extra_host=host_hint)

    # Step 0: Already paired? Auto-discover dynamic connect port and connect right now!
    print("Checking if already paired & scanning ports...")
    connected = auto_discover_and_connect(cand_ips)
    if connected:
        print(f"Connected automatically -> {connected}")
        print("Ready! Run: froggy autopilot --pattern concentric")
        return 0

    # Snapshot baseline open ports on candidate IPs (detects active Wireless Debugging connect port!)
    baseline: Dict[str, set[int]] = {}
    reachable_ips: List[str] = []
    for ip in cand_ips:
        ports = scan_open_tcp_ports(ip)
        baseline[ip] = set(ports)
        if ports:
            reachable_ips.append(ip)

    if not reachable_ips and not host_hint:
        print("\nTip: Ensure Wi-Fi is ON (not 5G) and")
        print("Wireless debugging is toggled ON.")
        print("No open ADB port seen on VM gateway directly.")
        print("Look at Settings > Wireless debugging for")
        print("just the IP (e.g. 192.168.1.42, NO port).")
        wifi_ip = fgs.clean_input("Phone Wi-Fi IP (Enter to watch mDNS/gw): ")
        if wifi_ip:
            wifi_ip = wifi_ip.split(":")[0].strip()
            try:
                ipaddress.IPv4Address(wifi_ip)
            except ValueError:
                print(f"Ignoring invalid IP '{wifi_ip}'.")
                wifi_ip = ""
        if wifi_ip:
            ports = scan_open_tcp_ports(wifi_ip)
            baseline[wifi_ip] = set(ports)
            if wifi_ip not in cand_ips:
                cand_ips.insert(0, wifi_ip)
            if ports:
                reachable_ips.append(wifi_ip)
                print(f"Found live Wireless Debugging on {wifi_ip}!")
            save_adb_config({**load_adb_config(), "last_ip": wifi_ip})

    watch_ips = reachable_ips if reachable_ips else cand_ips
    if watch_ips:
        print(f"Watching host IP(s): {', '.join(watch_ips)}")

    # Choose mode if neither --qr nor --code-mode was explicitly requested
    if qr_token is None and not code_mode:
        print("\nChoose automated pairing method:")
        print(" [1] Camera QR Auto-Pair (ZERO typing!)")
        print(" [2] 6-Digit Code (auto-finds IP & ports)")
        pick = fgs.clean_input("Select [1/2, default 1]: ")
        if pick == "2":
            code_mode = True
        else:
            qr_token = "AUTO"

    if not code_mode:
        token = fqr.generate_pairing_token(10) if (not qr_token or qr_token == "AUTO") else qr_token
        payload = fqr.build_adb_qr_payload(token=token)
        print("\n" + fqr.render_qr_ansi(payload, border=2))
        print(f"QR Token: {token}")
        if Path("/mnt/shared").is_dir() and os.access("/mnt/shared", os.W_OK):
            qr_out = Path("/mnt/shared/froggy-adb-qr.png")
            qr_out.write_bytes(fqr.render_qr_png(payload, scale=10, border=4))
            print(f"Saved QR PNG -> {qr_out}")
        print("\nNow switch FULL-SCREEN on your Pixel to:")
        print("  Settings > Developer options >")
        print("  Wireless debugging > Pair device with QR code")
        print("Point camera at the QR code (PC screen/other).")
        print(f"Auto-pairing in background (waiting {timeout_sec}s)...")

        deadline = time.monotonic() + timeout_sec
        tried_ports: set[Tuple[str, int]] = set()
        while time.monotonic() < deadline:
            # 1. Check mDNS pairing announcements
            mdns = discover_mdns_adb_services(timeout_sec=0.45)
            new_candidates: List[Tuple[str, int]] = [(ip, p) for ip, p, _n in mdns["pairing"]]

            # 2. Diff newly opened ephemeral ports against baseline on watched IPs
            for ip in watch_ips:
                cur_ports = set(scan_open_tcp_ports(ip))
                diff_ports = sorted(cur_ports - baseline.get(ip, set()))
                for p in diff_ports:
                    if (ip, p) not in new_candidates:
                        new_candidates.append((ip, p))

            for ip, pair_port in new_candidates:
                if (ip, pair_port) in tried_ports:
                    continue
                tried_ports.add((ip, pair_port))
                print(f"\nDetected pairing port {ip}:{pair_port} -> pairing...")
                ok, out = robust_adb_pair(ip, pair_port, token)
                print(out)
                if ok:
                    print("Paired! Auto-connecting to main ADB port...")
                    time.sleep(0.8)
                    serial = auto_discover_and_connect([ip] + [x for x in watch_ips if x != ip], extra_ports=baseline)
                    if serial:
                        print(f"\nAUTO-CONNECTED -> {serial}")
                        print("Ready! Run: froggy autopilot --pattern concentric")
                        return 0
                    print("Paired cleanly, but Wireless Debugging connect port not seen yet.")
                    return 0
            time.sleep(0.5)

        print("\nTimed out waiting for QR scan pairing port.")
        print("Tip: Keep Wireless debugging ON and verify Wi-Fi IP with --host <IP>.")
        return 1

    # Single-Phone Auto-Port 6-Digit Mode (no IP or port typing!)
    print("\nSingle-Phone Auto-Port Mode (Split Screen):")
    print(" 1) Open Settings > Wireless debugging in")
    print("    top half of Split Screen")
    print(" 2) Tap 'Pair device with pairing code'")
    print(f"Watching for live pairing port ({timeout_sec}s)...")

    found_pair: Optional[Tuple[str, int]] = None
    deadline = time.monotonic() + timeout_sec
    while time.monotonic() < deadline:
        mdns = discover_mdns_adb_services(timeout_sec=0.45)
        if mdns["pairing"]:
            found_pair = (mdns["pairing"][0][0], mdns["pairing"][0][1])
            break
        for ip in watch_ips:
            cur_ports = set(scan_open_tcp_ports(ip))
            diff_ports = sorted(cur_ports - baseline.get(ip, set()))
            if diff_ports:
                found_pair = (ip, diff_ports[0])
                break
        if found_pair:
            break
        time.sleep(0.5)

    if not found_pair:
        print("Could not auto-detect pairing port.")
        raw_addr = fgs.clean_input("Fallback Pair IP:PORT: ")
        if ":" not in raw_addr:
            print("Aborted.")
            return 1
        ip_s, p_s = raw_addr.rsplit(":", 1)
        if not p_s.strip().isdigit():
            print(f"Invalid port '{p_s}'. Aborted.")
            return 1
        found_pair = (ip_s.strip(), int(p_s.strip()))
    else:
        print(f"\nAuto-detected pairing port: {found_pair[0]}:{found_pair[1]}!")

    code = fgs.clean_input("Enter ONLY the 6-digit Pairing Code: ")
    if not code:
        print("Aborted.")
        return 1

    # Try detected IP first, then fallback candidate IPs on same port
    pair_ok = False
    pair_ip = found_pair[0]
    for try_ip in [found_pair[0]] + [x for x in watch_ips if x != found_pair[0]]:
        ok, out = robust_adb_pair(try_ip, found_pair[1], code)
        print(f"[{try_ip}:{found_pair[1]}] {out}")
        if ok:
            pair_ok = True
            pair_ip = try_ip
            break

    if not pair_ok:
        print("Pairing failed. Ensure the popup stayed open while entering the 6 digits.")
        return 1

    print("\nPaired! Auto-discovering main connect port...")
    time.sleep(0.8)
    serial = auto_discover_and_connect([pair_ip] + [x for x in watch_ips if x != pair_ip], extra_ports=baseline)
    if serial:
        print(f"\nAUTO-CONNECTED -> {serial}")
        print("Ready! Run: froggy autopilot --pattern concentric")
        return 0
    print("Paired cleanly! Toggle Wireless Debugging ON and run: froggy autopilot")
    return 0


def interactive_wireless_setup(
    auto_install: bool = True,
    qr_token: Optional[str] = None,
    host_hint: Optional[str] = None,
    code_mode: bool = False,
) -> int:
    return auto_pair_workflow(
        qr_token=qr_token,
        host_hint=host_hint,
        code_mode=code_mode,
        auto_install=auto_install,
    )


# ---------------------------------------------------------------------------
# Pure-Python Vision Scanner for Google Weather & Froggy's World
# ---------------------------------------------------------------------------


@dataclass
class DetectedDrawerSlot:
    slot_idx: int
    screen_x: float
    screen_y: float
    color_family: str
    confidence: float


@dataclass
class DetectedIslandItem:
    screen_x: float
    screen_y: float
    u: float
    v: float
    color_family: str
    footprint_radius: float
    pixel_area: int


@dataclass
class DetectedHarvestTarget:
    screen_x: float
    screen_y: float
    u: float
    v: float
    kind: str  # "sparkle", "sun", "moon", "waterdrop", "snowflake"
    confidence: float
    pixel_area: int


def classify_currency_token_rgb(r: float, g: float, b: float, turf_luma: float = 120.0) -> Optional[str]:
    luma = 0.299 * r + 0.587 * g + 0.114 * b
    mx = max(r, g, b)
    mn = min(r, g, b)
    if r >= 215.0 and g >= 150.0 and b <= 115.0 and (r - b) >= 108.0 and r >= g - 8.0:
        return "sun"
    if b >= 188.0 and g >= 118.0 and r <= 118.0 and (b - r) >= 85.0 and b >= g - 8.0:
        return "waterdrop"
    if r >= 208.0 and g >= 220.0 and b >= 232.0 and (mx - mn) <= 38.0 and luma >= max(210.0, turf_luma + 28.0):
        return "snowflake"
    if (
        r >= 205.0
        and g >= 192.0
        and 122.0 <= b <= 226.0
        and abs(r - g) <= 32.0
        and (r - b) >= 18.0
        and luma >= max(185.0, turf_luma + 42.0)
    ):
        return "moon"
    return None


class FroggyVisionScanner:
    """Stateless pure-Python computer vision & UIAutomator parser for Froggy's World."""

    @staticmethod
    def _parse_bounds(bounds_str: str) -> Optional[Tuple[int, int, int, int]]:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds_str or "")
        if not m:
            return None
        return (int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)))

    @classmethod
    def find_weather_play_button(
        cls,
        xml_text: str,
        img: Optional[PurePngImage],
        width: int,
        height: int,
    ) -> Optional[Tuple[float, float, str]]:
        """
        Locates Froggy's World Play icon on the Google Weather search card via:
          1) UIAutomator XML node text/content-desc/resource-id match.
          2) Visual vibrant-green play badge cluster in upper-right weather card region.
        """
        if xml_text:
            try:
                root = ET.fromstring(xml_text)
                best_xml: Optional[Tuple[int, float, float, str]] = None
                for node in root.iter("node"):
                    text = (node.attrib.get("text") or "").lower()
                    desc = (node.attrib.get("content-desc") or "").lower()
                    rid = (node.attrib.get("resource-id") or "").lower()
                    clickable = node.attrib.get("clickable") == "true"
                    bounds = cls._parse_bounds(node.attrib.get("bounds", ""))
                    if not bounds:
                        continue
                    x1, y1, x2, y2 = bounds
                    bw, bh = x2 - x1, y2 - y1
                    if bw < 20 or bh < 20 or bw > width * 0.65:
                        continue
                    cx, cy = (x1 + x2) * 0.5, (y1 + y2) * 0.5
                    blob = f"{text} {desc} {rid}"
                    score = 0
                    if "froggy" in blob:
                        score += 100
                    if "play" in blob and ("weather" in blob or "froggy" in blob or "game" in blob or cy < height * 0.62):
                        score += 70
                    if clickable and ("game" in blob or "world" in blob):
                        score += 45
                    if score > 0 and (best_xml is None or score > best_xml[0]):
                        best_xml = (score, cx, cy, f"xml:{desc or text or rid}")
                if best_xml is not None:
                    return (best_xml[1], best_xml[2], best_xml[3])
            except ET.ParseError:
                pass

        # Visual fallback: find vibrant green Play button badge on the right side of the Weather card
        if img is not None:
            ds = img.downsample
            x_min = int((width * 0.60) / ds)
            x_max = int((width * 0.96) / ds)
            y_min = int((height * 0.14) / ds)
            y_max = int((height * 0.58) / ds)
            pts: List[Tuple[int, int]] = []
            for dy in range(max(0, y_min), min(img.height, y_max)):
                for dx in range(max(0, x_min), min(img.width, x_max)):
                    r, g, b = img.get_rgb_ds(dx, dy)
                    if g >= 145 and g - r >= 40 and g - b >= 35:
                        pts.append((dx, dy))
            if len(pts) >= 6:
                cx = (sum(p[0] for p in pts) / len(pts)) * ds
                cy = (sum(p[1] for p in pts) / len(pts)) * ds
                return (cx, cy, "visual:green_play_badge")

        return None

    @classmethod
    def find_placement_grid_button(
        cls,
        xml_text: str,
        width: int,
        height: int,
    ) -> Tuple[float, float]:
        """Returns screen coordinates of Froggy's World bottom-left box/grid edit button."""
        if xml_text:
            try:
                root = ET.fromstring(xml_text)
                for node in root.iter("node"):
                    blob = f"{node.attrib.get('text', '')} {node.attrib.get('content-desc', '')}".lower()
                    bounds = cls._parse_bounds(node.attrib.get("bounds", ""))
                    if not bounds:
                        continue
                    x1, y1, x2, y2 = bounds
                    cx, cy = (x1 + x2) * 0.5, (y1 + y2) * 0.5
                    if cx < width * 0.35 and cy > height * 0.78:
                        if any(k in blob for k in ("inventory", "bag", "grid", "edit", "decor", "items", "box")):
                            return (cx, cy)
            except ET.ParseError:
                pass
        # Default bottom-left corner box icon position on portrait WebGL viewport
        return (width * 0.11, height * 0.915)

    @classmethod
    def detect_mushroom_house(
        cls,
        img: PurePngImage,
        profile: fgs.IslandProfile,
    ) -> Optional[Tuple[float, float]]:
        """Auto-detects Froggy's bright red-capped Mushroom House centroid -> (u, v)."""
        ds = img.downsample
        x_min = int((profile.width * 0.18) / ds)
        x_max = int((profile.width * 0.82) / ds)
        y_min = int((profile.top_header_y) / ds)
        y_max = int((profile.bottom_drawer_y * 0.85) / ds)

        red_pts: List[Tuple[int, int]] = []
        for dy in range(max(0, y_min), min(img.height, y_max)):
            for dx in range(max(0, x_min), min(img.width, x_max)):
                r, g, b = img.get_rgb_ds(dx, dy)
                if r >= 165 and r - max(g, b) >= 58 and g < 120:
                    sx, sy = dx * ds, dy * ds
                    u, v = profile.screen_to_island(sx, sy)
                    if profile.superellipse_norm(u, v) <= profile.island_radius:
                        red_pts.append((dx, dy))

        if len(red_pts) < 8:
            return None
        cx = (sum(p[0] for p in red_pts) / len(red_pts)) * ds
        cy = (sum(p[1] for p in red_pts) / len(red_pts)) * ds
        u, v = profile.screen_to_island(cx, cy)
        return (round(u, 4), round(v, 4))

    @classmethod
    def detect_drawer_slots(
        cls,
        img: PurePngImage,
        profile: fgs.IslandProfile,
        num_cols: int = 5,
        num_rows: int = 1,
    ) -> List[DetectedDrawerSlot]:
        """
        Scans the open bottom inventory drawer strip (y >= bottom_drawer_y) across
        `num_rows x num_cols` card cells (supporting both 5-column strips and 12-slot
        6x2/4x3 inventory grids) and returns occupied item slots.
        """
        ds = img.downsample
        drawer_top = int(profile.bottom_drawer_y)
        drawer_h = max(120, profile.height - drawer_top)
        rows = max(1, num_rows)
        band_y1 = int((drawer_top + drawer_h * (0.08 if rows > 1 else 0.18)) / ds)
        band_y2 = int(min(profile.height * 0.888, drawer_top + drawer_h * (0.80 if rows > 1 else 0.72)) / ds)
        tray_x1 = int((profile.width * 0.08) / ds)
        tray_x2 = int((profile.width * 0.92) / ds)
        cell_w = max(4, (tray_x2 - tray_x1) // num_cols)
        cell_h = max(4, (band_y2 - band_y1) // rows)

        slots: List[DetectedDrawerSlot] = []
        for r_idx in range(rows):
            ry1 = max(0, band_y1 + r_idx * cell_h + (max(1, cell_h // 10) if rows > 1 else 0))
            ry2 = min(img.height, band_y1 + (r_idx + 1) * cell_h - (max(1, cell_h // 10) if rows > 1 else 0))
            for idx in range(num_cols):
                cx1 = tray_x1 + idx * cell_w + max(1, cell_w // 8)
                cx2 = tray_x1 + (idx + 1) * cell_w - max(1, cell_w // 8)
                cy1 = ry1
                cy2 = ry2
                if cx2 <= cx1 or cy2 <= cy1:
                    continue

                # Sample border pixels of this card cell to estimate card background RGB
                border_r: List[int] = []
                border_g: List[int] = []
                border_b: List[int] = []
                for x in range(cx1, cx2):
                    for y in (cy1, cy2 - 1):
                        r, g, b = img.get_rgb_ds(x, y)
                        border_r.append(r)
                        border_g.append(g)
                        border_b.append(b)
                border_r.sort()
                border_g.sort()
                border_b.sort()
                mid = len(border_r) // 2
                bg_r, bg_g, bg_b = border_r[mid], border_g[mid], border_b[mid]

                fg_r = fg_g = fg_b = 0.0
                fg_cnt = 0
                total = 0
                dist_sum = 0.0
                for y in range(cy1 + 1, cy2 - 1):
                    for x in range(cx1 + 1, cx2 - 1):
                        r, g, b = img.get_rgb_ds(x, y)
                        d = math.sqrt((r - bg_r) ** 2 + (g - bg_g) ** 2 + (b - bg_b) ** 2)
                        dist_sum += d
                        total += 1
                        if d > 38.0:
                            fg_cnt += 1
                            fg_r += r
                            fg_g += g
                            fg_b += b

                if total == 0:
                    continue
                fg_ratio = fg_cnt / total
                mean_dist = dist_sum / total
                if fg_ratio >= 0.09 and mean_dist >= 12.0:
                    col_fam = classify_rgb_family(fg_r / max(1, fg_cnt), fg_g / max(1, fg_cnt), fg_b / max(1, fg_cnt))
                    sx = ((cx1 + cx2) * 0.5) * ds
                    sy = ((cy1 + cy2) * 0.5) * ds
                    slots.append(
                        DetectedDrawerSlot(
                            slot_idx=r_idx * num_cols + idx,
                            screen_x=round(sx, 1),
                            screen_y=round(sy, 1),
                            color_family=col_fam,
                            confidence=round(min(1.0, fg_ratio * 2.5), 2),
                        )
                    )
        return slots

    @classmethod
    def detect_placed_island_blobs(
        cls,
        img: PurePngImage,
        profile: fgs.IslandProfile,
        max_items: int = 250,
    ) -> List[DetectedIslandItem]:
        """
        Segments already-placed ornamentals on Froggy's island by estimating the island's
        median ground RGB color (works for Day green, Night blue, Rain teal, Snow white)
        and extracting 4-connected salient foreground blobs outside Mushroom House & Stash.
        """
        ds = img.downsample
        # Bounding box in downsampled coords covering the island above bottom drawer
        x1 = max(0, int((profile.cx - profile.sx * 1.42) / ds))
        x2 = min(img.width, int((profile.cx + profile.sx * 1.42) / ds))
        y1 = max(0, int((profile.cy - profile.sy * 1.42) / ds))
        y2 = min(img.height, int(min(profile.bottom_drawer_y - 8, profile.cy + profile.sy * 1.42) / ds))

        # 1. Estimate median island turf/ground color
        rs: List[int] = []
        gs: List[int] = []
        bs: List[int] = []
        valid_mask: Dict[Tuple[int, int], Tuple[int, int, int]] = {}

        for dy in range(y1, y2):
            sy = dy * ds
            for dx in range(x1, x2):
                sx = dx * ds
                u, v = profile.screen_to_island(sx, sy)
                if not profile.is_valid_spot(u, v, r=0.02, margin=0.01):
                    continue
                rgb = img.get_rgb_ds(dx, dy)
                valid_mask[(dx, dy)] = rgb
                if (dx + dy) % 2 == 0:
                    rs.append(rgb[0])
                    gs.append(rgb[1])
                    bs.append(rgb[2])

        if len(rs) < 20:
            return []
        rs.sort()
        gs.sort()
        bs.sort()
        mid = len(rs) // 2
        gr, gg, gb = rs[mid], gs[mid], bs[mid]

        # 2. Threshold salient non-ground ornamental pixels (squared-distance avoids sqrt per pixel)
        fg_set = set()
        thresh_sq = 52 * 52
        for pt, (r, g, b) in valid_mask.items():
            dr = r - gr
            dg = g - gg
            db = b - gb
            if dr * dr + dg * dg + db * db > thresh_sq:
                fg_set.add(pt)

        # 3. 4-connected BFS blob clustering
        visited = set()
        blobs: List[DetectedIslandItem] = []
        for seed_pt in fg_set:
            if seed_pt in visited:
                continue
            q = deque([seed_pt])
            visited.add(seed_pt)
            comp: List[Tuple[int, int]] = []
            while q:
                cx, cy = q.popleft()
                comp.append((cx, cy))
                for nx, ny in ((cx + 1, cy), (cx - 1, cy), (cx, cy + 1), (cx, cy - 1)):
                    if (nx, ny) in fg_set and (nx, ny) not in visited:
                        visited.add((nx, ny))
                        q.append((nx, ny))

            if len(comp) < 4:
                continue
            mean_x = (sum(p[0] for p in comp) / len(comp)) * ds
            mean_y = (sum(p[1] for p in comp) / len(comp)) * ds
            u, v = profile.screen_to_island(mean_x, mean_y)
            avg_r = sum(valid_mask[p][0] for p in comp) / len(comp)
            avg_g = sum(valid_mask[p][1] for p in comp) / len(comp)
            avg_b = sum(valid_mask[p][2] for p in comp) / len(comp)
            col_fam = classify_rgb_family(avg_r, avg_g, avg_b)
            # Resolution-normalized footprint radius from island-scaled blob pixel area
            orig_area_px = float(len(comp) * ds * ds)
            island_unit_px_area = max(12000.0, 2.0 * profile.sx * profile.sy)
            raw_uv_r = math.sqrt(orig_area_px / (math.pi * island_unit_px_area))
            est_rad = max(0.044, min(0.078, 0.030 + raw_uv_r * 0.65))
            blobs.append(
                DetectedIslandItem(
                    screen_x=round(mean_x, 1),
                    screen_y=round(mean_y, 1),
                    u=round(u, 4),
                    v=round(v, 4),
                    color_family=col_fam,
                    footprint_radius=round(est_rad, 3),
                    pixel_area=len(comp),
                )
            )

        blobs.sort(key=lambda b: -b.pixel_area)
        return blobs[:max_items]

    @classmethod
    def detect_currency_and_sparkles(
        cls,
        img_a: PurePngImage,
        img_b: Optional[PurePngImage],
        profile: fgs.IslandProfile,
        max_targets: int = 18,
    ) -> List[DetectedHarvestTarget]:
        """Detects twinkling magic ground sparkles & Sun/Moon/Waterdrop/Snowflake currency icons."""
        ds = img_a.downsample
        has_b = img_b is not None and img_b.width == img_a.width and img_b.height == img_a.height
        x1 = max(1, int((profile.width * 0.06) / ds))
        x2 = min(img_a.width - 1, int((profile.width * 0.94) / ds))
        y1 = max(1, int((profile.top_header_y + 20) / ds))
        y2 = min(img_a.height - 1, int(min(profile.bottom_drawer_y - 12, profile.height * 0.86) / ds))

        rs: List[int] = []
        gs: List[int] = []
        bs: List[int] = []
        for dy in range(y1, y2, 2):
            sy = dy * ds
            for dx in range(x1, x2, 2):
                u, v = profile.screen_to_island(dx * ds, sy)
                if profile.superellipse_norm(u, v) <= profile.island_radius * 0.85:
                    r, g, b = img_a.get_rgb_ds(dx, dy)
                    rs.append(r)
                    gs.append(g)
                    bs.append(b)
        if rs:
            rs.sort()
            gs.sort()
            bs.sort()
            tr, tg, tb = rs[len(rs) // 2], gs[len(gs) // 2], bs[len(bs) // 2]
        else:
            tr, tg, tb = 80, 150, 84
        turf_luma = 0.299 * tr + 0.587 * tg + 0.114 * tb

        cand_pts: Dict[Tuple[int, int], Tuple[bool, float]] = {}
        for dy in range(y1, y2):
            sy = dy * ds
            for dx in range(x1, x2):
                u, v = profile.screen_to_island(dx * ds, sy)
                if profile.superellipse_norm(u, v) > profile.island_radius * 0.98:
                    continue
                if profile.stash_clearance(u, v, r=0.02) < 0.0:
                    continue
                if profile.house_clearance(u, v, r=-0.05) < 0.0:
                    continue
                r_a, g_a, b_a = img_a.get_rgb_ds(dx, dy)
                l_a = 0.299 * r_a + 0.587 * g_a + 0.114 * b_a
                d_turf_a = math.sqrt((r_a - tr) ** 2 + (g_a - tg) ** 2 + (b_a - tb) ** 2)
                tok_a = classify_currency_token_rgb(r_a, g_a, b_a, turf_luma)
                if has_b and img_b is not None:
                    r_b, g_b, b_b = img_b.get_rgb_ds(dx, dy)
                    l_b = 0.299 * r_b + 0.587 * g_b + 0.114 * b_b
                    td = math.sqrt((r_a - r_b) ** 2 + (g_a - g_b) ** 2 + (b_a - b_b) ** 2)
                    max_l = max(l_a, l_b)
                    max_ch = max(r_a, g_a, b_a, r_b, g_b, b_b)
                    is_tw = td >= 20.0 and max_l >= max(150.0, turf_luma + 30.0) and max_ch >= 180
                    tok_b = classify_currency_token_rgb(r_b, g_b, b_b, turf_luma)
                    d_turf_b = math.sqrt((r_b - tr) ** 2 + (g_b - tg) ** 2 + (b_b - tb) ** 2)
                    is_tok = (tok_a is not None and d_turf_a >= 40.0) or (tok_b is not None and d_turf_b >= 40.0)
                    if is_tw or is_tok:
                        cand_pts[(dx, dy)] = (is_tw, td)
                elif tok_a is not None and d_turf_a >= 42.0:
                    cand_pts[(dx, dy)] = (False, 0.0)

        visited: set[Tuple[int, int]] = set()
        ds_area = ds * ds
        max_area = (profile.width * 0.08) ** 2
        raw_hits: List[DetectedHarvestTarget] = []
        for seed in cand_pts:
            if seed in visited:
                continue
            visited.add(seed)
            q: deque[Tuple[int, int]] = deque([seed])
            comp: List[Tuple[int, int]] = []
            tw_cnt = 0
            both_tok_cnt = 0
            max_td = 0.0
            sum_td = 0.0
            max_luma = 0.0
            votes: Dict[str, int] = {}
            sum_r = sum_g = sum_b = 0.0
            while q:
                cx, cy = q.popleft()
                comp.append((cx, cy))
                is_tw, td = cand_pts[(cx, cy)]
                if is_tw:
                    tw_cnt += 1
                max_td = max(max_td, td)
                sum_td += td
                ra, ga, ba = img_a.get_rgb_ds(cx, cy)
                la = 0.299 * ra + 0.587 * ga + 0.114 * ba
                ru, gu, bu = ra, ga, ba
                tok_in_a = classify_currency_token_rgb(ra, ga, ba, turf_luma) is not None
                if has_b and img_b is not None:
                    rb, gb, bb = img_b.get_rgb_ds(cx, cy)
                    lb = 0.299 * rb + 0.587 * gb + 0.114 * bb
                    max_luma = max(max_luma, la, lb)
                    if lb > la:
                        ru, gu, bu = rb, gb, bb
                    if tok_in_a and classify_currency_token_rgb(rb, gb, bb, turf_luma) is not None:
                        both_tok_cnt += 1
                else:
                    max_luma = max(max_luma, la)
                    if tok_in_a:
                        both_tok_cnt += 1
                sum_r += ru
                sum_g += gu
                sum_b += bu
                tk = classify_currency_token_rgb(ru, gu, bu, turf_luma)
                if tk:
                    votes[tk] = votes.get(tk, 0) + 1
                for ox in (-1, 0, 1):
                    for oy in (-1, 0, 1):
                        if ox == 0 and oy == 0:
                            continue
                        nb = (cx + ox, cy + oy)
                        if nb in cand_pts and nb not in visited:
                            visited.add(nb)
                            q.append(nb)

            orig_area = len(comp) * ds_area
            if orig_area < 24 or orig_area > max_area:
                continue
            xs = [p[0] for p in comp]
            ys = [p[1] for p in comp]
            span_w = (max(xs) - min(xs) + 1) * ds
            span_h = (max(ys) - min(ys) + 1) * ds
            if span_w > profile.width * 0.082 or span_h > profile.width * 0.085:
                continue
            fill = orig_area / max(1.0, span_w * span_h)
            mean_td = sum_td / len(comp)
            tok_kind = max(votes.items(), key=lambda kv: kv[1])[0] if votes else classify_currency_token_rgb(
                sum_r / len(comp), sum_g / len(comp), sum_b / len(comp), turf_luma
            )
            if has_b and not (tw_cnt >= 2 or max_td >= 20.0 or mean_td >= 8.0 or (tok_kind and max_luma >= 235.0 and fill >= 0.42)):
                continue
            both_tok_frac = both_tok_cnt / len(comp)
            if tok_kind and both_tok_frac >= 0.35 and fill >= 0.34:
                kind = tok_kind
            elif has_b and (tw_cnt >= 2 or max_td >= 22.0):
                kind = "sparkle"
            else:
                kind = tok_kind or "sparkle"
            sx = (sum(xs) / len(comp)) * ds
            sy = (sum(ys) / len(comp)) * ds
            u, v = profile.screen_to_island(sx, sy)
            raw_hits.append(DetectedHarvestTarget(round(sx, 1), round(sy, 1), round(u, 4), round(v, 4), kind, 0.9, orig_area))

        raw_hits.sort(key=lambda h: (0 if h.kind == "sparkle" else 1, -h.pixel_area))
        kept: List[DetectedHarvestTarget] = []
        min_sep = max(20.0, profile.width * 0.036)
        for h in raw_hits:
            if all(math.hypot(h.screen_x - ex.screen_x, h.screen_y - ex.screen_y) >= min_sep for ex in kept):
                kept.append(h)
                if len(kept) >= max_targets:
                    break
        return kept

    @classmethod
    def detect_spawned_currency(
        cls,
        pre_img: PurePngImage,
        post_img: PurePngImage,
        profile: fgs.IslandProfile,
        max_targets: int = 18,
    ) -> List[DetectedHarvestTarget]:
        """Detects newly spawned currency icons appearing after tapping magic sparkling ground spots."""
        ds = post_img.downsample
        x1 = max(1, int((profile.width * 0.06) / ds))
        x2 = min(post_img.width - 1, int((profile.width * 0.94) / ds))
        y1 = max(1, int((profile.top_header_y + 20) / ds))
        y2 = min(post_img.height - 1, int(min(profile.bottom_drawer_y - 12, profile.height * 0.86) / ds))

        rs: List[int] = []
        gs: List[int] = []
        bs: List[int] = []
        for dy in range(y1, y2, 2):
            for dx in range(x1, x2, 2):
                u, v = profile.screen_to_island(dx * ds, dy * ds)
                if profile.superellipse_norm(u, v) <= profile.island_radius * 0.85:
                    r, g, b = post_img.get_rgb_ds(dx, dy)
                    rs.append(r)
                    gs.append(g)
                    bs.append(b)
        tr, tg, tb = (sorted(rs)[len(rs) // 2], sorted(gs)[len(gs) // 2], sorted(bs)[len(bs) // 2]) if rs else (80, 150, 84)
        turf_luma = 0.299 * tr + 0.587 * tg + 0.114 * tb

        pts: set[Tuple[int, int]] = set()
        for dy in range(y1, y2):
            for dx in range(x1, x2):
                u, v = profile.screen_to_island(dx * ds, dy * ds)
                if profile.superellipse_norm(u, v) > profile.island_radius * 0.98 or profile.stash_clearance(u, v, r=0.02) < 0.0:
                    continue
                r0, g0, b0 = pre_img.get_rgb_ds(dx, dy)
                r1, g1, b1 = post_img.get_rgb_ds(dx, dy)
                if (r0 - r1) ** 2 + (g0 - g1) ** 2 + (b0 - b1) ** 2 >= 30 * 30 and (r1 - tr) ** 2 + (g1 - tg) ** 2 + (b1 - tb) ** 2 >= 38 * 38:
                    pts.add((dx, dy))

        visited: set[Tuple[int, int]] = set()
        ds_area = ds * ds
        hits: List[DetectedHarvestTarget] = []
        for seed in pts:
            if seed in visited:
                continue
            visited.add(seed)
            q: deque[Tuple[int, int]] = deque([seed])
            comp: List[Tuple[int, int]] = []
            votes: Dict[str, int] = {}
            while q:
                cx, cy = q.popleft()
                comp.append((cx, cy))
                r1, g1, b1 = post_img.get_rgb_ds(cx, cy)
                tk = classify_currency_token_rgb(r1, g1, b1, turf_luma)
                if tk:
                    votes[tk] = votes.get(tk, 0) + 1
                for ox in (-1, 0, 1):
                    for oy in (-1, 0, 1):
                        nb = (cx + ox, cy + oy)
                        if nb in pts and nb not in visited:
                            visited.add(nb)
                            q.append(nb)
            orig_area = len(comp) * ds_area
            if orig_area < 24 or orig_area > (profile.width * 0.085) ** 2:
                continue
            sx = (sum(p[0] for p in comp) / len(comp)) * ds
            sy = (sum(p[1] for p in comp) / len(comp)) * ds
            u, v = profile.screen_to_island(sx, sy)
            kind = max(votes.items(), key=lambda kv: kv[1])[0] if votes else "sun"
            hits.append(DetectedHarvestTarget(round(sx, 1), round(sy, 1), round(u, 4), round(v, 4), kind, 0.95, orig_area))
        return hits[:max_targets]


# ---------------------------------------------------------------------------
# End-to-End Live Autopilot Orchestrator
# ---------------------------------------------------------------------------


def _synthetic_catalog_item_from_vision(
    idx: int, color_family: str, footprint_radius: float, is_placed: bool
) -> fgs.CatalogItem:
    return fgs.CatalogItem(
        id=f"owned_{'island' if is_placed else 'drawer'}_{idx}",
        name=f"Owned {color_family.title()} Ornamental #{idx}",
        aliases=[],
        category="day_flora" if is_placed else "statue",
        weather_pool="day",
        token_cost=3,
        footprint_radius=footprint_radius,
        height_tier=2 if footprint_radius >= 0.08 else 1,
        color_family=color_family,
        is_living_flora=True,  # Conservatively protect every owned item from seed reversion
        glyph=f"O{idx % 10}",
    )


def auto_open_froggys_world(adb: AdbController, settle_sec: float = 3.0) -> Tuple[bool, str]:
    """
    Launches Google Weather search on the Pixel and taps Froggy's World's Play icon.
    Returns (launched_ok, detail_message).
    """
    w, h = adb.get_screen_size()
    print(f"Launching Google Weather search on Pixel ({w}x{h})...")
    adb.launch_google_weather()
    if settle_sec > 0:
        time.sleep(settle_sec)

    for attempt in range(2):
        xml_txt = adb.uiautomator_xml()
        png_bytes = adb.screencap_png()
        img = decode_png_rgba(png_bytes, downsample=4) if png_bytes.startswith(b"\x89PNG") else None
        hit = FroggyVisionScanner.find_weather_play_button(xml_txt, img, width=w, height=h)
        if hit is not None:
            px, py, src = hit
            print(f"Found Froggy's World Play icon ({src}) at ({px:.0f},{py:.0f}) -> tapping...")
            adb.tap(px, py)
            if settle_sec > 0:
                time.sleep(settle_sec + 1.0)
            return (True, f"Tapped Play button via {src} at ({px:.0f},{py:.0f})")
        if attempt == 0:
            # An AI overview or search header may sit above the Weather card; scroll gently down once
            print("Play icon not yet visible; scrolling past search header...")
            adb.swipe(w * 0.5, h * 0.68, w * 0.5, h * 0.34, duration_ms=360)
            if settle_sec > 0:
                time.sleep(max(1.0, settle_sec * 0.5))

    return (
        False,
        "Could not auto-detect the Weather card Play icon (Google Search layout may vary). "
        "Open Froggy's World manually and rerun with '--skip-launch'.",
    )


def run_autopilot(
    adb: AdbController,
    catalog: fgs.Catalog,
    pattern: str = "concentric",
    mode: str = "auto",
    count: Optional[int] = None,
    items_spec: Optional[str] = None,
    symmetry: int = 6,
    plane: str = "island",
    drawer_pages: int = 3,
    countdown: int = 3,
    skip_launch: bool = False,
    dry_run: bool = False,
    step_confirm: bool = False,
    settle_sec: float = 2.5,
) -> Dict[str, Any]:
    """
    Full live on-device automation loop:
      1. Connects to Pixel via local ADB & detects true screen resolution.
      2. Launches Google Weather -> Froggy's World (unless --skip-launch).
      3. Taps bottom-left box/grid icon to open yellow placement grid & owned drawer.
      4. Captures live screenshot, auto-calibrates Mushroom House, detects already-placed
         island ornamentals and owned items in the bottom inventory drawer.
      5. Solves geometric pattern + seed-safe Hungarian drag choreography + Stash detours.
      6. Executes live hold-dwell-glide drags with foreground emergency-stop checks
         (and scrolls through drawer pages to place additional owned drawer items!).
    """
    if mode not in ("sweep", "auto", "harvest", "drawer", "island"):
        raise ValueError("mode must be 'sweep', 'auto', 'harvest', 'drawer', or 'island'")

    serial = adb.ensure_connected()
    w, h = adb.get_screen_size()
    profile = fgs.build_device_profile(resolution=f"{w}x{h}")

    launch_note = "Skipped launch (--skip-launch)."
    if not skip_launch:
        ok, launch_note = auto_open_froggys_world(adb, settle_sec=settle_sec)
        print(launch_note)
        if not ok and not dry_run:
            # Give user brief countdown in case they already tapped Play themselves
            if countdown > 0:
                print(f"Waiting {countdown}s for Froggy's World to appear...")
                time.sleep(countdown)
    elif countdown > 0:
        print(f"Switch to Froggy's World on your Pixel! Starting in {countdown}s...")
        time.sleep(countdown)

    adb.assert_froggy_foreground()

    # Open bottom-left placement grid / owned inventory drawer
    xml_before = adb.uiautomator_xml()
    grid_x, grid_y = FroggyVisionScanner.find_placement_grid_button(xml_before, w, h)
    print(f"Opening placement grid & owned drawer at ({grid_x:.0f},{grid_y:.0f})...")
    adb.tap(grid_x, grid_y)
    if settle_sec > 0:
        time.sleep(min(1.5, settle_sec * 0.6))

    # Capture live frame of open placement grid + bottom drawer
    t_vision_start = time.perf_counter()
    png_bytes = adb.screencap_png()
    img = decode_png_rgba(png_bytes, downsample=4)

    # Auto-calibrate Mushroom House if clearly visible
    house_uv = FroggyVisionScanner.detect_mushroom_house(img, profile)
    if house_uv is not None:
        profile.house = fgs.CircleObstacle(u=house_uv[0], v=house_uv[1], r=profile.house.r)
        print(f"Auto-calibrated Mushroom House at island ({house_uv[0]:.2f}, {house_uv[1]:.2f})")

    harvested_targets: List[DetectedHarvestTarget] = []
    if mode in ("sweep", "harvest"):
        # Optional quick currency/sparkle sweep before organizing
        harvested_targets = FroggyVisionScanner.detect_currency_and_sparkles(img, None, profile)
        if harvested_targets and not dry_run:
            for tgt in harvested_targets:
                adb.assert_froggy_foreground()
                adb.tap(tgt.screen_x, tgt.screen_y)
                time.sleep(0.22)
        if mode == "harvest":
            vision_ms = (time.perf_counter() - t_vision_start) * 1000.0
            return {
                "serial": serial,
                "dry_run": dry_run,
                "launch_note": launch_note,
                "detected_island": 0,
                "detected_drawer": 0,
                "harvest_targets": len(harvested_targets),
                "executed_moves": 0 if dry_run else len(harvested_targets),
                "aborted": False,
                "telemetry": {"vision_ms": round(vision_ms, 2), "solve_ms": 0.0},
                "plan": None,
            }

    detected_island = FroggyVisionScanner.detect_placed_island_blobs(img, profile) if mode in ("sweep", "auto", "island") else []
    detected_drawer = FroggyVisionScanner.detect_drawer_slots(img, profile) if mode in ("sweep", "auto", "drawer") else []
    vision_ms = (time.perf_counter() - t_vision_start) * 1000.0
    print(
        f"Live vision scan ({vision_ms:.0f}ms): {len(detected_island)} placed island item(s), "
        f"{len(detected_drawer)} owned drawer slot(s) visible on page 1."
    )

    # Build the owned-items list to arrange
    placed_items: List[fgs.PlacedItem] = []
    drawer_slot_coords: Dict[str, Tuple[float, float]] = {}

    if items_spec:
        hint_pairs = fgs.parse_items_spec(items_spec, catalog)
        hint_flat = [it for it, qty in hint_pairs for _ in range(qty)]
    else:
        hint_flat = []

    if mode in ("sweep", "auto", "island"):
        for idx, blob in enumerate(detected_island, start=1):
            cat_it = (
                hint_flat.pop(0)
                if hint_flat
                else _synthetic_catalog_item_from_vision(idx, blob.color_family, blob.footprint_radius, True)
            )
            placed_items.append(
                fgs.PlacedItem(uid=f"island_{idx}", item=cat_it, placed=True, u=blob.u, v=blob.v)
            )

    if mode in ("sweep", "auto", "drawer"):
        # First include all detected visible drawer slots on page 1
        desired_drawer = 0
        if count is not None:
            desired_drawer = max(0, count - len(placed_items))
        elif hint_flat:
            desired_drawer = len(hint_flat)
        else:
            desired_drawer = len(detected_drawer)

        for idx in range(desired_drawer):
            cat_it = (
                hint_flat.pop(0)
                if hint_flat
                else (
                    _synthetic_catalog_item_from_vision(
                        idx + 1,
                        detected_drawer[idx].color_family if idx < len(detected_drawer) else "emerald",
                        0.065,
                        False,
                    )
                )
            )
            uid = f"drawer_{idx + 1}"
            placed_items.append(fgs.PlacedItem(uid=uid, item=cat_it, placed=False))
            if idx < len(detected_drawer):
                drawer_slot_coords[uid] = (detected_drawer[idx].screen_x, detected_drawer[idx].screen_y)

    if not placed_items:
        raise RuntimeError(
            "No placed island ornamentals or owned drawer items were detected in the screenshot.\n"
            "Make sure Froggy's World is open with items owned, or pass --count N (e.g. --count 12 --mode drawer)."
        )

    plan_result = fgs.optimize_layout(
        placed_items=placed_items,
        pattern=pattern,
        profile=profile,
        symmetry=symmetry,
        plane=plane,
    )

    m = plan_result["metrics"]
    print(
        f"Solved {pattern} layout for {m['total_items']} owned items: "
        f"{m['active_moves']} moves, {m['cycles_broken']} cycles broken, "
        f"{m['stash_detours']} Stash detours, 0 seeds reverted."
    )

    if dry_run:
        return {
            "serial": serial,
            "dry_run": True,
            "launch_note": launch_note,
            "detected_island": len(detected_island),
            "detected_drawer": len(detected_drawer),
            "harvest_targets": len(harvested_targets),
            "executed_moves": 0,
            "aborted": False,
            "telemetry": {
                "vision_ms": round(vision_ms, 2),
                "solve_ms": plan_result["metrics"]["telemetry"]["total_solve_ms"],
            },
            "plan": plan_result,
        }

    executed = 0
    aborted = False
    abort_reason = ""
    drawer_page_idx = 0
    current_drawer_slots = list(detected_drawer)
    panned_north = False
    pan_shift_y = h * 0.16

    for mv in plan_result["moves"]:
        try:
            adb.assert_froggy_foreground()
        except AdbSafetyAbort as exc:
            aborted = True
            abort_reason = str(exc)
            print(f"\n[!] {abort_reason}")
            break

        if step_confirm:
            ans = fgs.clean_input(f"Execute Move #{mv['step']} [{mv['action']}] {mv['item_name']}? [y/N/q]: ").lower()
            if ans == "q":
                aborted = True
                abort_reason = "User quit step confirmation."
                break
            if ans != "y":
                continue

        # Handle southern bottom-drawer overlap by gently panning camera north first
        need_pan = bool(mv.get("pan_camera_north_first"))
        if need_pan and not panned_north:
            adb.swipe(w * 0.5, h * 0.60, w * 0.5, h * 0.60 - pan_shift_y, duration_ms=380)
            panned_north = True
            time.sleep(0.25)
        elif not need_pan and panned_north:
            adb.swipe(w * 0.5, h * 0.44, w * 0.5, h * 0.44 + pan_shift_y, duration_ms=380)
            panned_north = False
            time.sleep(0.25)

        y_adj = -pan_shift_y if panned_north else 0.0

        if mv["action"] == "PLACE_FROM_INVENTORY":
            # Pull next occupied card from the bottom owned-items drawer
            if not current_drawer_slots and drawer_page_idx + 1 < drawer_pages:
                # Swipe drawer right-to-left to reveal next page of owned items
                drawer_y = profile.bottom_drawer_y + (h - profile.bottom_drawer_y) * 0.45
                adb.swipe(w * 0.84, drawer_y, w * 0.18, drawer_y, duration_ms=380)
                drawer_page_idx += 1
                time.sleep(0.45)
                next_img = decode_png_rgba(adb.screencap_png(), downsample=4)
                current_drawer_slots = FroggyVisionScanner.detect_drawer_slots(next_img, profile)

            if current_drawer_slots:
                card = current_drawer_slots.pop(0)
                start_px = (card.screen_x, card.screen_y)
            elif mv["uid"] in drawer_slot_coords:
                start_px = drawer_slot_coords[mv["uid"]]
            else:
                # Fallback to first left drawer card position
                start_px = (w * 0.20, profile.bottom_drawer_y + (h - profile.bottom_drawer_y) * 0.45)

            tx, ty = mv["waypoints_screen"][-1]
            # Route via safe vertical pull out of drawer -> target slot
            pull_mid = (start_px[0], min(start_px[1] - 180.0, profile.bottom_drawer_y - 120.0))
            adb.hold_and_glide([start_px, pull_mid, (tx, ty + y_adj)], dwell_ms=220, step_ms=32)
            executed += 1
        else:
            # In-place island-to-island drag (DIRECT, STAGE, or UNSTAGE)
            wps = [(pt[0], pt[1] + y_adj) for pt in mv["waypoints_screen"]]
            adb.hold_and_glide(wps, dwell_ms=220, step_ms=35)
            executed += 1

        time.sleep(0.32)

    if panned_north and not aborted:
        adb.swipe(w * 0.5, h * 0.44, w * 0.5, h * 0.44 + pan_shift_y, duration_ms=380)

    return {
        "serial": serial,
        "dry_run": False,
        "launch_note": launch_note,
        "detected_island": len(detected_island),
        "detected_drawer": len(detected_drawer),
        "harvest_targets": len(harvested_targets),
        "executed_moves": executed,
        "aborted": aborted,
        "abort_reason": abort_reason,
        "telemetry": {
            "vision_ms": round(vision_ms, 2),
            "solve_ms": plan_result["metrics"]["telemetry"]["total_solve_ms"],
        },
        "plan": plan_result,
    }
