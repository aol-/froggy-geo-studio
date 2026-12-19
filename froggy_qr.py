#!/usr/bin/env python3
"""
Pure-Python ISO/IEC 18004 QR Code Generator for Froggy Geo Studio
=================================================================
Zero external dependencies (pure Python 3 stdlib). Supports single-block
Byte-mode QR Codes (Versions 1-M, 2-M, 3-M, 4-L — up to 78 UTF-8 bytes),
perfect for Android Wireless Debugging QR payloads:

    WIFI:T:ADB;S:<service>;P:<password>;;

Renders crisp high-contrast PNG images (for PC monitor / web viewing) and
compact Unicode half-block terminal QR codes (<= 37 cols, fits Pixel 11 Pro
50-column portrait terminal).

License: GPL-3.0-or-later
"""

from __future__ import annotations

import secrets
import string
from typing import List, Tuple

# (version, ec_level_bits [M=0b00, L=0b01], data_codewords, ec_codewords, max_bytes, alignment_center)
_SPECS: List[Tuple[int, int, int, int, int, int]] = [
    (1, 0b00, 16, 10, 14, 0),   # 21x21, V1-M
    (2, 0b00, 28, 16, 26, 18),  # 25x25, V2-M
    (3, 0b00, 44, 26, 42, 22),  # 29x29, V3-M
    (4, 0b01, 80, 20, 78, 26),  # 33x33, V4-L
]

# GF(256) exp/log tables with primitive polynomial 0x11D
_GF_EXP = [0] * 512
_GF_LOG = [0] * 256
_x = 1
for _i in range(255):
    _GF_EXP[_i] = _x
    _GF_LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _GF_EXP[_i] = _GF_EXP[_i - 255]


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _GF_EXP[_GF_LOG[a] + _GF_LOG[b]]


def _rs_generator_poly(degree: int) -> List[int]:
    poly = [1]
    for i in range(degree):
        root = _GF_EXP[i]
        nxt = [0] * (len(poly) + 1)
        for j, coef in enumerate(poly):
            nxt[j] ^= coef
            nxt[j + 1] ^= _gf_mul(coef, root)
        poly = nxt
    return poly


def _rs_remainder(data: List[int], ec_count: int) -> List[int]:
    gen = _rs_generator_poly(ec_count)
    rem = list(data) + [0] * ec_count
    for i in range(len(data)):
        factor = rem[i]
        if factor != 0:
            for j in range(1, len(gen)):
                rem[i + j] ^= _gf_mul(gen[j], factor)
    return rem[len(data) :]


def _format_bits(ec_bits: int, mask_id: int) -> int:
    data5 = ((ec_bits & 0b11) << 3) | (mask_id & 0b111)
    rem = data5 << 10
    for bit in range(14, 9, -1):
        if rem & (1 << bit):
            rem ^= 0x537 << (bit - 10)
    return (((data5 << 10) | rem) ^ 0x5412) & 0x7FFF


def _mask_cond(mask_id: int, r: int, c: int) -> bool:
    if mask_id == 0:
        return (r + c) % 2 == 0
    if mask_id == 1:
        return r % 2 == 0
    if mask_id == 2:
        return c % 3 == 0
    if mask_id == 3:
        return (r + c) % 3 == 0
    if mask_id == 4:
        return ((r // 2) + (c // 3)) % 2 == 0
    if mask_id == 5:
        return ((r * c) % 2) + ((r * c) % 3) == 0
    if mask_id == 6:
        return (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
    return (((r + c) % 2) + ((r * c) % 3)) % 2 == 0


def _penalty_score(mat: List[List[bool]]) -> int:
    n = len(mat)
    score = 0
    # Rule 1: Adjacent modules in row/col in same color (5+)
    for r in range(n):
        run = 1
        for c in range(1, n):
            if mat[r][c] == mat[r][c - 1]:
                run += 1
                if run == 5:
                    score += 3
                elif run > 5:
                    score += 1
            else:
                run = 1
    for c in range(n):
        run = 1
        for r in range(1, n):
            if mat[r][c] == mat[r - 1][c]:
                run += 1
                if run == 5:
                    score += 3
                elif run > 5:
                    score += 1
            else:
                run = 1
    # Rule 2: 2x2 same-color blocks
    for r in range(n - 1):
        for c in range(n - 1):
            v = mat[r][c]
            if mat[r][c + 1] == v and mat[r + 1][c] == v and mat[r + 1][c + 1] == v:
                score += 3
    # Rule 3: Finder-like 1:1:3:1:1 patterns
    p1 = [True, False, True, True, True, False, True, False, False, False, False]
    p2 = [False, False, False, False, True, False, True, True, True, False, True]
    for r in range(n):
        for c in range(n - 10):
            sl = mat[r][c : c + 11]
            if sl == p1 or sl == p2:
                score += 40
    for c in range(n):
        for r in range(n - 10):
            sl = [mat[r + k][c] for k in range(11)]
            if sl == p1 or sl == p2:
                score += 40
    # Rule 4: Balance of dark modules
    dark = sum(1 for row in mat for cell in row if cell)
    pct = (dark * 100) // (n * n)
    k = abs(pct - 50) // 5
    score += k * 10
    return score


def _apply_format(mat: List[List[bool]], fmt15: int) -> None:
    n = len(mat)
    bits = [(fmt15 >> (14 - i)) & 1 == 1 for i in range(15)]

    # Copy 1 around top-left finder
    tl_coords = [
        (8, 0), (8, 1), (8, 2), (8, 3), (8, 4), (8, 5), (8, 7), (8, 8),
        (7, 8), (5, 8), (4, 8), (3, 8), (2, 8), (1, 8), (0, 8),
    ]
    for idx, (r, c) in enumerate(tl_coords):
        mat[r][c] = bits[idx]

    # Copy 2 across bottom-left and top-right finders
    for idx in range(7):
        mat[n - 1 - idx][8] = bits[idx]
    for idx in range(8):
        mat[8][n - 8 + idx] = bits[7 + idx]


def encode_qr_matrix(text: str) -> List[List[bool]]:
    payload = text.encode("utf-8")
    spec = None
    for cand in _SPECS:
        if len(payload) <= cand[4]:
            spec = cand
            break
    if spec is None:
        raise ValueError(f"QR payload too long ({len(payload)} bytes; max 78 bytes).")

    version, ec_bits, data_cw, ec_cw, _max_b, align_center = spec
    size = 17 + 4 * version

    # 1. Build Byte-mode bit stream
    bits: List[int] = []

    def push_bits(val: int, count: int) -> None:
        for b in range(count - 1, -1, -1):
            bits.append((val >> b) & 1)

    push_bits(0b0100, 4)          # Byte mode
    push_bits(len(payload), 8)    # Character count (V1-V9)
    for byte in payload:
        push_bits(byte, 8)
    cap_bits = data_cw * 8
    term_len = min(4, cap_bits - len(bits))
    push_bits(0, term_len)
    while len(bits) % 8 != 0:
        bits.append(0)

    data_bytes: List[int] = []
    for i in range(0, len(bits), 8):
        v = 0
        for b in bits[i : i + 8]:
            v = (v << 1) | b
        data_bytes.append(v)

    pad_cycle = (0xEC, 0x11)
    p_idx = 0
    while len(data_bytes) < data_cw:
        data_bytes.append(pad_cycle[p_idx & 1])
        p_idx += 1

    ec_bytes = _rs_remainder(data_bytes, ec_cw)
    all_bytes = data_bytes + ec_bytes
    stream: List[bool] = []
    for byte in all_bytes:
        for b in range(7, -1, -1):
            stream.append(((byte >> b) & 1) == 1)
    # Remainder zero bits for V2..V6
    if version >= 2:
        stream.extend([False] * 7)

    # 2. Place function patterns
    mat = [[False] * size for _ in range(size)]
    is_func = [[False] * size for _ in range(size)]

    def set_func(r: int, c: int, val: bool) -> None:
        if 0 <= r < size and 0 <= c < size:
            mat[r][c] = val
            is_func[r][c] = True

    # Finders + 1-module white separators
    for fr, fc in ((0, 0), (0, size - 7), (size - 7, 0)):
        for dr in range(-1, 8):
            for dc in range(-1, 8):
                r, c = fr + dr, fc + dc
                if not (0 <= r < size and 0 <= c < size):
                    continue
                if dr in (-1, 7) or dc in (-1, 7):
                    set_func(r, c, False)
                elif dr in (0, 6) or dc in (0, 6) or (2 <= dr <= 4 and 2 <= dc <= 4):
                    set_func(r, c, True)
                else:
                    set_func(r, c, False)

    # Timing patterns
    for i in range(8, size - 8):
        set_func(6, i, i % 2 == 0)
        set_func(i, 6, i % 2 == 0)

    # Alignment pattern (V2..V4)
    if align_center > 0:
        for dr in range(-2, 3):
            for dc in range(-2, 3):
                dark = abs(dr) == 2 or abs(dc) == 2 or (dr == 0 and dc == 0)
                set_func(align_center + dr, align_center + dc, dark)

    # Dark module + reserve format info positions
    set_func(4 * version + 9, 8, True)
    for i in range(9):
        if not is_func[8][i]:
            set_func(8, i, False)
        if not is_func[i][8]:
            set_func(i, 8, False)
    for i in range(size - 8, size):
        set_func(8, i, False)
    for i in range(size - 7, size):
        set_func(i, 8, False)

    # 3. Zig-zag data placement
    bit_i = 0
    col = size - 1
    upward = True
    while col > 0:
        if col == 6:
            col -= 1
        row_seq = range(size - 1, -1, -1) if upward else range(0, size)
        for row in row_seq:
            for c in (col, col - 1):
                if not is_func[row][c]:
                    mat[row][c] = stream[bit_i] if bit_i < len(stream) else False
                    bit_i += 1
        col -= 2
        upward = not upward

    # 4. Evaluate masks 0..7 and pick optimal ISO penalty score
    best_mat: List[List[bool]] = mat
    best_score = 10**9
    for mask_id in range(8):
        cand = [row[:] for row in mat]
        for r in range(size):
            for c in range(size):
                if not is_func[r][c] and _mask_cond(mask_id, r, c):
                    cand[r][c] = not cand[r][c]
        _apply_format(cand, _format_bits(ec_bits, mask_id))
        sc = _penalty_score(cand)
        if sc < best_score:
            best_score = sc
            best_mat = cand

    return best_mat


def generate_pairing_token(length: int = 10) -> str:
    alphabet = string.ascii_letters + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def build_adb_qr_payload(token: str, service: str = "studio-froggy") -> str:
    return f"WIFI:T:ADB;S:{service};P:{token};;"


def render_qr_ansi(text: str, border: int = 2) -> str:
    """
    Renders QR code using Unicode half-blocks (black modules on bright white quiet zone)
    so phone cameras can scan directly off any dark or light terminal.
    """
    mat = encode_qr_matrix(text)
    n = len(mat)
    full_n = n + 2 * border
    padded = [[False] * full_n for _ in range(full_n)]
    for r in range(n):
        for c in range(n):
            padded[r + border][c + border] = mat[r][c]

    # Set black foreground (30) on bright white background (107)
    lines: List[str] = []
    for r in range(0, full_n, 2):
        row_chars: List[str] = []
        for c in range(full_n):
            top = padded[r][c]
            bot = padded[r + 1][c] if r + 1 < full_n else False
            if top and bot:
                row_chars.append("█")
            elif top and not bot:
                row_chars.append("▀")
            elif not top and bot:
                row_chars.append("▄")
            else:
                row_chars.append(" ")
        lines.append("\033[30;107m" + "".join(row_chars) + "\033[0m")
    return "\n".join(lines)


def render_qr_png(text: str, scale: int = 10, border: int = 4) -> bytes:
    """Renders crisp high-contrast black-on-white QR PNG using pure-Python RGBA PNG encoder."""
    import froggy_autopilot as fap

    mat = encode_qr_matrix(text)
    n = len(mat)
    total_mods = n + 2 * border
    w = h = total_mods * scale
    rgba = bytearray(w * h * 4)
    # Fill white background
    for i in range(0, len(rgba), 4):
        rgba[i] = 255
        rgba[i + 1] = 255
        rgba[i + 2] = 255
        rgba[i + 3] = 255

    for mr in range(n):
        for mc in range(n):
            if mat[mr][mc]:
                y0 = (mr + border) * scale
                x0 = (mc + border) * scale
                for dy in range(scale):
                    row_off = (y0 + dy) * w * 4
                    for dx in range(scale):
                        off = row_off + (x0 + dx) * 4
                        rgba[off] = 0
                        rgba[off + 1] = 0
                        rgba[off + 2] = 0
                        rgba[off + 3] = 255
    return fap.encode_png_rgba(w, h, bytes(rgba), filter_type=0)
