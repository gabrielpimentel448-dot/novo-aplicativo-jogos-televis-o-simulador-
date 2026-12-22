#!/usr/bin/env python3
"""Extensoes de auditoria e recuperacao para VirtualRAM50TBImageSwap."""

from dataclasses import dataclass, field
import os
from typing import Any, Dict, List, Literal, Optional

PAGE_SIZE = 65536


@dataclass
class ImageVerifyReport:
    directory: str
    total_checked: int
    valid_count: int
    corrupted_count: int
    corrupted_images: List[Dict[str, Any]] = field(default_factory=list)


@dataclass
class ImageRecoveryReport:
    quarantine_dir: str
    mode: str
    dry_run: bool
    total_found: int
    recovered_count: int
    zeroed_count: int
    failed_count: int
    items: List[Dict[str, Any]] = field(default_factory=list)


class ImageSwapAuditMixin:
    """Mixin com verify_images() e recover_quarantined_images() para VirtualRAM50TBImageSwap."""

    def verify_images(self, quarantine_dir: Optional[str] = None) -> ImageVerifyReport:
        img_dir = self.img_store.directory
        corrupted: List[Dict[str, Any]] = []
        valid_count = 0

        if not os.path.isdir(img_dir):
            return ImageVerifyReport(img_dir, 0, 0, 0, [])

        files = sorted(f for f in os.listdir(img_dir) if f.startswith("mem_") and f.endswith(".png"))
        if quarantine_dir:
            os.makedirs(quarantine_dir, exist_ok=True)

        for fname in files:
            full_path = os.path.join(img_dir, fname)
            stem = fname[4:-4]
            page_id = int(stem) if stem.isdigit() else -1
            try:
                if page_id < 0:
                    raise ValueError("Nome de arquivo de pagina invalido.")
                data = self.img_store.read_page(page_id)
                if data is None:
                    raise FileNotFoundError("Pagina nao encontrada no indice.")
                valid_count += 1
            except Exception as exc:
                entry: Dict[str, Any] = {
                    "page_id": page_id,
                    "file": fname,
                    "path": full_path,
                    "error_type": type(exc).__name__,
                    "reason": str(exc),
                }
                if quarantine_dir:
                    dest = os.path.join(quarantine_dir, fname)
                    try:
                        os.replace(full_path, dest)
                        entry["quarantined_to"] = dest
                    except OSError as q_exc:
                        entry["quarantine_error"] = str(q_exc)
                corrupted.append(entry)

        return ImageVerifyReport(img_dir, len(files), valid_count, len(corrupted), corrupted)

    def recover_quarantined_images(
        self,
        quarantine_dir: str = "ram_50tb_quarentena",
        mode: Literal["reindex", "zero"] = "reindex",
        delete_quarantined: bool = False,
        dry_run: bool = False,
    ) -> ImageRecoveryReport:
        if mode not in ("reindex", "zero"):
            raise ValueError("mode deve ser 'reindex' ou 'zero'.")

        items: List[Dict[str, Any]] = []
        recovered_count = 0
        zeroed_count = 0
        failed_count = 0

        if not os.path.isdir(quarantine_dir):
            return ImageRecoveryReport(quarantine_dir, mode, dry_run, 0, 0, 0, 0, [])

        files = sorted(f for f in os.listdir(quarantine_dir) if f.startswith("mem_") and f.endswith(".png"))
        if not dry_run:
            os.makedirs(self.img_store.directory, exist_ok=True)

        for fname in files:
            q_path = os.path.join(quarantine_dir, fname)
            stem = fname[4:-4]
            page_id = int(stem) if stem.isdigit() else -1

            if page_id < 0:
                failed_count += 1
                items.append({"file": fname, "page_id": page_id, "status": "failed", "reason": "Nome invalido."})
                continue

            if mode == "reindex":
                dest_path = os.path.join(self.img_store.directory, fname)
                temp_store = type(self.img_store)(
                    directory=quarantine_dir,
                    compression_level=self.img_store.compression_level,
                )
                try:
                    data = temp_store.read_page(page_id)
                    if data is None:
                        raise FileNotFoundError("Falha ao ler PNG na quarentena.")
                    if dry_run:
                        recovered_count += 1
                        items.append({
                            "file": fname,
                            "page_id": page_id,
                            "status": "would_reindex",
                            "target_path": dest_path,
                            "decoded_bytes": len(data),
                        })
                        continue
                    os.replace(q_path, dest_path)
                    self.img_pages[page_id] = fname
                    self.img_store.index[page_id] = fname
                    self.l0_cache.pop(page_id, None)
                    self.l0_dirty.discard(page_id)
                    recovered_count += 1
                    items.append({"file": fname, "page_id": page_id, "status": "reindexed", "restored_to": dest_path})
                except Exception as exc:
                    failed_count += 1
                    items.append({
                        "file": fname,
                        "page_id": page_id,
                        "status": "failed",
                        "error_type": type(exc).__name__,
                        "reason": str(exc),
                    })
            else:
                if dry_run:
                    zeroed_count += 1
                    items.append({
                        "file": fname,
                        "page_id": page_id,
                        "status": "would_zero",
                        "would_remove_quarantine_file": delete_quarantined,
                    })
                    continue
                self.l0_cache[page_id] = bytearray(PAGE_SIZE)
                self.l0_dirty.add(page_id)
                self.img_pages.pop(page_id, None)
                self.img_store.index.pop(page_id, None)
                self.swap_map.pop(page_id, None)
                entry: Dict[str, Any] = {"file": fname, "page_id": page_id, "status": "zeroed"}
                if delete_quarantined:
                    try:
                        os.remove(q_path)
                        entry["removed_quarantine_file"] = True
                    except OSError as exc:
                        failed_count += 1
                        entry["status"] = "partial_zero_remove_failed"
                        entry["reason"] = str(exc)
                        items.append(entry)
                        continue
                zeroed_count += 1
                items.append(entry)

        return ImageRecoveryReport(
            quarantine_dir, mode, dry_run, len(files), recovered_count, zeroed_count, failed_count, items
        )
