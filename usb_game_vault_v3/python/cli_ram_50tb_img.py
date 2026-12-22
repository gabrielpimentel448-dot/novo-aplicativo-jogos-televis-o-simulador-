#!/usr/bin/env python3
"""CLI para auditoria, reparo, stats e check consolidado do VirtualRAM50TBImageSwap."""

import argparse
import json
import os
import sys
from dataclasses import asdict
from datetime import datetime, timezone

from allocator_ram_50tb import AllocatorRAM50TB
from virtual_ram_50tb_img import VirtualRAM50TBImageSwap


def repair_allocator_state(allocator: AllocatorRAM50TB) -> dict:
    new_bitmap: dict[int, int] = {}
    occupied_spans: list[tuple[int, int]] = []

    for rec in sorted(allocator.allocations.values(), key=lambda r: r.page_start):
        start = max(0, min(rec.page_start, allocator.arena_pages))
        end = max(start, min(rec.page_start + rec.page_count, allocator.arena_pages))
        if end - start <= 0:
            continue
        if occupied_spans and start < occupied_spans[-1][1]:
            prev_start, prev_end = occupied_spans[-1]
            occupied_spans[-1] = (prev_start, max(prev_end, end))
        else:
            occupied_spans.append((start, end))
        p = start
        while p < end:
            word_idx = p // 64
            bit_offset = p % 64
            bits = min(64 - bit_offset, end - p)
            mask = ((1 << bits) - 1) << bit_offset
            new_bitmap[word_idx] = new_bitmap.get(word_idx, 0) | mask
            p += bits

    free_list: list[tuple[int, int]] = []
    cursor = 0
    for start, end in occupied_spans:
        if start > cursor:
            free_list.append((cursor, start - cursor))
        cursor = max(cursor, end)
    if cursor < allocator.arena_pages:
        free_list.append((cursor, allocator.arena_pages - cursor))

    allocator.bitmap_words = new_bitmap
    allocator.free_list = free_list
    allocator.save_state()
    return {
        "repaired": True,
        "occupied_spans": len(occupied_spans),
        "bitmap_words": len(new_bitmap),
        "free_list_fragments": len(free_list),
    }


def prune_reports(output_path: str, keep_last: int) -> dict:
    out_dir = os.path.dirname(os.path.abspath(output_path))
    target_name = os.path.basename(output_path)
    prefix = target_name.split("_", 1)[0] + "_" if "_" in target_name else ""
    candidates: list[str] = []
    for fname in os.listdir(out_dir):
        if not fname.endswith(".json") or fname.endswith(".tmp"):
            continue
        full_path = os.path.join(out_dir, fname)
        if not os.path.isfile(full_path):
            continue
        if (prefix and fname.startswith(prefix)) or not prefix:
            candidates.append(full_path)
    candidates.sort(key=lambda p: (os.path.getmtime(p), p == os.path.abspath(output_path)), reverse=True)
    removed = []
    for old_path in candidates[keep_last:]:
        os.remove(old_path)
        removed.append(old_path)
    return {
        "keep_last": keep_last,
        "kept_count": min(len(candidates), keep_last),
        "removed_count": len(removed),
        "removed_files": removed,
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="cli_ram_50tb_img.py")
    parser.add_argument("--img-dir", default="ram_50tb_img_swap")
    parser.add_argument("--swap-path", default="ram_50tb_img_swap.meta.img")
    parser.add_argument("--l0-max-pages", type=int, default=64)
    parser.add_argument("--compression-level", type=int, default=6, choices=range(1, 10), metavar="1-9")
    parser.add_argument("--json", action="store_true")
    sub = parser.add_subparsers(dest="command", required=True)

    v_cmd = sub.add_parser("verify")
    v_cmd.add_argument("--quarantine-dir", default=None)

    r_cmd = sub.add_parser("recover")
    r_cmd.add_argument("--quarantine-dir", default="ram_50tb_quarentena")
    r_cmd.add_argument("--mode", choices=["reindex", "zero"], default="reindex")
    r_cmd.add_argument("--delete-quarantined", action="store_true")
    r_cmd.add_argument("--dry-run", action="store_true")
    r_cmd.add_argument("--sync", action="store_true")

    sub.add_parser("stats")

    a_cmd = sub.add_parser("audit-alloc")
    a_cmd.add_argument("--alloc-meta", default=None)
    a_cmd.add_argument("--base-addr", type=int, default=0)
    a_cmd.add_argument("--no-strict-bitmap", action="store_true")
    a_cmd.add_argument("--repair", action="store_true")

    c_cmd = sub.add_parser("check")
    c_cmd.add_argument("--quarantine-dir", default=None)
    c_cmd.add_argument("--alloc-meta", default=None)
    c_cmd.add_argument("--base-addr", type=int, default=0)
    c_cmd.add_argument("--no-strict-bitmap", action="store_true")
    c_cmd.add_argument("--repair", action="store_true")
    c_cmd.add_argument("--output", default=None)
    c_cmd.add_argument("--keep-last", type=int, default=None)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    with VirtualRAM50TBImageSwap(
        img_dir=args.img_dir,
        swap_path=args.swap_path,
        l0_max_pages=args.l0_max_pages,
        compression_level=args.compression_level,
    ) as ram:
        if args.command == "verify":
            report = ram.verify_images(quarantine_dir=args.quarantine_dir)
            print(json.dumps(asdict(report), indent=2, ensure_ascii=False) if args.json else report)
            return 1 if report.corrupted_count > 0 else 0
        if args.command == "recover":
            report = ram.recover_quarantined_images(
                quarantine_dir=args.quarantine_dir,
                mode=args.mode,
                delete_quarantined=args.delete_quarantined,
                dry_run=args.dry_run,
            )
            if args.sync and not args.dry_run:
                ram.sync()
            print(json.dumps(asdict(report), indent=2, ensure_ascii=False) if args.json else report)
            return 1 if report.failed_count > 0 else 0
        if args.command == "stats":
            info = ram.stats()
            print(json.dumps(info, indent=2, ensure_ascii=False) if args.json else info)
            return 0
        if args.command == "audit-alloc":
            allocator = AllocatorRAM50TB(ram, meta_path=args.alloc_meta, base_addr=args.base_addr)
            report = allocator.audit(strict_bitmap_scan=not args.no_strict_bitmap)
            repair_info = None
            if args.repair and not report.healthy:
                repair_info = repair_allocator_state(allocator)
                report = allocator.audit(strict_bitmap_scan=not args.no_strict_bitmap)
            payload = asdict(report)
            if repair_info is not None:
                payload["repair"] = repair_info
            print(json.dumps(payload, indent=2, ensure_ascii=False) if args.json else payload)
            return 0 if report.healthy else 1
        if args.command == "check":
            if args.keep_last is not None and args.keep_last < 1:
                parser.error("--keep-last deve ser maior ou igual a 1.")
            verify_report = ram.verify_images(quarantine_dir=args.quarantine_dir)
            allocator = AllocatorRAM50TB(ram, meta_path=args.alloc_meta, base_addr=args.base_addr)
            audit_report = allocator.audit(strict_bitmap_scan=not args.no_strict_bitmap)
            repair_info = None
            if args.repair and not audit_report.healthy:
                repair_info = repair_allocator_state(allocator)
                audit_report = allocator.audit(strict_bitmap_scan=not args.no_strict_bitmap)
            images_ok = verify_report.corrupted_count == 0
            allocator_ok = audit_report.healthy
            overall_ok = images_ok and allocator_ok
            consolidated = {
                "checked_at": datetime.now(timezone.utc).isoformat(),
                "ok": overall_ok,
                "images_ok": images_ok,
                "allocator_ok": allocator_ok,
                "verify": asdict(verify_report),
                "audit_alloc": asdict(audit_report),
            }
            if repair_info is not None:
                consolidated["repair"] = repair_info
            serialized = json.dumps(consolidated, indent=2, ensure_ascii=False)
            if args.output:
                out_dir = os.path.dirname(os.path.abspath(args.output))
                if out_dir:
                    os.makedirs(out_dir, exist_ok=True)
                tmp_path = f"{args.output}.tmp"
                with open(tmp_path, "w", encoding="utf-8") as f:
                    f.write(serialized + "\n")
                os.replace(tmp_path, args.output)
                consolidated["output_file"] = args.output
                if args.keep_last is not None:
                    consolidated["retention"] = prune_reports(args.output, args.keep_last)
                serialized = json.dumps(consolidated, indent=2, ensure_ascii=False)
            print(serialized if args.json else f"[CHECK] ok={overall_ok} images_ok={images_ok} allocator_ok={allocator_ok}")
            return 0 if overall_ok else 1
    return 2


if __name__ == "__main__":
    sys.exit(main())
