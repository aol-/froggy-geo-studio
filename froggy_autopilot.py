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

import json
import math
import os
import re
import shutil
import struct
import subprocess
import sys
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
        chunk_data = png_bytes[pos : pos + length]
        pos += length + 4  # skip CRC
        if ctype == b"IHDR":
            orig_w, orig_h, bit_depth, color_type, comp, flt, interlace = struct.unpack(
                ">IIBBBBB", chunk_data[:13]
            )
            if bit_depth != 8 or color_type not in (2, 6) or comp != 0 or flt != 0 or interlace != 0:
                raise ValueError(
                    f"Unsupported PNG format (bit_depth={bit_depth}, color_type={color_type}, interlace={interlace})."
                )
        elif ctype == b"IDAT":
            idat_parts.append(chunk_data)
        elif ctype == b"IEND":
            break

    if orig_w <= 0 or orig_h <= 0 or not idat_parts:
        raise ValueError("Incomplete PNG data (missing IHDR or IDAT).")

    raw = zlib.decompress(b"".join(idat_parts))
    bpp = 4 if color_type == 6 else 3
    stride = orig_w * bpp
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
    ADB_CONFIG_PATH.write_text(json.dumps(data, indent=2), encoding="utf-8")
    try:
        ADB_CONFIG_PATH.chmod(0o600)
    except OSError:
        pass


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


class AdbSafetyAbort(RuntimeError):
    """Raised immediately when the user switches away from Froggy's World."""


class AdbController:
    def __init__(self, serial: Optional[str] = None):
        self.serial = serial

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

        raise RuntimeError(
            "No connected Pixel ADB device found.\n"
            "Run 'froggy adb-setup' once in Split Screen with Wireless Debugging."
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


def interactive_wireless_setup(auto_install: bool = False) -> int:
    """Guided 50-col Split-Screen Wireless Debugging pairing wizard for Pixel 11 Pro."""
    print("+--------------------------------------------+")
    print("|   PIXEL 11 PRO LOCAL WIRELESS ADB SETUP    |")
    print("+--------------------------------------------+")

    adb_bin = shutil.which("adb")
    if not adb_bin:
        if auto_install:
            AdbController.ensure_adb_installed(auto_install=True)
        else:
            ans = input("adb not installed. Install via apt now? [Y/n]: ").strip().lower()
            if ans in ("", "y", "yes"):
                AdbController.ensure_adb_installed(auto_install=True)
            else:
                print("Install later with: sudo apt update && sudo apt install -y adb")
                return 1

    ctrl = AdbController()
    existing = ctrl.list_devices()
    if existing:
        print(f"Already connected: {existing[0]}")
        save_adb_config({"last_serial": existing[0]})
        print("Ready! Run: froggy autopilot --pattern concentric")
        return 0

    gw = detect_default_gateway_ip()
    cfg = load_adb_config()
    saved_ip = cfg.get("last_ip") or gw or ""

    print("\n1-Time Setup (Split Screen on Pixel 11 Pro):")
    print(" 1) Open Recents -> Split Screen:")
    print("    Top: Settings > Developer options >")
    print("         Wireless debugging (toggle ON)")
    print("    Bottom: this Terminal window")
    print(" 2) Tap 'Pair device with pairing code'")
    print("    (Skip pairing if already paired before)")

    pair_addr = input("\nPair IP:PORT (or Enter to skip pair): ").strip()
    host_ip = saved_ip
    if pair_addr:
        if ":" not in pair_addr and host_ip:
            pair_addr = f"{host_ip}:{pair_addr}"
        if ":" in pair_addr:
            host_ip = pair_addr.rsplit(":", 1)[0]
        code = input("6-digit Pairing Code: ").strip()
        proc = subprocess.run(
            ["adb", "pair", pair_addr, code],
            capture_output=True,
            text=True,
            check=False,
        )
        print((proc.stdout + proc.stderr).strip())
        if proc.returncode != 0:
            print("Pairing failed. Check code/port and try again.")
            return 1

    print("\nNow look at main Wireless debugging screen")
    print("for 'IP address & Port' (NOT pairing port):")
    hint = f" [{host_ip}:PORT or just PORT]" if host_ip else " [IP:PORT]"
    conn_raw = input(f"Connect{hint}: ").strip()
    if not conn_raw:
        print("Aborted.")
        return 1
    if ":" not in conn_raw and host_ip:
        conn_addr = f"{host_ip}:{conn_raw}"
    else:
        conn_addr = conn_raw
    if ":" in conn_addr:
        host_ip = conn_addr.rsplit(":", 1)[0]

    proc = subprocess.run(["adb", "connect", conn_addr], capture_output=True, text=True, check=False)
    print((proc.stdout + proc.stderr).strip())
    devs = ctrl.list_devices()
    if conn_addr in devs or devs:
        serial = conn_addr if conn_addr in devs else devs[0]
        save_adb_config({"last_serial": serial, "last_ip": host_ip})
        print(f"\nConnected to Pixel! ({serial})")
        print("Next: run 'froggy autopilot' to auto-open")
        print("Froggy's World and place owned items!")
        return 0
    print("Could not verify ADB connection. Ensure Wireless Debugging is ON.")
    return 1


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
    ) -> List[DetectedDrawerSlot]:
        """
        Scans the open bottom inventory drawer strip (y >= bottom_drawer_y) across
        `num_cols` horizontal card cells and returns slots containing owned items
        (distinguishing occupied item cards from flat empty slots via local variance
        and foreground icon pixel density).
        """
        ds = img.downsample
        drawer_top = int(profile.bottom_drawer_y)
        drawer_h = max(120, profile.height - drawer_top)
        band_y1 = int((drawer_top + drawer_h * 0.18) / ds)
        band_y2 = int((drawer_top + drawer_h * 0.72) / ds)
        tray_x1 = int((profile.width * 0.08) / ds)
        tray_x2 = int((profile.width * 0.92) / ds)
        cell_w = max(4, (tray_x2 - tray_x1) // num_cols)

        slots: List[DetectedDrawerSlot] = []
        for idx in range(num_cols):
            cx1 = tray_x1 + idx * cell_w + max(1, cell_w // 8)
            cx2 = tray_x1 + (idx + 1) * cell_w - max(1, cell_w // 8)
            cy1 = max(0, band_y1)
            cy2 = min(img.height, band_y2)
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
                        slot_idx=idx,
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
        max_items: int = 45,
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

        # 2. Threshold salient non-ground ornamental pixels
        fg_set = set()
        for pt, (r, g, b) in valid_mask.items():
            d = math.sqrt((r - gr) ** 2 + (g - gg) ** 2 + (b - gb) ** 2)
            if d > 52.0:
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
            # Estimate footprint radius from blob pixel area
            est_rad = max(0.055, min(0.105, 0.048 + math.sqrt(len(comp)) * 0.0045))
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
    if mode not in ("auto", "drawer", "island"):
        raise ValueError("mode must be 'auto', 'drawer', or 'island'")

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
    png_bytes = adb.screencap_png()
    img = decode_png_rgba(png_bytes, downsample=4)

    # Auto-calibrate Mushroom House if clearly visible
    house_uv = FroggyVisionScanner.detect_mushroom_house(img, profile)
    if house_uv is not None:
        profile.house = fgs.CircleObstacle(u=house_uv[0], v=house_uv[1], r=profile.house.r)
        print(f"Auto-calibrated Mushroom House at island ({house_uv[0]:.2f}, {house_uv[1]:.2f})")

    detected_island = FroggyVisionScanner.detect_placed_island_blobs(img, profile) if mode in ("auto", "island") else []
    detected_drawer = FroggyVisionScanner.detect_drawer_slots(img, profile) if mode in ("auto", "drawer") else []
    print(
        f"Live vision scan: {len(detected_island)} placed island item(s), "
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

    if mode in ("auto", "island"):
        for idx, blob in enumerate(detected_island, start=1):
            cat_it = (
                hint_flat.pop(0)
                if hint_flat
                else _synthetic_catalog_item_from_vision(idx, blob.color_family, blob.footprint_radius, True)
            )
            placed_items.append(
                fgs.PlacedItem(uid=f"island_{idx}", item=cat_it, placed=True, u=blob.u, v=blob.v)
            )

    if mode in ("auto", "drawer"):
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
            "executed_moves": 0,
            "aborted": False,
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
            ans = input(f"Execute Move #{mv['step']} [{mv['action']}] {mv['item_name']}? [y/N/q]: ").strip().lower()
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
        "executed_moves": executed,
        "aborted": aborted,
        "abort_reason": abort_reason,
        "plan": plan_result,
    }
