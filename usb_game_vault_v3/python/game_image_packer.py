#!/usr/bin/env python3
"""Exporta blocos de HD/Disco Virtual ou dados de jogo para imagens PNG lossless com dedup + zlib."""

import argparse
import hashlib
import json
import math
import os
import struct
import sys
import zlib
from dataclasses import asdict, dataclass
from typing import Dict, List, Optional, Tuple

try:
    from PIL import Image  # type: ignore
    HAS_PIL = True
except ImportError:
    HAS_PIL = False

BLOCK_SIZE = 65536
MAGIC = b"GIMG"
FRAME_FMT = "<4sBII"
FRAME_SIZE = struct.calcsize(FRAME_FMT)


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
class PackReport:
    out_dir: str
    logical_bytes: int
    unique_images: int
    dedup_hits: int
    zero_blocks_skipped: int
    images_bytes: int
    sha256: str


@dataclass
class PackVerifyReport:
    ok: bool
    out_dir: str
    manifest_found: bool
    source_type: str
    total_unique_frames: int
    verified_frames: int
    missing_frames: List[str]
    corrupted_frames: List[Dict[str, str]]
    manifest_sha256: Optional[str]


class GameImagePacker:
    def __init__(self, out_dir: str = "game_img_pack", compression_level: int = 6) -> None:
        self.out_dir = out_dir
        self.compression_level = compression_level
        self.frames_dir = os.path.join(self.out_dir, "frames")
        os.makedirs(self.frames_dir, exist_ok=True)

    def _encode_block_frame(self, block: bytes) -> bytes:
        crc = zlib.crc32(block) & 0xFFFFFFFF
        comp = zlib.compress(block, level=self.compression_level)
        flag, payload = (2, comp) if len(comp) < len(block) else (1, block)
        return struct.pack(FRAME_FMT, MAGIC, flag, len(payload), crc) + payload

    def _decode_block_frame(self, frame: bytes) -> bytes:
        if len(frame) < FRAME_SIZE:
            raise ValueError("Frame truncado.")
        magic, flag, plen, expected_crc = struct.unpack(FRAME_FMT, frame[:FRAME_SIZE])
        if magic != MAGIC:
            raise ValueError("Assinatura GIMG invalida.")
        payload = frame[FRAME_SIZE : FRAME_SIZE + plen]
        data = zlib.decompress(payload) if flag == 2 else payload
        if (zlib.crc32(data) & 0xFFFFFFFF) != expected_crc:
            raise ValueError("Falha CRC32 no frame PNG.")
        return data

    def pack_file(self, game_file_path: str, block_size: int = BLOCK_SIZE, max_blocks: Optional[int] = None) -> PackReport:
        hash_to_file: Dict[str, str] = {}
        block_table: List[Optional[str]] = []
        dedup_hits = 0
        zero_skipped = 0
        logical_bytes = 0
        hasher = hashlib.sha256()

        with open(game_file_path, "rb") as f:
            idx = 0
            while True:
                if max_blocks is not None and idx >= max_blocks:
                    break
                chunk = f.read(block_size)
                if not chunk:
                    break
                logical_bytes += len(chunk)
                hasher.update(chunk)
                if not any(chunk):
                    block_table.append(None)
                    zero_skipped += 1
                    idx += 1
                    continue
                digest = hashlib.sha1(chunk).hexdigest()
                if digest in hash_to_file:
                    block_table.append(hash_to_file[digest])
                    dedup_hits += 1
                else:
                    fname = f"blk_{len(hash_to_file):08d}.png"
                    _write_png_frame(os.path.join(self.frames_dir, fname), self._encode_block_frame(chunk))
                    hash_to_file[digest] = fname
                    block_table.append(fname)
                idx += 1

        manifest = {
            "source_type": "FILE",
            "source_name": os.path.basename(game_file_path),
            "logical_bytes": logical_bytes,
            "block_size": block_size,
            "sha256": hasher.hexdigest(),
            "blocks": block_table,
        }
        with open(os.path.join(self.out_dir, "manifest.json"), "w", encoding="utf-8") as mf:
            json.dump(manifest, mf, separators=(",", ":"))
        img_bytes = sum(
            os.path.getsize(os.path.join(self.frames_dir, n))
            for n in os.listdir(self.frames_dir)
            if n.endswith(".png")
        )
        return PackReport(self.out_dir, logical_bytes, len(hash_to_file), dedup_hits, zero_skipped, img_bytes, manifest["sha256"])

    def pack_hd80tb_mapped(self, hd: object, limit_blocks: Optional[int] = None) -> PackReport:
        hash_to_file: Dict[str, str] = {}
        mapped_entries: List[Tuple[int, Optional[str]]] = []
        dedup_hits = 0
        zero_skipped = 0
        hasher = hashlib.sha256()
        extents = getattr(hd, "extents", {})
        block_ids = sorted(extents.keys())
        if limit_blocks is not None:
            block_ids = block_ids[:limit_blocks]
        for bid in block_ids:
            data = hd.read_block(bid)
            hasher.update(struct.pack("<Q", bid) + data)
            if not any(data):
                mapped_entries.append((bid, None))
                zero_skipped += 1
                continue
            digest = hashlib.sha1(data).hexdigest()
            if digest in hash_to_file:
                mapped_entries.append((bid, hash_to_file[digest]))
                dedup_hits += 1
            else:
                fname = f"blk_{len(hash_to_file):08d}.png"
                _write_png_frame(os.path.join(self.frames_dir, fname), self._encode_block_frame(data))
                hash_to_file[digest] = fname
                mapped_entries.append((bid, fname))
        manifest = {
            "source_type": "HD80TB_MAPPED",
            "block_size": BLOCK_SIZE,
            "sha256": hasher.hexdigest(),
            "mapped_blocks": mapped_entries,
        }
        with open(os.path.join(self.out_dir, "manifest.json"), "w", encoding="utf-8") as mf:
            json.dump(manifest, mf, separators=(",", ":"))
        img_bytes = sum(
            os.path.getsize(os.path.join(self.frames_dir, n))
            for n in os.listdir(self.frames_dir)
            if n.endswith(".png")
        )
        return PackReport(self.out_dir, len(block_ids) * BLOCK_SIZE, len(hash_to_file), dedup_hits, zero_skipped, img_bytes, manifest["sha256"])

    def verify_pack(self) -> PackVerifyReport:
        manifest_path = os.path.join(self.out_dir, "manifest.json")
        if not os.path.isfile(manifest_path):
            return PackVerifyReport(False, self.out_dir, False, "unknown", 0, 0, [], [{"file": "manifest.json", "reason": "Manifesto nao encontrado."}], None)
        try:
            with open(manifest_path, "r", encoding="utf-8") as mf:
                manifest = json.load(mf)
        except Exception as exc:
            return PackVerifyReport(False, self.out_dir, True, "unknown", 0, 0, [], [{"file": "manifest.json", "reason": f"JSON invalido: {exc}"}], None)
        source_type = str(manifest.get("source_type", "FILE"))
        manifest_sha256 = manifest.get("sha256")
        unique_files: List[str] = []
        seen: set[str] = set()
        if isinstance(manifest.get("blocks"), list):
            for fname in manifest["blocks"]:
                if fname and fname not in seen:
                    seen.add(fname)
                    unique_files.append(fname)
        elif isinstance(manifest.get("mapped_blocks"), list):
            for item in manifest["mapped_blocks"]:
                if isinstance(item, (list, tuple)) and len(item) == 2 and item[1] and item[1] not in seen:
                    seen.add(item[1])
                    unique_files.append(item[1])
        else:
            return PackVerifyReport(False, self.out_dir, True, source_type, 0, 0, [], [{"file": "manifest.json", "reason": "Tabela de blocos ausente."}], manifest_sha256)

        missing_frames: List[str] = []
        corrupted_frames: List[Dict[str, str]] = []
        verified_frames = 0
        for fname in unique_files:
            fpath = os.path.join(self.frames_dir, fname)
            if not os.path.isfile(fpath):
                missing_frames.append(fname)
                continue
            try:
                self._decode_block_frame(_read_png_frame(fpath))
                verified_frames += 1
            except Exception as exc:
                corrupted_frames.append({"file": fname, "error": type(exc).__name__, "reason": str(exc)})
        ok = (len(missing_frames) == 0) and (len(corrupted_frames) == 0)
        return PackVerifyReport(ok, self.out_dir, True, source_type, len(unique_files), verified_frames, missing_frames, corrupted_frames, manifest_sha256)

    def unpack_file(self, output_file_path: str) -> str:
        manifest_path = os.path.join(self.out_dir, "manifest.json")
        with open(manifest_path, "r", encoding="utf-8") as mf:
            manifest = json.load(mf)
        block_size = int(manifest["block_size"])
        logical_bytes = int(manifest["logical_bytes"])
        blocks: List[Optional[str]] = manifest["blocks"]
        cache: Dict[str, bytes] = {}
        hasher = hashlib.sha256()
        written = 0
        os.makedirs(os.path.dirname(os.path.abspath(output_file_path)) or ".", exist_ok=True)
        with open(output_file_path, "wb") as out:
            for fname in blocks:
                chunk_len = min(block_size, logical_bytes - written)
                if fname is None:
                    data = b"\x00" * chunk_len
                else:
                    if fname not in cache:
                        cache[fname] = self._decode_block_frame(_read_png_frame(os.path.join(self.frames_dir, fname)))
                    data = cache[fname][:chunk_len]
                out.write(data)
                hasher.update(data)
                written += len(data)
        digest = hasher.hexdigest()
        if digest != manifest["sha256"]:
            raise ValueError(f"SHA-256 divergente na restauracao: {digest} != {manifest['sha256']}")
        return digest


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="game_image_packer.py")
    parser.add_argument("--out-dir", default="game_img_pack")
    parser.add_argument("--compression-level", type=int, default=6, choices=range(1, 10), metavar="1-9")
    parser.add_argument("--json", action="store_true")
    sub = parser.add_subparsers(dest="command", required=True)
    p_file = sub.add_parser("pack")
    p_file.add_argument("input_file")
    p_file.add_argument("--block-size", type=int, default=BLOCK_SIZE)
    p_file.add_argument("--max-blocks", type=int, default=None)
    p_hd = sub.add_parser("pack-hd")
    p_hd.add_argument("--img-path", default="hd_80tb.img")
    p_hd.add_argument("--limit-blocks", type=int, default=None)
    p_up = sub.add_parser("unpack")
    p_up.add_argument("output_file")
    sub.add_parser("verify-pack")
    return parser


def main(argv: Optional[List[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    packer = GameImagePacker(out_dir=args.out_dir, compression_level=args.compression_level)
    if args.command == "pack":
        report = packer.pack_file(args.input_file, block_size=args.block_size, max_blocks=args.max_blocks)
        print(json.dumps(asdict(report), indent=2, ensure_ascii=False) if args.json else report)
        return 0
    if args.command == "pack-hd":
        from hd_80tb import HD80TB  # type: ignore
        with HD80TB(args.img_path) as hd:
            report = packer.pack_hd80tb_mapped(hd, limit_blocks=args.limit_blocks)
        print(json.dumps(asdict(report), indent=2, ensure_ascii=False) if args.json else report)
        return 0
    if args.command == "unpack":
        digest = packer.unpack_file(args.output_file)
        payload = {"ok": True, "out_dir": args.out_dir, "output_file": args.output_file, "sha256": digest}
        print(json.dumps(payload, indent=2, ensure_ascii=False) if args.json else f"[UNPACK] ok=True output={args.output_file} sha256={digest}")
        return 0
    if args.command == "verify-pack":
        report = packer.verify_pack()
        print(json.dumps(asdict(report), indent=2, ensure_ascii=False) if args.json else report)
        return 0 if report.ok else 1
    return 2


if __name__ == "__main__":
    sys.exit(main())
