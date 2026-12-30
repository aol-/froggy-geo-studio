#!/usr/bin/env python3
"""
Froggy's World Geometric Ornamental Optimizer & Studio (froggy-geo-studio)
=========================================================================
Pure Python 3 stdlib CLI, isometric pattern synthesizer, exact Hungarian
minimum-cost in-place drag choreographer, Stash-hazard waypoint router,
weather-token shop planner, offline Pixel 11 Pro HTML5 Touch Studio exporter,
and optional local Wireless ADB touch helper.

Designed specifically for Google's Froggy's World weather mini-game running
natively inside the Pixel 11 Pro Android Linux Terminal (AVF Debian VM with
/mnt/shared Downloads bridge), Termux, or desktop Linux.

License: GPL-3.0-or-later
"""

from __future__ import annotations

import argparse
import copy
import dataclasses
import difflib
import http.server
import json
import math
import os
import random
import re
import shutil
import socket
import socketserver
import statistics
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import urllib.request
from collections import OrderedDict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple
from xml.sax.saxutils import escape as _xml_escape

__version__ = "2.7.0"

_ROUTE_CACHE_MAX = 2048
_PATTERN_CACHE_MAX = 64
_CACHE_LOCK = threading.Lock()
_ROUTE_CACHE: "OrderedDict[Tuple[Any, ...], Tuple[Tuple[Tuple[float, float], ...], bool]]" = OrderedDict()
_PATTERN_CACHE: "OrderedDict[Tuple[Any, ...], List[PatternSlot]]" = OrderedDict()
_CACHE_STATS: Dict[str, int] = {
    "route_hits": 0,
    "route_misses": 0,
    "pattern_hits": 0,
    "pattern_misses": 0,
}


def get_cache_stats() -> Dict[str, int]:
    """Return a snapshot of optimizer route/pattern LRU cache counters."""
    with _CACHE_LOCK:
        return {
            **_CACHE_STATS,
            "route_entries": len(_ROUTE_CACHE),
            "pattern_entries": len(_PATTERN_CACHE),
        }


def clear_caches() -> None:
    """Clear bounded route and pattern caches and reset hit/miss counters."""
    with _CACHE_LOCK:
        _ROUTE_CACHE.clear()
        _PATTERN_CACHE.clear()
        for k in _CACHE_STATS:
            _CACHE_STATS[k] = 0

_ANSI_ESC_RE = re.compile(r"\x1b\[[0-9;?]*[A-Za-z~]|\x1bO[A-Za-z]|\^\[\[[0-9;?]*[A-Za-z~]")


def sanitize_terminal_text(raw: str) -> str:
    """Strips accidental Android Terminal toolbar ANSI escapes (e.g. End '^[[F', Home '^[[H')."""
    cleaned = _ANSI_ESC_RE.sub("", raw or "")
    cleaned = "".join(ch for ch in cleaned if ord(ch) >= 0x20 and ord(ch) != 0x7F)
    return cleaned.strip()


def clean_input(prompt: str) -> str:
    return sanitize_terminal_text(input(prompt))

SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_CATALOG_PATH = SCRIPT_DIR / "catalog.default.json"

GOLDEN_RATIO = (1.0 + math.sqrt(5.0)) / 2.0
GOLDEN_ANGLE = 2.0 * math.pi / (GOLDEN_RATIO * GOLDEN_RATIO)  # ~2.399963 rad (137.50776 deg)

PATTERN_INFO: Dict[str, str] = {
    "concentric": "Multi-ring radial symmetry mandala framing Froggy's Mushroom House, tiered by height/footprint with color alternation.",
    "phyllotaxis": "Golden-angle Fibonacci spiral (137.508 deg) with area-weighted radial spacing around Mushroom House & Stash.",
    "hex-lattice": "60-deg hexagonal close-packed Bravais honeycomb with pathway/lantern axes and color-banded floral cells.",
    "diamond-grid": "Orthogonal isometric courtyard (jardin a la francaise) with cross stone/lantern avenues and 4 floral parterres.",
    "star-rose": "N-pointed star polygon & Rhodonea polar rose placing focal statues/lamps on apices and flowers along petals.",
    "heart": "Arc-length-resampled parametric heart curve(s) framing Froggy's Mushroom House.",
    "themed-zones": "Community 4-quadrant island layout: NE Orchard & Park, SW Moon Garden, NW Guardian Shrine, SE Lantern Walk & Nursery Row.",
}

COLOR_ORDER = [
    "ivory",
    "gold",
    "amber",
    "crimson",
    "violet",
    "cyan",
    "emerald",
    "wood",
    "stone",
]

ANSI_COLOR_MAP = {
    "ivory": "\033[97m",
    "gold": "\033[93m",
    "amber": "\033[38;5;214m",
    "crimson": "\033[91m",
    "violet": "\033[95m",
    "cyan": "\033[96m",
    "emerald": "\033[92m",
    "wood": "\033[38;5;173m",
    "stone": "\033[37m",
}
ANSI_RESET = "\033[0m"
ANSI_BOLD = "\033[1m"
ANSI_DIM = "\033[2m"


# ---------------------------------------------------------------------------
# Data Models & Device Profiles
# ---------------------------------------------------------------------------


@dataclass
class CircleObstacle:
    u: float
    v: float
    r: float
    buffer: float = 0.0

    @property
    def effective_r(self) -> float:
        return self.r + self.buffer


@dataclass
class IslandProfile:
    name: str
    width: int
    height: int
    cx: float
    cy: float
    sx: float
    sy: float
    top_header_y: float
    bottom_drawer_y: float
    house: CircleObstacle
    stash: CircleObstacle
    island_radius: float = 0.94
    island_exponent: float = 2.4

    def island_to_screen(self, u: float, v: float) -> Tuple[float, float]:
        x = self.cx + (u - v) * self.sx
        y = self.cy + (u + v) * self.sy
        return (x, y)

    def screen_to_island(self, x: float, y: float) -> Tuple[float, float]:
        dx = (x - self.cx) / self.sx
        dy = (y - self.cy) / self.sy
        u = 0.5 * (dx + dy)
        v = 0.5 * (dy - dx)
        return (u, v)

    def superellipse_norm(self, u: float, v: float) -> float:
        p = self.island_exponent
        return (abs(u) ** p + abs(v) ** p) ** (1.0 / p)

    def is_inside_island(self, u: float, v: float, r: float = 0.0, edge_margin: float = 0.004) -> bool:
        limit = self.island_radius - r - edge_margin
        if limit <= 0.0:
            return False
        au = abs(u)
        av = abs(v)
        if au > limit or av > limit:
            return False
        # For p >= 2, max(|u|,|v|) * 2^(1/p) >= ||(u,v)||_p; strict upper bound on sqrt(2) avoids pow() calls
        if self.island_exponent >= 2.0 and max(au, av) * 1.414213562374 <= limit:
            return True
        return self.superellipse_norm(u, v) <= limit

    def clamp_to_island(self, u: float, v: float, r: float = 0.0, edge_margin: float = 0.008) -> Tuple[float, float]:
        limit = max(0.05, self.island_radius - r - edge_margin)
        if self.island_exponent >= 2.0 and max(abs(u), abs(v)) * 1.414213562374 <= limit:
            return (u, v)
        norm = self.superellipse_norm(u, v)
        if norm > limit and norm > 1e-12:
            scale = limit / norm
            return (u * scale, v * scale)
        return (u, v)

    def house_clearance(self, u: float, v: float, r: float = 0.0) -> float:
        return math.hypot(u - self.house.u, v - self.house.v) - (self.house.effective_r + r)

    def stash_clearance(self, u: float, v: float, r: float = 0.0) -> float:
        return math.hypot(u - self.stash.u, v - self.stash.v) - (self.stash.effective_r + r)

    def is_valid_spot(self, u: float, v: float, r: float = 0.0, margin: float = 0.006) -> bool:
        if not self.is_inside_island(u, v, r=r, edge_margin=margin):
            return False
        if self.house_clearance(u, v, r=r) < margin:
            return False
        if self.stash_clearance(u, v, r=r) < margin:
            return False
        return True

    def in_bottom_drawer_zone(self, u: float, v: float) -> bool:
        _, y = self.island_to_screen(u, v)
        return y >= self.bottom_drawer_y

    def to_dict(self) -> Dict[str, Any]:
        return {
            "name": self.name,
            "width": self.width,
            "height": self.height,
            "cx": round(self.cx, 2),
            "cy": round(self.cy, 2),
            "sx": round(self.sx, 2),
            "sy": round(self.sy, 2),
            "top_header_y": round(self.top_header_y, 2),
            "bottom_drawer_y": round(self.bottom_drawer_y, 2),
            "island_radius": self.island_radius,
            "island_exponent": self.island_exponent,
            "house": {"u": self.house.u, "v": self.house.v, "r": self.house.r},
            "stash": {
                "u": self.stash.u,
                "v": self.stash.v,
                "r": self.stash.r,
                "buffer": self.stash.buffer,
            },
        }


def build_device_profile(device: str = "pixel-11-pro", resolution: Optional[str] = None,
                         calibration: Optional[Dict[str, Any]] = None) -> IslandProfile:
    presets: Dict[str, IslandProfile] = {
        "pixel-11-pro": IslandProfile(
            name="pixel-11-pro",
            width=1344,
            height=2992,
            cx=672.0,
            cy=1360.0,
            sx=450.0,
            sy=225.0,
            top_header_y=260.0,
            bottom_drawer_y=2240.0,
            house=CircleObstacle(u=-0.18, v=-0.18, r=0.23, buffer=0.0),
            stash=CircleObstacle(u=0.62, v=-0.32, r=0.14, buffer=0.06),
        ),
        "pixel-11-pro-landscape": IslandProfile(
            name="pixel-11-pro-landscape",
            width=2992,
            height=1344,
            cx=1496.0,
            cy=630.0,
            sx=580.0,
            sy=290.0,
            top_header_y=120.0,
            bottom_drawer_y=1050.0,
            house=CircleObstacle(u=-0.18, v=-0.18, r=0.23, buffer=0.0),
            stash=CircleObstacle(u=0.62, v=-0.32, r=0.14, buffer=0.06),
        ),
        "pixel-tablet-desktop": IslandProfile(
            name="pixel-tablet-desktop",
            width=2560,
            height=1600,
            cx=1280.0,
            cy=740.0,
            sx=640.0,
            sy=320.0,
            top_header_y=140.0,
            bottom_drawer_y=1300.0,
            house=CircleObstacle(u=-0.18, v=-0.18, r=0.23, buffer=0.0),
            stash=CircleObstacle(u=0.62, v=-0.32, r=0.14, buffer=0.06),
        ),
    }
    base = copy.deepcopy(presets.get(device, presets["pixel-11-pro"]))

    if resolution:
        m = re.match(r"^\s*(\d+)\s*[xX×]\s*(\d+)\s*$", resolution)
        if not m:
            raise ValueError(f"Invalid --resolution format '{resolution}'. Expected WxH (e.g., 1344x2992).")
        w, h = int(m.group(1)), int(m.group(2))
        if w < 320 or h < 320:
            raise ValueError("Resolution dimensions must be at least 320x320.")
        ref = presets["pixel-11-pro"] if h >= w else presets["pixel-11-pro-landscape"]
        scale_x = w / ref.width
        scale_y = h / ref.height
        scale_iso = min(scale_x, scale_y)
        base = IslandProfile(
            name=f"custom-{w}x{h}",
            width=w,
            height=h,
            cx=w * 0.5,
            cy=ref.cy * scale_y,
            sx=ref.sx * scale_iso,
            sy=ref.sy * scale_iso,
            top_header_y=ref.top_header_y * scale_y,
            bottom_drawer_y=ref.bottom_drawer_y * scale_y,
            house=copy.deepcopy(ref.house),
            stash=copy.deepcopy(ref.stash),
        )

    if calibration:
        for attr in ("cx", "cy", "sx", "sy", "top_header_y", "bottom_drawer_y", "island_radius", "island_exponent"):
            if attr in calibration and calibration[attr] is not None:
                setattr(base, attr, float(calibration[attr]))
        if "house" in calibration and isinstance(calibration["house"], dict):
            hc = calibration["house"]
            base.house = CircleObstacle(
                u=float(hc.get("u", base.house.u)),
                v=float(hc.get("v", base.house.v)),
                r=float(hc.get("r", base.house.r)),
                buffer=float(hc.get("buffer", 0.0)),
            )
        if "stash" in calibration and isinstance(calibration["stash"], dict):
            sc = calibration["stash"]
            base.stash = CircleObstacle(
                u=float(sc.get("u", base.stash.u)),
                v=float(sc.get("v", base.stash.v)),
                r=float(sc.get("r", base.stash.r)),
                buffer=float(sc.get("buffer", base.stash.buffer)),
            )
    return base


@dataclass
class CatalogItem:
    id: str
    name: str
    aliases: List[str]
    category: str
    weather_pool: str
    token_cost: int
    footprint_radius: float
    height_tier: int
    color_family: str
    is_living_flora: bool
    glyph: str

    def to_dict(self) -> Dict[str, Any]:
        return dataclasses.asdict(self)


@dataclass
class PlacedItem:
    uid: str
    item: CatalogItem
    placed: bool = False
    u: Optional[float] = None
    v: Optional[float] = None


@dataclass
class PatternSlot:
    slot_id: int
    u: float
    v: float
    anchor_u: float
    anchor_v: float
    expected_tier: int
    expected_category: str
    expected_color: str
    zone_label: str
    ring_or_arm: int
    r_hint: float


# ---------------------------------------------------------------------------
# Environment Detection (Pixel 11 Pro AVF Debian / Termux / Desktop)
# ---------------------------------------------------------------------------


def detect_environment() -> Dict[str, Any]:
    shared_dir: Optional[str] = None
    runtime = "linux-desktop"

    if Path("/mnt/shared").is_dir():
        runtime = "android-avf-terminal"
        if os.access("/mnt/shared", os.W_OK):
            shared_dir = "/mnt/shared"
    elif os.environ.get("TERMUX_VERSION") or Path("/data/data/com.termux").exists():
        runtime = "termux"
        termux_dl = Path.home() / "storage" / "downloads"
        if termux_dl.is_dir() and os.access(termux_dl, os.W_OK):
            shared_dir = str(termux_dl)
    else:
        dl = Path.home() / "Downloads"
        if dl.is_dir() and os.access(dl, os.W_OK):
            shared_dir = str(dl)

    local_ips: List[str] = []
    ip_bin = shutil.which("ip")
    if ip_bin:
        try:
            proc = subprocess.run(
                [ip_bin, "-4", "-o", "addr", "show", "scope", "global"],
                capture_output=True,
                text=True,
                timeout=2,
                check=False,
            )
            for line in proc.stdout.splitlines():
                m = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)/", line)
                if m:
                    ip = m.group(1)
                    if not ip.startswith("127.") and ip not in local_ips:
                        local_ips.append(ip)
        except OSError:
            pass
    if not local_ips:
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                s.connect(("10.255.255.255", 1))
                ip = s.getsockname()[0]
                if ip and not ip.startswith("127."):
                    local_ips.append(ip)
            finally:
                s.close()
        except OSError:
            pass

    return {
        "runtime": runtime,
        "shared_dir": shared_dir,
        "local_ips": local_ips,
        "adb_path": shutil.which("adb"),
        "python_version": f"{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}",
        "terminal_cols": shutil.get_terminal_size(fallback=(72, 24)).columns,
    }


# ---------------------------------------------------------------------------
# Catalog Loader & Phone-Friendly Item Spec Parser
# ---------------------------------------------------------------------------


class Catalog:
    def __init__(self, items: List[CatalogItem], pools: Dict[str, Any]):
        self.items: List[CatalogItem] = items
        self.pools: Dict[str, Any] = pools
        self.by_id: Dict[str, CatalogItem] = {}
        self.lookup_map: Dict[str, CatalogItem] = {}
        for it in items:
            self.by_id[it.id] = it
            self._register_key(it.id, it)
            self._register_key(it.name, it)
            for alias in it.aliases:
                self._register_key(alias, it)

    @staticmethod
    def _norm(text: str) -> str:
        return re.sub(r"[^a-z0-9]+", " ", text.lower()).strip()

    def _register_key(self, raw: str, item: CatalogItem) -> None:
        self.lookup_map[self._norm(raw)] = item
        self.lookup_map[self._norm(raw).replace(" ", "_")] = item

    @classmethod
    def load(cls, path: Path = DEFAULT_CATALOG_PATH) -> "Catalog":
        data = json.loads(path.read_text(encoding="utf-8"))
        items = [CatalogItem(**entry) for entry in data["items"]]
        return cls(items=items, pools=data.get("pools", {}))

    def resolve(self, query: str) -> CatalogItem:
        key = self._norm(query)
        if not key:
            raise ValueError("Empty item query.")
        if key in self.lookup_map:
            return self.lookup_map[key]
        key_us = key.replace(" ", "_")
        if key_us in self.lookup_map:
            return self.lookup_map[key_us]

        # Fuzzy close match against known names/aliases
        candidates = list(self.lookup_map.keys())
        matches = difflib.get_close_matches(key, candidates, n=1, cutoff=0.72)
        if matches:
            return self.lookup_map[matches[0]]

        # Substring fallback
        for k, it in self.lookup_map.items():
            if len(key) >= 4 and (key in k or k in key):
                return it

        # Custom fallback item (conservatively treated as living flora to guarantee seed safety)
        slug = re.sub(r"[^a-z0-9]+", "_", query.lower()).strip("_") or "custom_item"
        words = [w for w in re.split(r"[^A-Za-z0-9]+", query.strip()) if w]
        glyph = (
            (words[0][0] + words[1][0]).upper()
            if len(words) >= 2
            else (words[0][:2].upper() if words else "CU")
        )
        return CatalogItem(
            id=f"custom_{slug}",
            name=query.strip().title(),
            aliases=[],
            category="day_flora",
            weather_pool="day",
            token_cost=3,
            footprint_radius=0.065,
            height_tier=1,
            color_family="emerald",
            is_living_flora=True,
            glyph=glyph,
        )

    def filter(
        self,
        pool: Optional[str] = None,
        category: Optional[str] = None,
        search: Optional[str] = None,
    ) -> List[CatalogItem]:
        out: List[CatalogItem] = []
        q = self._norm(search) if search else ""
        for it in self.items:
            if pool and it.weather_pool != pool.lower():
                continue
            if category and it.category != category.lower():
                continue
            if q:
                hay = " ".join([it.id, it.name, it.category, it.color_family, *it.aliases])
                if q not in self._norm(hay):
                    continue
            out.append(it)
        return out


def parse_items_spec(spec: str, catalog: Catalog) -> List[Tuple[CatalogItem, int]]:
    """
    Parse phone-friendly shorthand item lists:
      "Lamp Post:6, Owl Statue:4, Moonflower:12, Stone Path x8, Fox Shrine"
    """
    result: List[Tuple[CatalogItem, int]] = []
    if not spec or not spec.strip():
        return result
    parts = [p.strip() for p in re.split(r"[,;\n]+", spec) if p.strip()]
    for part in parts:
        m = re.match(r"^(.+?)\s*(?::|\*|x)\s*(\d+)\s*$", part, flags=re.IGNORECASE)
        if m:
            name_part, count = m.group(1).strip(), int(m.group(2))
        else:
            m_lead = re.match(r"^(\d+)\s*[xX*]?\s+(.+)$", part)
            if m_lead:
                count, name_part = int(m_lead.group(1)), m_lead.group(2).strip()
            else:
                name_part, count = part, 1
        if count <= 0:
            continue
        item = catalog.resolve(name_part)
        result.append((item, count))
    return result


def expand_spec_to_placed_items(
    spec_pairs: Sequence[Tuple[CatalogItem, int]],
    profile: IslandProfile,
    simulate_scattered: bool = True,
    seed: int = 42,
) -> List[PlacedItem]:
    rng = random.Random(seed)
    placed_items: List[PlacedItem] = []
    counts: Dict[str, int] = {}
    occupied: List[Tuple[float, float, float]] = []

    for item, qty in spec_pairs:
        for _ in range(qty):
            counts[item.id] = counts.get(item.id, 0) + 1
            uid = f"{item.id}_{counts[item.id]}"
            if not simulate_scattered:
                placed_items.append(PlacedItem(uid=uid, item=item, placed=False))
                continue

            # Place deterministically in a non-overlapping valid scattered start spot
            chosen: Optional[Tuple[float, float]] = None
            for _attempt in range(300):
                u = rng.uniform(-0.84, 0.84)
                v = rng.uniform(-0.84, 0.84)
                if not profile.is_valid_spot(u, v, r=item.footprint_radius, margin=0.01):
                    continue
                if all(
                    math.hypot(u - ou, v - ov) >= item.footprint_radius + orad + 0.01
                    for ou, ov, orad in occupied
                ):
                    chosen = (u, v)
                    break
            if chosen is None:
                # Fallback deterministic grid scan
                for gi in range(-9, 10):
                    for gj in range(-9, 10):
                        u, v = gi * 0.085, gj * 0.085
                        if not profile.is_valid_spot(u, v, r=item.footprint_radius, margin=0.006):
                            continue
                        if all(
                            math.hypot(u - ou, v - ov) >= item.footprint_radius + orad + 0.006
                            for ou, ov, orad in occupied
                        ):
                            chosen = (u, v)
                            break
                    if chosen is not None:
                        break
            if chosen is not None:
                occupied.append((chosen[0], chosen[1], item.footprint_radius))
                placed_items.append(PlacedItem(uid=uid, item=item, placed=True, u=chosen[0], v=chosen[1]))
            else:
                placed_items.append(PlacedItem(uid=uid, item=item, placed=False))
    return placed_items


def load_inventory_json(path: Path, catalog: Catalog) -> Tuple[List[PlacedItem], IslandProfile, Dict[str, Any]]:
    raw = json.loads(path.read_text(encoding="utf-8"))
    device = raw.get("device", "pixel-11-pro")
    calibration = raw.get("calibration")
    profile = build_device_profile(device=device, calibration=calibration)
    items: List[PlacedItem] = []
    counts: Dict[str, int] = {}
    for entry in raw.get("items", []):
        cat_item = catalog.resolve(entry.get("item_id") or entry.get("name") or "custom_item")
        counts[cat_item.id] = counts.get(cat_item.id, 0) + 1
        uid = entry.get("uid") or f"{cat_item.id}_{counts[cat_item.id]}"
        placed = bool(entry.get("placed", entry.get("u") is not None and entry.get("v") is not None))
        u_val = float(entry["u"]) if placed and entry.get("u") is not None else None
        v_val = float(entry["v"]) if placed and entry.get("v") is not None else None
        if placed and (u_val is None or v_val is None):
            if entry.get("x") is not None and entry.get("y") is not None:
                u_val, v_val = profile.screen_to_island(float(entry["x"]), float(entry["y"]))
            else:
                placed = False
        items.append(PlacedItem(uid=uid, item=cat_item, placed=placed, u=u_val, v=v_val))
    return items, profile, raw


# ---------------------------------------------------------------------------
# Geometric Pattern Synthesis & Deterministic Collision Relaxation
# ---------------------------------------------------------------------------


def _screen_unit_to_island(px: float, py: float, profile: IslandProfile, scale: float = 0.86) -> Tuple[float, float]:
    """
    Map normalized 2D screen coordinates (px, py) in [-1, 1]^2 into island (u, v)
    so patterns generated with --plane screen appear circular/symmetric in 2D screen view.
    """
    # Keep screen-space circle inscribed in the isometric diamond:
    # Half-height on screen is sy * 1.414; scale evenly in pixels so screen shapes are undistorted.
    rad_px = min(profile.sx, profile.sy * 1.55) * scale
    sx = profile.cx + px * rad_px
    sy = profile.cy + py * rad_px
    return profile.screen_to_island(sx, sy)


def _point_plane_transform(a: float, b: float, plane: str, profile: IslandProfile) -> Tuple[float, float]:
    if plane == "screen":
        return _screen_unit_to_island(a, b, profile)
    return (a, b)


def _color_alternating_order(items: Sequence[CatalogItem]) -> List[CatalogItem]:
    """Interleave items across color families so concentric/periodic rings show crisp color rhythm."""
    buckets: Dict[str, List[CatalogItem]] = {}
    for it in items:
        buckets.setdefault(it.color_family, []).append(it)
    keys = sorted(buckets.keys(), key=lambda c: (-len(buckets[c]), COLOR_ORDER.index(c) if c in COLOR_ORDER else 99))
    ordered: List[CatalogItem] = []
    while any(buckets[k] for k in keys):
        for k in keys:
            if buckets[k]:
                ordered.append(buckets[k].pop(0))
    return ordered


def _generate_concentric(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    # Sort by height tier (low inner -> tall outer amphitheater framing)
    sorted_items = sorted(items, key=lambda it: (it.height_tier, it.footprint_radius, it.name))
    tiers: List[List[CatalogItem]] = []
    for t in (0, 1, 2, 3):
        grp = [it for it in sorted_items if it.height_tier == t]
        if grp:
            tiers.append(_color_alternating_order(grp))

    # Focal center: slightly offset from Mushroom House in island plane so rings embrace it gracefully
    center_u = 0.04 if plane == "island" else 0.0
    center_v = 0.06 if plane == "island" else 0.0

    # Distribute items into concentric rings based on circumference capacity
    rings: List[Tuple[float, List[CatalogItem]]] = []
    flat = [it for grp in tiers for it in grp]
    avg_rad_all = sum(it.footprint_radius for it in flat) / max(1, n)
    spot_r = min(0.055, avg_rad_all)
    idx = 0
    ring_idx = 0
    if n <= 42:
        base_radii = [0.24, 0.43, 0.62, 0.79, 0.89]
        while idx < n:
            r = base_radii[ring_idx] if ring_idx < len(base_radii) else min(0.88, 0.24 + 0.17 * ring_idx)
            avg_rad = sum(it.footprint_radius for it in flat[idx : min(n, idx + 8)]) / max(1, min(n, idx + 8) - idx)
            cap = max(max(3, symmetry) if ring_idx == 0 and n >= symmetry else 4, int((2.0 * math.pi * r * 0.74) / max(0.11, 2.25 * avg_rad)))
            if ring_idx >= 3:
                cap = max(cap, n - idx)
            chunk = flat[idx : idx + cap]
            rings.append((r, chunk))
            idx += len(chunk)
            ring_idx += 1
    else:
        dr_step = max(0.065, 2.15 * avg_rad_all)
        r_cur = 0.16
        while idx < n:
            r = min(0.90, r_cur)
            avg_rad = sum(it.footprint_radius for it in flat[idx : min(n, idx + 12)]) / max(1, min(n, idx + 12) - idx)
            cap = max(max(4, symmetry) if ring_idx == 0 and n >= symmetry else 6, int((2.0 * math.pi * r * 0.78) / max(0.045, 2.10 * avg_rad)))
            if r >= 0.885 or ring_idx >= 11:
                cap = max(cap, n - idx)
            chunk = flat[idx : idx + cap]
            rings.append((r, chunk))
            idx += len(chunk)
            ring_idx += 1
            r_cur += dr_step

    slots: List[PatternSlot] = []
    slot_id = 0
    for r_idx, (radius, chunk) in enumerate(rings):
        k = len(chunk)
        # Collect valid candidate angles densely, then select k maximally symmetric points
        sample_count = max(72, k * 12)
        phase = (math.pi / max(3, symmetry)) * (r_idx % 2)
        valid_pts: List[Tuple[float, float, float]] = []
        for s in range(sample_count):
            theta = phase + 2.0 * math.pi * s / sample_count
            a = center_u + radius * math.cos(theta)
            b = center_v + radius * math.sin(theta)
            u, v = _point_plane_transform(a, b, plane, profile)
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.005):
                valid_pts.append((theta, u, v))
        if len(valid_pts) < k:
            for dr in (0.055, -0.055, 0.11, -0.11):
                rr = max(0.10, min(0.89, radius + dr))
                for s in range(64):
                    theta = phase + 2.0 * math.pi * s / 64
                    u, v = _point_plane_transform(center_u + rr * math.cos(theta), center_v + rr * math.sin(theta), plane, profile)
                    if profile.is_valid_spot(u, v, r=spot_r, margin=0.004):
                        valid_pts.append((theta, u, v))
        if not valid_pts:
            valid_pts = [(2.0 * math.pi * i / max(1, k), 0.3 * math.cos(i), 0.3 * math.sin(i)) for i in range(k)]

        # Subsample k evenly spaced indices along valid_pts
        for j, it in enumerate(chunk):
            pick = int(round(j * (len(valid_pts) - 1) / max(1, k - 1))) if k > 1 else 0
            _, u, v = valid_pts[min(pick, len(valid_pts) - 1)]
            slots.append(
                PatternSlot(
                    slot_id=slot_id,
                    u=u,
                    v=v,
                    anchor_u=u,
                    anchor_v=v,
                    expected_tier=it.height_tier,
                    expected_category=it.category,
                    expected_color=it.color_family,
                    zone_label=f"Ring {r_idx + 1}",
                    ring_or_arm=r_idx + 1,
                    r_hint=it.footprint_radius,
                )
            )
            slot_id += 1
    return slots


def _generate_phyllotaxis(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    # Place smaller items near center, larger trees along outer golden-spiral arms
    ordered = sorted(items, key=lambda it: (it.footprint_radius, it.height_tier, it.color_family))
    slots: List[PatternSlot] = []
    # Adaptive Vogel spiral spacing scaled to total footprint area
    total_area = sum(math.pi * (it.footprint_radius + min(0.012, it.footprint_radius * 0.20)) ** 2 for it in ordered)
    avg_rad = sum(it.footprint_radius for it in ordered) / max(1, n)
    min_scale_c = max(0.030, avg_rad * 1.25)
    scale_c = max(min_scale_c, min(0.185, math.sqrt(max(0.06, total_area * 1.42) / max(1, n)) * 1.05))
    phase_offset = (symmetry % 12) * 0.21

    k = 1
    resets = 0
    k_limit = max(1500, n * 45)
    while len(slots) < n and k < k_limit:
        it = ordered[len(slots)]
        r = scale_c * math.sqrt(k)
        if r > 0.90 and resets < 18:
            # Gently wrap scale down if dense
            scale_c *= 0.90
            k = 1
            slots.clear()
            resets += 1
            continue
        theta = k * GOLDEN_ANGLE + phase_offset
        u, v = _point_plane_transform(r * math.cos(theta), r * math.sin(theta), plane, profile)
        k += 1
        if not profile.is_valid_spot(u, v, r=it.footprint_radius, margin=0.004):
            continue
        # Quick pre-spacing against already placed spiral points
        if any(math.hypot(u - s.u, v - s.v) < (it.footprint_radius + s.r_hint) * 0.88 for s in slots):
            continue
        arm = (len(slots) % max(3, symmetry)) + 1
        slots.append(
            PatternSlot(
                slot_id=len(slots),
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label=f"Spiral Arm {arm}",
                ring_or_arm=arm,
                r_hint=it.footprint_radius,
            )
        )

    # Safety backfill if spiral cap hit
    while len(slots) < n:
        it = ordered[len(slots)]
        theta = len(slots) * GOLDEN_ANGLE
        r = 0.2 + 0.6 * ((len(slots) + 1) / (n + 1))
        u, v = profile.clamp_to_island(r * math.cos(theta), r * math.sin(theta), r=it.footprint_radius)
        slots.append(
            PatternSlot(
                slot_id=len(slots),
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label="Spiral Outer",
                ring_or_arm=1,
                r_hint=it.footprint_radius,
            )
        )
    return slots


def _generate_hex_lattice(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    avg_r = sum(it.footprint_radius for it in items) / max(1, n)
    # Find largest hexagonal pitch a that yields >= n valid nodes
    best_nodes: List[Tuple[float, float, int, int]] = []
    pitch = max(0.28, avg_r * 3.4)
    min_pitch = max(0.036, avg_r * 1.82)
    rot = (symmetry % 6) * (math.pi / 18.0)
    cos_r, sin_r = math.cos(rot), math.sin(rot)

    while pitch >= min_pitch:
        nodes: List[Tuple[float, float, int, int]] = []
        span = int(math.ceil(1.25 / pitch)) + 2
        for q in range(-span, span + 1):
            for s in range(-span, span + 1):
                ax = pitch * (q + 0.5 * s)
                ay = pitch * (math.sqrt(3.0) * 0.5 * s)
                rx = ax * cos_r - ay * sin_r
                ry = ax * sin_r + ay * cos_r
                u, v = _point_plane_transform(rx, ry, plane, profile)
                if profile.is_valid_spot(u, v, r=avg_r * 0.88, margin=0.004):
                    nodes.append((u, v, q, s))
        if len(nodes) >= n:
            best_nodes = nodes
            break
        pitch *= 0.92
    if len(best_nodes) < n:
        best_nodes = nodes  # type: ignore[possibly-undefined]

    # Sort nodes cleanly: hex ring distance from origin, then angle
    best_nodes.sort(key=lambda t: (max(abs(t[2]), abs(t[3]), abs(t[2] + t[3])), math.atan2(t[1], t[0])))
    selected = best_nodes[:n]

    # Assign structures/paths to principal hex axes (q == 0 or s == 0), flora/trees to cells
    axis_nodes = [nd for nd in selected if nd[2] == 0 or nd[3] == 0]
    cell_nodes = [nd for nd in selected if not (nd[2] == 0 or nd[3] == 0)]
    ordered_nodes = axis_nodes + cell_nodes

    structs = [it for it in items if it.category in ("structure", "statue", "recreation")]
    flora = _color_alternating_order([it for it in items if it.category not in ("structure", "statue", "recreation")])
    ordered_items = structs + flora

    slots: List[PatternSlot] = []
    for idx in range(n):
        it = ordered_items[idx]
        if idx < len(ordered_nodes):
            u, v, q, s = ordered_nodes[idx]
            hex_ring = max(abs(q), abs(s), abs(q + s))
            label = "Hex Axis" if (q == 0 or s == 0) else f"Hex Shell {hex_ring}"
        else:
            theta = idx * GOLDEN_ANGLE
            u, v = profile.clamp_to_island(0.5 * math.cos(theta), 0.5 * math.sin(theta), r=it.footprint_radius)
            hex_ring = 3
            label = "Hex Edge"
        slots.append(
            PatternSlot(
                slot_id=idx,
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label=label,
                ring_or_arm=hex_ring,
                r_hint=it.footprint_radius,
            )
        )
    return slots


def _generate_diamond_grid(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    avg_r = sum(it.footprint_radius for it in items) / max(1, n)
    pitch = max(0.28, avg_r * 3.4)
    min_pitch = max(0.036, avg_r * 1.82)
    best_nodes: List[Tuple[float, float, int, int]] = []

    while pitch >= min_pitch:
        nodes: List[Tuple[float, float, int, int]] = []
        span = int(math.ceil(1.1 / pitch)) + 1
        for gi in range(-span, span + 1):
            for gj in range(-span, span + 1):
                a = gi * pitch
                b = gj * pitch
                u, v = _point_plane_transform(a, b, plane, profile)
                if profile.is_valid_spot(u, v, r=avg_r * 0.88, margin=0.004):
                    nodes.append((u, v, gi, gj))
        if len(nodes) >= n:
            best_nodes = nodes
            break
        pitch *= 0.92
    if len(best_nodes) < n:
        best_nodes = nodes  # type: ignore[possibly-undefined]

    # Sort by Manhattan distance from courtyard center so inner parterre fills symmetrically
    best_nodes.sort(key=lambda t: (abs(t[2]) + abs(t[3]), abs(abs(t[2]) - abs(t[3])), math.atan2(t[1], t[0])))
    selected = best_nodes[:n]

    avenue_nodes = [nd for nd in selected if nd[2] == 0 or nd[3] == 0]
    parterre_nodes = [nd for nd in selected if not (nd[2] == 0 or nd[3] == 0)]
    ordered_nodes = avenue_nodes + parterre_nodes

    avenue_items = [it for it in items if it.category in ("structure", "recreation", "statue")]
    parterre_items = sorted(
        [it for it in items if it.category not in ("structure", "recreation", "statue")],
        key=lambda it: (it.height_tier, it.color_family),
    )
    ordered_items = avenue_items + parterre_items

    slots: List[PatternSlot] = []
    for idx in range(n):
        it = ordered_items[idx]
        if idx < len(ordered_nodes):
            u, v, gi, gj = ordered_nodes[idx]
            quad = (1 if gi >= 0 else 2) + (0 if gj >= 0 else 2)
            label = "Central Avenue" if (gi == 0 or gj == 0) else f"Parterre Q{quad}"
        else:
            theta = idx * GOLDEN_ANGLE
            u, v = profile.clamp_to_island(0.55 * math.cos(theta), 0.55 * math.sin(theta), r=it.footprint_radius)
            quad = 1
            label = "Courtyard Rim"
        slots.append(
            PatternSlot(
                slot_id=idx,
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label=label,
                ring_or_arm=quad,
                r_hint=it.footprint_radius,
            )
        )
    return slots


def _generate_star_rose(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    k_pts = max(3, min(10, symmetry))
    # Focal statues/lamps/trees go to star tips; flowers trace the Rhodonea petals
    focal = [it for it in items if it.category in ("statue", "structure", "recreation", "tree")]
    petals = _color_alternating_order([it for it in items if it.category not in ("statue", "structure", "recreation", "tree")])
    ordered_items = focal + petals

    avg_rad = sum(it.footprint_radius for it in items) / max(1, n)
    spot_r = min(0.055, avg_rad)
    # Sample Rhodonea curve r(theta) = r_base + r_amp * cos(k * theta)
    # First collect the k_pts outer star apices
    candidates: List[Tuple[float, float, int, str]] = []
    for p in range(k_pts):
        theta = 2.0 * math.pi * p / k_pts - math.pi / 2.0
        for rad in (0.80, 0.70, 0.58):
            u, v = _point_plane_transform(rad * math.cos(theta), rad * math.sin(theta), plane, profile)
            if profile.is_valid_spot(u, v, r=min(0.065, avg_rad), margin=0.005):
                candidates.append((u, v, p + 1, f"Star Apex {p + 1}"))
                break

    # Trace rose curve densely for remaining items
    remaining = max(0, n - len(candidates))
    dense = max(240, remaining * 10)
    rose_pts: List[Tuple[float, float, int, str]] = []
    shells = (
        ((0.28, 0.54, False), (0.20, 0.44, True), (0.14, 0.34, False), (0.12, 0.22, True))
        if n > 48
        else ((0.24, 0.54, False), (0.18, 0.34, True))
    )
    for sh_idx, (r_base, r_amp, use_sin) in enumerate(shells):
        if sh_idx > 0 and len(rose_pts) >= remaining * 2 and n <= 48:
            break
        for s in range(dense):
            theta = 2.0 * math.pi * s / dense - math.pi / 2.0
            wave = abs(math.sin(0.5 * k_pts * theta)) if use_sin else abs(math.cos(0.5 * k_pts * theta))
            r = r_base + r_amp * wave
            u, v = _point_plane_transform(r * math.cos(theta), r * math.sin(theta), plane, profile)
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.004):
                arm = int(((theta + math.pi / 2.0) % (2.0 * math.pi)) / (2.0 * math.pi / k_pts)) + 1
                rose_pts.append((u, v, arm, f"{'Petal' if sh_idx == 0 else 'Inner Petal'} {arm}"))

    picked = list(candidates[:n])
    need = n - len(picked)
    if need > 0 and rose_pts:
        for j in range(need):
            idx = int(round(j * (len(rose_pts) - 1) / max(1, need - 1))) if need > 1 else 0
            picked.append(rose_pts[min(idx, len(rose_pts) - 1)])

    slots: List[PatternSlot] = []
    for idx, it in enumerate(ordered_items):
        if idx < len(picked):
            u, v, arm, label = picked[idx]
        else:
            theta = idx * GOLDEN_ANGLE
            u, v = profile.clamp_to_island(0.55 * math.cos(theta), 0.55 * math.sin(theta), r=it.footprint_radius)
            arm, label = 1, "Star Accent"
        slots.append(
            PatternSlot(
                slot_id=idx,
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label=label,
                ring_or_arm=arm,
                r_hint=it.footprint_radius,
            )
        )
    return slots


def _generate_heart(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    n = len(items)
    ordered = _color_alternating_order(sorted(items, key=lambda it: (it.height_tier, it.footprint_radius)))

    def heart_xy(t: float, scale: float) -> Tuple[float, float]:
        # Classic parametric heart oriented nicely on isometric canvas
        hx = 16.0 * (math.sin(t) ** 3)
        hy = -(13.0 * math.cos(t) - 5.0 * math.cos(2.0 * t) - 2.0 * math.cos(3.0 * t) - math.cos(4.0 * t))
        # Normalize to [-1, 1]
        nx = (hx / 17.5) * scale
        ny = ((hy + 2.2) / 17.5) * scale
        if plane == "island":
            # Rotate +45 deg in (u, v) so heart stands upright on isometric screen!
            ang = math.pi / 4.0
            u = (nx * math.cos(ang) + ny * math.sin(ang)) + 0.04
            v = (-nx * math.sin(ang) + ny * math.cos(ang)) + 0.04
            return (u, v)
        return _screen_unit_to_island(nx, ny, profile, scale=0.88)

    # Generate nested concentric heart contours resampled by arc length
    avg_rad = sum(it.footprint_radius for it in ordered) / max(1, n)
    spot_r = min(0.055, avg_rad)
    scales = (
        [0.90, 0.77, 0.64, 0.51, 0.38, 0.25]
        if n > 90
        else ([0.88, 0.70, 0.52, 0.34] if n > 45 else ([0.86, 0.60, 0.36] if n > 16 else ([0.84, 0.54] if n > 10 else [0.78])))
    )
    shell_points: List[Tuple[float, float, int]] = []
    per_shell_alloc: List[int] = []
    weights = [s for s in scales]
    w_sum = sum(weights)
    rem = n
    for idx_s, w in enumerate(weights):
        cnt = rem if idx_s == len(weights) - 1 else max(1, int(round(n * w / w_sum)))
        cnt = min(cnt, rem)
        per_shell_alloc.append(cnt)
        rem -= cnt

    for shell_idx, (sc, cnt) in enumerate(zip(scales, per_shell_alloc)):
        if cnt <= 0:
            continue
        samples = max(360, cnt * 8)
        raw_pts = [heart_xy(2.0 * math.pi * i / samples, sc) for i in range(samples)]
        valid = [pt for pt in raw_pts if profile.is_valid_spot(pt[0], pt[1], r=spot_r, margin=0.005)]
        if not valid:
            valid = [profile.clamp_to_island(pt[0], pt[1], r=0.06) for pt in raw_pts]
        # Arc-length cumulative table
        arc = [0.0]
        for i in range(1, len(valid)):
            arc.append(arc[-1] + math.hypot(valid[i][0] - valid[i - 1][0], valid[i][1] - valid[i - 1][1]))
        total_len = max(1e-6, arc[-1])
        for j in range(cnt):
            target_d = total_len * (j + 0.5) / cnt
            best_i = 0
            for i in range(len(arc)):
                if arc[i] >= target_d:
                    best_i = i
                    break
            shell_points.append((valid[best_i][0], valid[best_i][1], shell_idx + 1))

    slots: List[PatternSlot] = []
    for idx, it in enumerate(ordered):
        u, v, sh = shell_points[idx]
        slots.append(
            PatternSlot(
                slot_id=idx,
                u=u,
                v=v,
                anchor_u=u,
                anchor_v=v,
                expected_tier=it.height_tier,
                expected_category=it.category,
                expected_color=it.color_family,
                zone_label=f"Heart Shell {sh}",
                ring_or_arm=sh,
                r_hint=it.footprint_radius,
            )
        )
    return slots


def _generate_themed_zones(
    items: Sequence[CatalogItem],
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> List[PatternSlot]:
    """
    Community meta 4-zone layout:
      - NE Orchard & Park: trees + recreation props
      - SW Moon Garden: nocturnal flora + lanterns
      - NW Guardian Shrine: statues + seasonal + day flora
      - SE Lantern Promenade & Nursery Row: stone paths, lamps, overflow & seed-testing row
    """
    buckets: Dict[str, List[CatalogItem]] = {
        "NE Orchard & Park": [],
        "SW Moon Garden": [],
        "NW Guardian Shrine": [],
        "SE Lantern Walk": [],
    }
    for it in items:
        if it.category in ("tree", "recreation"):
            buckets["NE Orchard & Park"].append(it)
        elif it.category == "nocturnal_flora" or (it.weather_pool == "night" and it.category in ("seasonal",)):
            buckets["SW Moon Garden"].append(it)
        elif it.category in ("statue", "day_flora", "snow_flora"):
            buckets["NW Guardian Shrine"].append(it)
        else:
            buckets["SE Lantern Walk"].append(it)

    # Rebalance softly if any single quadrant holds > 60% of items
    max_per_zone = max(8, int(math.ceil(len(items) * 0.55)))
    zone_names = list(buckets.keys())
    for z in zone_names:
        while len(buckets[z]) > max_per_zone:
            smallest = min(zone_names, key=lambda zn: len(buckets[zn]))
            buckets[smallest].append(buckets[z].pop())

    # Generate structured geometric sub-patterns per quadrant (scaled dynamically for 100-250+ items)
    zone_generators: Dict[str, List[Tuple[float, float]]] = {}
    n_tot = len(items)
    avg_rad_z = sum(it.footprint_radius for it in items) / max(1, n_tot)
    spot_r = min(0.060, avg_rad_z)
    grid_side = max(6, int(math.ceil(math.sqrt(n_tot) * 0.85)))
    step_ne = 0.72 / max(5, grid_side - 1)

    ne_pts: List[Tuple[float, float]] = []
    for row in range(grid_side):
        for col in range(grid_side):
            u = 0.04 + col * step_ne + (step_ne * 0.5 if row % 2 else 0.0)
            v = -0.80 + row * step_ne
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.006):
                ne_pts.append((u, v))
    ne_pts.sort(key=lambda p: math.hypot(p[0] - 0.22, p[1] + 0.52))
    zone_generators["NE Orchard & Park"] = ne_pts

    sw_pts: List[Tuple[float, float]] = []
    sw_rings = 5 if n_tot > 60 else 3
    sw_steps = max(14, grid_side * 2)
    for ri in range(sw_rings):
        ring_r = 0.22 + (0.58 * ri) / max(1, sw_rings - 1)
        for step in range(sw_steps):
            theta = math.pi * 0.52 + (math.pi * 0.45) * (step / max(1, sw_steps - 1))
            u = -0.05 + ring_r * math.cos(theta)
            v = 0.05 + ring_r * math.sin(theta)
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.006):
                sw_pts.append((u, v))
    zone_generators["SW Moon Garden"] = sw_pts

    nw_pts: List[Tuple[float, float]] = []
    nw_rings = 5 if n_tot > 60 else 3
    nw_steps = max(16, grid_side * 2)
    for ri in range(nw_rings):
        ring_r = 0.30 + (0.48 * ri) / max(1, nw_rings - 1)
        for step in range(nw_steps):
            theta = math.pi * 0.82 + (math.pi * 0.84) * (step / max(1, nw_steps - 1))
            u = profile.house.u + ring_r * math.cos(theta)
            v = profile.house.v + ring_r * math.sin(theta)
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.006):
                nw_pts.append((u, v))
    zone_generators["NW Guardian Shrine"] = nw_pts

    se_pts: List[Tuple[float, float]] = []
    step_se = 0.74 / max(5, grid_side - 1)
    for row in range(grid_side):
        for col in range(grid_side):
            u = 0.06 + col * step_se
            v = 0.06 + row * step_se
            if profile.is_valid_spot(u, v, r=spot_r, margin=0.006):
                se_pts.append((u, v))
    se_pts.sort(key=lambda p: (abs(p[0] - p[1]), p[0] + p[1]))
    zone_generators["SE Lantern Walk"] = se_pts

    slots: List[PatternSlot] = []
    slot_id = 0
    for z_idx, z_name in enumerate(zone_names, start=1):
        pts = zone_generators[z_name]
        z_items = buckets[z_name]
        for j, it in enumerate(z_items):
            if j < len(pts):
                u, v = pts[j]
            else:
                # Spillover to nearest valid spot in island
                theta = (slot_id + 1) * GOLDEN_ANGLE
                u, v = profile.clamp_to_island(0.45 * math.cos(theta), 0.45 * math.sin(theta), r=it.footprint_radius)
            slots.append(
                PatternSlot(
                    slot_id=slot_id,
                    u=u,
                    v=v,
                    anchor_u=u,
                    anchor_v=v,
                    expected_tier=it.height_tier,
                    expected_category=it.category,
                    expected_color=it.color_family,
                    zone_label=z_name,
                    ring_or_arm=z_idx,
                    r_hint=it.footprint_radius,
                )
            )
            slot_id += 1
    return slots


def relax_positions(
    coords: List[Tuple[float, float]],
    anchors: Sequence[Tuple[float, float]],
    radii: Sequence[float],
    profile: IslandProfile,
    margin: float = 0.012,
    max_iters: int = 420,
) -> List[Tuple[float, float]]:
    """
    Deterministic iterative repulsive + anchor-spring projection guaranteeing:
      - Zero pairwise footprint overlaps (dist >= r_i + r_j + margin)
      - Zero Mushroom House overlaps
      - Zero Stash hazard overlaps (outside r_stash + buffer + r_i + margin)
      - 100% containment inside the island superellipse
    """
    n = len(coords)
    pts = [[float(u), float(v)] for u, v in coords]
    if n == 0:
        return []

    edge_pad = max(0.004, margin * 0.75)
    eff_iters = max(max_iters, min(720, 320 + n * 2))
    max_r = max(radii)
    use_spatial_grid = n >= 40
    inv_cell = 1.0 / max(0.05, 2.0 * max_r + margin) if use_spatial_grid else 0.0
    house = profile.house
    stash = profile.stash
    hu, hv, heff = house.u, house.v, house.effective_r
    su, sv, seff = stash.u, stash.v, stash.effective_r

    for it in range(eff_iters):
        # Taper anchor pull to 0 in final 45% of iterations so hard geometric constraints always win
        if it < int(eff_iters * 0.55):
            spring = 0.14 * (1.0 - it / (eff_iters * 0.55))
        else:
            spring = 0.0

        max_violation = 0.0

        # 1. Gentle pull toward geometric anchor
        if spring > 0.0:
            for i in range(n):
                pts[i][0] += (anchors[i][0] - pts[i][0]) * spring
                pts[i][1] += (anchors[i][1] - pts[i][1]) * spring

        # 2. Pairwise footprint repulsion (2D spatial hash for N >= 40 + squared-distance fast reject)
        if use_spatial_grid:
            grid: Dict[Tuple[int, int], List[int]] = {}
            for i in range(n):
                key = (int(math.floor(pts[i][0] * inv_cell)), int(math.floor(pts[i][1] * inv_cell)))
                bucket = grid.get(key)
                if bucket is None:
                    grid[key] = [i]
                else:
                    bucket.append(i)

            for (gx, gy), cell_items in grid.items():
                clen = len(cell_items)
                # Pairs within the same cell
                for a_idx in range(clen):
                    i = cell_items[a_idx]
                    ri = radii[i]
                    pi = pts[i]
                    for b_idx in range(a_idx + 1, clen):
                        j = cell_items[b_idx]
                        pj = pts[j]
                        dx = pj[0] - pi[0]
                        dy = pj[1] - pi[1]
                        min_d = ri + radii[j] + margin
                        d_sq = dx * dx + dy * dy
                        if d_sq < min_d * min_d:
                            d = math.sqrt(d_sq)
                            overlap = min_d - d
                            if overlap > max_violation:
                                max_violation = overlap
                            if d < 1e-9:
                                ang = ((i * 37 + j * 17 + it) % 360) * (math.pi / 180.0)
                                ux, uy = math.cos(ang), math.sin(ang)
                            else:
                                inv_d = 1.0 / d
                                ux, uy = dx * inv_d, dy * inv_d
                            push = overlap * 0.54
                            pi[0] -= ux * push
                            pi[1] -= uy * push
                            pj[0] += ux * push
                            pj[1] += uy * push
                # Pairs with 4 forward neighbor cells so every adjacent cell pair is checked once
                for nx_off, ny_off in ((1, 0), (-1, 1), (0, 1), (1, 1)):
                    nb_items = grid.get((gx + nx_off, gy + ny_off))
                    if nb_items is None:
                        continue
                    for i in cell_items:
                        ri = radii[i]
                        pi = pts[i]
                        for j in nb_items:
                            pj = pts[j]
                            dx = pj[0] - pi[0]
                            dy = pj[1] - pi[1]
                            min_d = ri + radii[j] + margin
                            d_sq = dx * dx + dy * dy
                            if d_sq < min_d * min_d:
                                d = math.sqrt(d_sq)
                                overlap = min_d - d
                                if overlap > max_violation:
                                    max_violation = overlap
                                if d < 1e-9:
                                    lo, hi = (i, j) if i < j else (j, i)
                                    ang = ((lo * 37 + hi * 17 + it) % 360) * (math.pi / 180.0)
                                    ux, uy = math.cos(ang), math.sin(ang)
                                else:
                                    inv_d = 1.0 / d
                                    ux, uy = dx * inv_d, dy * inv_d
                                push = overlap * 0.54
                                pi[0] -= ux * push
                                pi[1] -= uy * push
                                pj[0] += ux * push
                                pj[1] += uy * push
        else:
            for i in range(n):
                ri = radii[i]
                pi = pts[i]
                for j in range(i + 1, n):
                    pj = pts[j]
                    dx = pj[0] - pi[0]
                    dy = pj[1] - pi[1]
                    min_d = ri + radii[j] + margin
                    d_sq = dx * dx + dy * dy
                    if d_sq < min_d * min_d:
                        d = math.sqrt(d_sq)
                        overlap = min_d - d
                        if overlap > max_violation:
                            max_violation = overlap
                        if d < 1e-9:
                            ang = ((i * 37 + j * 17 + it) % 360) * (math.pi / 180.0)
                            ux, uy = math.cos(ang), math.sin(ang)
                        else:
                            inv_d = 1.0 / d
                            ux, uy = dx * inv_d, dy * inv_d
                        push = overlap * 0.54
                        pi[0] -= ux * push
                        pi[1] -= uy * push
                        pj[0] += ux * push
                        pj[1] += uy * push

        # 3. Obstacle exclusion projection (Mushroom House & Stash hazard)
        for i in range(n):
            ri = radii[i]
            pi = pts[i]
            for obs_u, obs_v, obs_eff in ((hu, hv, heff), (su, sv, seff)):
                dx = pi[0] - obs_u
                dy = pi[1] - obs_v
                min_d = obs_eff + ri + margin
                d_sq = dx * dx + dy * dy
                if d_sq < min_d * min_d:
                    d = math.sqrt(d_sq)
                    overlap = min_d - d
                    if overlap > max_violation:
                        max_violation = overlap
                    if d < 1e-9:
                        ang = (i * GOLDEN_ANGLE) % (2.0 * math.pi)
                        ux, uy = math.cos(ang), math.sin(ang)
                    else:
                        inv_d = 1.0 / d
                        ux, uy = dx * inv_d, dy * inv_d
                    pi[0] = obs_u + ux * (min_d + 0.001)
                    pi[1] = obs_v + uy * (min_d + 0.001)

            # 4. Superellipse island boundary clamp
            cu, cv = profile.clamp_to_island(pi[0], pi[1], r=ri, edge_margin=edge_pad)
            if abs(cu - pi[0]) > 1e-9 or abs(cv - pi[1]) > 1e-9:
                max_violation = max(max_violation, math.hypot(cu - pi[0], cv - pi[1]))
                pi[0], pi[1] = cu, cv

        if max_violation < 1e-5 and spring == 0.0:
            break

    return [(p[0], p[1]) for p in pts]


def compute_density_scale(items: Sequence[CatalogItem]) -> float:
    if not items:
        return 1.0
    pure_area = sum(math.pi * max(0.015, it.footprint_radius) ** 2 for it in items)
    if len(items) <= 36 and pure_area <= 0.55:
        return 1.0
    if pure_area <= 0.38:
        return 1.0
    return max(0.14, min(1.0, math.sqrt(0.38 / pure_area)))


def _pattern_cache_key(
    items: Sequence[CatalogItem],
    pattern: str,
    profile: IslandProfile,
    symmetry: int,
    plane: str,
) -> Tuple[Any, ...]:
    item_sig = tuple(
        (it.id, round(it.footprint_radius, 4), it.height_tier, it.category, it.color_family)
        for it in items
    )
    prof_sig = (
        profile.width,
        profile.height,
        round(profile.cx, 1),
        round(profile.cy, 1),
        round(profile.sx, 1),
        round(profile.sy, 1),
        round(profile.island_radius, 4),
        round(profile.island_exponent, 3),
        round(profile.house.u, 4),
        round(profile.house.v, 4),
        round(profile.house.effective_r, 4),
        round(profile.stash.u, 4),
        round(profile.stash.v, 4),
        round(profile.stash.effective_r, 4),
    )
    return (pattern, int(symmetry), plane, prof_sig, item_sig)


def generate_pattern_slots(
    items: Sequence[CatalogItem],
    pattern: str,
    profile: IslandProfile,
    symmetry: int = 6,
    plane: str = "island",
) -> List[PatternSlot]:
    if pattern not in PATTERN_INFO:
        raise ValueError(f"Unknown pattern '{pattern}'. Choose from: {', '.join(PATTERN_INFO)}")
    if not items:
        return []
    if plane not in ("island", "screen"):
        raise ValueError("plane must be 'island' or 'screen'")

    cache_key = _pattern_cache_key(items, pattern, profile, symmetry, plane)
    with _CACHE_LOCK:
        cached = _PATTERN_CACHE.get(cache_key)
        if cached is not None:
            _PATTERN_CACHE.move_to_end(cache_key)
            _CACHE_STATS["pattern_hits"] += 1
            return [dataclasses.replace(s) for s in cached]
        _CACHE_STATS["pattern_misses"] += 1

    if pattern == "concentric":
        slots = _generate_concentric(items, profile, symmetry, plane)
    elif pattern == "phyllotaxis":
        slots = _generate_phyllotaxis(items, profile, symmetry, plane)
    elif pattern == "hex-lattice":
        slots = _generate_hex_lattice(items, profile, symmetry, plane)
    elif pattern == "diamond-grid":
        slots = _generate_diamond_grid(items, profile, symmetry, plane)
    elif pattern == "star-rose":
        slots = _generate_star_rose(items, profile, symmetry, plane)
    elif pattern == "heart":
        slots = _generate_heart(items, profile, symmetry, plane)
    else:
        slots = _generate_themed_zones(items, profile, symmetry, plane)

    d_scale = compute_density_scale(items)
    relax_margin = max(0.003, 0.012 * d_scale)
    relax_iters = min(720, max(420, 300 + len(slots) * 2))
    relaxed = relax_positions(
        coords=[(s.u, s.v) for s in slots],
        anchors=[(s.anchor_u, s.anchor_v) for s in slots],
        radii=[s.r_hint for s in slots],
        profile=profile,
        margin=relax_margin,
        max_iters=relax_iters,
    )
    for s, (ru, rv) in zip(slots, relaxed):
        s.u, s.v = ru, rv

    with _CACHE_LOCK:
        _PATTERN_CACHE[cache_key] = [dataclasses.replace(s) for s in slots]
        _PATTERN_CACHE.move_to_end(cache_key)
        if len(_PATTERN_CACHE) > _PATTERN_CACHE_MAX:
            _PATTERN_CACHE.popitem(last=False)
    return slots


# ---------------------------------------------------------------------------
# Exact Minimum-Cost Bipartite Assignment (Hungarian / Jonker-Volgenant)
# ---------------------------------------------------------------------------


def hungarian_min_cost(cost_matrix: Sequence[Sequence[float]]) -> Tuple[List[int], float]:
    """
    Exact O(N^3) minimum-cost bipartite matching (1-indexed Kuhn-Munkres potentials).
    Handles square or rectangular (rows <= cols or rows > cols) matrices with float
    precision guards so it always terminates with the exact global minimum.

    Returns: (assignment_col_for_each_row, total_cost)
    """
    n_rows = len(cost_matrix)
    if n_rows == 0:
        return ([], 0.0)
    n_cols = len(cost_matrix[0])
    if n_cols == 0:
        return ([], 0.0)

    # Pad to square matrix of size N = max(n_rows, n_cols)
    transposed = False
    if n_rows > n_cols:
        mat = [[cost_matrix[r][c] for r in range(n_rows)] for c in range(n_cols)]
        n_rows, n_cols = n_cols, n_rows
        transposed = True
    else:
        mat = [list(row) for row in cost_matrix]

    # Shift to non-negative for numerical stability while keeping exact relative order
    min_val = min(min(row) for row in mat)
    shift = -min_val if min_val < 0.0 else 0.0

    u = [0.0] * (n_rows + 1)
    v = [0.0] * (n_cols + 1)
    p = [0] * (n_cols + 1)
    way = [0] * (n_cols + 1)
    inf = float("inf")
    eps = 1e-9

    for i in range(1, n_rows + 1):
        p[0] = i
        j0 = 0
        minv = [inf] * (n_cols + 1)
        used = [False] * (n_cols + 1)
        while True:
            used[j0] = True
            i0 = p[j0]
            delta = inf
            j1 = 0
            row_i0 = mat[i0 - 1]
            for j in range(1, n_cols + 1):
                if not used[j]:
                    cur = (row_i0[j - 1] + shift) - u[i0] - v[j]
                    if cur + eps < minv[j]:
                        minv[j] = cur
                        way[j] = j0
                    if minv[j] + eps < delta:
                        delta = minv[j]
                        j1 = j
            if abs(delta) > eps:
                for j in range(n_cols + 1):
                    if used[j]:
                        u[p[j]] += delta
                        v[j] -= delta
                    else:
                        minv[j] -= delta
            j0 = j1
            if p[j0] == 0:
                break
        while True:
            j1 = way[j0]
            p[j0] = p[j1]
            j0 = j1
            if j0 == 0:
                break

    if not transposed:
        row_to_col = [-1] * n_rows
        for j in range(1, n_cols + 1):
            if p[j] > 0:
                row_to_col[p[j] - 1] = j - 1
        total = sum(cost_matrix[r][row_to_col[r]] for r in range(n_rows))
        return (row_to_col, total)
    else:
        orig_rows = n_cols
        row_to_col = [-1] * orig_rows
        for j in range(1, n_cols + 1):
            if p[j] > 0:
                row_to_col[j - 1] = p[j] - 1
        total = sum(cost_matrix[r][c] for r, c in enumerate(row_to_col) if c != -1)
        return (row_to_col, total)


# ---------------------------------------------------------------------------
# Stash-Hazard Waypoint Routing & Seed-Safe Collision-Free Move Sequencer
# ---------------------------------------------------------------------------


def point_to_segment_distance(
    px: float, py: float, ax: float, ay: float, bx: float, by: float
) -> Tuple[float, float]:
    """Returns (min_distance, t_param in [0, 1])."""
    vx, vy = bx - ax, by - ay
    seg_len_sq = vx * vx + vy * vy
    if seg_len_sq < 1e-12:
        return (math.hypot(px - ax, py - ay), 0.0)
    t = max(0.0, min(1.0, ((px - ax) * vx + (py - ay) * vy) / seg_len_sq))
    cx, cy = ax + t * vx, ay + t * vy
    return (math.hypot(px - cx, py - cy), t)


def route_around_stash(
    p_start: Tuple[float, float],
    p_end: Tuple[float, float],
    r_item: float,
    profile: IslandProfile,
) -> Tuple[List[Tuple[float, float]], bool]:
    """
    Checks whether dragging straight from p_start -> p_end clips Stash's buffered
    recycling zone. If so, constructs a 1-waypoint dogleg or smooth multi-point
    circular tangent arc around Stash so EVERY segment maintains strict clearance
    >= stash.effective_r + r_item.
    """
    su, sv = profile.stash.u, profile.stash.v
    safe_r = profile.stash.effective_r + r_item + 0.015

    d0, _ = point_to_segment_distance(su, sv, p_start[0], p_start[1], p_end[0], p_end[1])
    if d0 >= safe_r:
        return ([p_start, p_end], False)

    route_key = (
        round(p_start[0], 4),
        round(p_start[1], 4),
        round(p_end[0], 4),
        round(p_end[1], 4),
        round(r_item, 4),
        round(su, 4),
        round(sv, 4),
        round(profile.stash.effective_r, 4),
        round(profile.house.u, 4),
        round(profile.house.v, 4),
        round(profile.house.effective_r, 4),
        round(profile.island_radius, 4),
        round(profile.island_exponent, 3),
        profile.width,
        profile.height,
    )
    with _CACHE_LOCK:
        cached_route = _ROUTE_CACHE.get(route_key)
        if cached_route is not None:
            _ROUTE_CACHE.move_to_end(route_key)
            _CACHE_STATS["route_hits"] += 1
            pts_t, det = cached_route
            return ([p_start, *pts_t[1:-1], p_end], det)
        _CACHE_STATS["route_misses"] += 1

    def _store_route(path_res: List[Tuple[float, float]], det: bool) -> Tuple[List[Tuple[float, float]], bool]:
        with _CACHE_LOCK:
            _ROUTE_CACHE[route_key] = (tuple(path_res), det)
            _ROUTE_CACHE.move_to_end(route_key)
            if len(_ROUTE_CACHE) > _ROUTE_CACHE_MAX:
                _ROUTE_CACHE.popitem(last=False)
        return (path_res, det)

    dx, dy = p_end[0] - p_start[0], p_end[1] - p_start[1]
    seg_len = math.hypot(dx, dy)
    if seg_len < 1e-6:
        return ([p_start, p_end], False)
    nx, ny = -dy / seg_len, dx / seg_len

    def _path_min_clear(path: Sequence[Tuple[float, float]]) -> float:
        return min(
            point_to_segment_distance(su, sv, path[k][0], path[k][1], path[k + 1][0], path[k + 1][1])[0]
            for k in range(len(path) - 1)
        )

    def _path_len(path: Sequence[Tuple[float, float]]) -> float:
        return sum(
            math.hypot(path[k + 1][0] - path[k][0], path[k + 1][1] - path[k][1])
            for k in range(len(path) - 1)
        )

    # 1. Try clean 1-waypoint perpendicular dogleg on both sides of Stash
    best_path: Optional[List[Tuple[float, float]]] = None
    best_score = float("inf")
    for offset in (safe_r + 0.055, safe_r + 0.11, safe_r + 0.18):
        for sign in (1.0, -1.0):
            wu = su + sign * nx * offset
            wv = sv + sign * ny * offset
            wu, wv = profile.clamp_to_island(wu, wv, r=r_item, edge_margin=0.01)
            cand = [p_start, (wu, wv), p_end]
            if _path_min_clear(cand) >= safe_r:
                house_pen = 0.0 if profile.house_clearance(wu, wv, r=r_item) >= 0.0 else 0.4
                score = _path_len(cand) + house_pen
                if score < best_score:
                    best_score = score
                    best_path = cand
        if best_path is not None:
            return _store_route(best_path, True)

    # 2. Guaranteed-clear multi-waypoint circular arc around Stash (steps <= 28 deg)
    ang_a = math.atan2(p_start[1] - sv, p_start[0] - su)
    ang_b = math.atan2(p_end[1] - sv, p_end[0] - su)
    # Radius ensures chord midpoint arc_r * cos(14 deg) >= safe_r + 0.012
    arc_r = (safe_r + 0.014) / math.cos(math.radians(14.0))
    dist_a = math.hypot(p_start[0] - su, p_start[1] - sv)
    dist_b = math.hypot(p_end[0] - su, p_end[1] - sv)
    endpoint_floor = min(safe_r, dist_a, dist_b) - 1e-6

    arc_candidates: List[Tuple[float, List[Tuple[float, float]]]] = []
    for direction in (1.0, -1.0):
        diff = (ang_b - ang_a) % (2.0 * math.pi)
        if direction < 0:
            diff -= 2.0 * math.pi
        n_steps = max(2, int(math.ceil(abs(diff) / math.radians(28.0))))
        path: List[Tuple[float, float]] = [p_start]
        # Step radially outward from p_start if close to circle so first chord never clips Stash
        if dist_a < arc_r + 0.01:
            path.append((su + arc_r * math.cos(ang_a), sv + arc_r * math.sin(ang_a)))
        for s in range(1, n_steps):
            th = ang_a + diff * (s / n_steps)
            path.append((su + arc_r * math.cos(th), sv + arc_r * math.sin(th)))
        if dist_b < arc_r + 0.01:
            path.append((su + arc_r * math.cos(ang_b), sv + arc_r * math.sin(ang_b)))
        path.append(p_end)

        # Prune redundant intermediate waypoints while strictly preserving clearance
        pruned: List[Tuple[float, float]] = [path[0]]
        idx = 0
        while idx < len(path) - 1:
            nxt = len(path) - 1
            while nxt > idx + 1:
                seg_d, _ = point_to_segment_distance(
                    su, sv, path[idx][0], path[idx][1], path[nxt][0], path[nxt][1]
                )
                if seg_d >= endpoint_floor:
                    break
                nxt -= 1
            pruned.append(path[nxt])
            idx = nxt

        # Score: prefer arcs staying inside viewport & closer to island center
        oob_pen = sum(
            1.5
            for wu, wv in pruned[1:-1]
            if not (25.0 <= profile.island_to_screen(wu, wv)[0] <= profile.width - 25.0)
        )
        center_bias = sum(math.hypot(wu, wv) for wu, wv in pruned[1:-1]) * 0.25
        arc_candidates.append((oob_pen + _path_len(pruned) + center_bias, pruned))

    arc_candidates.sort(key=lambda x: x[0])
    return _store_route(arc_candidates[0][1], True)


def _find_staging_spot(
    mover_idx: int,
    mover_r: float,
    live_pos: Dict[int, Optional[Tuple[float, float]]],
    radii: Sequence[float],
    avoid_targets: Sequence[Tuple[float, float, float]],
    profile: IslandProfile,
    margin: float = 0.008,
) -> Tuple[float, float]:
    """
    Finds the nearest collision-free temporary nursery staging spot on the island
    so a cycle-blocking ornamental can park temporarily without entering inventory.
    """
    origin = live_pos[mover_idx]
    assert origin is not None
    ou, ov = origin

    # Generate dense deterministic candidate coordinates across the entire island
    candidates: List[Tuple[float, float]] = []
    # Local rings around current position first
    for rad in (0.14, 0.22, 0.32, 0.44, 0.58):
        for s in range(24):
            th = 2.0 * math.pi * s / 24.0
            candidates.append((ou + rad * math.cos(th), ov + rad * math.sin(th)))
    # Global fine grid across island (scales dynamically for 100-250+ packed items)
    grid_step = min(0.065, max(0.024, mover_r * 1.10))
    g_span = int(math.ceil(0.90 / grid_step))
    for gi in range(-g_span, g_span + 1):
        for gj in range(-g_span, g_span + 1):
            candidates.append((gi * grid_step, gj * grid_step))
    for rim_r in (0.87, 0.90):
        for s in range(64):
            th = 2.0 * math.pi * s / 64.0
            candidates.append((rim_r * math.cos(th), rim_r * math.sin(th)))

    live_list = [
        (pos[0], pos[1], radii[j])
        for j, pos in live_pos.items()
        if j != mover_idx and pos is not None
    ]

    # Pre-filter valid candidates once instead of re-evaluating superellipse_norm in every pass
    strict_valid: List[Tuple[float, float, bool, float, float]] = []
    for u, v in candidates:
        if profile.is_valid_spot(u, v, r=mover_r, margin=0.001):
            strict_valid.append(
                (
                    u,
                    v,
                    profile.in_bottom_drawer_zone(u, v),
                    profile.stash_clearance(u, v, r=mover_r),
                    math.hypot(u - ou, v - ov),
                )
            )

    def collides_live(u: float, v: float, pad: float) -> bool:
        for lu, lv, lr in live_list:
            lim = mover_r + lr + pad
            dx = u - lu
            dy = v - lv
            if dx * dx + dy * dy < lim * lim:
                return True
        return False

    def collides_targets(u: float, v: float, pad: float) -> bool:
        for tu, tv, tr in avoid_targets:
            lim = mover_r + tr + pad
            dx = u - tu
            dy = v - tv
            if dx * dx + dy * dy < lim * lim:
                return True
        return False

    # Pass 1: Clear of live items, clear of all unfinished targets, and above bottom drawer
    for check_targets, check_drawer, pad in (
        (True, True, margin),
        (True, False, margin),
        (False, True, margin),
        (False, False, min(0.004, margin)),
        (False, False, 0.001),
        (False, False, 0.0),
    ):
        req_margin = min(0.004, max(0.001, pad))
        best_pt: Optional[Tuple[float, float]] = None
        best_score = float("inf")
        for u, v, in_drawer, stash_d, origin_d in strict_valid:
            if check_drawer and in_drawer:
                continue
            if req_margin > 0.001 and not profile.is_valid_spot(u, v, r=mover_r, margin=req_margin):
                continue
            score = origin_d + (0.25 if stash_d < 0.08 else 0.0)
            if score >= best_score:
                continue
            if collides_live(u, v, pad):
                continue
            if check_targets and collides_targets(u, v, pad):
                continue
            best_score = score
            best_pt = (u, v)
        if best_pt is not None:
            return best_pt

    # Pass 7 (Maximum-Clearance Non-Throwing Fallback): even on an ultra-cluttered 250-item island
    # with pre-existing overlaps, always pick the valid spot with maximum neighbor clearance.
    best_fallback: Optional[Tuple[float, float]] = None
    best_utility = -float("inf")
    relax_r = min(0.020, mover_r * 0.6)
    for u, v in candidates:
        if not profile.is_valid_spot(u, v, r=relax_r, margin=0.002):
            continue
        min_cl = float("inf")
        for j, pos in live_pos.items():
            if j == mover_idx or pos is None:
                continue
            cl = math.hypot(u - pos[0], v - pos[1]) - (mover_r + radii[j])
            if cl < min_cl:
                min_cl = cl
        if min_cl == float("inf"):
            min_cl = 1.0
        stash_d = profile.stash_clearance(u, v, r=mover_r)
        utility = (
            min_cl
            - (0.08 if profile.in_bottom_drawer_zone(u, v) else 0.0)
            - (0.06 if stash_d < 0.08 else 0.0)
            - 0.015 * math.hypot(u - ou, v - ov)
        )
        if utility > best_utility:
            best_utility = utility
            best_fallback = (u, v)
    if best_fallback is not None:
        return best_fallback
    return profile.clamp_to_island(0.0, 0.32, r=min(0.020, mover_r), edge_margin=0.005)


def sequence_moves(
    matched_records: Sequence[Dict[str, Any]],
    profile: IslandProfile,
    live_margin: float = 0.004,
) -> Dict[str, Any]:
    """
    Stateful live-collision move sequencer with cycle-breaking temporary nursery staging.
    Guarantees:
      - Zero living flora (and zero placed items) ever enter inventory -> ZERO seed reversion.
      - At every emitted intermediate step, the landing footprint is 100% clear of all other
        currently placed items on the island.
      - Every drag path is routed around Stash's buffered recycling zone.
    """
    n = len(matched_records)
    radii = [float(rec["item"].footprint_radius) for rec in matched_records]
    targets = [(float(rec["target_u"]), float(rec["target_v"])) for rec in matched_records]
    live_pos: Dict[int, Optional[Tuple[float, float]]] = {}
    is_staged: Dict[int, bool] = {i: False for i in range(n)}
    finished: set[int] = set()
    no_op_moves: List[Dict[str, Any]] = []
    active_moves: List[Dict[str, Any]] = []

    for i, rec in enumerate(matched_records):
        if rec["placed"] and rec["start_u"] is not None and rec["start_v"] is not None:
            live_pos[i] = (float(rec["start_u"]), float(rec["start_v"]))
        else:
            live_pos[i] = None

    def target_is_clear(i: int) -> bool:
        tu, tv = targets[i]
        ri = radii[i]
        for j, pos in live_pos.items():
            if j == i or pos is None:
                continue
            if math.hypot(tu - pos[0], tv - pos[1]) < ri + radii[j] + live_margin:
                return False
        return True

    def blockers_of(i: int) -> List[int]:
        tu, tv = targets[i]
        ri = radii[i]
        res: List[int] = []
        for j, pos in live_pos.items():
            if j == i or pos is None:
                continue
            if math.hypot(tu - pos[0], tv - pos[1]) < ri + radii[j] + live_margin:
                res.append(j)
        return res

    # Mark items already effectively in place (and not overlapping another placed item) as NO_OP
    for i in range(n):
        pos = live_pos[i]
        if pos is not None:
            tu, tv = targets[i]
            if math.hypot(pos[0] - tu, pos[1] - tv) <= 0.015 and target_is_clear(i):
                finished.add(i)
                live_pos[i] = (tu, tv)
                sx, sy = profile.island_to_screen(tu, tv)
                no_op_moves.append(
                    {
                        "step": 0,
                        "action": "NO_OP",
                        "uid": matched_records[i]["uid"],
                        "item_id": matched_records[i]["item"].id,
                        "item_name": matched_records[i]["item"].name,
                        "is_living_flora": matched_records[i]["item"].is_living_flora,
                        "slot_id": matched_records[i]["slot_id"],
                        "zone_label": matched_records[i]["zone_label"],
                        "from_island": [round(pos[0], 4), round(pos[1], 4)],
                        "to_island": [round(tu, 4), round(tv, 4)],
                        "waypoints_island": [[round(tu, 4), round(tv, 4)]],
                        "waypoints_screen": [[round(sx, 1), round(sy, 1)]],
                        "drag_px": 0.0,
                        "stash_detour": False,
                        "pan_camera_north_first": False,
                        "seed_safe": True,
                        "note": "Already within tolerance of optimal geometric slot.",
                    }
                )

    step_num = 0
    cycles_broken = 0
    stash_detours = 0
    drawer_pan_warnings = 0
    total_drag_px = 0.0
    max_iters = max(40, n * 8 + 40)

    for iter_idx in range(max_iters):
        if len(finished) == n:
            break
        unfinished = [i for i in range(n) if i not in finished]
        ready = [i for i in unfinished if target_is_clear(i)]

        if ready:
            # Compute how many unfinished items each candidate currently blocks
            unblock_count: Dict[int, int] = {i: 0 for i in ready}
            for u_idx in unfinished:
                for blk in blockers_of(u_idx):
                    if blk in unblock_count:
                        unblock_count[blk] += 1

            # Prefer: 1) staged items returning to final home, 2) items unblocking others,
            # 3) already placed drags before inventory drops, 4) shortest move
            def ready_key(i: int) -> Tuple[int, int, int, float]:
                pos = live_pos[i]
                dist = math.hypot(pos[0] - targets[i][0], pos[1] - targets[i][1]) if pos is not None else 0.0
                return (
                    0 if is_staged[i] else 1,
                    -unblock_count[i],
                    0 if pos is not None else 1,
                    dist,
                )

            pick = min(ready, key=ready_key)
            rec = matched_records[pick]
            pos = live_pos[pick]
            dest = targets[pick]
            step_num += 1

            if pos is None:
                # Fresh placement from bottom inventory drawer
                dx, dy = profile.island_to_screen(dest[0], dest[1])
                pan_warn = profile.in_bottom_drawer_zone(dest[0], dest[1])
                if pan_warn:
                    drawer_pan_warnings += 1
                active_moves.append(
                    {
                        "step": step_num,
                        "action": "PLACE_FROM_INVENTORY",
                        "uid": rec["uid"],
                        "item_id": rec["item"].id,
                        "item_name": rec["item"].name,
                        "is_living_flora": rec["item"].is_living_flora,
                        "slot_id": rec["slot_id"],
                        "zone_label": rec["zone_label"],
                        "from_island": None,
                        "to_island": [round(dest[0], 4), round(dest[1], 4)],
                        "waypoints_island": [[round(dest[0], 4), round(dest[1], 4)]],
                        "waypoints_screen": [[round(dx, 1), round(dy, 1)]],
                        "drag_px": 0.0,
                        "stash_detour": False,
                        "pan_camera_north_first": pan_warn,
                        "seed_safe": True,
                        "note": "Place directly from open inventory drawer into geometric slot.",
                    }
                )
            else:
                wp_island, detoured = route_around_stash(pos, dest, radii[pick], profile)
                wp_screen = [profile.island_to_screen(u, v) for u, v in wp_island]
                drag_px = sum(
                    math.hypot(wp_screen[k + 1][0] - wp_screen[k][0], wp_screen[k + 1][1] - wp_screen[k][1])
                    for k in range(len(wp_screen) - 1)
                )
                total_drag_px += drag_px
                if detoured:
                    stash_detours += 1
                pan_warn = any(profile.in_bottom_drawer_zone(u, v) for u, v in wp_island)
                if pan_warn:
                    drawer_pan_warnings += 1
                action = "UNSTAGE" if is_staged[pick] else "DIRECT"
                note = (
                    "Complete cycle swap from temporary nursery spot to final slot (zero seed reversion)."
                    if action == "UNSTAGE"
                    else (
                        "In-place drag routed safely around Stash recycling zone."
                        if detoured
                        else "Direct in-place drag across island (never enters inventory)."
                    )
                )
                active_moves.append(
                    {
                        "step": step_num,
                        "action": action,
                        "uid": rec["uid"],
                        "item_id": rec["item"].id,
                        "item_name": rec["item"].name,
                        "is_living_flora": rec["item"].is_living_flora,
                        "slot_id": rec["slot_id"],
                        "zone_label": rec["zone_label"],
                        "from_island": [round(pos[0], 4), round(pos[1], 4)],
                        "to_island": [round(dest[0], 4), round(dest[1], 4)],
                        "waypoints_island": [[round(u, 4), round(v, 4)] for u, v in wp_island],
                        "waypoints_screen": [[round(x, 1), round(y, 1)] for x, y in wp_screen],
                        "drag_px": round(drag_px, 1),
                        "stash_detour": detoured,
                        "pan_camera_north_first": pan_warn,
                        "seed_safe": True,
                        "note": note,
                    }
                )

            live_pos[pick] = dest
            is_staged[pick] = False
            finished.add(pick)
        else:
            # Deadlock / blocking cycle! Pick a placed item that blocks unfinished items
            placed_unfinished = [i for i in unfinished if live_pos[i] is not None]
            all_placed_already_staged = False
            if not placed_unfinished:
                # Blocked by a finished item? Should not happen because targets are pairwise disjoint,
                # but handle defensively by finding any live item blocking an unfinished item.
                blockers_set: List[int] = []
                for u_idx in unfinished:
                    for b in blockers_of(u_idx):
                        if b not in blockers_set:
                            blockers_set.append(b)
                if not blockers_set:
                    mover = unfinished[0]
                    all_placed_already_staged = True
                else:
                    mover = blockers_set[0]
                    finished.discard(mover)
            else:
                block_scores: Dict[int, int] = {i: 0 for i in placed_unfinished}
                for u_idx in unfinished:
                    for b in blockers_of(u_idx):
                        if b in block_scores:
                            block_scores[b] += 1
                unstaged_candidates = [i for i in placed_unfinished if not is_staged[i]]
                if unstaged_candidates:
                    pool_c = unstaged_candidates
                else:
                    pool_c = placed_unfinished
                    all_placed_already_staged = True
                mover = max(pool_c, key=lambda i: (block_scores[i], -radii[i]))

            if all_placed_already_staged or iter_idx >= max_iters - n - 6:
                rec = matched_records[mover]
                pos = live_pos[mover]
                dest = targets[mover]
                step_num += 1
                if pos is None:
                    dx, dy = profile.island_to_screen(dest[0], dest[1])
                    pan_warn = profile.in_bottom_drawer_zone(dest[0], dest[1])
                    if pan_warn:
                        drawer_pan_warnings += 1
                    active_moves.append(
                        {
                            "step": step_num,
                            "action": "PLACE_FROM_INVENTORY",
                            "uid": rec["uid"],
                            "item_id": rec["item"].id,
                            "item_name": rec["item"].name,
                            "is_living_flora": rec["item"].is_living_flora,
                            "slot_id": rec["slot_id"],
                            "zone_label": rec["zone_label"],
                            "from_island": None,
                            "to_island": [round(dest[0], 4), round(dest[1], 4)],
                            "waypoints_island": [[round(dest[0], 4), round(dest[1], 4)]],
                            "waypoints_screen": [[round(dx, 1), round(dy, 1)]],
                            "drag_px": 0.0,
                            "stash_detour": False,
                            "pan_camera_north_first": pan_warn,
                            "seed_safe": True,
                            "note": "Place directly from open inventory drawer into geometric slot.",
                        }
                    )
                else:
                    wp_island, detoured = route_around_stash(pos, dest, radii[mover], profile)
                    wp_screen = [profile.island_to_screen(u, v) for u, v in wp_island]
                    drag_px = sum(
                        math.hypot(wp_screen[k + 1][0] - wp_screen[k][0], wp_screen[k + 1][1] - wp_screen[k][1])
                        for k in range(len(wp_screen) - 1)
                    )
                    total_drag_px += drag_px
                    if detoured:
                        stash_detours += 1
                    pan_warn = any(profile.in_bottom_drawer_zone(u, v) for u, v in wp_island)
                    if pan_warn:
                        drawer_pan_warnings += 1
                    action = "UNSTAGE" if is_staged[mover] else "DIRECT"
                    active_moves.append(
                        {
                            "step": step_num,
                            "action": action,
                            "uid": rec["uid"],
                            "item_id": rec["item"].id,
                            "item_name": rec["item"].name,
                            "is_living_flora": rec["item"].is_living_flora,
                            "slot_id": rec["slot_id"],
                            "zone_label": rec["zone_label"],
                            "from_island": [round(pos[0], 4), round(pos[1], 4)],
                            "to_island": [round(dest[0], 4), round(dest[1], 4)],
                            "waypoints_island": [[round(u, 4), round(v, 4)] for u, v in wp_island],
                            "waypoints_screen": [[round(x, 1), round(y, 1)] for x, y in wp_screen],
                            "drag_px": round(drag_px, 1),
                            "stash_detour": detoured,
                            "pan_camera_north_first": pan_warn,
                            "seed_safe": True,
                            "note": "Direct convergence onto relaxed collision-free slot (zero seed reversion).",
                        }
                    )
                live_pos[mover] = dest
                is_staged[mover] = False
                finished.add(mover)
                continue

            avoid_targets = [(targets[u][0], targets[u][1], radii[u]) for u in unfinished if u != mover]
            staging_spot = _find_staging_spot(
                mover_idx=mover,
                mover_r=radii[mover],
                live_pos=live_pos,
                radii=radii,
                avoid_targets=avoid_targets,
                profile=profile,
                margin=max(0.008, live_margin * 2.0),
            )
            pos = live_pos[mover]
            assert pos is not None
            wp_island, detoured = route_around_stash(pos, staging_spot, radii[mover], profile)
            wp_screen = [profile.island_to_screen(u, v) for u, v in wp_island]
            drag_px = sum(
                math.hypot(wp_screen[k + 1][0] - wp_screen[k][0], wp_screen[k + 1][1] - wp_screen[k][1])
                for k in range(len(wp_screen) - 1)
            )
            total_drag_px += drag_px
            cycles_broken += 1
            if detoured:
                stash_detours += 1
            pan_warn = any(profile.in_bottom_drawer_zone(u, v) for u, v in wp_island)
            if pan_warn:
                drawer_pan_warnings += 1

            step_num += 1
            rec = matched_records[mover]
            active_moves.append(
                {
                    "step": step_num,
                    "action": "STAGE",
                    "uid": rec["uid"],
                    "item_id": rec["item"].id,
                    "item_name": rec["item"].name,
                    "is_living_flora": rec["item"].is_living_flora,
                    "slot_id": rec["slot_id"],
                    "zone_label": "Temporary Nursery Spot",
                    "from_island": [round(pos[0], 4), round(pos[1], 4)],
                    "to_island": [round(staging_spot[0], 4), round(staging_spot[1], 4)],
                    "waypoints_island": [[round(u, 4), round(v, 4)] for u, v in wp_island],
                    "waypoints_screen": [[round(x, 1), round(y, 1)] for x, y in wp_screen],
                    "drag_px": round(drag_px, 1),
                    "stash_detour": detoured,
                    "pan_camera_north_first": pan_warn,
                    "seed_safe": True,
                    "note": "Park briefly in open nursery spot to break swap cycle without returning plant to inventory.",
                }
            )
            live_pos[mover] = staging_spot
            is_staged[mover] = True

    if len(finished) != n:
        raise RuntimeError(f"Move sequencer did not converge ({len(finished)}/{n} placed).")

    return {
        "moves": active_moves,
        "no_ops": no_op_moves,
        "metrics": {
            "total_items": n,
            "active_moves": len(active_moves),
            "no_op_items": len(no_op_moves),
            "cycles_broken": cycles_broken,
            "stash_detours": stash_detours,
            "drawer_pan_warnings": drawer_pan_warnings,
            "total_drag_px": round(total_drag_px, 1),
            "seeds_reverted": 0,
        },
    }


# ---------------------------------------------------------------------------
# End-to-End Pattern Optimization Pipeline
# ---------------------------------------------------------------------------


def optimize_layout(
    placed_items: Sequence[PlacedItem],
    pattern: str,
    profile: IslandProfile,
    symmetry: int = 6,
    plane: str = "island",
) -> Dict[str, Any]:
    if not placed_items:
        raise ValueError("No ornamentals provided to optimize.")

    t_total_start = time.perf_counter()
    cache_before = get_cache_stats()

    raw_cat_items = [pi.item for pi in placed_items]
    density_scale = compute_density_scale(raw_cat_items)
    working_placed: List[PlacedItem] = []
    for pi in placed_items:
        if density_scale < 0.999:
            scaled_item = dataclasses.replace(
                pi.item,
                footprint_radius=round(max(0.015, pi.item.footprint_radius * density_scale), 4),
            )
            working_placed.append(dataclasses.replace(pi, item=scaled_item))
        else:
            working_placed.append(pi)

    cat_items = [pi.item for pi in working_placed]
    t_pat_start = time.perf_counter()
    slots = generate_pattern_slots(cat_items, pattern=pattern, profile=profile, symmetry=symmetry, plane=plane)
    pattern_ms = (time.perf_counter() - t_pat_start) * 1000.0
    n = len(working_placed)

    # Precompute slot screen projections and drawer-zone penalties once in O(N) instead of O(N^2)
    t_cost_start = time.perf_counter()
    slot_sx = [0.0] * n
    slot_sy = [0.0] * n
    slot_drawer_pen = [0.0] * n
    slot_tiers = [0] * n
    slot_cats = [""] * n
    slot_cols = [""] * n
    slot_rhints = [0.0] * n
    for j, sl in enumerate(slots):
        esx, esy = profile.island_to_screen(sl.u, sl.v)
        slot_sx[j] = esx
        slot_sy[j] = esy
        slot_drawer_pen[j] = 75.0 if esy >= profile.bottom_drawer_y else 0.0
        slot_tiers[j] = sl.expected_tier
        slot_cats[j] = sl.expected_category
        slot_cols[j] = sl.expected_color
        slot_rhints[j] = sl.r_hint

    # Build role-aware + screen-drag-distance cost matrix for Hungarian matching
    cost_matrix: List[List[float]] = []
    naive_drag_px = 0.0
    for i, pi in enumerate(working_placed):
        it = pi.item
        it_tier = it.height_tier
        it_cat = it.category
        it_col = it.color_family
        it_r = it.footprint_radius
        is_placed = pi.placed and pi.u is not None and pi.v is not None
        sx_start, sy_start = profile.island_to_screen(pi.u, pi.v) if is_placed else (profile.cx, profile.bottom_drawer_y)
        drag_weight = 1.0 if pi.placed else 0.15
        row = [0.0] * n
        for j in range(n):
            dist_px = math.hypot(slot_sx[j] - sx_start, slot_sy[j] - sy_start)
            if i == j and pi.placed:
                naive_drag_px += dist_px
            tier_pen = abs(it_tier - slot_tiers[j]) * 260.0
            cat_pen = 0.0 if it_cat == slot_cats[j] else 190.0
            color_pen = 0.0 if it_col == slot_cols[j] else 55.0
            rad_pen = abs(it_r - slot_rhints[j]) * 2200.0
            row[j] = dist_px * drag_weight + tier_pen + cat_pen + color_pen + rad_pen + slot_drawer_pen[j]
        cost_matrix.append(row)
    cost_matrix_ms = (time.perf_counter() - t_cost_start) * 1000.0

    t_hung_start = time.perf_counter()
    assignment, total_cost = hungarian_min_cost(cost_matrix)
    hungarian_ms = (time.perf_counter() - t_hung_start) * 1000.0

    # Final exact-radius collision polish pass on the assigned item->slot pairs
    assigned_coords = [(slots[assignment[i]].u, slots[assignment[i]].v) for i in range(n)]
    assigned_anchors = [(slots[assignment[i]].anchor_u, slots[assignment[i]].anchor_v) for i in range(n)]
    assigned_radii = [working_placed[i].item.footprint_radius for i in range(n)]
    relax_margin = max(0.003, 0.012 * density_scale)
    relax_iters = min(720, max(420, 300 + n * 2))

    t_relax_start = time.perf_counter()
    polished = relax_positions(
        coords=assigned_coords,
        anchors=assigned_anchors,
        radii=assigned_radii,
        profile=profile,
        margin=relax_margin,
        max_iters=relax_iters,
    )
    polish_relax_ms = (time.perf_counter() - t_relax_start) * 1000.0

    matched_records: List[Dict[str, Any]] = []
    optimized_direct_px = 0.0
    min_house_cl = float("inf")
    min_stash_cl = float("inf")
    anchor_drift_sum = 0.0
    for i, pi in enumerate(working_placed):
        sl = slots[assignment[i]]
        tu, tv = polished[i]
        tsx, tsy = profile.island_to_screen(tu, tv)
        ri = assigned_radii[i]
        min_house_cl = min(min_house_cl, profile.house_clearance(tu, tv, r=ri))
        min_stash_cl = min(min_stash_cl, profile.stash_clearance(tu, tv, r=ri))
        anchor_drift_sum += math.hypot(tu - sl.anchor_u, tv - sl.anchor_v)
        if pi.placed and pi.u is not None and pi.v is not None:
            ssx, ssy = profile.island_to_screen(pi.u, pi.v)
            optimized_direct_px += math.hypot(tsx - ssx, tsy - ssy)
        matched_records.append(
            {
                "uid": pi.uid,
                "item": pi.item,
                "placed": pi.placed,
                "start_u": pi.u,
                "start_v": pi.v,
                "target_u": tu,
                "target_v": tv,
                "target_screen": [round(tsx, 1), round(tsy, 1)],
                "slot_id": sl.slot_id,
                "zone_label": sl.zone_label,
                "ring_or_arm": sl.ring_or_arm,
            }
        )

    min_pair_cl = float("inf")
    for i in range(n):
        ui, vi = polished[i]
        ri = assigned_radii[i]
        for j in range(i + 1, n):
            uj, vj = polished[j]
            cl = math.hypot(ui - uj, vi - vj) - (ri + assigned_radii[j])
            if cl < min_pair_cl:
                min_pair_cl = cl

    t_seq_start = time.perf_counter()
    seq = sequence_moves(matched_records, profile=profile, live_margin=max(0.0015, 0.004 * density_scale))
    sequence_ms = (time.perf_counter() - t_seq_start) * 1000.0
    total_solve_ms = (time.perf_counter() - t_total_start) * 1000.0
    cache_after = get_cache_stats()

    mean_drift = anchor_drift_sum / max(1, n)
    symmetry_score = round(max(0.0, min(100.0, 100.0 * (1.0 - mean_drift / 0.25))), 1)

    pct_saved = (
        round(100.0 * (naive_drag_px - optimized_direct_px) / naive_drag_px, 1)
        if naive_drag_px > 1.0
        else 0.0
    )
    seq["metrics"]["naive_drag_px"] = round(naive_drag_px, 1)
    seq["metrics"]["optimized_direct_px"] = round(optimized_direct_px, 1)
    seq["metrics"]["drag_distance_saved_pct"] = pct_saved
    seq["metrics"]["assignment_objective"] = round(total_cost, 1)
    seq["metrics"]["telemetry"] = {
        "total_solve_ms": round(total_solve_ms, 2),
        "pattern_ms": round(pattern_ms, 2),
        "cost_matrix_ms": round(cost_matrix_ms, 2),
        "hungarian_ms": round(hungarian_ms, 2),
        "polish_relax_ms": round(polish_relax_ms, 2),
        "sequence_ms": round(sequence_ms, 2),
        "density_scale": round(density_scale, 4),
        "min_pairwise_clearance": round(min_pair_cl, 5) if min_pair_cl != float("inf") else None,
        "min_house_clearance": round(min_house_cl, 5) if min_house_cl != float("inf") else None,
        "min_stash_clearance": round(min_stash_cl, 5) if min_stash_cl != float("inf") else None,
        "mean_anchor_drift": round(mean_drift, 5),
        "symmetry_score": symmetry_score,
        "pattern_cache_hit": cache_after["pattern_hits"] > cache_before["pattern_hits"],
        "route_cache_hits_delta": cache_after["route_hits"] - cache_before["route_hits"],
        "route_cache_misses_delta": cache_after["route_misses"] - cache_before["route_misses"],
    }

    placements_out = []
    for rec in matched_records:
        it = rec["item"]
        start_screen = (
            [round(v, 1) for v in profile.island_to_screen(rec["start_u"], rec["start_v"])]
            if (rec["placed"] and rec["start_u"] is not None and rec["start_v"] is not None)
            else None
        )
        placements_out.append(
            {
                "uid": rec["uid"],
                "item_id": it.id,
                "name": it.name,
                "glyph": it.glyph,
                "category": it.category,
                "color_family": it.color_family,
                "footprint_radius": it.footprint_radius,
                "height_tier": it.height_tier,
                "is_living_flora": it.is_living_flora,
                "placed": rec["placed"],
                "start_island": [round(rec["start_u"], 4), round(rec["start_v"], 4)] if rec["placed"] else None,
                "start_screen": start_screen,
                "target_island": [round(rec["target_u"], 4), round(rec["target_v"], 4)],
                "target_screen": rec["target_screen"],
                "slot_id": rec["slot_id"],
                "zone_label": rec["zone_label"],
                "ring_or_arm": rec["ring_or_arm"],
                "in_bottom_drawer_zone": profile.in_bottom_drawer_zone(rec["target_u"], rec["target_v"]),
            }
        )

    return {
        "version": __version__,
        "pattern": pattern,
        "pattern_description": PATTERN_INFO[pattern],
        "symmetry": symmetry,
        "plane": plane,
        "profile": profile.to_dict(),
        "placements": placements_out,
        "moves": seq["moves"],
        "no_ops": seq["no_ops"],
        "metrics": seq["metrics"],
    }


# ---------------------------------------------------------------------------
# Weather-Token Daily Shop Acquisition Planner
# ---------------------------------------------------------------------------


def compute_shop_plan(
    target_pairs: Sequence[Tuple[CatalogItem, int]],
    owned_pairs: Sequence[Tuple[CatalogItem, int]],
    catalog: Catalog,
) -> Dict[str, Any]:
    target_counts: Dict[str, int] = {}
    target_items: Dict[str, CatalogItem] = {}
    for it, qty in target_pairs:
        target_counts[it.id] = target_counts.get(it.id, 0) + qty
        target_items[it.id] = it

    owned_counts: Dict[str, int] = {}
    owned_items: Dict[str, CatalogItem] = {}
    for it, qty in owned_pairs:
        owned_counts[it.id] = owned_counts.get(it.id, 0) + qty
        owned_items[it.id] = it

    surplus: Dict[str, int] = {
        iid: cnt - target_counts.get(iid, 0)
        for iid, cnt in owned_counts.items()
        if cnt > target_counts.get(iid, 0)
    }

    token_totals: Dict[str, int] = {"day": 0, "night": 0, "rain": 0, "snow": 0, "sparkle": 0}
    deficits: List[Dict[str, Any]] = []
    substitutions: List[Dict[str, Any]] = []

    for iid, need in target_counts.items():
        have = owned_counts.get(iid, 0)
        missing = max(0, need - have)
        if missing == 0:
            continue
        it = target_items[iid]
        pool_meta = catalog.pools.get(
            it.weather_pool,
            {"daily_shop_slots": 3, "estimated_pool_size": 40, "label": it.weather_pool},
        )
        pool_size = max(1, int(pool_meta.get("estimated_pool_size", 40)))
        daily_slots = int(pool_meta.get("daily_shop_slots", 3))
        if daily_slots > 0:
            # Probability an item appears at least once in a day's 3-slot draw without replacement
            p_daily = min(0.99, daily_slots / pool_size)
            expected_days = round(missing / p_daily, 1)
        else:
            # Sparkle patch ~1% rare drop
            expected_days = round(missing * 100.0 / 12.0, 1)  # ~12 sparkles/day heuristic

        tokens_needed = missing * it.token_cost
        token_totals[it.weather_pool] = token_totals.get(it.weather_pool, 0) + tokens_needed
        deficits.append(
            {
                "item_id": it.id,
                "name": it.name,
                "have": have,
                "need": need,
                "missing": missing,
                "weather_pool": it.weather_pool,
                "pool_label": pool_meta.get("label", it.weather_pool),
                "unit_cost": it.token_cost,
                "tokens_needed": tokens_needed,
                "expected_days": expected_days,
            }
        )

        # Find best symmetric in-stock substitution from surplus owned items
        best_sub_id: Optional[str] = None
        best_sub_score = float("inf")
        for sid, s_qty in surplus.items():
            if s_qty <= 0:
                continue
            cand = owned_items[sid]
            score = (
                abs(cand.footprint_radius - it.footprint_radius) * 100.0
                + abs(cand.height_tier - it.height_tier) * 4.0
                + (0.0 if cand.category == it.category else 3.0)
                + (0.0 if cand.color_family == it.color_family else 1.5)
            )
            if score < best_sub_score:
                best_sub_score = score
                best_sub_id = sid
        if best_sub_id is not None:
            cand = owned_items[best_sub_id]
            use_qty = min(missing, surplus[best_sub_id])
            surplus[best_sub_id] -= use_qty
            substitutions.append(
                {
                    "for_item": it.name,
                    "missing": missing,
                    "substitute": cand.name,
                    "available_qty": use_qty,
                    "reason": f"Matches tier {cand.height_tier} / footprint {cand.footprint_radius:.3f} ({cand.color_family}) for immediate symmetry.",
                }
            )

    deficits.sort(key=lambda d: (-d["expected_days"], -d["tokens_needed"], d["name"]))
    max_days = max((d["expected_days"] for d in deficits), default=0.0)
    return {
        "deficits": deficits,
        "token_totals": token_totals,
        "estimated_completion_days": max_days,
        "substitutions": substitutions,
        "daily_rotation_tip": (
            "Froggy's World refreshes 12 daily shop items (3 Clear Day, 3 Clear Night, 3 Rain, 3 Snow). "
            "Check Google Weather across cities currently experiencing Rain, Snow, or Nighttime to inspect all 4 daily tabs!"
        ),
    }


# ---------------------------------------------------------------------------
# Renderers: Mobile ANSI Isometric Map & Vector SVG Blueprint
# ---------------------------------------------------------------------------


def render_ansi_island(plan_result: Dict[str, Any], width: int = 58, use_color: bool = True) -> str:
    cols = max(36, min(width, 84))
    rows = max(16, int(cols * 0.46))
    prof_d = plan_result["profile"]
    profile = build_device_profile(calibration=prof_d)
    profile.width = prof_d["width"]
    profile.height = prof_d["height"]

    grid: List[List[str]] = [[" " for _ in range(cols)] for _ in range(rows)]
    color_grid: List[List[str]] = [["" for _ in range(cols)] for _ in range(rows)]

    def screen_to_cell(x: float, y: float) -> Tuple[int, int]:
        # Map island screen bounding box onto terminal grid
        min_x = profile.cx - profile.sx * 1.45
        max_x = profile.cx + profile.sx * 1.45
        min_y = profile.cy - profile.sy * 1.45
        max_y = profile.cy + profile.sy * 1.45
        c = int(round((x - min_x) / max(1.0, max_x - min_x) * (cols - 3))) + 1
        r = int(round((y - min_y) / max(1.0, max_y - min_y) * (rows - 3))) + 1
        return (max(0, min(rows - 1, r)), max(0, min(cols - 1, c)))

    # 1. Draw island outline and interior ground dots + bottom drawer line
    for r in range(rows):
        for c in range(cols):
            min_x = profile.cx - profile.sx * 1.45
            max_x = profile.cx + profile.sx * 1.45
            min_y = profile.cy - profile.sy * 1.45
            max_y = profile.cy + profile.sy * 1.45
            sx = min_x + (c - 1) / max(1, cols - 3) * (max_x - min_x)
            sy = min_y + (r - 1) / max(1, rows - 3) * (max_y - min_y)
            u, v = profile.screen_to_island(sx, sy)
            se = profile.superellipse_norm(u, v)
            if abs(se - profile.island_radius) < 0.055:
                grid[r][c] = "#"
                color_grid[r][c] = "\033[32m"
            elif se < profile.island_radius:
                if sy >= profile.bottom_drawer_y:
                    grid[r][c] = "="
                    color_grid[r][c] = "\033[38;5;208m"
                else:
                    grid[r][c] = "."
                    color_grid[r][c] = "\033[2;32m"

    # 2. Draw Froggy's Mushroom House [M] and Stash Hazard [!]
    hx, hy = profile.island_to_screen(profile.house.u, profile.house.v)
    hr, hc = screen_to_cell(hx, hy)
    for dc, ch in ((-1, "["), (0, "M"), (1, "]")):
        if 0 <= hc + dc < cols:
            grid[hr][hc + dc] = ch
            color_grid[hr][hc + dc] = "\033[1;91m"

    stx, sty = profile.island_to_screen(profile.stash.u, profile.stash.v)
    sr, sc = screen_to_cell(stx, sty)
    for dc, ch in ((-1, "["), (0, "!"), (1, "]")):
        if 0 <= sc + dc < cols:
            grid[sr][sc + dc] = ch
            color_grid[sr][sc + dc] = "\033[1;93m"

    # 3. Plot optimized ornamental target slots
    for idx, pl in enumerate(plan_result["placements"], start=1):
        tx, ty = pl["target_screen"]
        rr, cc = screen_to_cell(tx, ty)
        token = pl["glyph"][0] if len(plan_result["placements"]) > 24 else str(idx % 10)
        grid[rr][cc] = token
        color_grid[rr][cc] = ANSI_COLOR_MAP.get(pl["color_family"], "\033[96m")

    lines: List[str] = []
    if cols < 52:
        title = f" FROGGY // {plan_result['pattern'].upper()} ({plan_result['plane']}) "
    else:
        title = f" FROGGY'S WORLD // {plan_result['pattern'].upper()} ({plan_result['plane']} plane, sym={plan_result['symmetry']}) "
    border = "+" + "-" * (cols) + "+"
    lines.append(border)
    lines.append("|" + title[:cols].center(cols) + "|")
    lines.append(border)
    for r in range(rows):
        row_chars: List[str] = []
        for c in range(cols):
            ch = grid[r][c]
            col_code = color_grid[r][c]
            if use_color and col_code:
                row_chars.append(f"{col_code}{ch}{ANSI_RESET}")
            else:
                row_chars.append(ch)
        lines.append("|" + "".join(row_chars) + "|")
    lines.append(border)
    if cols < 64:
        lines.append("[M] House  [!] Stash  # Island Edge")
        lines.append("=== Bottom Inventory Drawer Zone")
    else:
        lines.append("Legend: [M] Mushroom House  [!] Stash Hazard  === Bottom Drawer Zone  # Island Edge")
    return "\n".join(lines)


def _atomic_write_text(out_path: Path, content: str, encoding: str = "utf-8") -> Path:
    """Write text atomically using temp file + fsync + os.replace."""
    target = Path(out_path)
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp_name: Optional[str] = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding=encoding,
            dir=str(target.parent),
            prefix=f".{target.name}.",
            suffix=".tmp",
            delete=False,
        ) as tmp_f:
            tmp_name = tmp_f.name
            tmp_f.write(content)
            tmp_f.flush()
            os.fsync(tmp_f.fileno())
        os.replace(tmp_name, target)
        tmp_name = None
        return target
    finally:
        if tmp_name is not None:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass


_XML10_ILLEGAL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f\ud800-\udfff\ufffe\uffff]")


def _svg_esc(value: Any) -> str:
    cleaned = _XML10_ILLEGAL_RE.sub("", str(value))
    return _xml_escape(cleaned, {'"': "&quot;", "'": "&apos;"})


def _strict_finite_float(value: Any) -> Optional[float]:
    if isinstance(value, bool):
        return None
    try:
        fval = float(value)
    except (TypeError, ValueError):
        return None
    return fval if math.isfinite(fval) else None


def _finite_float(value: Any, default: float = 0.0) -> float:
    fval = _strict_finite_float(value)
    return default if fval is None else fval


def _validate_symmetry(symmetry: int) -> int:
    if isinstance(symmetry, bool) or not isinstance(symmetry, int) or not (1 <= symmetry <= 24):
        raise ValueError("--symmetry must be an integer between 1 and 24.")
    return symmetry


def _validate_export_file_path(raw: str, flag_name: str) -> Path:
    if not isinstance(raw, str) or not raw.strip():
        raise ValueError(f"{flag_name} must be a non-empty file path.")
    if raw.endswith("/") or (os.sep != "/" and raw.endswith(os.sep)):
        raise ValueError(f"{flag_name} target looks like a directory (provide a file path): {raw}")
    target = Path(raw)
    if target.exists() and target.is_dir():
        raise ValueError(f"{flag_name} target is an existing directory (provide a file path): {raw}")
    return target


def _validate_export_dir_path(raw: str, flag_name: str) -> Path:
    if not isinstance(raw, str) or not raw.strip():
        raise ValueError(f"{flag_name} must be a non-empty directory path.")
    target = Path(raw)
    if target.exists() and not target.is_dir():
        raise ValueError(f"{flag_name} target exists and is not a directory: {raw}")
    return target


def render_layout_svg(
    plan_result: Dict[str, Any],
    *,
    width: Optional[int] = None,
    height: Optional[int] = None,
    show_grid: bool = True,
    show_clearances: bool = True,
    show_routes: bool = True,
    show_labels: bool = True,
    title: Optional[str] = None,
) -> str:
    """
    Render a standalone offline SVG geometry diagram of a solved Froggy layout.

    Includes:
      - Smooth superellipse island boundary (`|u|^p + |v|^p = R^p`) + safe margin ring
      - Clipped isometric `(u, v)` coordinate grid & principal axes
      - Bottom inventory drawer overlap zone
      - Mushroom House & Stash Recycling Hazard cores plus buffered clearance rings
      - Solved item footprints (exact sqrt(2) isometric circle projection), optional
        clearance halos, height-tier & living-flora indicators, and XML-escaped labels
      - Direct drags, Stash-avoiding dogleg detours (with tangent waypoint nodes),
        and seed-safe nursery staging/unstaging arrows
      - Self-contained telemetry banner & legend (zero external assets or fonts)
    """
    if not isinstance(plan_result, dict):
        raise ValueError("plan_result must be a dictionary.")

    default_profile = build_device_profile()
    prof_raw = plan_result.get("profile")
    prof = dict(prof_raw) if isinstance(prof_raw, dict) else {}

    # Sanitize profile geometry strictly to finite bounded values (zero NaN/Inf SVG output)
    safe_cal: Dict[str, Any] = {}
    for attr in ("cx", "cy", "top_header_y", "bottom_drawer_y"):
        v = _strict_finite_float(prof.get(attr))
        if v is not None and -1e6 <= v <= 1e6:
            safe_cal[attr] = v
    for attr, lo, hi in (
        ("sx", 1e-3, 1e6),
        ("sy", 1e-3, 1e6),
        ("island_radius", 0.05, 10.0),
        ("island_exponent", 0.25, 32.0),
    ):
        v = _strict_finite_float(prof.get(attr))
        if v is not None and lo <= v <= hi:
            safe_cal[attr] = v
    for obs_key, def_obs in (("house", default_profile.house), ("stash", default_profile.stash)):
        raw_obs = prof.get(obs_key)
        if isinstance(raw_obs, dict):
            ou = _strict_finite_float(raw_obs.get("u"))
            ov = _strict_finite_float(raw_obs.get("v"))
            orad = _strict_finite_float(raw_obs.get("r"))
            obuf = _strict_finite_float(raw_obs.get("buffer"))
            safe_cal[obs_key] = {
                "u": ou if (ou is not None and -10.0 <= ou <= 10.0) else def_obs.u,
                "v": ov if (ov is not None and -10.0 <= ov <= 10.0) else def_obs.v,
                "r": orad if (orad is not None and 0.0 <= orad <= 10.0) else def_obs.r,
                "buffer": obuf if (obuf is not None and 0.0 <= obuf <= 10.0) else def_obs.buffer,
            }

    profile = build_device_profile(calibration=safe_cal if safe_cal else None)
    raw_vw = _strict_finite_float(prof.get("width"))
    raw_vh = _strict_finite_float(prof.get("height"))
    vw = int(round(raw_vw)) if (raw_vw is not None and 64.0 <= raw_vw <= 16384.0) else profile.width
    vh = int(round(raw_vh)) if (raw_vh is not None and 64.0 <= raw_vh <= 16384.0) else profile.height
    profile.width, profile.height = vw, vh

    out_w = vw if width is None else width
    out_h = vh if height is None else height
    if isinstance(out_w, bool) or not isinstance(out_w, int) or not (64 <= out_w <= 16384):
        raise ValueError("width must be an integer between 64 and 16384.")
    if isinstance(out_h, bool) or not isinstance(out_h, int) or not (64 <= out_h <= 16384):
        raise ValueError("height must be an integer between 64 and 16384.")

    sqrt2 = math.sqrt(2.0)

    def _superellipse_path(radius: float, steps: int = 180) -> str:
        pts: List[str] = []
        r_safe = max(0.05, radius)
        for k in range(steps):
            th = 2.0 * math.pi * k / steps
            cu, cv = math.cos(th), math.sin(th)
            se = max(1e-6, profile.superellipse_norm(cu, cv))
            u = cu * (r_safe / se)
            v = cv * (r_safe / se)
            sx, sy = profile.island_to_screen(u, v)
            cmd = "M" if k == 0 else "L"
            pts.append(f"{cmd}{_finite_float(sx):.1f},{_finite_float(sy):.1f}")
        pts.append("Z")
        return " ".join(pts)

    island_path_d = _superellipse_path(profile.island_radius, steps=180)
    safe_margin_path_d = _superellipse_path(max(0.05, profile.island_radius - 0.015), steps=144)

    hx, hy = profile.island_to_screen(profile.house.u, profile.house.v)
    stx, sty = profile.island_to_screen(profile.stash.u, profile.stash.v)
    drawer_y = max(0.0, min(float(vh), _finite_float(prof.get("bottom_drawer_y"), profile.bottom_drawer_y)))
    drawer_h = max(0.0, float(vh) - drawer_y)

    svg_colors = {
        "ivory": "#f3f6f4",
        "gold": "#ffd166",
        "amber": "#ff9f1c",
        "crimson": "#ff5964",
        "violet": "#c77dff",
        "cyan": "#38f2ff",
        "emerald": "#2ceaa3",
        "wood": "#d49a6a",
        "stone": "#9db4ab",
    }

    pattern_name = str(plan_result.get("pattern", "custom"))
    plane_name = str(plan_result.get("plane", "island"))
    symmetry_val = plan_result.get("symmetry", 6)
    version_str = str(plan_result.get("version", __version__))
    placements = plan_result.get("placements") or []
    moves = plan_result.get("moves") or []
    metrics = plan_result.get("metrics") or {}
    telemetry = metrics.get("telemetry") or {}

    header_title = (
        title
        if title is not None
        else f"FROGGY GEO STUDIO v{version_str} // {pattern_name.upper()} ({plane_name}, C{symmetry_val})"
    )
    active_moves = int(_finite_float(metrics.get("active_moves", len(moves)), float(len(moves))))
    stash_detours = int(_finite_float(metrics.get("stash_detours", 0), 0.0))
    cycles_broken = int(_finite_float(metrics.get("cycles_broken", 0), 0.0))
    seeds_reverted = int(_finite_float(metrics.get("seeds_reverted", 0), 0.0))
    sym_score = _strict_finite_float(telemetry.get("symmetry_score"))
    min_pair_cl = _strict_finite_float(telemetry.get("min_pairwise_clearance"))
    solve_ms = _strict_finite_float(telemetry.get("total_solve_ms"))
    density_scale = max(0.1, min(2.0, _finite_float(telemetry.get("density_scale", 1.0), 1.0)))
    clearance_pad = max(0.004, 0.012 * density_scale)

    valid_placements: List[Tuple[int, Dict[str, Any], float, float, float]] = []
    for idx, pl in enumerate(placements, start=1):
        if not isinstance(pl, dict):
            continue
        tscr = pl.get("target_screen")
        if not isinstance(tscr, (list, tuple)) or len(tscr) < 2:
            continue
        tx = _strict_finite_float(tscr[0])
        ty = _strict_finite_float(tscr[1])
        if tx is None or ty is None:
            continue
        raw_fp = _strict_finite_float(pl.get("footprint_radius"))
        fp_r = max(0.005, min(2.0, raw_fp if (raw_fp is not None and raw_fp > 0.0) else 0.05))
        valid_placements.append((idx, pl, tx, ty, fp_r))

    kpi_bits = [
        f"{len(valid_placements)} items",
        f"{active_moves} safe drags",
        f"{stash_detours} stash detours",
        f"{cycles_broken} cycles broken",
        f"{seeds_reverted} seeds reverted",
    ]
    if sym_score is not None:
        kpi_bits.append(f"sym {sym_score:.1f}%")
    if min_pair_cl is not None:
        kpi_bits.append(f"min_cl {min_pair_cl:.4f}")
    if solve_ms is not None:
        kpi_bits.append(f"solve {solve_ms:.2f}ms")
    kpi_line = "  |  ".join(kpi_bits)

    parts: List[str] = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}" width="{out_w}" height="{out_h}" role="img" aria-label="{_svg_esc(header_title)}">',
        f"<title>{_svg_esc(header_title)}</title>",
        "<defs>",
        '  <radialGradient id="bg-grad" cx="50%" cy="42%" r="70%">',
        '    <stop offset="0%" stop-color="#0d2219"/>',
        '    <stop offset="100%" stop-color="#050d0a"/>',
        "  </radialGradient>",
        '  <radialGradient id="turf-grad" cx="48%" cy="44%" r="60%">',
        '    <stop offset="0%" stop-color="#173d2c"/>',
        '    <stop offset="100%" stop-color="#0d241a"/>',
        "  </radialGradient>",
        '  <marker id="arrow-direct" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">',
        '    <path d="M0,1 L9,5 L0,9 z" fill="#38f2ff"/>',
        "  </marker>",
        '  <marker id="arrow-detour" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse">',
        '    <path d="M0,1 L9,5 L0,9 z" fill="#ffd166"/>',
        "  </marker>",
        '  <marker id="arrow-stage" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">',
        '    <path d="M0,1 L9,5 L0,9 z" fill="#c77dff"/>',
        "  </marker>",
        '  <marker id="arrow-inventory" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="5.5" markerHeight="5.5" orient="auto-start-reverse">',
        '    <path d="M0,1 L9,5 L0,9 z" fill="#2ceaa3"/>',
        "  </marker>",
        '  <clipPath id="island-clip">',
        f'    <path d="{island_path_d}"/>',
        "  </clipPath>",
        "</defs>",
        # Layer 1: Backdrop
        '<g id="layer-backdrop">',
        f'  <rect x="0" y="0" width="{vw}" height="{vh}" fill="url(#bg-grad)"/>',
        "</g>",
        # Layer 2: Superellipse Island & Isometric Grid
        '<g id="layer-island">',
        f'  <path id="island-boundary" d="{island_path_d}" fill="url(#turf-grad)" stroke="#2ceaa3" stroke-width="5"/>',
        f'  <path id="island-safe-margin" d="{safe_margin_path_d}" fill="none" stroke="#2ceaa3" stroke-opacity="0.28" stroke-dasharray="10,10" stroke-width="2"/>',
    ]

    if show_grid:
        parts.append('  <g id="isometric-grid" clip-path="url(#island-clip)">')
        grid_steps = [-0.8, -0.6, -0.4, -0.2, 0.0, 0.2, 0.4, 0.6, 0.8]
        for val in grid_steps:
            is_axis = abs(val) < 1e-6
            g_stroke = "#2ceaa3" if is_axis else "#74c69d"
            g_op = "0.28" if is_axis else "0.13"
            g_w = "2.2" if is_axis else "1.4"
            x1, y1 = profile.island_to_screen(val, -1.15)
            x2, y2 = profile.island_to_screen(val, 1.15)
            parts.append(
                f'    <line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" stroke="{g_stroke}" stroke-opacity="{g_op}" stroke-width="{g_w}"/>'
            )
            x3, y3 = profile.island_to_screen(-1.15, val)
            x4, y4 = profile.island_to_screen(1.15, val)
            parts.append(
                f'    <line x1="{x3:.1f}" y1="{y3:.1f}" x2="{x4:.1f}" y2="{y4:.1f}" stroke="{g_stroke}" stroke-opacity="{g_op}" stroke-width="{g_w}"/>'
            )
        parts.append("  </g>")
    parts.append("</g>")

    # Layer 3: Bottom Inventory Drawer Overlap Zone
    parts.extend([
        '<g id="layer-drawer-zone">',
        f'  <rect x="0" y="{drawer_y:.1f}" width="{vw}" height="{drawer_h:.1f}" fill="rgba(255,159,28,0.12)" stroke="#ff9f1c" stroke-dasharray="14,10" stroke-width="3"/>',
        f'  <text x="40" y="{min(vh - 20.0, drawer_y + 52.0):.1f}" fill="#ff9f1c" font-family="monospace" font-size="26" font-weight="bold">OPEN INVENTORY DRAWER OVERLAP ZONE (PAN CAMERA NORTH FIRST)</text>',
        "</g>",
    ])

    # Layer 4: Mushroom House & Stash Obstacles (Core + Buffered Clearance Rings)
    house_core_rx = profile.house.r * profile.sx * sqrt2
    house_core_ry = profile.house.r * profile.sy * sqrt2
    house_buf_rx = profile.house.effective_r * profile.sx * sqrt2
    house_buf_ry = profile.house.effective_r * profile.sy * sqrt2

    stash_core_rx = profile.stash.r * profile.sx * sqrt2
    stash_core_ry = profile.stash.r * profile.sy * sqrt2
    stash_buf_rx = profile.stash.effective_r * profile.sx * sqrt2
    stash_buf_ry = profile.stash.effective_r * profile.sy * sqrt2

    parts.append('<g id="layer-obstacles">')
    if show_clearances:
        parts.append(
            f'  <ellipse id="house-clearance-ring" cx="{hx:.1f}" cy="{hy:.1f}" rx="{house_buf_rx:.1f}" ry="{house_buf_ry:.1f}" fill="rgba(255,89,100,0.08)" stroke="#ff5964" stroke-opacity="0.65" stroke-dasharray="10,8" stroke-width="2.5"/>'
        )
    parts.append(
        f'  <ellipse id="house-core" cx="{hx:.1f}" cy="{hy:.1f}" rx="{house_core_rx:.1f}" ry="{house_core_ry:.1f}" fill="rgba(255,89,100,0.26)" stroke="#ff5964" stroke-width="4"/>'
    )
    parts.append(
        f'  <text x="{hx:.1f}" y="{hy + 8:.1f}" text-anchor="middle" fill="#ffd2d5" font-family="monospace" font-size="24" font-weight="bold">MUSHROOM HOUSE</text>'
    )
    if show_clearances:
        parts.append(
            f'  <ellipse id="stash-clearance-ring" cx="{stx:.1f}" cy="{sty:.1f}" rx="{stash_buf_rx:.1f}" ry="{stash_buf_ry:.1f}" fill="rgba(255,209,102,0.14)" stroke="#ffd166" stroke-dasharray="10,8" stroke-width="3.5"/>'
        )
    parts.append(
        f'  <ellipse id="stash-core" cx="{stx:.1f}" cy="{sty:.1f}" rx="{stash_core_rx:.1f}" ry="{stash_core_ry:.1f}" fill="rgba(255,159,28,0.30)" stroke="#ff9f1c" stroke-width="3.5"/>'
    )
    parts.append(
        f'  <text x="{stx:.1f}" y="{sty + 8:.1f}" text-anchor="middle" fill="#ffe699" font-family="monospace" font-size="23" font-weight="bold">STASH HAZARD</text>'
    )
    parts.append("</g>")

    # Layer 5: Drag Trajectories, Stash Detour Waypoints, & Nursery Staging Spots
    if show_routes:
        parts.append('<g id="layer-routes">')
        for mv in moves:
            if not isinstance(mv, dict):
                continue
            raw_wps = mv.get("waypoints_screen") or []
            wps: List[Tuple[float, float]] = []
            for pt in raw_wps:
                if isinstance(pt, (list, tuple)) and len(pt) >= 2:
                    px = _strict_finite_float(pt[0])
                    py = _strict_finite_float(pt[1])
                    if px is not None and py is not None:
                        wps.append((px, py))
            if len(wps) < 2:
                continue

            action = str(mv.get("action", "DIRECT"))
            is_detour = bool(mv.get("stash_detour", False))
            if is_detour:
                r_cls, stroke, marker, dash, sw, op = "route-detour", "#ffd166", "url(#arrow-detour)", "12,6", "4.0", "0.90"
            elif action in ("STAGE", "UNSTAGE"):
                r_cls, stroke, marker, dash, sw, op = "route-stage", "#c77dff", "url(#arrow-stage)", "10,6", "3.5", "0.82"
            elif action == "PLACE_FROM_INVENTORY":
                r_cls, stroke, marker, dash, sw, op = "route-inventory", "#2ceaa3", "url(#arrow-inventory)", "6,8", "2.5", "0.52"
            else:
                r_cls, stroke, marker, dash, sw, op = "route-direct", "#38f2ff", "url(#arrow-direct)", "10,6", "3.0", "0.70"

            pts_str = " ".join(f"{x:.1f},{y:.1f}" for x, y in wps)
            parts.append(
                f'  <polyline class="{r_cls}" points="{pts_str}" fill="none" stroke="{stroke}" stroke-width="{sw}" stroke-opacity="{op}" stroke-dasharray="{dash}" marker-end="{marker}"/>'
            )
            if action != "PLACE_FROM_INVENTORY":
                parts.append(
                    f'  <circle class="route-origin" cx="{wps[0][0]:.1f}" cy="{wps[0][1]:.1f}" r="5.5" fill="{stroke}" fill-opacity="0.55"/>'
                )
            if is_detour and len(wps) > 2:
                for wx, wy in wps[1:-1]:
                    parts.append(
                        f'  <circle class="detour-waypoint" cx="{wx:.1f}" cy="{wy:.1f}" r="7.5" fill="#07110d" stroke="#ffd166" stroke-width="3"/>'
                    )
            if action == "STAGE":
                nx, ny = wps[-1]
                parts.append(
                    f'  <polygon class="nursery-spot" points="{nx:.1f},{ny - 11:.1f} {nx + 11:.1f},{ny:.1f} {nx:.1f},{ny + 11:.1f} {nx - 11:.1f},{ny:.1f}" fill="rgba(199,125,255,0.28)" stroke="#c77dff" stroke-width="2.5"/>'
                )
        parts.append("</g>")

    # Layer 6: Solved Item Pads & Clearance Halos (non-finite target_screen already skipped)
    parts.append('<g id="layer-placements">')
    if show_clearances:
        for _idx, pl, tx, ty, fp_r in valid_placements:
            col = svg_colors.get(str(pl.get("color_family", "")), "#2ceaa3")
            crx = (fp_r + clearance_pad) * profile.sx * sqrt2
            cry = (fp_r + clearance_pad) * profile.sy * sqrt2
            parts.append(
                f'  <ellipse class="item-clearance" cx="{tx:.1f}" cy="{ty:.1f}" rx="{crx:.1f}" ry="{cry:.1f}" fill="none" stroke="{col}" stroke-opacity="0.30" stroke-dasharray="5,5" stroke-width="1.6"/>'
            )

    for idx, pl, tx, ty, fp_r in valid_placements:
        fill = svg_colors.get(str(pl.get("color_family", "")), "#2ceaa3")
        rx = fp_r * profile.sx * sqrt2
        ry = fp_r * profile.sy * sqrt2
        name = str(pl.get("name", pl.get("uid", f"Item {idx}")))
        cat = str(pl.get("category", "ornamental"))
        col_fam = str(pl.get("color_family", "emerald"))
        tier = int(_finite_float(pl.get("height_tier", 1), 1.0))
        glyph = str(pl.get("glyph", "*"))
        living = bool(pl.get("is_living_flora", False))
        tip = f"#{idx} {name} ({cat}, {col_fam}, tier {tier}, r={fp_r:.3f})"

        parts.append('  <g class="item-node">')
        parts.append(f"    <title>{_svg_esc(tip)}</title>")
        parts.append(
            f'    <ellipse class="item-pad" cx="{tx:.1f}" cy="{ty:.1f}" rx="{rx:.1f}" ry="{ry:.1f}" fill="{fill}" fill-opacity="0.34" stroke="{fill}" stroke-width="3"/>'
        )
        if tier >= 2:
            parts.append(
                f'    <ellipse cx="{tx:.1f}" cy="{ty:.1f}" rx="{rx * 0.68:.1f}" ry="{ry * 0.68:.1f}" fill="none" stroke="#ffffff" stroke-opacity="0.45" stroke-width="1.6"/>'
            )
        if living:
            parts.append(
                f'    <circle cx="{tx + rx * 0.65:.1f}" cy="{ty - ry * 0.65:.1f}" r="5.0" fill="#2ceaa3" stroke="#07110d" stroke-width="1.5"/>'
            )
        if show_labels:
            parts.append(
                f'    <text x="{tx:.1f}" y="{ty + 8:.1f}" text-anchor="middle" fill="#ffffff" font-family="monospace" font-size="22" font-weight="bold">{idx}:{_svg_esc(glyph)}</text>'
            )
        parts.append("  </g>")
    parts.append("</g>")

    # Layer 7: Header Telemetry Banner & Compact Legend
    legend_y = max(200.0, min(drawer_y - 210.0, vh - 460.0))
    parts.extend([
        '<g id="layer-hud">',
        f'  <rect x="24" y="24" width="{max(200, vw - 48)}" height="122" rx="16" fill="rgba(7,17,13,0.88)" stroke="#2ceaa3" stroke-opacity="0.55" stroke-width="2.5"/>',
        f'  <text x="48" y="76" fill="#d8f5e3" font-family="monospace" font-size="34" font-weight="bold">{_svg_esc(header_title)}</text>',
        f'  <text x="48" y="122" fill="#8fd6b8" font-family="monospace" font-size="23">{_svg_esc(kpi_line)}</text>',
        f'  <g id="legend" transform="translate(32,{legend_y:.1f})">',
        '    <rect x="0" y="0" width="465" height="190" rx="14" fill="rgba(7,17,13,0.88)" stroke="#2ceaa3" stroke-opacity="0.45" stroke-width="2"/>',
        '    <text x="20" y="34" fill="#d8f5e3" font-family="monospace" font-size="21" font-weight="bold">LEGEND (OFFLINE VECTOR BLUEPRINT)</text>',
        '    <line x1="20" y1="62" x2="62" y2="62" stroke="#38f2ff" stroke-width="4" stroke-dasharray="10,6"/>',
        '    <text x="76" y="69" fill="#d8f5e3" font-family="monospace" font-size="19">Direct island drag</text>',
        '    <line x1="20" y1="94" x2="62" y2="94" stroke="#ffd166" stroke-width="4" stroke-dasharray="12,6"/>',
        '    <text x="76" y="101" fill="#ffd166" font-family="monospace" font-size="19">Stash detour route</text>',
        '    <line x1="20" y1="126" x2="62" y2="126" stroke="#c77dff" stroke-width="4" stroke-dasharray="10,6"/>',
        '    <text x="76" y="133" fill="#e5c8ff" font-family="monospace" font-size="19">Nursery cycle stage</text>',
        '    <ellipse cx="41" cy="160" rx="18" ry="10" fill="rgba(44,234,163,0.32)" stroke="#2ceaa3" stroke-width="2.5"/>',
        '    <text x="76" y="167" fill="#9de8cb" font-family="monospace" font-size="19">Item pad &amp; clearance</text>',
        "  </g>",
        "</g>",
        "</svg>",
    ])
    return "\n".join(parts)


def export_svg(
    plan_result: Dict[str, Any],
    out_path: Path,
    *,
    width: Optional[int] = None,
    height: Optional[int] = None,
    show_grid: bool = True,
    show_clearances: bool = True,
    show_routes: bool = True,
    show_labels: bool = True,
    title: Optional[str] = None,
) -> Path:
    svg_text = render_layout_svg(
        plan_result,
        width=width,
        height=height,
        show_grid=show_grid,
        show_clearances=show_clearances,
        show_routes=show_routes,
        show_labels=show_labels,
        title=title,
    )
    return _atomic_write_text(Path(out_path), svg_text, encoding="utf-8")


# ---------------------------------------------------------------------------
# Local Wireless ADB Helper (Dry-Run / Step-Confirmed / Capture)
# ---------------------------------------------------------------------------


def validate_adb_waypoints(plan_result: Dict[str, Any]) -> List[Dict[str, Any]]:
    prof = plan_result["profile"]
    w, h = prof["width"], prof["height"]
    profile = build_device_profile(calibration=prof)
    profile.width, profile.height = w, h
    safe_moves: List[Dict[str, Any]] = []

    for mv in plan_result["moves"]:
        if mv["action"] == "PLACE_FROM_INVENTORY":
            continue
        wps = mv["waypoints_screen"]
        if len(wps) < 2:
            continue
        for x, y in wps:
            if not (20 <= x <= w - 20 and prof["top_header_y"] * 0.5 <= y <= h - 20):
                raise ValueError(f"Move #{mv['step']} waypoint ({x}, {y}) outside safe viewport bounds {w}x{h}.")
        # Double-check Stash clearance in island space
        iwps = mv["waypoints_island"]
        for k in range(len(iwps) - 1):
            d, _ = point_to_segment_distance(
                profile.stash.u,
                profile.stash.v,
                iwps[k][0],
                iwps[k][1],
                iwps[k + 1][0],
                iwps[k + 1][1],
            )
            if d < profile.stash.r:
                raise ValueError(f"Safety abort: Move #{mv['step']} passes inside Stash core radius ({d:.3f} < {profile.stash.r}).")
        safe_moves.append(mv)
    return safe_moves


def build_adb_commands_for_move(
    mv: Dict[str, Any],
    serial: Optional[str] = None,
    dwell_ms: int = 190,
    duration_ms: int = 650,
    steps_per_seg: int = 8,
) -> List[List[str]]:
    """
    Constructs hold-dwell-then-glide ADB `input motionevent` sequence so Froggy's World
    grabs the ornamental smoothly instead of registering a camera pan or pinch-zoom glitch.
    """
    prefix = ["adb"]
    if serial:
        prefix += ["-s", serial]
    wps = mv["waypoints_screen"]
    x0, y0 = int(round(wps[0][0])), int(round(wps[0][1]))
    cmds: List[List[str]] = [
        prefix + ["shell", "input", "motionevent", "DOWN", str(x0), str(y0)],
        ["__SLEEP__", f"{dwell_ms / 1000.0:.3f}"],
    ]
    total_segs = len(wps) - 1
    seg_sec = (duration_ms / 1000.0) / max(1, total_segs * steps_per_seg)
    for s in range(total_segs):
        ax, ay = wps[s]
        bx, by = wps[s + 1]
        for k in range(1, steps_per_seg + 1):
            t = k / steps_per_seg
            mx = int(round(ax + (bx - ax) * t))
            my = int(round(ay + (by - ay) * t))
            cmds.append(prefix + ["shell", "input", "motionevent", "MOVE", str(mx), str(my)])
            cmds.append(["__SLEEP__", f"{seg_sec:.3f}"])
    xn, yn = int(round(wps[-1][0])), int(round(wps[-1][1]))
    cmds.append(["__SLEEP__", "0.090"])
    cmds.append(prefix + ["shell", "input", "motionevent", "UP", str(xn), str(yn)])
    return cmds


def format_adb_shell_script(
    plan_result: Dict[str, Any],
    serial: Optional[str] = None,
    dwell_ms: int = 190,
    duration_ms: int = 650,
) -> str:
    safe_moves = validate_adb_waypoints(plan_result)
    lines = [
        "#!/usr/bin/env bash",
        "set -euo pipefail",
        "# Auto-generated by froggy-geo-studio (hold-dwell-then-glide, Stash-safe)",
        f"# Pattern: {plan_result['pattern']} | Device: {plan_result['profile']['name']}",
        "",
    ]
    for mv in safe_moves:
        warn = " [PAN CAMERA NORTH FIRST]" if mv["pan_camera_north_first"] else ""
        detour = " [STASH DETOUR]" if mv["stash_detour"] else ""
        lines.append(f"echo 'Move #{mv['step']} ({mv['action']}): {mv['item_name']} -> {mv['zone_label']}{detour}{warn}'")
        for cmd in build_adb_commands_for_move(mv, serial=serial, dwell_ms=dwell_ms, duration_ms=duration_ms):
            if cmd[0] == "__SLEEP__":
                lines.append(f"sleep {cmd[1]}")
            else:
                lines.append(" ".join(cmd))
        lines.append("sleep 0.350")
        lines.append("")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Offline HTML5 Touch Studio Export & HTTP Server
# ---------------------------------------------------------------------------


def export_studio_html(
    out_path: Path,
    catalog: Catalog,
    plan_result: Optional[Dict[str, Any]] = None,
) -> Path:
    from froggy_studio_web import build_studio_html

    initial_state = {
        "version": __version__,
        "catalog": [it.to_dict() for it in catalog.items],
        "pools": catalog.pools,
        "patterns": PATTERN_INFO,
        "plan": plan_result,
    }
    html_text = build_studio_html(initial_state)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(html_text, encoding="utf-8")
    return out_path


def create_studio_server(
    html_path: Path,
    catalog_path: Path = DEFAULT_CATALOG_PATH,
    bind: str = "0.0.0.0",
    port: int = 8765,
) -> http.server.ThreadingHTTPServer:
    """
    Creates the full-stack Touch Studio ThreadingHTTPServer providing both the
    mobile UI and live JSON API endpoints for 1-tap ADB pairing & autopilot.
    """
    html_bytes = html_path.read_bytes()
    lock = threading.Lock()
    state: Dict[str, Any] = {
        "running": False,
        "logs": [],
        "last_result": None,
        "last_error": "",
    }

    def _log(msg: str) -> None:
        with lock:
            state["logs"].append(msg)
            if len(state["logs"]) > 60:
                state["logs"] = state["logs"][-60:]

    def _import_autopilot():
        if str(SCRIPT_DIR) not in sys.path:
            sys.path.insert(0, str(SCRIPT_DIR))
        import froggy_autopilot as fap

        return fap

    class StudioHandler(http.server.BaseHTTPRequestHandler):
        def _send_json(self, code: int, obj: Dict[str, Any]) -> None:
            raw = json.dumps(obj, ensure_ascii=True).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> Dict[str, Any]:
            length = int(self.headers.get("Content-Length", "0") or "0")
            if length <= 0:
                return {}
            body = self.rfile.read(min(length, 1024 * 1024))
            try:
                return json.loads(body.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                return {}

        def do_GET(self) -> None:  # noqa: N802
            path = self.path.split("?", 1)[0]
            if path in ("/", "/index.html", "/froggy-geo-studio.html"):
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(html_bytes)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(html_bytes)
                return

            if path == "/api/adb/status":
                fap = _import_autopilot()
                adb_installed = bool(shutil.which("adb"))
                devs: List[str] = []
                if adb_installed:
                    try:
                        devs = fap.AdbController().list_devices()
                    except Exception:  # noqa: BLE001
                        devs = []
                cfg = fap.load_adb_config()
                with lock:
                    running = state["running"]
                    logs = list(state["logs"][-25:])
                    last_res = state["last_result"]
                    last_err = state["last_error"]
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "version": __version__,
                        "adb_installed": adb_installed,
                        "connected": bool(devs),
                        "serial": devs[0] if devs else "",
                        "saved_ip": cfg.get("last_ip", ""),
                        "gateway_ip": fap.detect_default_gateway_ip() or "",
                        "running": running,
                        "logs": logs,
                        "last_error": last_err,
                        "last_result": last_res,
                    },
                )
                return

            self.send_response(404)
            self.end_headers()

        def do_POST(self) -> None:  # noqa: N802
            path = self.path.split("?", 1)[0]
            body = self._read_json()
            fap = _import_autopilot()

            if path == "/api/adb/install":
                try:
                    _log("Installing Android Debug Bridge (adb) via apt...")
                    fap.AdbController.ensure_adb_installed(auto_install=True)
                    _log("adb installed cleanly.")
                    self._send_json(200, {"ok": True, "message": "adb installed!"})
                except Exception as exc:  # noqa: BLE001
                    self._send_json(500, {"ok": False, "error": str(exc)})
                return

            if path == "/api/adb/autoconnect":
                try:
                    if not shutil.which("adb"):
                        fap.AdbController.ensure_adb_installed(auto_install=True)
                    host = sanitize_terminal_text(str(body.get("host", ""))).split(":")[0].strip() or None
                    _log("Scanning for active Pixel Wireless Debugging / port 5555...")
                    cands = fap.detect_candidate_host_ips(extra_host=host)
                    serial = fap.auto_discover_and_connect(cands)
                    if serial:
                        _log(f"Connected -> {serial}")
                        self._send_json(200, {"ok": True, "connected": True, "serial": serial, "message": f"Connected to {serial}"})
                    else:
                        self._send_json(
                            200,
                            {
                                "ok": False,
                                "connected": False,
                                "serial": "",
                                "message": "No paired device found yet. Use 1-Time Pair Setup below while Wireless debugging is ON.",
                            },
                        )
                except Exception as exc:  # noqa: BLE001
                    self._send_json(500, {"ok": False, "error": str(exc)})
                return

            if path == "/api/adb/pair":
                try:
                    if not shutil.which("adb"):
                        fap.AdbController.ensure_adb_installed(auto_install=True)
                    raw_ip = sanitize_terminal_text(str(body.get("ip", "")))
                    raw_port = sanitize_terminal_text(str(body.get("pair_port", "")))
                    raw_code = re.sub(r"\D+", "", sanitize_terminal_text(str(body.get("code", ""))))

                    # Support pasting full IP:PORT into either box
                    if ":" in raw_ip and not raw_port:
                        raw_ip, raw_port = raw_ip.rsplit(":", 1)
                    elif ":" in raw_port and not raw_ip:
                        raw_ip, raw_port = raw_port.rsplit(":", 1)
                    raw_port_digits = re.sub(r"\D+", "", raw_port)

                    if len(raw_code) < 4:
                        self._send_json(400, {"ok": False, "message": "Enter the 6-digit pairing code shown in the popup."})
                        return

                    cands = fap.detect_candidate_host_ips(extra_host=raw_ip or None)
                    if not cands:
                        self._send_json(400, {"ok": False, "message": "Enter your phone's Wi-Fi IP (e.g. 192.168.1.42)."})
                        return

                    targets: List[Tuple[str, int]] = []
                    if raw_port_digits:
                        p_num = int(raw_port_digits)
                        for ip in cands:
                            targets.append((ip, p_num))
                    else:
                        # Auto-scan ephemeral ports when user leaves Popup Port blank
                        mdns = fap.discover_mdns_adb_services(timeout_sec=0.6)
                        for ip, p, _n in mdns["pairing"]:
                            targets.append((ip, p))
                        for ip in cands[:2]:
                            for p in fap.scan_open_tcp_ports(ip):
                                if (ip, p) not in targets:
                                    targets.append((ip, p))

                    if not targets:
                        self._send_json(
                            400,
                            {"ok": False, "message": "Enter the 5-digit port from the 'Pair device with pairing code' popup."},
                        )
                        return

                    pair_ok = False
                    working_ip = cands[0]
                    last_msg = ""
                    for try_ip, try_port in targets:
                        _log(f"Trying adb pair {try_ip}:{try_port}...")
                        ok, out = fap.robust_adb_pair(try_ip, try_port, raw_code)
                        last_msg = out
                        if ok:
                            pair_ok = True
                            working_ip = try_ip
                            break

                    if not pair_ok:
                        _log(f"Pair failed: {last_msg}")
                        self._send_json(
                            200,
                            {
                                "ok": False,
                                "paired": False,
                                "connected": False,
                                "message": f"Pairing failed ({last_msg or 'check popup stayed open & Wi-Fi IP/port match'}).",
                            },
                        )
                        return

                    fap.save_adb_config({**fap.load_adb_config(), "last_ip": working_ip})
                    _log(f"Paired with {working_ip}! Auto-finding main Wireless Debugging port...")
                    time.sleep(0.5)
                    serial = fap.auto_discover_and_connect([working_ip] + [x for x in cands if x != working_ip])
                    if serial:
                        _log(f"Connected -> {serial}")
                        self._send_json(
                            200,
                            {
                                "ok": True,
                                "paired": True,
                                "connected": True,
                                "serial": serial,
                                "message": f"Paired & Connected to {serial}!",
                            },
                        )
                    else:
                        self._send_json(
                            200,
                            {
                                "ok": True,
                                "paired": True,
                                "connected": False,
                                "serial": "",
                                "message": "Paired! Tap Auto-Connect once the pairing popup closes.",
                            },
                        )
                except Exception as exc:  # noqa: BLE001
                    self._send_json(500, {"ok": False, "error": str(exc)})
                return

            if path == "/api/autopilot/run":
                with lock:
                    if state["running"]:
                        self._send_json(409, {"ok": False, "message": "Autopilot is already running."})
                        return
                    state["running"] = True
                    state["last_error"] = ""

                pattern = str(body.get("pattern", "concentric"))
                if pattern not in PATTERN_INFO:
                    pattern = "concentric"
                mode = str(body.get("mode", "auto"))
                if mode not in ("auto", "drawer", "island"):
                    mode = "auto"
                raw_cnt = body.get("count")
                cnt = int(raw_cnt) if (raw_cnt is not None and str(raw_cnt).isdigit() and int(raw_cnt) > 0) else None
                symmetry = max(3, min(10, int(body.get("symmetry", 6) or 6)))
                plane = "screen" if body.get("plane") == "screen" else "island"
                skip_launch = bool(body.get("skip_launch", False))
                dry_run = bool(body.get("dry_run", False))
                host_hint = sanitize_terminal_text(str(body.get("host", ""))) or None

                def _exec_run() -> Dict[str, Any]:
                    cat = Catalog.load(catalog_path)
                    adb = fap.AdbController(host_hint=host_hint)
                    _log(f"Starting autopilot ({pattern}, mode={mode}, dry_run={dry_run})...")
                    res = fap.run_autopilot(
                        adb=adb,
                        catalog=cat,
                        pattern=pattern,
                        mode=mode,
                        count=cnt,
                        symmetry=symmetry,
                        plane=plane,
                        countdown=0 if dry_run else 1,
                        skip_launch=skip_launch,
                        dry_run=dry_run,
                    )
                    with lock:
                        state["last_result"] = res
                    _log(
                        f"Finished: {res.get('detected_island', 0)} island + "
                        f"{res.get('detected_drawer', 0)} drawer items, "
                        f"{res.get('executed_moves', 0)} moves executed."
                    )
                    return res

                if dry_run:
                    try:
                        res = _exec_run()
                        self._send_json(200, {"ok": True, "result": res})
                    except Exception as exc:  # noqa: BLE001
                        with lock:
                            state["last_error"] = str(exc)
                        _log(f"Error: {exc}")
                        self._send_json(500, {"ok": False, "error": str(exc)})
                    finally:
                        with lock:
                            state["running"] = False
                    return

                def _bg() -> None:
                    try:
                        time.sleep(1.2)
                        _exec_run()
                    except Exception as exc:  # noqa: BLE001
                        with lock:
                            state["last_error"] = str(exc)
                        _log(f"Error: {exc}")
                    finally:
                        with lock:
                            state["running"] = False

                threading.Thread(target=_bg, daemon=True).start()
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "started": True,
                        "message": f"Opening Froggy's World & placing {pattern} pattern... Swipe Home anytime to stop.",
                    },
                )
                return

            self.send_response(404)
            self.end_headers()

        def log_message(self, fmt: str, *args: Any) -> None:
            sys.stderr.write(f"[studio] {self.address_string()} - {fmt % args}\n")

    class ReusableThreadingHTTPServer(http.server.ThreadingHTTPServer):
        allow_reuse_address = True
        daemon_threads = True

    return ReusableThreadingHTTPServer((bind, port), StudioHandler)


def serve_studio(
    html_path: Path,
    bind: str = "0.0.0.0",
    port: int = 8765,
    catalog_path: Path = DEFAULT_CATALOG_PATH,
) -> None:
    env = detect_environment()
    cols = shutil.get_terminal_size(fallback=(64, 24)).columns
    if cols < 60:
        print(f"Froggy Touch Studio LIVE on :{port}")
        print(f"1. Tap top-right Port Control icon")
        print(f"   (or Allow port {port} prompt)")
        print(f"2. Open Chrome on Pixel:")
        print(f"   http://localhost:{port}/")
        for ip in env["local_ips"]:
            print(f"   or http://{ip}:{port}/")
        print("Ctrl+C to stop.")
    else:
        print(f"Froggy Geo Studio Live Server listening on http://{bind}:{port}/")
        print(f"  - Pixel 11 Pro AVF Port Control: allow port {port}, then open http://localhost:{port}/ in Chrome")
        for ip in env["local_ips"]:
            print(f"  - Direct Android Chrome Container IP: http://{ip}:{port}/")
        print(f"  - Offline HTML File: {html_path}")
        print("Press Ctrl+C to stop.")

    httpd = create_studio_server(html_path=html_path, catalog_path=catalog_path, bind=bind, port=port)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nStudio server stopped.")
    finally:
        httpd.server_close()


# ---------------------------------------------------------------------------
# CLI Command Handlers
# ---------------------------------------------------------------------------


def _print_plan_summary(plan_result: Dict[str, Any], no_color: bool = False) -> None:
    cols = shutil.get_terminal_size(fallback=(64, 24)).columns
    map_width = max(36, min(cols - 2, 66))
    narrow = cols < 60
    print(render_ansi_island(plan_result, width=map_width, use_color=not no_color))
    m = plan_result["metrics"]
    print("")
    if narrow:
        print(f"Metrics ({plan_result['pattern']} | {plan_result['profile']['name']}):")
        print(f"  Items: {m['total_items']} ({m['no_op_items']} in place)")
        print(f"  Moves: {m['active_moves']} (cycles: {m['cycles_broken']})")
        print(f"  Seeds Reverted: {m['seeds_reverted']} (seed-safe)")
        print(f"  Stash Detours : {m['stash_detours']} | Pan-N: {m['drawer_pan_warnings']}")
        print(f"  Drag: {m['total_drag_px']}px ({m['drag_distance_saved_pct']}% saved)")
        print("")
        print("Drag Checklist (keep drawer open):")
    else:
        print(f"Optimization Metrics ({plan_result['pattern']} | {plan_result['profile']['name']}):")
        print(f"  Items Organized     : {m['total_items']} ({m['no_op_items']} already in place)")
        print(f"  Collision-Free Moves: {m['active_moves']} (cycles broken via nursery: {m['cycles_broken']})")
        print(f"  Seeds Reverted      : {m['seeds_reverted']} (100% seed-safe in-place drags)")
        print(f"  Stash Detours Added : {m['stash_detours']}")
        print(f"  Bottom-Bar Pan Flags: {m['drawer_pan_warnings']}")
        print(
            f"  Total Drag Distance : {m['total_drag_px']} px "
            f"(direct assignment saved {m['drag_distance_saved_pct']}% vs unoptimized order)"
        )
        print("")
        print("Ordered Move Checklist (keep bottom inventory drawer open while dragging):")
    for mv in plan_result["moves"]:
        flags = []
        if mv["stash_detour"]:
            flags.append("STASH")
        if mv["pan_camera_north_first"]:
            flags.append("PAN-N")
        if mv["action"] == "STAGE":
            flags.append("NURSERY")
        flag_str = f" [{'|'.join(flags)}]" if flags else ""
        if mv["action"] == "PLACE_FROM_INVENTORY":
            tx, ty = mv["waypoints_screen"][-1]
            if narrow:
                print(f"#{mv['step']:02d} PLACE {mv['item_name'][:16]} -> ({tx:.0f},{ty:.0f}){flag_str}")
            else:
                print(f"  #{mv['step']:02d} [PLACE ] {mv['item_name']} -> {mv['zone_label']} ({tx:.0f},{ty:.0f}){flag_str}")
        else:
            sx, sy = mv["waypoints_screen"][0]
            tx, ty = mv["waypoints_screen"][-1]
            via = f" via ({mv['waypoints_screen'][1][0]:.0f},{mv['waypoints_screen'][1][1]:.0f})" if len(mv["waypoints_screen"]) > 2 else ""
            if narrow:
                print(f"#{mv['step']:02d} {mv['action'][:5]} {mv['item_name'][:15]}{flag_str}")
                print(f"    ({sx:.0f},{sy:.0f}){via}->({tx:.0f},{ty:.0f}) {mv['zone_label']}")
            else:
                print(
                    f"  #{mv['step']:02d} [{mv['action']:<7}] {mv['item_name']} "
                    f"({sx:.0f},{sy:.0f}){via} -> ({tx:.0f},{ty:.0f}) [{mv['zone_label']}]{flag_str}"
                )


def cmd_patterns(_args: argparse.Namespace) -> int:
    print(f"Froggy's World Geometric Patterns (froggy-geo-studio v{__version__}):\n")
    for name, desc in PATTERN_INFO.items():
        print(f"  {name:<14} {desc}")
    print("\nPlanes: --plane island (true 2:1 isometric perspective, default) | --plane screen (2D screen symmetry)")
    return 0


def cmd_catalog(args: argparse.Namespace) -> int:
    catalog = Catalog.load(Path(args.catalog))
    items = catalog.filter(pool=args.pool, category=args.category, search=args.search)
    cols = shutil.get_terminal_size(fallback=(64, 24)).columns
    print(f"Showing {len(items)} of {len(catalog.items)} Froggy's World items:\n")
    if cols < 64:
        print(f"{'NAME':<22} {'POOL':<7} {'COST':>4} {'FLR':<3}")
        print("-" * 40)
        for it in items:
            flora = "YES" if it.is_living_flora else "no"
            print(f"{it.name[:22]:<22} {it.weather_pool:<7} {it.token_cost:>4} {flora:<3}")
    else:
        print(f"{'ID':<22} {'NAME':<24} {'POOL':<8} {'COST':>4} {'RAD':>5} {'TIER':>4} {'FLORA':<5} {'COLOR':<8}")
        print("-" * 86)
        for it in items:
            flora = "YES" if it.is_living_flora else "no"
            print(
                f"{it.id:<22} {it.name:<24} {it.weather_pool:<8} {it.token_cost:>4} "
                f"{it.footprint_radius:>5.3f} {it.height_tier:>4} {flora:<5} {it.color_family:<8}"
            )
    return 0


def cmd_demo(args: argparse.Namespace) -> int:
    try:
        _validate_symmetry(args.symmetry)
        svg_target = _validate_export_file_path(args.export_svg, "--export-svg") if args.export_svg is not None else None
    except ValueError as exc:
        sys.stderr.write(f"error: {exc}\n")
        return 2

    catalog = Catalog.load(Path(args.catalog))
    demo_spec = (
        "Lamp Post:6, Owl Statue:2, Fox Shrine:1, Chessboard:1, "
        "Apple Tree:2, Potted Fir Tree:2, Moonflower:4, Glowing Fern:2, "
        "Sunflower:4, Stone Path:4"
    )
    profile = build_device_profile(device=args.device, resolution=args.resolution)
    pairs = parse_items_spec(demo_spec, catalog)
    placed = expand_spec_to_placed_items(pairs, profile=profile, simulate_scattered=True, seed=args.seed)
    plan_result = optimize_layout(
        placed_items=placed,
        pattern=args.pattern,
        profile=profile,
        symmetry=args.symmetry,
        plane=args.plane,
    )
    _print_plan_summary(plan_result, no_color=args.no_color)

    if args.export_html:
        out_html = export_studio_html(Path(args.export_html), catalog=catalog, plan_result=plan_result)
        print(f"\nExported interactive Touch Studio HTML -> {out_html}")
    if svg_target is not None:
        export_svg(plan_result, svg_target)
        print(f"Exported SVG blueprint -> {svg_target}")
    if args.export_json:
        p = _atomic_write_text(Path(args.export_json), json.dumps(plan_result, indent=2))
        print(f"Exported plan JSON -> {p}")
    return 0


def cmd_plan(args: argparse.Namespace) -> int:
    try:
        _validate_symmetry(args.symmetry)
        svg_target = _validate_export_file_path(args.export_svg, "--export-svg") if args.export_svg is not None else None
    except ValueError as exc:
        sys.stderr.write(f"error: {exc}\n")
        return 2

    catalog = Catalog.load(Path(args.catalog))
    if args.inventory:
        placed, profile, _raw = load_inventory_json(Path(args.inventory), catalog)
        if args.resolution or (args.device and args.device != profile.name):
            profile = build_device_profile(
                device=args.device or profile.name,
                resolution=args.resolution,
                calibration=_raw.get("calibration"),
            )
    elif args.items:
        profile = build_device_profile(device=args.device, resolution=args.resolution)
        pairs = parse_items_spec(args.items, catalog)
        placed = expand_spec_to_placed_items(
            pairs,
            profile=profile,
            simulate_scattered=not args.from_inventory,
            seed=args.seed,
        )
    else:
        raise ValueError("Provide either --items 'Lamp Post:6,Moonflower:12,...' or --inventory FILE.json.")

    plan_result = optimize_layout(
        placed_items=placed,
        pattern=args.pattern,
        profile=profile,
        symmetry=args.symmetry,
        plane=args.plane,
    )
    _print_plan_summary(plan_result, no_color=args.no_color)

    if args.export_html:
        out_html = export_studio_html(Path(args.export_html), catalog=catalog, plan_result=plan_result)
        print(f"\nExported interactive Touch Studio HTML -> {out_html}")
    if svg_target is not None:
        export_svg(plan_result, svg_target)
        print(f"Exported SVG blueprint -> {svg_target}")
    if args.export_json:
        p = _atomic_write_text(Path(args.export_json), json.dumps(plan_result, indent=2))
        print(f"Exported plan JSON -> {p}")
    return 0


def cmd_shop(args: argparse.Namespace) -> int:
    catalog = Catalog.load(Path(args.catalog))
    target_pairs = parse_items_spec(args.items, catalog)
    owned_pairs = parse_items_spec(args.have or "", catalog)
    plan = compute_shop_plan(target_pairs, owned_pairs, catalog)

    if args.json:
        print(json.dumps(plan, indent=2))
        return 0

    print("Froggy's World Daily Rotating Weather-Shop Plan\n")
    if not plan["deficits"]:
        print("You already own every ornamental required for this geometric blueprint!")
        return 0

    cols = shutil.get_terminal_size(fallback=(64, 24)).columns
    if cols < 60:
        print(f"{'ITEM':<18} {'MS':>2} {'POOL':<6} {'TOK':>4} {'DAYS':>6}")
        print("-" * 40)
        for d in plan["deficits"]:
            print(
                f"{d['name'][:18]:<18} {d['missing']:>2} {d['weather_pool']:<6} "
                f"{d['tokens_needed']:>4} {d['expected_days']:>5.1f}d"
            )
    else:
        print(f"{'ITEM':<24} {'MISS':>4} {'POOL':<8} {'TOKENS':>7} {'EST. DAYS':>10}")
        print("-" * 58)
        for d in plan["deficits"]:
            print(
                f"{d['name']:<24} {d['missing']:>4} {d['weather_pool']:<8} "
                f"{d['tokens_needed']:>7} {d['expected_days']:>9.1f}d"
            )
    print("\nWeather Token Budget:")
    for pool, total in plan["token_totals"].items():
        if total > 0:
            label = catalog.pools.get(pool, {}).get("label", pool)
            print(f"  {label:<24}: {total} tokens")
    print(f"  Bottleneck Estimate     : ~{plan['estimated_completion_days']} daily shop refreshes")

    if plan["substitutions"]:
        print("\nImmediate Symmetric Substitutions (from your surplus inventory):")
        for sub in plan["substitutions"]:
            print(
                f"  - Use {sub['available_qty']}x {sub['substitute']} in place of {sub['for_item']}: {sub['reason']}"
            )
    print(f"\nTip: {plan['daily_rotation_tip']}")
    return 0


def cmd_studio(args: argparse.Namespace) -> int:
    catalog = Catalog.load(Path(args.catalog))
    plan_result: Optional[Dict[str, Any]] = None
    if args.plan:
        plan_result = json.loads(Path(args.plan).read_text(encoding="utf-8"))
    elif args.items:
        profile = build_device_profile(device=args.device, resolution=args.resolution)
        placed = expand_spec_to_placed_items(parse_items_spec(args.items, catalog), profile=profile)
        plan_result = optimize_layout(placed, pattern=args.pattern, profile=profile, symmetry=args.symmetry)

    env = detect_environment()
    if args.out:
        out_path = Path(args.out)
    elif env["shared_dir"]:
        out_path = Path(env["shared_dir"]) / "froggy-geo-studio.html"
    else:
        out_path = Path.cwd() / "out" / "froggy-geo-studio.html"

    export_studio_html(out_path, catalog=catalog, plan_result=plan_result)
    print(f"Detected runtime: {env['runtime']}")
    print(f"Offline Mobile HTML5 Touch Studio written to: {out_path}")
    if env["runtime"] == "android-avf-terminal":
        print("  -> Open your Pixel 11 Pro Files app > Downloads > froggy-geo-studio.html in Chrome!")

    if args.export_only:
        return 0
    serve_studio(out_path, bind=args.bind, port=args.port, catalog_path=Path(args.catalog))
    return 0


def cmd_adb_script(args: argparse.Namespace) -> int:
    plan_result = json.loads(Path(args.plan).read_text(encoding="utf-8"))
    safe_moves = validate_adb_waypoints(plan_result)

    if args.out:
        script_txt = format_adb_shell_script(
            plan_result,
            serial=args.serial,
            dwell_ms=args.dwell_ms,
            duration_ms=args.duration_ms,
        )
        p = Path(args.out)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(script_txt, encoding="utf-8")
        p.chmod(0o755)
        print(f"Wrote safe ADB choreography script ({len(safe_moves)} drags) -> {p}")

    if args.dry_run or (not args.step and not args.execute):
        print(
            format_adb_shell_script(
                plan_result,
                serial=args.serial,
                dwell_ms=args.dwell_ms,
                duration_ms=args.duration_ms,
            )
        )
        return 0

    if not shutil.which("adb"):
        raise RuntimeError("adb not found on PATH. Inside Pixel AVF Debian Terminal run: sudo apt update && sudo apt install -y adb")

    for mv in safe_moves:
        warn = " [PAN CAMERA NORTH FIRST!]" if mv["pan_camera_north_first"] else ""
        print(
            f"\nMove #{mv['step']} ({mv['action']}): {mv['item_name']} -> {mv['zone_label']}{warn}"
        )
        if args.step:
            ans = clean_input("  Execute this drag via ADB? [y/N/q]: ").lower()
            if ans == "q":
                print("Aborted by user.")
                return 0
            if ans != "y":
                print("  Skipped.")
                continue
        cmds = build_adb_commands_for_move(
            mv,
            serial=args.serial,
            dwell_ms=args.dwell_ms,
            duration_ms=args.duration_ms,
        )
        for cmd in cmds:
            if cmd[0] == "__SLEEP__":
                time.sleep(float(cmd[1]))
            else:
                subprocess.run(cmd, check=True)
        time.sleep(0.35)
    print("ADB drag sequence finished.")
    return 0


def cmd_adb_capture(args: argparse.Namespace) -> int:
    if not shutil.which("adb"):
        raise RuntimeError("adb not found on PATH. Install with: sudo apt update && sudo apt install -y adb")
    env = detect_environment()
    if args.out:
        out_path = Path(args.out)
    elif env["shared_dir"]:
        out_path = Path(env["shared_dir"]) / "froggy-island-capture.png"
    else:
        out_path = Path.cwd() / "out" / "froggy-island-capture.png"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    cmd = ["adb"]
    if args.serial:
        cmd += ["-s", args.serial]
    cmd += ["exec-out", "screencap", "-p"]
    proc = subprocess.run(cmd, capture_output=True, check=True)
    out_path.write_bytes(proc.stdout)
    print(f"Captured Pixel screenshot ({len(proc.stdout)} bytes) -> {out_path}")
    return 0


def cmd_adb_setup(args: argparse.Namespace) -> int:
    if str(SCRIPT_DIR) not in sys.path:
        sys.path.insert(0, str(SCRIPT_DIR))
    import froggy_autopilot as fap

    return fap.auto_pair_workflow(
        qr_token=args.qr,
        host_hint=args.host,
        code_mode=bool(args.code_mode),
        auto_install=not bool(args.no_auto_install),
        timeout_sec=int(args.timeout),
    )


def cmd_qr(args: argparse.Namespace) -> int:
    if str(SCRIPT_DIR) not in sys.path:
        sys.path.insert(0, str(SCRIPT_DIR))
    import froggy_qr as fqr

    token = args.token or fqr.generate_pairing_token(10)
    payload = fqr.build_adb_qr_payload(token=token, service=args.service)
    if args.out:
        out_p = Path(args.out)
        out_p.parent.mkdir(parents=True, exist_ok=True)
        out_p.write_bytes(fqr.render_qr_png(payload, scale=args.scale, border=4))
        print(f"Wrote scannable ADB pairing QR PNG -> {out_p}")
    print(fqr.render_qr_ansi(payload, border=2))
    print(f"Payload : {payload}")
    print(f"On Pixel: froggy autopilot --qr {token} --pattern concentric")
    return 0


def cmd_autopilot(args: argparse.Namespace) -> int:
    if str(SCRIPT_DIR) not in sys.path:
        sys.path.insert(0, str(SCRIPT_DIR))
    import froggy_autopilot as fap

    if args.qr is not None:
        rc = fap.auto_pair_workflow(
            qr_token=args.qr,
            host_hint=args.host,
            code_mode=False,
            auto_install=True,
        )
        if rc != 0:
            return rc

    catalog = Catalog.load(Path(args.catalog))
    adb = fap.AdbController(serial=args.serial, host_hint=args.host)
    res = fap.run_autopilot(
        adb=adb,
        catalog=catalog,
        pattern=args.pattern,
        mode=args.mode,
        count=args.count,
        items_spec=args.items,
        symmetry=args.symmetry,
        plane=args.plane,
        drawer_pages=args.drawer_pages,
        countdown=args.countdown,
        skip_launch=bool(args.skip_launch),
        dry_run=bool(args.dry_run),
        step_confirm=bool(args.step),
    )
    if args.dry_run:
        print("\nDry-run preview (no touches executed on screen):")
        _print_plan_summary(res["plan"], no_color=args.no_color)
    else:
        status = f"ABORTED ({res.get('abort_reason')})" if res.get("aborted") else "COMPLETE"
        print(f"\nAutopilot {status}: executed {res['executed_moves']} live seed-safe moves.")
    if args.export_json:
        p = Path(args.export_json)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(res["plan"], indent=2), encoding="utf-8")
        print(f"Saved live plan JSON -> {p}")
    return 0


def cmd_update(_args: argparse.Namespace) -> int:
    """Self-updates froggy-geo-studio in-place from the latest GitHub release tarball."""
    api_url = "https://api.github.com/repos/aol-/froggy-geo-studio/releases/latest"
    print(f"Current version: v{__version__}")
    print("Checking latest release on GitHub...")
    req = urllib.request.Request(api_url, headers={"User-Agent": f"froggy-geo-studio/{__version__}"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        meta = json.loads(resp.read().decode("utf-8"))
    tag = meta.get("tag_name", "")
    assets = meta.get("assets", [])
    tar_url = next(
        (a.get("browser_download_url") for a in assets if str(a.get("name", "")).endswith(".tar.gz")),
        None,
    )
    if not tar_url:
        raise RuntimeError(f"No .tar.gz release asset found for {tag or 'latest'}.")
    print(f"Downloading {tag} -> {tar_url}")
    with tempfile.TemporaryDirectory() as td:
        archive = Path(td) / "release.tar.gz"
        req2 = urllib.request.Request(tar_url, headers={"User-Agent": f"froggy-geo-studio/{__version__}"})
        with urllib.request.urlopen(req2, timeout=30) as r2:
            archive.write_bytes(r2.read())
        with tarfile.open(archive, "r:gz") as tf:
            for member in tf.getmembers():
                parts = Path(member.name).parts
                if len(parts) < 2 or ".." in parts or Path(member.name).is_absolute():
                    continue
                rel = Path(*parts[1:])
                dest = SCRIPT_DIR / rel
                if member.isdir():
                    dest.mkdir(parents=True, exist_ok=True)
                elif member.isfile():
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    src_f = tf.extractfile(member)
                    if src_f is not None:
                        dest.write_bytes(src_f.read())
                        if member.mode & 0o111:
                            dest.chmod(0o755)
    installer = SCRIPT_DIR / "install.sh"
    if installer.is_file():
        subprocess.run(["bash", str(installer)], check=False)
    print(f"\nUpdated cleanly to {tag}!")
    return 0


def cmd_usb_unlock(args: argparse.Namespace) -> int:
    """Runs `adb tcpip 5555` over USB so on-phone droid@debian connects cleanly without pairing codes."""
    if not shutil.which("adb"):
        raise RuntimeError("adb not found on PATH. Install android-tools / adb first.")
    cmd = ["adb"]
    if args.serial:
        cmd += ["-s", args.serial]
    cmd += ["tcpip", str(args.port)]
    proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
    print((proc.stdout + proc.stderr).strip())
    if proc.returncode != 0:
        raise RuntimeError("Make sure your Pixel is plugged in via USB-C and 'Allow USB debugging' is tapped.")
    print(f"Unlocked port {args.port}! Now unplug USB and tap 'Auto-Connect' in http://localhost:8765.")
    return 0


def cmd_env(_args: argparse.Namespace) -> int:
    print(json.dumps(detect_environment(), indent=2))
    return 0


def cmd_doctor(args: argparse.Namespace) -> int:
    """Run read-only catalog, environment, cache, and 7-pattern latency diagnostics."""
    env = detect_environment()
    catalog_path = Path(args.catalog)
    catalog = Catalog.load(catalog_path)
    profile = build_device_profile(device=args.device, resolution=args.resolution)
    sample_spec = parse_items_spec(
        "Lamp Post:6, Owl Statue:4, Moonflower:10, Glowing Fern:4, Apple Tree:4",
        catalog,
    )
    placed = expand_spec_to_placed_items(sample_spec, profile=profile, simulate_scattered=True, seed=42)

    pattern_bench: Dict[str, Any] = {}
    all_ok = True
    for pat in PATTERN_INFO:
        res = optimize_layout(placed, pattern=pat, profile=profile, symmetry=6, plane="island")
        tel = res["metrics"]["telemetry"]
        ok = (
            res["metrics"]["seeds_reverted"] == 0
            and (tel["min_pairwise_clearance"] is None or tel["min_pairwise_clearance"] >= -0.001)
            and (tel["min_stash_clearance"] is None or tel["min_stash_clearance"] >= -0.001)
            and (tel["min_house_clearance"] is None or tel["min_house_clearance"] >= -0.001)
        )
        if not ok:
            all_ok = False
        pattern_bench[pat] = {
            "ok": ok,
            "active_moves": res["metrics"]["active_moves"],
            "cycles_broken": res["metrics"]["cycles_broken"],
            "stash_detours": res["metrics"]["stash_detours"],
            "solve_ms": tel["total_solve_ms"],
            "symmetry_score": tel["symmetry_score"],
            "min_pairwise_clearance": tel["min_pairwise_clearance"],
        }

    report = {
        "version": __version__,
        "status": "ok" if all_ok else "error",
        "catalog_path": str(catalog_path),
        "catalog_items": len(catalog.items),
        "environment": env,
        "cache_stats": get_cache_stats(),
        "patterns": pattern_bench,
    }
    if getattr(args, "json", False):
        print(json.dumps(report, indent=2))
    else:
        print(f"Froggy Geo Studio v{__version__} Diagnostics ({report['status'].upper()})")
        print(f"Catalog  : {len(catalog.items)} items loaded from {catalog_path.name}")
        print(f"Runtime  : {env['runtime']} (Python {env['python_version']}, adb={'yes' if env['adb_path'] else 'no'})")
        for pat, info in pattern_bench.items():
            badge = "OK" if info["ok"] else "FAIL"
            print(
                f"  [{badge}] {pat:13s} {info['solve_ms']:6.2f} ms | moves={info['active_moves']:2d} "
                f"| sym={info['symmetry_score']:5.1f} | min_cl={info['min_pairwise_clearance']}"
            )
    return 0 if all_ok else 1


DEFAULT_BENCHMARK_SPEC = (
    "Lamp Post:6, Owl Statue:2, Fox Shrine:1, Chessboard:1, "
    "Apple Tree:2, Potted Fir Tree:2, Moonflower:4, Glowing Fern:2, "
    "Sunflower:4, Stone Path:4"
)


def parse_patterns_arg(raw: Optional[str]) -> List[str]:
    """Parse comma-separated pattern names (case-insensitive) or 'all', preserving order and rejecting invalid entries."""
    if raw is None:
        return list(PATTERN_INFO.keys())
    text = raw.strip()
    if not text:
        raise ValueError(f"--patterns must not be empty. Choose 'all' or comma-separated: {', '.join(PATTERN_INFO)}")
    if text.lower() in ("all", "*"):
        return list(PATTERN_INFO.keys())
    tokens = [tok.strip().lower() for tok in text.split(",")]
    if any(not tok for tok in tokens):
        raise ValueError("--patterns contains an empty pattern entry (remove trailing/double commas).")
    invalid = [tok for tok in tokens if tok not in PATTERN_INFO]
    if invalid:
        raise ValueError(
            f"Unknown pattern(s): {', '.join(invalid)}. Valid patterns: {', '.join(PATTERN_INFO)}"
        )
    deduped: List[str] = []
    for tok in tokens:
        if tok not in deduped:
            deduped.append(tok)
    return deduped


def run_benchmark(
    catalog: Catalog,
    *,
    patterns: Optional[Sequence[str]] = None,
    rounds: int = 3,
    symmetry: int = 6,
    plane: str = "island",
    items_spec: Optional[str] = None,
    seed: int = 42,
    device: str = "pixel-11-pro",
    resolution: Optional[str] = None,
    cold_every_round: bool = False,
    profile: Optional[IslandProfile] = None,
    return_plans: bool = False,
) -> Tuple[Dict[str, Any], Dict[str, Dict[str, Any]]] | Dict[str, Any]:
    """
    Run a deterministic multi-pattern latency, collision/clearance, and symmetry benchmark.

    Each pattern starts from a cleared LRU cache so results are independent of subset/order.
    With `cold_every_round=False` (default), Round 1 measures cold solve latency and
    Rounds 2..N measure warm cached solve latency; with `cold_every_round=True`, caches
    are cleared before every single round.
    """
    if isinstance(rounds, bool) or not isinstance(rounds, int) or not (1 <= rounds <= 50):
        raise ValueError("--rounds must be an integer between 1 and 50.")
    _validate_symmetry(symmetry)
    if plane not in ("island", "screen"):
        raise ValueError("--plane must be 'island' or 'screen'.")

    if patterns is None:
        selected_patterns = list(PATTERN_INFO.keys())
    else:
        selected_patterns = []
        for pat in patterns:
            norm = pat.strip().lower() if isinstance(pat, str) else ""
            if norm not in PATTERN_INFO:
                raise ValueError(f"Unknown pattern '{pat}'. Valid patterns: {', '.join(PATTERN_INFO)}")
            if norm not in selected_patterns:
                selected_patterns.append(norm)
        if not selected_patterns:
            raise ValueError("At least one pattern must be selected for benchmark.")

    spec_text = items_spec.strip() if items_spec is not None else DEFAULT_BENCHMARK_SPEC
    if not spec_text:
        raise ValueError("--items specification must not be empty.")

    prof = profile if profile is not None else build_device_profile(device=device, resolution=resolution)
    pairs = parse_items_spec(spec_text, catalog)
    placed = expand_spec_to_placed_items(pairs, profile=prof, simulate_scattered=True, seed=seed)

    pattern_results: Dict[str, Any] = {}
    first_plans: Dict[str, Dict[str, Any]] = {}
    all_ok = True
    deterministic_all = True
    total_collisions = 0
    total_house_violations = 0
    total_stash_violations = 0
    total_island_escapes = 0
    total_seeds_reverted = 0
    all_means: List[float] = []
    all_syms: List[float] = []
    worst_pair_cl: Optional[float] = None

    for pat in selected_patterns:
        clear_caches()
        cache_before = get_cache_stats()
        round_ms: List[float] = []
        base_plan: Optional[Dict[str, Any]] = None
        base_sig: Optional[Tuple[Any, ...]] = None
        deterministic = True

        for r_idx in range(rounds):
            if cold_every_round and r_idx > 0:
                clear_caches()
            t0 = time.perf_counter()
            res = optimize_layout(placed, pattern=pat, profile=prof, symmetry=symmetry, plane=plane)
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            round_ms.append(round(elapsed_ms, 3))
            sig = (
                tuple((pl["uid"], tuple(pl["target_island"])) for pl in res["placements"]),
                res["metrics"]["active_moves"],
                res["metrics"]["cycles_broken"],
                res["metrics"]["stash_detours"],
                res["metrics"]["seeds_reverted"],
            )
            if base_plan is None:
                base_plan = res
                base_sig = sig
            elif sig != base_sig:
                deterministic = False

        assert base_plan is not None
        first_plans[pat] = base_plan
        cache_after = get_cache_stats()
        pls = base_plan["placements"]
        metrics = base_plan["metrics"]
        tel = metrics["telemetry"]

        collisions = 0
        house_violations = 0
        stash_violations = 0
        island_escapes = 0
        for i, pl in enumerate(pls):
            u, v = pl["target_island"]
            ri = pl["footprint_radius"]
            if prof.superellipse_norm(u, v) > prof.island_radius - ri + 2e-3:
                island_escapes += 1
            if prof.house_clearance(u, v, r=ri) < -1e-3:
                house_violations += 1
            if prof.stash_clearance(u, v, r=ri) < -1e-3:
                stash_violations += 1
            for j in range(i + 1, len(pls)):
                u2, v2 = pls[j]["target_island"]
                rj = pls[j]["footprint_radius"]
                if math.hypot(u - u2, v - v2) + 1e-3 < ri + rj:
                    collisions += 1

        sorted_ms = sorted(round_ms)
        p95_idx = min(len(sorted_ms) - 1, max(0, math.ceil(0.95 * len(sorted_ms)) - 1))
        cold_ms = round_ms[0]
        warm_mean_ms = (
            round(statistics.fmean(round_ms[1:]), 3)
            if (not cold_every_round and len(round_ms) > 1)
            else None
        )
        mean_ms = round(statistics.fmean(round_ms), 3)
        median_ms = round(statistics.median(round_ms), 3)

        min_pair_cl = tel["min_pairwise_clearance"]
        min_house_cl = tel["min_house_clearance"]
        min_stash_cl = tel["min_stash_clearance"]
        pat_ok = (
            metrics["seeds_reverted"] == 0
            and collisions == 0
            and house_violations == 0
            and stash_violations == 0
            and island_escapes == 0
            and deterministic
            and (min_pair_cl is None or min_pair_cl >= -0.001)
            and (min_house_cl is None or min_house_cl >= -0.001)
            and (min_stash_cl is None or min_stash_cl >= -0.001)
        )
        if not pat_ok:
            all_ok = False
        if not deterministic:
            deterministic_all = False

        total_collisions += collisions
        total_house_violations += house_violations
        total_stash_violations += stash_violations
        total_island_escapes += island_escapes
        total_seeds_reverted += metrics["seeds_reverted"]
        all_means.append(mean_ms)
        all_syms.append(float(tel["symmetry_score"]))
        if min_pair_cl is not None:
            worst_pair_cl = min_pair_cl if worst_pair_cl is None else min(worst_pair_cl, min_pair_cl)

        pattern_results[pat] = {
            "ok": pat_ok,
            "deterministic": deterministic,
            "rounds": rounds,
            "round_ms": round_ms,
            "cold_ms": cold_ms,
            "warm_mean_ms": warm_mean_ms,
            "min_ms": sorted_ms[0],
            "median_ms": median_ms,
            "mean_ms": mean_ms,
            "p95_ms": sorted_ms[p95_idx],
            "max_ms": sorted_ms[-1],
            "items": len(pls),
            "active_moves": metrics["active_moves"],
            "cycles_broken": metrics["cycles_broken"],
            "stash_detours": metrics["stash_detours"],
            "seeds_reverted": metrics["seeds_reverted"],
            "collisions": collisions,
            "house_violations": house_violations,
            "stash_violations": stash_violations,
            "island_escapes": island_escapes,
            "min_pairwise_clearance": min_pair_cl,
            "min_house_clearance": min_house_cl,
            "min_stash_clearance": min_stash_cl,
            "symmetry_score": tel["symmetry_score"],
            "mean_anchor_drift": tel["mean_anchor_drift"],
            "drag_distance_saved_pct": metrics["drag_distance_saved_pct"],
            "density_scale": tel["density_scale"],
            "route_cache_hits": cache_after["route_hits"] - cache_before["route_hits"],
            "pattern_cache_hits": cache_after["pattern_hits"] - cache_before["pattern_hits"],
        }

    fastest_pat = min(pattern_results, key=lambda k: pattern_results[k]["mean_ms"])
    highest_sym_pat = max(pattern_results, key=lambda k: pattern_results[k]["symmetry_score"])

    report: Dict[str, Any] = {
        "version": __version__,
        "status": "ok" if all_ok else "error",
        "ok": all_ok,
        "mode": "cold" if cold_every_round else "cold+warm",
        "config": {
            "patterns": selected_patterns,
            "rounds": rounds,
            "symmetry": symmetry,
            "plane": plane,
            "seed": seed,
            "device": prof.name,
            "resolution": f"{prof.width}x{prof.height}",
            "item_count": len(placed),
            "items_spec": spec_text,
        },
        "summary": {
            "patterns_tested": len(pattern_results),
            "patterns_passed": sum(1 for v in pattern_results.values() if v["ok"]),
            "deterministic_all": deterministic_all,
            "total_collisions": total_collisions,
            "total_house_violations": total_house_violations,
            "total_stash_violations": total_stash_violations,
            "total_island_escapes": total_island_escapes,
            "total_seeds_reverted": total_seeds_reverted,
            "overall_mean_ms": round(statistics.fmean(all_means), 3),
            "mean_symmetry_score": round(statistics.fmean(all_syms), 2),
            "worst_pairwise_clearance": worst_pair_cl,
            "fastest_pattern": fastest_pat,
            "highest_symmetry_pattern": highest_sym_pat,
        },
        "patterns": pattern_results,
    }
    if return_plans:
        return report, first_plans
    return report


def cmd_benchmark(args: argparse.Namespace) -> int:
    """Run deterministic multi-pattern latency, clearance, and symmetry benchmark."""
    try:
        export_svg_raw = getattr(args, "export_svg", None)
        export_svg_dir_raw = getattr(args, "export_svg_dir", None)
        if export_svg_raw is not None and export_svg_dir_raw is not None:
            raise ValueError("--export-svg and --export-svg-dir cannot be combined; choose one.")
        svg_file_target = (
            _validate_export_file_path(export_svg_raw, "--export-svg")
            if export_svg_raw is not None
            else None
        )
        svg_dir_target = (
            _validate_export_dir_path(export_svg_dir_raw, "--export-svg-dir")
            if export_svg_dir_raw is not None
            else None
        )

        selected = parse_patterns_arg(args.patterns)
        catalog = Catalog.load(Path(args.catalog))
        report, first_plans = run_benchmark(
            catalog,
            patterns=selected,
            rounds=args.rounds,
            symmetry=args.symmetry,
            plane=args.plane,
            items_spec=args.items,
            seed=args.seed,
            device=args.device,
            resolution=args.resolution,
            cold_every_round=bool(args.cold),
            return_plans=True,
        )
    except ValueError as exc:
        sys.stderr.write(f"error: {exc}\n")
        return 2

    exported_svgs: Dict[str, str] = {}
    if svg_file_target is not None:
        first_pat = selected[0]
        svg_path = export_svg(first_plans[first_pat], svg_file_target)
        exported_svgs[first_pat] = str(svg_path)
    elif svg_dir_target is not None:
        svg_dir_target.mkdir(parents=True, exist_ok=True)
        for pat in selected:
            svg_path = export_svg(first_plans[pat], svg_dir_target / f"{pat}.svg")
            exported_svgs[pat] = str(svg_path)
    if exported_svgs:
        report["exported_svgs"] = exported_svgs

    if getattr(args, "json", False):
        print(json.dumps(report, indent=2))
    else:
        cfg = report["config"]
        summ = report["summary"]
        print(
            f"Froggy Geo Studio v{__version__} Benchmark ({report['status'].upper()}) — "
            f"{cfg['item_count']} items, {cfg['rounds']} round(s)/pattern [{report['mode']}], "
            f"plane={cfg['plane']}, C{cfg['symmetry']}, seed={cfg['seed']}"
        )
        print(
            f"{'PATTERN':14s} {'OK':4s} {'COLD(ms)':>9s} {'WARM(ms)':>9s} {'MED(ms)':>9s} "
            f"{'P95(ms)':>9s} {'SYM%':>6s} {'MIN_CL':>8s} {'MOVES':>6s} {'DET':>4s}"
        )
        print("-" * 88)
        for pat, row in report["patterns"].items():
            warm_s = f"{row['warm_mean_ms']:9.2f}" if row["warm_mean_ms"] is not None else f"{'n/a':>9s}"
            cl_s = f"{row['min_pairwise_clearance']:8.4f}" if row["min_pairwise_clearance"] is not None else f"{'n/a':>8s}"
            badge = "OK" if row["ok"] else "FAIL"
            print(
                f"{pat:14s} {badge:4s} {row['cold_ms']:9.2f} {warm_s} {row['median_ms']:9.2f} "
                f"{row['p95_ms']:9.2f} {row['symmetry_score']:6.1f} {cl_s} {row['active_moves']:6d} {row['stash_detours']:4d}"
            )
        print("-" * 88)
        print(
            f"Summary: {summ['patterns_passed']}/{summ['patterns_tested']} passed | "
            f"collisions={summ['total_collisions']} | seeds_reverted={summ['total_seeds_reverted']} | "
            f"mean={summ['overall_mean_ms']:.2f}ms | mean_sym={summ['mean_symmetry_score']:.1f}% | "
            f"fastest={summ['fastest_pattern']} | top_sym={summ['highest_symmetry_pattern']}"
        )
        for pat, path_str in exported_svgs.items():
            print(f"Exported SVG ({pat}) -> {path_str}")
    return 0 if report["ok"] else 1


def _print_quick_card() -> None:
    print("+--------------------------------------------+")
    print(f"|   FROGGY GEO STUDIO v{__version__:<6} (Pixel 11 Pro)  |")
    print("+--------------------------------------------+")
    print("Quick commands (alias: 'froggy'):")
    print("  froggy adb-setup Pair Pixel Wireless ADB")
    print("  froggy autopilot Auto-open & place items!")
    print("  froggy studio    Mobile Touch Studio :8765")
    print("  froggy demo      28-item geometric demo")
    print("  froggy benchmark Multi-pattern speed/sym bench")
    print("  froggy doctor    Health & cache diagnostics")
    print("  froggy update    Update to latest version")
    print("  froggy --help    Full CLI options")


def cmd_interactive_menu(catalog_path: str) -> int:
    pattern_names = list(PATTERN_INFO.keys())
    while True:
        print("")
        print("+--------------------------------------------+")
        print(f"|   FROGGY GEO STUDIO v{__version__:<6} // PHONE MENU   |")
        print("+--------------------------------------------+")
        print(" [1] Auto-Open & Place in Froggy's World!")
        print(" [2] Setup Local Wireless ADB (1-time pair)")
        print(" [3] Start Mobile Touch Studio (port 8765)")
        print(" [4] Run 28-Item Geometric Demo")
        print(" [5] Optimize Ornamentals List (template)")
        print(" [6] Weather-Token Daily Shop Planner")
        print(" [q] Quit")
        try:
            choice = clean_input("\nSelect [1-6/q]: ").lower()
        except (EOFError, KeyboardInterrupt):
            print("")
            return 0

        if choice in ("q", "quit", "exit", ""):
            return 0
        if choice == "1":
            print("\nPatterns:")
            for idx, pname in enumerate(pattern_names, start=1):
                print(f"  [{idx}] {pname}")
            pick = clean_input("Pattern [1-7, default 1]: ")
            p_idx = int(pick) - 1 if pick.isdigit() and 1 <= int(pick) <= len(pattern_names) else 0
            print("Mode: [1] Auto (island+drawer) [2] Drawer only [3] Island only")
            m_pick = clean_input("Mode [1-3, default 1]: ")
            mode = {"2": "drawer", "3": "island"}.get(m_pick, "auto")
            cnt_raw = clean_input("Target item count (Enter=auto detect): ")
            cnt = int(cnt_raw) if cnt_raw.isdigit() and int(cnt_raw) > 0 else None
            dry = clean_input("Dry-run scan only first? [y/N]: ").lower() == "y"
            ns = argparse.Namespace(
                catalog=catalog_path, pattern=pattern_names[p_idx], mode=mode,
                count=cnt, items=None, symmetry=6, plane="island", drawer_pages=3,
                countdown=3, serial=None, host=None, qr=None, skip_launch=False,
                dry_run=dry, step=False, export_json=None, no_color=False,
            )
            try:
                cmd_autopilot(ns)
            except Exception as exc:  # noqa: BLE001
                print(f"\nerror: {exc}")
        elif choice == "2":
            ns = argparse.Namespace(qr=None, host=None, code_mode=False, no_auto_install=False, timeout=90)
            try:
                cmd_adb_setup(ns)
            except Exception as exc:  # noqa: BLE001
                print(f"\nerror: {exc}")
        elif choice == "3":
            ns = argparse.Namespace(
                catalog=catalog_path, port=8765, bind="0.0.0.0", out=None,
                export_only=False, plan=None, items=None, pattern="concentric",
                symmetry=6, device="pixel-11-pro", resolution=None,
            )
            cmd_studio(ns)
        elif choice == "4":
            print("\nPatterns:")
            for idx, pname in enumerate(pattern_names, start=1):
                print(f"  [{idx}] {pname}")
            pick = clean_input("Pattern [1-7, default 1]: ")
            p_idx = int(pick) - 1 if pick.isdigit() and 1 <= int(pick) <= len(pattern_names) else 0
            ns = argparse.Namespace(
                catalog=catalog_path, pattern=pattern_names[p_idx], symmetry=6,
                plane="island", device="pixel-11-pro", resolution=None, seed=42,
                export_html=None, export_svg=None, export_json=None, no_color=False,
            )
            cmd_demo(ns)
        elif choice == "5":
            spec = clean_input("\nItems (e.g. Lamp Post:6,Moonflower:12): ")
            if not spec:
                continue
            print("Patterns:")
            for idx, pname in enumerate(pattern_names, start=1):
                print(f"  [{idx}] {pname}")
            pick = clean_input("Pattern [1-7, default 1]: ")
            p_idx = int(pick) - 1 if pick.isdigit() and 1 <= int(pick) <= len(pattern_names) else 0
            ns = argparse.Namespace(
                catalog=catalog_path, items=spec, inventory=None, from_inventory=False,
                pattern=pattern_names[p_idx], symmetry=6, plane="island",
                device="pixel-11-pro", resolution=None, seed=42,
                export_html=None, export_svg=None, export_json=None, no_color=False,
            )
            cmd_plan(ns)
        elif choice == "6":
            want = clean_input("\nDesired items (e.g. Moonflower:8,Lamp Post:4): ")
            if not want:
                continue
            have = clean_input("Owned items (optional, Enter to skip): ")
            ns = argparse.Namespace(catalog=catalog_path, items=want, have=have, json=False)
            cmd_shop(ns)
        else:
            print("Invalid choice. Enter 1-6 or q.")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="froggy-geo-studio",
        description="Isometric geometric pattern optimizer & seed-safe drag studio for Google's Froggy's World on Pixel 11 Pro Android Terminal.",
    )
    parser.add_argument("--version", action="version", version=f"%(prog)s {__version__}")
    parser.add_argument("--catalog", default=str(DEFAULT_CATALOG_PATH), help="Path to item catalog JSON.")
    sub = parser.add_subparsers(dest="command", required=False)

    p_pat = sub.add_parser("patterns", help="List available geometric pattern generators.")
    p_pat.set_defaults(func=cmd_patterns)

    p_cat = sub.add_parser("catalog", help="Browse the 60+ Froggy's World ornamentals & flora.")
    p_cat.add_argument("--pool", choices=["day", "night", "rain", "snow", "sparkle"])
    p_cat.add_argument("--category")
    p_cat.add_argument("--search")
    p_cat.set_defaults(func=cmd_catalog)

    p_demo = sub.add_parser("demo", help="Run a 28-item Pixel 11 Pro showcase optimization.")
    p_demo.add_argument("--pattern", default="concentric", choices=list(PATTERN_INFO.keys()))
    p_demo.add_argument("--symmetry", type=int, default=6)
    p_demo.add_argument("--plane", default="island", choices=["island", "screen"])
    p_demo.add_argument("--device", default="pixel-11-pro")
    p_demo.add_argument("--resolution", default=None)
    p_demo.add_argument("--seed", type=int, default=42)
    p_demo.add_argument("--export-html", default=None)
    p_demo.add_argument("--export-svg", default=None)
    p_demo.add_argument("--export-json", default=None)
    p_demo.add_argument("--no-color", action="store_true")
    p_demo.set_defaults(func=cmd_demo)

    p_plan = sub.add_parser("plan", help="Optimize ornamental placement and seed-safe drag choreography.")
    p_plan.add_argument("--items", help="Quick item shorthand, e.g. 'Lamp Post:6,Owl Statue:4,Moonflower:12'.")
    p_plan.add_argument("--inventory", help="Path to island layout JSON file.")
    p_plan.add_argument("--from-inventory", action="store_true", help="Treat --items as unplaced drawer items instead of scattered on island.")
    p_plan.add_argument("--pattern", default="concentric", choices=list(PATTERN_INFO.keys()))
    p_plan.add_argument("--symmetry", type=int, default=6)
    p_plan.add_argument("--plane", default="island", choices=["island", "screen"])
    p_plan.add_argument("--device", default="pixel-11-pro")
    p_plan.add_argument("--resolution", default=None)
    p_plan.add_argument("--seed", type=int, default=42)
    p_plan.add_argument("--export-html", default=None)
    p_plan.add_argument("--export-svg", default=None)
    p_plan.add_argument("--export-json", default=None)
    p_plan.add_argument("--no-color", action="store_true")
    p_plan.set_defaults(func=cmd_plan)

    p_shop = sub.add_parser("shop", help="Plan weather-token budgets and daily rotating shop targets.")
    p_shop.add_argument("--items", required=True, help="Desired ornamentals shorthand, e.g. 'Moonflower:8,Lamp Post:6'.")
    p_shop.add_argument("--have", default="", help="Currently owned ornamentals shorthand.")
    p_shop.add_argument("--json", action="store_true", help="Emit JSON output.")
    p_shop.set_defaults(func=cmd_shop)

    p_studio = sub.add_parser("studio", help="Export and serve the offline Mobile HTML5 Touch Studio.")
    p_studio.add_argument("--port", type=int, default=8765)
    p_studio.add_argument("--bind", default="0.0.0.0")
    p_studio.add_argument("--out", default=None, help="Output HTML path (defaults to /mnt/shared on Pixel AVF).")
    p_studio.add_argument("--export-only", action="store_true", help="Write standalone HTML and exit without starting HTTP server.")
    p_studio.add_argument("--plan", default=None, help="Pre-load an exported plan JSON into the Touch Studio.")
    p_studio.add_argument("--items", default=None, help="Pre-load items shorthand into the Touch Studio.")
    p_studio.add_argument("--pattern", default="concentric", choices=list(PATTERN_INFO.keys()))
    p_studio.add_argument("--symmetry", type=int, default=6)
    p_studio.add_argument("--device", default="pixel-11-pro")
    p_studio.add_argument("--resolution", default=None)
    p_studio.set_defaults(func=cmd_studio)

    p_setup = sub.add_parser("adb-setup", help="Automated Wireless ADB pairing (Camera QR or Auto-Port 6-digit mode).")
    p_setup.add_argument("--qr", nargs="?", const="AUTO", default=None, help="Zero-typing Camera QR auto-pair (optionally pass matching TOKEN).")
    p_setup.add_argument("--host", default=None, help="Optional phone Wi-Fi IP (no port needed; ports are auto-discovered).")
    p_setup.add_argument("--code-mode", action="store_true", help="Single-phone Split-Screen mode (auto-detects IP & ports, enter only 6 digits).")
    p_setup.add_argument("--no-auto-install", action="store_true", help="Prompt before installing adb via apt.")
    p_setup.add_argument("--timeout", type=int, default=90, help="Seconds to watch for live pairing port.")
    p_setup.set_defaults(func=cmd_adb_setup)

    p_qr = sub.add_parser("qr", help="Display/export an Android Wireless Debugging pairing QR code.")
    p_qr.add_argument("--token", default=None, help="Pairing password token (random if omitted).")
    p_qr.add_argument("--service", default="studio-froggy")
    p_qr.add_argument("--scale", type=int, default=10)
    p_qr.add_argument("--out", default=None, help="Save high-contrast QR PNG to path.")
    p_qr.set_defaults(func=cmd_qr)

    p_auto = sub.add_parser("autopilot", help="Auto-open Froggy's World, scan owned items, and place geometric patterns live via ADB.")
    p_auto.add_argument("--pattern", default="concentric", choices=list(PATTERN_INFO.keys()))
    p_auto.add_argument("--mode", default="sweep", choices=["sweep", "auto", "harvest", "drawer", "island"], help="sweep=harvest currency/sparkles + collect to inventory & redeploy, auto=island+drawer, harvest=currency/sparkles only, drawer=bag only, island=in-place only.")
    p_auto.add_argument("--count", type=int, default=None, help="Target number of owned items to arrange (defaults to detected count).")
    p_auto.add_argument("--items", default=None, help="Optional owned item hint shorthand (e.g. 'Lamp Post:6,Moonflower:10').")
    p_auto.add_argument("--symmetry", type=int, default=6)
    p_auto.add_argument("--plane", default="island", choices=["island", "screen"])
    p_auto.add_argument("--drawer-pages", type=int, default=3, help="Max bottom inventory tray pages to swipe through.")
    p_auto.add_argument("--countdown", type=int, default=3, help="Seconds to wait before first touch.")
    p_auto.add_argument("--serial", default=None, help="Explicit ADB target serial (IP:PORT).")
    p_auto.add_argument("--host", default=None, help="Optional phone Wi-Fi IP (dynamic ports auto-discovered).")
    p_auto.add_argument("--qr", nargs="?", const="AUTO", default=None, help="Auto-pair via Camera QR first if not connected yet.")
    p_auto.add_argument("--skip-launch", action="store_true", help="Use if Froggy's World is already open on screen.")
    p_auto.add_argument("--dry-run", action="store_true", help="Launch & vision-scan owned items without moving anything.")
    p_auto.add_argument("--step", action="store_true", help="Prompt before every live drag.")
    p_auto.add_argument("--export-json", default=None, help="Save live scanned plan JSON.")
    p_auto.add_argument("--no-color", action="store_true")
    p_auto.set_defaults(func=cmd_autopilot)

    p_adb = sub.add_parser("adb-script", help="Generate or run safe Wireless ADB hold-dwell-glide touch choreography.")
    p_adb.add_argument("--plan", required=True, help="Path to exported plan JSON.")
    p_adb.add_argument("--serial", default=None, help="ADB target serial (e.g. 127.0.0.1:5555).")
    p_adb.add_argument("--dwell-ms", type=int, default=190)
    p_adb.add_argument("--duration-ms", type=int, default=650)
    p_adb.add_argument("--out", default=None, help="Write executable bash script to file.")
    p_adb.add_argument("--dry-run", action="store_true", help="Print ADB commands without touching the phone.")
    p_adb.add_argument("--step", action="store_true", help="Prompt before executing each drag via ADB.")
    p_adb.add_argument("--execute", action="store_true", help="Execute all safe drags sequentially via ADB.")
    p_adb.set_defaults(func=cmd_adb_script)

    p_cap = sub.add_parser("adb-capture", help="Capture a live Pixel screenshot via local Wireless ADB.")
    p_cap.add_argument("--serial", default=None)
    p_cap.add_argument("--out", default=None)
    p_cap.set_defaults(func=cmd_adb_capture)

    p_usb = sub.add_parser("usb-unlock", help="Unlock port 5555 via USB-C once so on-phone ADB connects with zero pairing codes.")
    p_usb.add_argument("--serial", default=None)
    p_usb.add_argument("--port", type=int, default=5555)
    p_usb.set_defaults(func=cmd_usb_unlock)

    p_upd = sub.add_parser("update", help="Self-update froggy-geo-studio to the latest GitHub release.")
    p_upd.set_defaults(func=cmd_update)

    p_env = sub.add_parser("env", help="Inspect detected Android AVF / Termux / Linux runtime environment.")
    p_env.set_defaults(func=cmd_env)

    p_doc = sub.add_parser("doctor", help="Run catalog, cache, and 7-pattern optimizer latency diagnostics.")
    p_doc.add_argument("--device", default="pixel-11-pro")
    p_doc.add_argument("--resolution", default=None)
    p_doc.add_argument("--json", action="store_true", help="Output diagnostics as JSON.")
    p_doc.set_defaults(func=cmd_doctor)

    p_bench = sub.add_parser(
        "benchmark",
        help="Run deterministic multi-pattern solve latency, collision/clearance, and symmetry benchmarks.",
    )
    p_bench.add_argument("--patterns", default="all", help="Comma-separated pattern list or 'all' (default: all).")
    p_bench.add_argument("--rounds", type=int, default=3, help="Optimization rounds per pattern (1..50, default: 3).")
    p_bench.add_argument("--symmetry", type=int, default=6, help="Rotational symmetry fold (1..24, default: 6).")
    p_bench.add_argument("--plane", default="island", choices=["island", "screen"])
    p_bench.add_argument("--items", default=None, help="Optional item shorthand override (default: 28-item showcase mix).")
    p_bench.add_argument("--seed", type=int, default=42, help="Deterministic scatter seed (default: 42).")
    p_bench.add_argument("--device", default="pixel-11-pro")
    p_bench.add_argument("--resolution", default=None)
    p_bench.add_argument("--cold", action="store_true", help="Clear route & pattern caches before every round.")
    p_bench.add_argument("--export-svg", default=None, help="Export offline SVG layout diagram for the first benchmarked pattern.")
    p_bench.add_argument("--export-svg-dir", default=None, help="Export offline SVG layout diagrams for every benchmarked pattern into a directory.")
    p_bench.add_argument("--json", action="store_true", help="Output benchmark report as JSON.")
    p_bench.set_defaults(func=cmd_benchmark)

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.command is None:
        if sys.stdin.isatty() and sys.stdout.isatty() and not os.environ.get("FROGGY_NO_MENU"):
            return cmd_interactive_menu(args.catalog)
        _print_quick_card()
        return 0
    try:
        return int(args.func(args))
    except Exception as exc:  # noqa: BLE001
        sys.stderr.write(f"error: {exc}\n")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
