#!/usr/bin/env python3
"""Cofre de saves em PNG lossless: grava apenas fases, niveis, manual de habilidades e configs."""

import argparse
import hashlib
import json
import math
import os
import struct
import sys
import zlib
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

try:
    from PIL import Image  # type: ignore
    HAS_PIL = True
except ImportError:
    HAS_PIL = False

MAGIC = b"SAV1"
FRAME_FMT = "<4sBII"
FRAME_SIZE = struct.calcsize(FRAME_FMT)
ALLOWED_CATEGORIES = {"stages", "levels", "skill_manual", "game_config", "pad_config"}


def _png_chunk(chunk_type: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(chunk_type + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + chunk_type + data + struct.pack(">I", crc)


def _encode_png_rgba_raw(width: int, height: int, rgba_bytes: bytes) -> bytes:
    stride = width * 4
    raw_rows = bytearray()
    for y in range(height):
        raw_rows.append(0)
        start = y * stride
        raw_rows.extend(rgba_bytes[start : start + stride])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw_rows), level=6)
    return b"\x89PNG\r\n\x1a\n" + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"IDAT", idat) + _png_chunk(b"IEND", b"")


def _decode_png_rgba_raw(png_bytes: bytes) -> Tuple[int, int, bytes]:
    if not png_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError("PNG invalido.")
    pos = 8
    width = height = 0
    idat_parts: List[bytes] = []
    while pos < len(png_bytes):
        length = struct.unpack(">I", png_bytes[pos : pos + 4])[0]
        ctype = png_bytes[pos + 4 : pos + 8]
        data = png_bytes[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type = struct.unpack(">IIBB", data[:10])
            if bit_depth != 8 or color_type != 6:
                raise ValueError("Fallback puro exige PNG RGBA 8-bit.")
        elif ctype == b"IDAT":
            idat_parts.append(data)
        elif ctype == b"IEND":
            break
    raw = zlib.decompress(b"".join(idat_parts))
    stride = width * 4
    out = bytearray(width * height * 4)
    for y in range(height):
        row_start = y * (stride + 1)
        filter_type = raw[row_start]
        row = raw[row_start + 1 : row_start + 1 + stride]
        dst = y * stride
        if filter_type == 0:
            out[dst : dst + stride] = row
        elif filter_type == 1:
            for i in range(stride):
                left = out[dst + i - 4] if i >= 4 else 0
                out[dst + i] = (row[i] + left) & 0xFF
        elif filter_type == 2:
            for i in range(stride):
                up = out[dst - stride + i] if y > 0 else 0
                out[dst + i] = (row[i] + up) & 0xFF
        else:
            raise ValueError(f"Filtro PNG {filter_type} nao suportado; instale Pillow.")
    return width, height, bytes(out)


def _write_png_frame(path: str, frame: bytes) -> None:
    payload = struct.pack("<I", len(frame)) + frame
    pixels = (len(payload) + 3) // 4
    side = max(16, math.isqrt(pixels) + (1 if math.isqrt(pixels) ** 2 < pixels else 0))
    rgba = payload.ljust(side * side * 4, b"\x00")
    if HAS_PIL:
        Image.frombytes("RGBA", (side, side), rgba).save(path, format="PNG", optimize=False)
    else:
        with open(path, "wb") as f:
            f.write(_encode_png_rgba_raw(side, side, rgba))


def _read_png_frame(path: str) -> bytes:
    if HAS_PIL:
        with Image.open(path) as img:
            rgba = img.convert("RGBA").tobytes()
    else:
        with open(path, "rb") as f:
            _, _, rgba = _decode_png_rgba_raw(f.read())
    frame_len = struct.unpack("<I", rgba[:4])[0]
    return rgba[4 : 4 + frame_len]


@dataclass
class SaveVaultReport:
    game_id: str
    vault_dir: str
    saved_categories: List[str]
    total_png_bytes: int
    sha256: str


class SaveOnlyImageVault:
    def __init__(self, vault_dir: str = "saves_png_vault", compression_level: int = 6) -> None:
        self.vault_dir = vault_dir
        self.compression_level = compression_level
        os.makedirs(self.vault_dir, exist_ok=True)

    def _encode_frame(self, raw: bytes) -> bytes:
        crc = zlib.crc32(raw) & 0xFFFFFFFF
        comp = zlib.compress(raw, level=self.compression_level)
        flag, payload = (2, comp) if len(comp) < len(raw) else (1, raw)
        return struct.pack(FRAME_FMT, MAGIC, flag, len(payload), crc) + payload

    def _decode_frame(self, frame: bytes) -> bytes:
        if len(frame) < FRAME_SIZE:
            raise ValueError("Frame de save truncado.")
        magic, flag, plen, expected_crc = struct.unpack(FRAME_FMT, frame[:FRAME_SIZE])
        if magic != MAGIC:
            raise ValueError("Assinatura SAV1 invalida.")
        payload = frame[FRAME_SIZE : FRAME_SIZE + plen]
        data = zlib.decompress(payload) if flag == 2 else payload
        if (zlib.crc32(data) & 0xFFFFFFFF) != expected_crc:
            raise ValueError("Falha CRC32 no save em PNG.")
        return data

    def _game_dir(self, game_id: str) -> str:
        safe = "".join(c if c.isalnum() or c in ("-", "_") else "_" for c in game_id)
        path = os.path.join(self.vault_dir, safe)
        os.makedirs(path, exist_ok=True)
        return path

    def save_game_progress(self, game_id: str, *, stages, levels, skill_manual, game_config, pad_config, usb_launcher=None) -> SaveVaultReport:
        sections = {
            "stages": stages,
            "levels": levels,
            "skill_manual": skill_manual,
            "game_config": game_config,
            "pad_config": pad_config,
        }
        gdir = self._game_dir(game_id)
        manifest_entries: Dict[str, Dict[str, Any]] = {}
        hasher = hashlib.sha256()
        total_png_bytes = 0

        for cat, obj in sections.items():
            if cat not in ALLOWED_CATEGORIES:
                continue
            raw_json = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            frame = self._encode_frame(raw_json)
            fname = f"{game_id}_{cat}.png"
            fpath = os.path.join(gdir, fname)
            _write_png_frame(fpath, frame)
            fsize = os.path.getsize(fpath)
            total_png_bytes += fsize
            cat_hash = hashlib.sha256(raw_json).hexdigest()
            hasher.update(cat.encode("utf-8") + cat_hash.encode("utf-8"))
            manifest_entries[cat] = {"file": fname, "raw_bytes": len(raw_json), "png_bytes": fsize, "sha256": cat_hash}

        bundle_sha256 = hasher.hexdigest()
        manifest = {
            "schema": "SAVE_ONLY_VAULT_V1",
            "game_id": game_id,
            "saved_at": datetime.now(timezone.utc).isoformat(),
            "mode": "SAVE_ONLY_NO_GAME_BINARY",
            "usb_launcher": usb_launcher or {},
            "categories": manifest_entries,
            "bundle_sha256": bundle_sha256,
        }
        manifest_path = os.path.join(gdir, "manifest.json")
        tmp = f"{manifest_path}.tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(manifest, f, indent=2, ensure_ascii=False)
        os.replace(tmp, manifest_path)
        return SaveVaultReport(game_id, gdir, sorted(manifest_entries.keys()), total_png_bytes, bundle_sha256)

    def load_game_progress(self, game_id: str) -> Dict[str, Any]:
        gdir = self._game_dir(game_id)
        with open(os.path.join(gdir, "manifest.json"), "r", encoding="utf-8") as f:
            manifest = json.load(f)
        loaded: Dict[str, Any] = {
            "game_id": game_id,
            "saved_at": manifest.get("saved_at"),
            "usb_launcher": manifest.get("usb_launcher", {}),
            "data": {},
        }
        hasher = hashlib.sha256()
        for cat, meta in manifest.get("categories", {}).items():
            if cat not in ALLOWED_CATEGORIES:
                continue
            raw_json = self._decode_frame(_read_png_frame(os.path.join(gdir, meta["file"])))
            actual_hash = hashlib.sha256(raw_json).hexdigest()
            if actual_hash != meta["sha256"]:
                raise ValueError(f"SHA-256 divergente em {cat}.")
            hasher.update(cat.encode("utf-8") + actual_hash.encode("utf-8"))
            loaded["data"][cat] = json.loads(raw_json.decode("utf-8"))
        if hasher.hexdigest() != manifest.get("bundle_sha256"):
            raise ValueError("Hash geral do cofre divergente.")
        return loaded


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="save_only_image_vault.py")
    p.add_argument("--vault-dir", default="saves_png_vault")
    p.add_argument("--json", action="store_true")
    sub = p.add_subparsers(dest="command", required=True)
    ps = sub.add_parser("save")
    ps.add_argument("game_id")
    ps.add_argument("--input-json", required=True)
    ps.add_argument("--usb-mount", default=None)
    ps.add_argument("--game-entry", default=None)
    pl = sub.add_parser("load")
    pl.add_argument("game_id")
    pl.add_argument("--output-json", default=None)
    return p


def main(argv: Optional[List[str]] = None) -> int:
    args = build_parser().parse_args(argv)
    vault = SaveOnlyImageVault(vault_dir=args.vault_dir)
    if args.command == "save":
        with open(args.input_json, "r", encoding="utf-8") as f:
            payload = json.load(f)
        usb_info = {"usb_mount": args.usb_mount, "game_entry": args.game_entry, "launch_on_pull": True} if (args.usb_mount or args.game_entry) else {}
        report = vault.save_game_progress(
            args.game_id,
            stages=payload.get("stages", {}),
            levels=payload.get("levels", {}),
            skill_manual=payload.get("skill_manual", {}),
            game_config=payload.get("game_config", {}),
            pad_config=payload.get("pad_config", {}),
            usb_launcher=usb_info,
        )
        print(json.dumps(report.__dict__, indent=2, ensure_ascii=False) if args.json else f"[SAVE-VAULT] game={report.game_id} sha256={report.sha256[:12]}")
        return 0
    if args.command == "load":
        restored = vault.load_game_progress(args.game_id)
        serialized = json.dumps(restored, indent=2, ensure_ascii=False)
        if args.output_json:
            with open(args.output_json, "w", encoding="utf-8") as f:
                f.write(serialized + "\n")
        if args.json or not args.output_json:
            print(serialized)
        return 0
    return 2


if __name__ == "__main__":
    sys.exit(main())
