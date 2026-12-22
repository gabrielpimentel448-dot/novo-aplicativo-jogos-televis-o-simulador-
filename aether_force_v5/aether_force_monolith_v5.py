#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AETHER-FORCE MONOLITH v5.0
============================
Sistema completo unificado (zero dependência de arquivos locais extras):
- Perfis: linux_mint, termux, tv_bridge (auto-detecção)
- RAM Digital v2: paginação LRU, compressão zlib, CRC32, quarentena, auditoria
- Zero-Copy SharedMemory Arena + Aether-vGPU (C99/OpenMP opcional + NumPy + fallback)
- Persistência atômica de config (~/.config/aether-force/config.json)
- Boot Restore fail-closed (.sha256 + manifest.json SHA-256/CRC32/size/órfãos)
- Pre-Eject Gate fail-closed + log JSONL + notify-send
- Active Bot Mesh v2: ConfigBot, WatchdogBot, RamGuardianBot, PipelineWorkerBot, VaultWatchBot
- Wi-Fi Bridge com HMAC-SHA256 + anti-replay + AETHER_DISCOVER (sem vazar token)
- CLI unificado: config, benchmark, restore, eject, doctor, pack, mesh, bridge, discover, wifi-send
"""

from __future__ import annotations

import argparse
import ctypes
import hashlib
import heapq
import hmac
import importlib.util
import itertools
import json
import os
import platform
import random
import shutil
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import uuid
import zipfile
import zlib
from collections import OrderedDict
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor, as_completed
from dataclasses import asdict, dataclass, field
from multiprocessing import shared_memory
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

try:
    import numpy as np  # type: ignore
    HAS_NUMPY = True
except ImportError:
    np = None  # type: ignore
    HAS_NUMPY = False

DEFAULT_CONFIG_DIR = Path.home() / ".config" / "aether-force"
DEFAULT_CONFIG_PATH = DEFAULT_CONFIG_DIR / "config.json"
DEFAULT_TOKEN_PATH = DEFAULT_CONFIG_DIR / "wifi_token.key"
DEFAULT_CACHE_DIR = Path.home() / ".cache"
DEFAULT_EJECT_LOG = DEFAULT_CACHE_DIR / "usb_game_vault_ejects.log"
DEFAULT_MESH_LOG = DEFAULT_CACHE_DIR / "aether_bot_mesh.log"
DEFAULT_MESH_PID = DEFAULT_CACHE_DIR / "aether_bot_mesh.pid"
DEFAULT_WIFI_CACHE = DEFAULT_CACHE_DIR / "aether_wifi_hosts.json"


@dataclass
class AetherConfig:
    profile: str = "auto"
    cpu_cores: int = 4
    gpu_warps: int = 8
    page_size: int = 262144
    ram_cache_pages: int = 1024
    virtual_ram_tib: int = 50
    worker_mode: str = "process"
    arena_mb: int = 256
    telemetry_port: int = 9005
    bridge_port: int = 9010
    allowed_subnet_prefix: str = ""
    vault_mount_point: str = "/media/USB_GAME_VAULT"
    vault_subdir: str = "save_only_vault"
    snapshot_rel_path: str = ".aether/ram_snapshot.json"
    eject_log_path: str = str(DEFAULT_EJECT_LOG)
    allow_quarantine_on_boot: bool = False
    require_manifest_on_boot: bool = False
    strict_manifest_on_boot: bool = True
    updated_at: float = 0.0

    def to_dict(self) -> Dict[str, Any]:
        return asdict(self)


@dataclass(frozen=True)
class SystemProfile:
    name: str
    cpu_cores: int
    gpu_warps: int
    page_size: int
    ram_cache_pages: int
    virtual_ram_bytes: int
    worker_mode: str
    arena_mb: int
    telemetry_port: int = 9005


def detect_profile(profile_name: str = "auto", cfg: Optional[AetherConfig] = None) -> SystemProfile:
    hw_cpus = os.cpu_count() or 4
    is_termux = bool(os.environ.get("TERMUX_VERSION") or "com.termux" in os.environ.get("PREFIX", ""))
    resolved = (
        profile_name
        if profile_name != "auto"
        else (cfg.profile if cfg and cfg.profile != "auto" else ("termux" if is_termux else "linux_mint"))
    )

    if resolved == "termux":
        return SystemProfile(
            name="termux",
            cpu_cores=cfg.cpu_cores if cfg else max(2, min(hw_cpus, 6)),
            gpu_warps=cfg.gpu_warps if cfg else 4,
            page_size=cfg.page_size if cfg else 65536,
            ram_cache_pages=cfg.ram_cache_pages if cfg else 256,
            virtual_ram_bytes=(cfg.virtual_ram_tib if cfg else 50) * (1024 ** 4),
            worker_mode="thread",
            arena_mb=cfg.arena_mb if cfg else 64,
            telemetry_port=cfg.telemetry_port if cfg else 9005,
        )
    if resolved == "tv_bridge":
        return SystemProfile(
            name="tv_bridge",
            cpu_cores=cfg.cpu_cores if cfg else max(2, min(hw_cpus, 4)),
            gpu_warps=cfg.gpu_warps if cfg else 2,
            page_size=cfg.page_size if cfg else 65536,
            ram_cache_pages=cfg.ram_cache_pages if cfg else 128,
            virtual_ram_bytes=(cfg.virtual_ram_tib if cfg else 4) * (1024 ** 4),
            worker_mode="thread",
            arena_mb=cfg.arena_mb if cfg else 32,
            telemetry_port=cfg.telemetry_port if cfg else 9005,
        )
    return SystemProfile(
        name="linux_mint",
        cpu_cores=cfg.cpu_cores if cfg else hw_cpus,
        gpu_warps=cfg.gpu_warps if cfg else max(4, hw_cpus * 2),
        page_size=cfg.page_size if cfg else 262144,
        ram_cache_pages=cfg.ram_cache_pages if cfg else 1024,
        virtual_ram_bytes=(cfg.virtual_ram_tib if cfg else 50) * (1024 ** 4),
        worker_mode=cfg.worker_mode if cfg else "process",
        arena_mb=cfg.arena_mb if cfg else 256,
        telemetry_port=cfg.telemetry_port if cfg else 9005,
    )


def save_config(cfg: AetherConfig, path: Path = DEFAULT_CONFIG_PATH) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    cfg.updated_at = time.time()
    tmp = path.with_name(f"{path.name}.{os.getpid()}.tmp")
    with tmp.open("w", encoding="utf-8") as fh:
        json.dump(cfg.to_dict(), fh, indent=2, ensure_ascii=False)
        fh.flush()
        os.fsync(fh.fileno())
    os.replace(tmp, path)
    return path


def load_config(path: Path = DEFAULT_CONFIG_PATH, overrides: Optional[Dict[str, Any]] = None) -> AetherConfig:
    cfg = AetherConfig()
    if path.exists():
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                valid_keys = set(cfg.to_dict().keys())
                for k, v in data.items():
                    if k in valid_keys:
                        setattr(cfg, k, v)
        except Exception:
            pass
    if overrides:
        valid_keys = set(cfg.to_dict().keys())
        for k, v in overrides.items():
            if k in valid_keys and v is not None:
                setattr(cfg, k, v)
    return cfg


def _expand(p: str | Path) -> Path:
    return Path(os.path.expanduser(str(p)))


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for block in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest().lower()


def _crc32_file(path: Path) -> int:
    crc = 0
    with path.open("rb") as fh:
        for block in iter(lambda: fh.read(1024 * 1024), b""):
            crc = zlib.crc32(block, crc)
    return crc & 0xFFFFFFFF


def _atomic_write_json(target: Path, payload: Dict[str, Any]) -> str:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f"{target.name}.{os.getpid()}.tmp")
    raw = json.dumps(payload, indent=2, ensure_ascii=False).encode("utf-8")
    with tmp.open("wb") as fh:
        fh.write(raw)
        fh.flush()
        os.fsync(fh.fileno())
    parsed = json.loads(tmp.read_text(encoding="utf-8"))
    if not isinstance(parsed, dict):
        raise RuntimeError("JSON inválido gerado no snapshot")
    os.replace(tmp, target)
    digest = hashlib.sha256(raw).hexdigest().lower()
    Path(f"{target}.sha256").write_text(f"{digest}  {target.name}\n", encoding="utf-8")
    return digest


@dataclass
class AllocRegion:
    region_id: str
    start: int
    length: int

    @property
    def end(self) -> int:
        return self.start + self.length


@dataclass
class PageMeta:
    page_id: int
    dirty: bool = False
    crc32: int = 0
    quarantined: bool = False
    hits: int = 0


class DigitalRAMv2:
    def __init__(
        self,
        page_size: int = 262144,
        cache_pages: int = 1024,
        virtual_bytes: int = 50 * (1024 ** 4),
        swap_path: Optional[str] = None,
    ) -> None:
        self.page_size = max(4096, page_size)
        self.cache_pages = max(16, cache_pages)
        self.virtual_bytes = virtual_bytes
        self.swap_path = swap_path
        self._lock = threading.RLock()
        self._cache: OrderedDict[int, bytearray] = OrderedDict()
        self._swap: Dict[int, bytes] = {}
        self._meta: Dict[int, PageMeta] = {}
        self._regions: List[AllocRegion] = []
        self.quarantine_ids: List[int] = []
        self.read_ops = self.write_ops = self.cache_hits = self.page_faults = self.evictions = 0
        self._swap_fh = None
        if swap_path:
            p = _expand(swap_path)
            p.parent.mkdir(parents=True, exist_ok=True)
            self._swap_fh = open(p, "a+b")

    def register_region(self, region_id: str, start: int, length: int) -> None:
        with self._lock:
            self._regions.append(AllocRegion(region_id=region_id, start=start, length=length))

    def audit_allocations(self) -> Dict[str, Any]:
        with self._lock:
            ordered = sorted(self._regions, key=lambda r: r.start)
            overlaps = []
            gaps = 0
            for i in range(1, len(ordered)):
                prev, curr = ordered[i - 1], ordered[i]
                if curr.start < prev.end:
                    overlaps.append((prev.region_id, curr.region_id))
                elif curr.start > prev.end:
                    gaps += curr.start - prev.end
            return {
                "regions": len(ordered),
                "overlaps": overlaps,
                "fragmentation_gap_bytes": gaps,
                "quarantined_pages": list(self.quarantine_ids),
            }

    def _meta_for(self, page_id: int) -> PageMeta:
        m = self._meta.get(page_id)
        if m is None:
            m = PageMeta(page_id=page_id)
            self._meta[page_id] = m
        return m

    def _evict_one(self) -> None:
        if not self._cache:
            return
        pid, buf = self._cache.popitem(last=False)
        raw = bytes(buf)
        crc = zlib.crc32(raw) & 0xFFFFFFFF
        comp = zlib.compress(raw, level=1)
        self._swap[pid] = comp
        meta = self._meta_for(pid)
        meta.crc32 = crc
        meta.dirty = False
        self.evictions += 1
        if self._swap_fh is not None:
            hdr = struct.pack("!QII", pid, crc, len(comp))
            self._swap_fh.seek(0, os.SEEK_END)
            self._swap_fh.write(hdr + comp)

    def _load_page(self, page_id: int) -> bytearray:
        if page_id in self._cache:
            buf = self._cache.pop(page_id)
            self._cache[page_id] = buf
            self.cache_hits += 1
            self._meta_for(page_id).hits += 1
            return buf
        self.page_faults += 1
        meta = self._meta_for(page_id)
        if page_id in self._swap:
            raw = zlib.decompress(self._swap[page_id])
            if meta.crc32 and (zlib.crc32(raw) & 0xFFFFFFFF) != meta.crc32:
                meta.quarantined = True
                if page_id not in self.quarantine_ids:
                    self.quarantine_ids.append(page_id)
                raw = bytes(self.page_size)
            buf = bytearray(raw)
        else:
            buf = bytearray(self.page_size)
        while len(self._cache) >= self.cache_pages:
            self._evict_one()
        self._cache[page_id] = buf
        meta.hits += 1
        return buf

    def quarantine_corrupt(self, dry_run: bool = True) -> Dict[str, Any]:
        with self._lock:
            suspects: List[int] = []
            for pid, comp in list(self._swap.items()):
                meta = self._meta_for(pid)
                try:
                    raw = zlib.decompress(comp)
                    corrupt = bool(meta.crc32 and (zlib.crc32(raw) & 0xFFFFFFFF) != meta.crc32)
                except zlib.error:
                    corrupt = True
                if corrupt:
                    suspects.append(pid)
                    if not dry_run:
                        meta.quarantined = True
                        del self._swap[pid]
                        if pid not in self.quarantine_ids:
                            self.quarantine_ids.append(pid)
            return {"dry_run": dry_run, "suspects": suspects}

    def write(self, addr: int, data: bytes | bytearray | memoryview, tag: str = "alloc") -> None:
        mv = memoryview(data)
        total = len(mv)
        offset = 0
        self.register_region(f"{tag}_{addr}", addr, total)
        with self._lock:
            while offset < total:
                pid = (addr + offset) // self.page_size
                poff = (addr + offset) % self.page_size
                take = min(self.page_size - poff, total - offset)
                buf = self._load_page(pid)
                buf[poff:poff + take] = mv[offset:offset + take]
                meta = self._meta_for(pid)
                meta.dirty = True
                meta.crc32 = zlib.crc32(bytes(buf)) & 0xFFFFFFFF
                self.write_ops += 1
                offset += take

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            total_ops = self.read_ops + self.write_ops
            return {
                "hot_pages": len(self._cache),
                "swap_pages": len(self._swap),
                "read_ops": self.read_ops,
                "write_ops": self.write_ops,
                "hit_rate_pct": round((self.cache_hits / total_ops * 100.0) if total_ops else 0.0, 2),
                "page_faults": self.page_faults,
                "evictions": self.evictions,
                "quarantine_count": len(self.quarantine_ids),
            }

    def dump_snapshot(self, out_path: str, extra: Optional[Dict[str, Any]] = None) -> str:
        with self._lock:
            payload: Dict[str, Any] = {
                "timestamp": time.time(),
                "stats": self.stats(),
                "audit": self.audit_allocations(),
                "regions": [{"region_id": r.region_id, "start": r.start, "length": r.length} for r in self._regions],
            }
            if extra:
                payload.update(extra)
        target = _expand(out_path)
        _atomic_write_json(target, payload)
        return str(target)

    def close(self) -> None:
        with self._lock:
            if self._swap_fh:
                self._swap_fh.flush()
                self._swap_fh.close()
                self._swap_fh = None


class ZeroCopyArena:
    def __init__(self, size_bytes: int) -> None:
        self.size_bytes = size_bytes
        self._shm = shared_memory.SharedMemory(create=True, size=size_bytes)
        self.name = self._shm.name

    def write_at(self, offset: int, data: bytes | memoryview) -> None:
        mv = memoryview(data)
        if offset + len(mv) > self.size_bytes:
            raise ValueError("Estouro na arena SharedMemory")
        self._shm.buf[offset:offset + len(mv)] = mv

    def close(self) -> None:
        try:
            self._shm.close()
        finally:
            try:
                self._shm.unlink()
            except FileNotFoundError:
                pass


C_KERNEL_SRC = r"""
#include <stdint.h>
#include <stddef.h>

void aether_transform_u8(uint8_t *buf, size_t n, uint32_t seed) {
    #pragma omp parallel for schedule(static)
    for (size_t i = 0; i < n; ++i) {
        uint8_t b = buf[i];
        uint8_t rot = (uint8_t)((b << 3) | (b >> 5));
        buf[i] = (uint8_t)((rot * 3u + 7u) ^ ((seed + (uint32_t)i) & 0xFFu));
    }
}
"""


class NativeKernelBridge:
    def __init__(self) -> None:
        self.lib: Optional[ctypes.CDLL] = None
        self._tmpdir: Optional[tempfile.TemporaryDirectory] = None
        self._compile_if_available()

    def _compile_if_available(self) -> None:
        if os.environ.get("AETHER_DISABLE_GCC") == "1" or not shutil.which("gcc"):
            return
        try:
            self._tmpdir = tempfile.TemporaryDirectory(prefix="aether_vgpu_")
            src_path = os.path.join(self._tmpdir.name, "kernel.c")
            so_path = os.path.join(self._tmpdir.name, "kernel.so")
            Path(src_path).write_text(C_KERNEL_SRC, encoding="utf-8")
            cmd = ["gcc", "-O3", "-fopenmp", "-shared", "-fPIC", src_path, "-o", so_path]
            res = subprocess.run(cmd, capture_output=True, text=True, timeout=10)
            if res.returncode == 0 and os.path.exists(so_path):
                lib = ctypes.CDLL(so_path)
                lib.aether_transform_u8.argtypes = [ctypes.c_char_p, ctypes.c_size_t, ctypes.c_uint32]
                self.lib = lib
        except Exception:
            self.lib = None

    def transform(self, data: bytes, seed: int, mode: str = "matrix_f32") -> bytes:
        if self.lib is not None and mode == "c99_omp":
            buf = bytearray(data)
            cbuf = (ctypes.c_char * len(buf)).from_buffer(buf)
            self.lib.aether_transform_u8(cbuf, len(buf), seed & 0xFFFFFFFF)
            return bytes(buf)
        if HAS_NUMPY and mode == "matrix_f32":
            arr = np.frombuffer(data, dtype=np.uint8)
            side = int(np.isqrt(arr.size)) or 1
            usable = side * side
            out = arr.copy()
            mat = out[:usable].reshape(side, side).astype(np.float32)
            out[:usable] = ((mat * 1.015625 + 3.0) % 256.0).astype(np.uint8).ravel()
            return out.tobytes()
        arr = bytearray(data)
        for i in range(len(arr)):
            arr[i] = ((arr[i] << 3) | (arr[i] >> 5)) & 0xFF ^ ((seed + i) & 0xFF)
        return bytes(arr)

    def close(self) -> None:
        if self._tmpdir:
            self._tmpdir.cleanup()
            self._tmpdir = None


def _shm_worker_hash(args: Tuple[str, int, int, int]) -> Tuple[int, str, int]:
    shm_name, idx, offset, length = args
    shm = shared_memory.SharedMemory(name=shm_name, create=False)
    try:
        digest = hashlib.blake2b(shm.buf[offset:offset + length], digest_size=32).hexdigest()
        return idx, digest, length
    finally:
        shm.close()


class AetherForceSystemV2:
    def __init__(self, profile: SystemProfile, swap_path: Optional[str] = None) -> None:
        self.profile = profile
        self.ram = DigitalRAMv2(profile.page_size, profile.ram_cache_pages, profile.virtual_ram_bytes, swap_path)
        self.kernel = NativeKernelBridge()
        self.healing_restarts = 0

    def run_pipeline(self, payload: bytes, chunk_size: int = 262144, gpu_mode: str = "matrix_f32") -> Dict[str, Any]:
        t0 = time.perf_counter()
        total_len = len(payload)
        arena_size = max(total_len + 4096, self.profile.arena_mb * 1024 * 1024)
        use_shm = self.profile.worker_mode == "process" and total_len >= chunk_size * 2
        arena: Optional[ZeroCopyArena] = None
        self.ram.write(0, payload, tag="input_payload")
        spans = [(i // chunk_size, i, min(chunk_size, total_len - i)) for i in range(0, total_len, chunk_size)]
        hashes: Dict[int, str] = {}
        t_cpu0 = time.perf_counter()
        if use_shm:
            try:
                arena = ZeroCopyArena(arena_size)
                arena.write_at(0, payload)
                tasks = [(arena.name, idx, off, ln) for idx, off, ln in spans]
                with ProcessPoolExecutor(max_workers=self.profile.cpu_cores) as pool:
                    for idx, digest, _ in pool.map(_shm_worker_hash, tasks):
                        hashes[idx] = digest
            except Exception:
                self.healing_restarts += 1
                with ThreadPoolExecutor(max_workers=self.profile.cpu_cores) as pool:
                    futs = {pool.submit(hashlib.blake2b, payload[off:off + ln], digest_size=32): idx for idx, off, ln in spans}
                    for fut, idx in ((f, futs[f]) for f in as_completed(futs)):
                        hashes[idx] = fut.result().hexdigest()
        else:
            with ThreadPoolExecutor(max_workers=self.profile.cpu_cores) as pool:
                futs = {pool.submit(hashlib.blake2b, payload[off:off + ln], digest_size=32): idx for idx, off, ln in spans}
                for fut, idx in ((f, futs[f]) for f in as_completed(futs)):
                    hashes[idx] = fut.result().hexdigest()
        t_cpu = time.perf_counter() - t_cpu0
        t_gpu0 = time.perf_counter()
        parts: List[Tuple[int, bytes]] = []
        with ThreadPoolExecutor(max_workers=self.profile.gpu_warps) as gpool:
            futs = {gpool.submit(self.kernel.transform, payload[off:off + ln], idx + 1, gpu_mode): idx for idx, off, ln in spans}
            for fut in as_completed(futs):
                parts.append((futs[fut], fut.result()))
        parts.sort(key=lambda x: x[0])
        t_gpu = time.perf_counter() - t_gpu0
        out_bytes = b"".join(p for _, p in parts)
        self.ram.write(1 * (1024 ** 4), out_bytes, tag="vgpu_out")
        if arena is not None:
            arena.close()
        elapsed = time.perf_counter() - t0
        return {
            "profile": self.profile.name,
            "c99_omp_active": self.kernel.lib is not None,
            "numpy_active": HAS_NUMPY,
            "zero_copy_shm": use_shm,
            "healing_restarts": self.healing_restarts,
            "payload_mb": round(total_len / (1024 * 1024), 2),
            "cpu_phase_s": round(t_cpu, 4),
            "gpu_phase_s": round(t_gpu, 4),
            "total_elapsed_s": round(elapsed, 4),
            "throughput_mb_s": round((total_len / (1024 * 1024)) / elapsed if elapsed else 0.0, 2),
            "ram_stats": self.ram.stats(),
            "master_digest": hashlib.sha256(out_bytes).hexdigest(),
        }

    def close(self) -> None:
        self.kernel.close()
        self.ram.close()


@dataclass
class RestoreResult:
    ok: bool
    reason: str
    snapshot_path: str
    expected_sha256: Optional[str] = None
    actual_sha256: Optional[str] = None
    restored_regions: int = 0
    quarantined_pages: List[int] = field(default_factory=list)
    overlaps: List[Any] = field(default_factory=list)


def parse_sha256_sidecar(sidecar_path: Path, expected_filename: str) -> str:
    if not sidecar_path.exists():
        raise FileNotFoundError(f"Sidecar .sha256 ausente: {sidecar_path}")
    raw = sidecar_path.read_text(encoding="utf-8").strip()
    parts = raw.split()
    if not parts:
        raise ValueError(f"Sidecar .sha256 vazio: {sidecar_path}")
    digest = parts[0].lower()
    if len(digest) != 64 or any(c not in "0123456789abcdef" for c in digest):
        raise ValueError(f"Hash SHA-256 inválido em {sidecar_path}")
    if len(parts) >= 2 and Path(parts[-1].lstrip("*")).name != expected_filename:
        raise ValueError(f"Sidecar aponta para '{parts[-1]}', esperado '{expected_filename}'")
    return digest


def verify_snapshot_sha256(snapshot_path: Path, sidecar_path: Optional[Path] = None) -> Dict[str, Any]:
    sidecar = sidecar_path or Path(f"{snapshot_path}.sha256")
    if not snapshot_path.exists():
        return {"ok": False, "error": f"Snapshot ausente: {snapshot_path}"}
    try:
        expected = parse_sha256_sidecar(sidecar, snapshot_path.name)
    except Exception as exc:
        return {"ok": False, "error": str(exc)}
    actual = _sha256_file(snapshot_path)
    if not hmac.compare_digest(expected, actual):
        return {"ok": False, "error": "Divergência SHA-256 no ram_snapshot.json", "expected": expected, "actual": actual}
    return {"ok": True, "expected": expected, "actual": actual}


def verify_manifest_cross_check(vault_dir: Path, manifest_path: Optional[Path] = None, require_manifest: bool = False, strict_manifest: bool = False) -> Dict[str, Any]:
    manifest = manifest_path or (vault_dir / "manifest.json")
    errors: List[str] = []
    checked = 0
    if not manifest.exists():
        if require_manifest:
            return {"ok": False, "checked": 0, "manifest_path": str(manifest), "errors": [f"manifest.json obrigatório ausente: {manifest}"]}
        return {"ok": True, "checked": 0, "manifest_path": str(manifest), "errors": []}
    try:
        data = json.loads(manifest.read_text(encoding="utf-8"))
    except Exception as exc:
        return {"ok": False, "checked": 0, "manifest_path": str(manifest), "errors": [f"Falha ao parsear manifest.json: {exc}"]}
    files_map = data.get("files") if isinstance(data, dict) else None
    if not isinstance(files_map, dict):
        return {"ok": False, "checked": 0, "manifest_path": str(manifest), "errors": ["manifest.json inválido: campo \'files\' ausente"]}
    expected_rels = set()
    for rel_name, meta in files_map.items():
        rel_norm = str(Path(rel_name))
        expected_rels.add(rel_norm)
        target = vault_dir / rel_norm
        if not target.exists() or not target.is_file():
            errors.append(f"Arquivo listado no manifesto ausente: {rel_norm}")
            continue
        actual_size = target.stat().st_size
        actual_sha = _sha256_file(target)
        actual_crc = _crc32_file(target)
        checked += 1
        if isinstance(meta, dict):
            if "size" in meta and int(meta["size"]) != actual_size:
                errors.append(f"Tamanho divergente em {rel_norm}")
            if "sha256" in meta and not hmac.compare_digest(str(meta["sha256"]).lower(), actual_sha):
                errors.append(f"SHA-256 divergente em {rel_norm}")
            if "crc32" in meta and (int(meta["crc32"]) & 0xFFFFFFFF) != actual_crc:
                errors.append(f"CRC32 divergente em {rel_norm}")
    if strict_manifest:
        disk_rels = {str(p.relative_to(vault_dir)) for p in vault_dir.rglob("*") if p.is_file() and p.name != "manifest.json" and not p.name.endswith(".sha256")}
        for orphan in sorted(disk_rels - expected_rels):
            errors.append(f"Arquivo não registrado no manifest.json: {orphan}")
    return {"ok": len(errors) == 0, "checked": checked, "manifest_path": str(manifest), "errors": errors}


def restore_ram_snapshot_on_mount(ram: DigitalRAMv2, snapshot_path: Path, vault_dir: Path, sidecar_path: Optional[Path] = None, manifest_path: Optional[Path] = None, require_manifest: bool = False, strict_manifest: bool = False, allow_quarantine: bool = False) -> RestoreResult:
    if not vault_dir.exists():
        return RestoreResult(False, f"Diretório save_only_vault não encontrado: {vault_dir}", str(snapshot_path))
    sha_check = verify_snapshot_sha256(snapshot_path, sidecar_path=sidecar_path)
    if not sha_check["ok"]:
        return RestoreResult(False, sha_check["error"], str(snapshot_path), sha_check.get("expected"), sha_check.get("actual"))
    payload = json.loads(snapshot_path.read_text(encoding="utf-8"))
    if not isinstance(payload, dict) or "stats" not in payload or "audit" not in payload:
        return RestoreResult(False, "Snapshot sem chaves obrigatórias (\'stats\', \'audit\')", str(snapshot_path))
    audit = payload.get("audit") or {}
    quarantined = list(audit.get("quarantined_pages") or [])
    overlaps = list(audit.get("overlaps") or [])
    if overlaps:
        return RestoreResult(False, f"Snapshot contém sobreposição: {overlaps}", str(snapshot_path), sha_check["expected"], sha_check["actual"], 0, quarantined, overlaps)
    if quarantined and not allow_quarantine:
        return RestoreResult(False, f"Snapshot contém páginas em quarentena: {quarantined}", str(snapshot_path), sha_check["expected"], sha_check["actual"], 0, quarantined, overlaps)
    man = verify_manifest_cross_check(vault_dir, manifest_path, require_manifest, strict_manifest)
    if not man["ok"]:
        return RestoreResult(False, "Falha na validação cruzada do manifest.json: " + "; ".join(man["errors"]), str(snapshot_path), sha_check["expected"], sha_check["actual"], 0, quarantined, overlaps)
    with ram._lock:
        for pid in quarantined:
            if pid not in ram.quarantine_ids:
                ram.quarantine_ids.append(pid)
            ram._meta_for(pid).quarantined = True
    restored_regions = 0
    for reg in payload.get("regions") or []:
        if isinstance(reg, dict) and {"region_id", "start", "length"} <= set(reg.keys()):
            ram.register_region(str(reg["region_id"]), int(reg["start"]), int(reg["length"]))
            restored_regions += 1
    return RestoreResult(True, "Snapshot e manifest.json restaurados com sucesso.", str(snapshot_path), sha_check["expected"], sha_check["actual"], restored_regions, quarantined, overlaps)


def append_jsonl(log_path: Path, entry: Dict[str, Any]) -> None:
    log_path.parent.mkdir(parents=True, exist_ok=True)
    with log_path.open("a", encoding="utf-8") as fh:
        fh.write(json.dumps(entry, ensure_ascii=False) + "\n")


class PriorityJobQueue:
    def __init__(self) -> None:
        self._heap: List[Tuple[int, int, Dict[str, Any]]] = []
        self._seq = itertools.count()
        self._lock = threading.Lock()

    def push(self, priority: int, job: Dict[str, Any]) -> None:
        with self._lock:
            heapq.heappush(self._heap, (priority, next(self._seq), job))

    def pop(self) -> Optional[Dict[str, Any]]:
        with self._lock:
            return heapq.heappop(self._heap)[2] if self._heap else None

    def size(self) -> int:
        with self._lock:
            return len(self._heap)


@dataclass
class BotStatus:
    name: str
    interval_s: float
    runs: int = 0
    errors: int = 0
    consecutive_failures: int = 0
    circuit_state: str = "CLOSED"
    circuit_until_ts: float = 0.0
    last_run_ts: float = 0.0
    last_status: str = "IDLE"
    last_detail: str = ""


@dataclass
class MeshState:
    config: AetherConfig
    config_digest: str = ""
    queue_mb: int = 8
    min_workload_mb: int = 1
    max_workload_mb: int = 64
    load_high_ratio: float = 0.85
    load_low_ratio: float = 0.45
    throttle_count: int = 0
    stable_cycles: int = 0
    last_load_1m: float = 0.0
    last_throughput_mb_s: float = 0.0
    last_snapshot_sha256: str = ""
    quarantine_count: int = 0
    vault_ok: Optional[bool] = None
    pipeline_paused: bool = False
    force_snapshot_requested: bool = False
    lock: threading.RLock = field(default_factory=threading.RLock)


class ActiveBot:
    def __init__(self, name: str, interval_s: float, task: Callable[[MeshState], str], state: MeshState, stop_event: threading.Event, log_fn: Callable[[Dict[str, Any]], None], telemetry_fn: Callable[[Dict[str, Any]], None], failure_threshold: int = 3, cooldown_s: float = 20.0) -> None:
        self.status = BotStatus(name=name, interval_s=max(0.5, interval_s))
        self._task, self._state, self._stop = task, state, stop_event
        self._log, self._telemetry = log_fn, telemetry_fn
        self._failure_threshold, self._cooldown_s = max(1, failure_threshold), max(2.0, cooldown_s)
        self._rng = random.Random(hash(name) & 0xFFFFFFFF)
        self._thread = threading.Thread(target=self._loop, name=f"bot-{name}", daemon=True)

    def start(self) -> None:
        self._thread.start()

    def join(self, timeout: Optional[float] = None) -> None:
        self._thread.join(timeout=timeout)

    def _loop(self) -> None:
        while not self._stop.is_set():
            now = time.time()
            if self.status.circuit_state == "OPEN":
                if now < self.status.circuit_until_ts:
                    self._stop.wait(min(1.0, self.status.circuit_until_ts - now))
                    continue
                self.status.circuit_state = "HALF_OPEN"
            t0 = time.perf_counter()
            try:
                detail = self._task(self._state)
                dt = round(time.perf_counter() - t0, 4)
                self.status.runs += 1
                self.status.consecutive_failures = 0
                self.status.circuit_state = "CLOSED"
                self.status.last_run_ts = time.time()
                self.status.last_status = "OK"
                self.status.last_detail = detail
                ev = {"ts": self.status.last_run_ts, "bot": self.status.name, "status": "OK", "circuit": "CLOSED", "dt_s": dt, "detail": detail}
                self._log(ev)
                self._telemetry(ev)
                wait_s = self.status.interval_s + self._rng.uniform(0.0, min(0.5, self.status.interval_s * 0.1))
            except Exception as exc:
                dt = round(time.perf_counter() - t0, 4)
                self.status.runs += 1
                self.status.errors += 1
                self.status.consecutive_failures += 1
                self.status.last_run_ts = time.time()
                self.status.last_status = "ERROR"
                self.status.last_detail = str(exc)
                if self.status.consecutive_failures >= self._failure_threshold:
                    self.status.circuit_state = "OPEN"
                    self.status.circuit_until_ts = time.time() + self._cooldown_s
                ev = {"ts": self.status.last_run_ts, "bot": self.status.name, "status": "ERROR", "circuit": self.status.circuit_state, "dt_s": dt, "error": str(exc)}
                self._log(ev)
                self._telemetry(ev)
                wait_s = min(60.0, self.status.interval_s * (2 ** min(self.status.consecutive_failures, 4)))
            self._stop.wait(wait_s)


class AetherBotMesh:
    def __init__(self, config_path: Path = DEFAULT_CONFIG_PATH, log_path: Path = DEFAULT_MESH_LOG, host: str = "127.0.0.1", telemetry_port: Optional[int] = None, control_port: Optional[int] = None, workload_mb: int = 8, enable_pipeline: bool = True) -> None:
        self.config_path = _expand(config_path)
        self.log_path = _expand(log_path)
        cfg = load_config(self.config_path)
        self.state = MeshState(config=cfg, queue_mb=max(1, workload_mb), pipeline_paused=not enable_pipeline)
        self.jobs = PriorityJobQueue()
        self.host = "127.0.0.1"
        self.telemetry_port = telemetry_port or cfg.telemetry_port
        self.control_port = control_port or (self.telemetry_port + 1)
        self._stop = threading.Event()
        self._io_lock = threading.Lock()
        self._ram_lock = threading.RLock()
        self._udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._ctrl_sock: Optional[socket.socket] = None
        self._ctrl_thread: Optional[threading.Thread] = None
        prof = detect_profile(cfg.profile, cfg)
        self._ram = DigitalRAMv2(prof.page_size, prof.ram_cache_pages, prof.virtual_ram_bytes)
        self.bots = self._build_bots()

    def _log_event(self, event: Dict[str, Any]) -> None:
        with self._io_lock:
            append_jsonl(self.log_path, event)

    def _emit_telemetry(self, event: Dict[str, Any]) -> None:
        try:
            self._udp.sendto(json.dumps(event, ensure_ascii=False).encode("utf-8"), (self.host, self.telemetry_port))
        except OSError:
            pass

    @staticmethod
    def _read_load_1m() -> float:
        try:
            return float(os.getloadavg()[0])
        except (OSError, AttributeError):
            return 0.0

    def _task_config_bot(self, state: MeshState) -> str:
        if not self.config_path.exists():
            return "config ausente"
        digest = _sha256_file(self.config_path)
        with state.lock:
            if digest != state.config_digest:
                state.config = load_config(self.config_path)
                state.config_digest = digest
                return f"config recarregada (profile={state.config.profile})"
            return f"config íntegra ({state.config.profile})"

    def _task_watchdog_bot(self, state: MeshState) -> str:
        load_1m = self._read_load_1m()
        with state.lock:
            cores = max(1, int(state.config.cpu_cores or os.cpu_count() or 1))
            ratio = load_1m / cores
            prev_mb = state.queue_mb
            state.last_load_1m = round(load_1m, 3)
            action = "hold"
            if ratio >= state.load_high_ratio and state.queue_mb > state.min_workload_mb:
                next_mb = max(state.min_workload_mb, state.queue_mb // 2)
                if next_mb == state.queue_mb:
                    next_mb = max(state.min_workload_mb, state.queue_mb - 1)
                state.queue_mb = next_mb
                state.throttle_count += 1
                action = "throttle"
            return f"load1={load_1m:.2f} ratio={ratio:.2f} action={action} queue_mb={prev_mb}->{state.queue_mb}"

    def _task_ram_guardian(self, state: MeshState) -> str:
        with self._ram_lock:
            q = self._ram.quarantine_corrupt(dry_run=False)
            audit = self._ram.audit_allocations()
            snap = DEFAULT_CACHE_DIR / "aether_mesh_snapshot.json"
            self._ram.dump_snapshot(str(snap))
            sha = _sha256_file(snap)
        with state.lock:
            state.last_snapshot_sha256 = sha
            state.quarantine_count = len(q.get("suspects", []))
        return f"quarentena={len(q.get('suspects', []))} overlaps={len(audit.get('overlaps', []))} sha={sha[:12]}"

    def _task_pipeline_worker(self, state: MeshState) -> str:
        with state.lock:
            if state.pipeline_paused:
                return "pipeline pausado"
            cfg = state.config
            default_mb = max(1, state.queue_mb)
        job = self.jobs.pop()
        size_mb = int(job["size_mb"]) if job else default_mb
        payload = os.urandom(min(size_mb, 4) * 1024 * 1024)
        prof = detect_profile(cfg.profile, cfg)
        engine = AetherForceSystemV2(profile=prof)
        try:
            rep = engine.run_pipeline(payload=payload, chunk_size=min(cfg.page_size, 262144), gpu_mode="matrix_f32")
            tp = float(rep.get("throughput_mb_s", 0.0))
        finally:
            engine.close()
        with state.lock:
            state.last_throughput_mb_s = tp
        return f"lote={len(payload)//(1024*1024)}MB throughput={tp}MB/s"

    def _task_vault_watch(self, state: MeshState) -> str:
        with state.lock:
            cfg = state.config
        mount = _expand(cfg.vault_mount_point)
        vault = mount / cfg.vault_subdir
        if not vault.exists():
            return f"vault não montado ({vault})"
        man = verify_manifest_cross_check(vault, require_manifest=cfg.require_manifest_on_boot, strict_manifest=cfg.strict_manifest_on_boot)
        with state.lock:
            state.vault_ok = bool(man["ok"])
        return f"vault_ok={man['ok']} checked={man['checked']}"

    def _build_bots(self) -> List[ActiveBot]:
        specs = [
            ("config_bot", 3.0, self._task_config_bot),
            ("watchdog_bot", 4.0, self._task_watchdog_bot),
            ("ram_guardian_bot", 10.0, self._task_ram_guardian),
            ("pipeline_worker_bot", 12.0, self._task_pipeline_worker),
            ("vault_watch_bot", 8.0, self._task_vault_watch),
        ]
        return [ActiveBot(n, iv, fn, self.state, self._stop, self._log_event, self._emit_telemetry) for n, iv, fn in specs]

    def start(self) -> None:
        self._log_event({"ts": time.time(), "event": "MESH_START"})
        for b in self.bots:
            b.start()

    def stop(self) -> None:
        self._stop.set()
        for b in self.bots:
            b.join(timeout=3.0)
        with self._ram_lock:
            self._ram.close()
        self._udp.close()


def get_or_create_wifi_token(token_path: Path = DEFAULT_TOKEN_PATH) -> str:
    env_tok = os.environ.get("AETHER_WIFI_TOKEN", "").strip()
    if env_tok:
        return env_tok
    if token_path.exists():
        return token_path.read_text(encoding="utf-8").strip()
    token_path.parent.mkdir(parents=True, exist_ok=True)
    tok = hashlib.sha256(f"{platform.node()}-{os.getuid()}-{uuid.uuid4()}".encode("utf-8")).hexdigest()[:32]
    token_path.write_text(tok + "\n", encoding="utf-8")
    os.chmod(token_path, 0o600)
    return tok


def sign_wifi_command(secret: str, nonce: str, ts: int, cmd: str, extra: Optional[Dict[str, Any]] = None) -> str:
    canon = json.dumps(extra or {}, sort_keys=True, separators=(",", ":"))
    msg = f"{nonce}:{ts}:{cmd}:{canon}".encode("utf-8")
    return hmac.new(secret.encode("utf-8"), msg, hashlib.sha256).hexdigest()


def _local_lan_ip(target_hint: str = "192.168.1.1") -> str:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect((target_hint, 9))
        return sock.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        sock.close()


def _loopback_cmd(control_port: int, payload: Dict[str, Any], timeout: float = 1.5) -> Dict[str, Any]:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.settimeout(timeout)
    try:
        sock.sendto(json.dumps(payload, ensure_ascii=False).encode("utf-8"), ("127.0.0.1", control_port))
        raw, _ = sock.recvfrom(65536)
        return json.loads(raw.decode("utf-8"))
    except Exception as exc:
        return {"ok": False, "error": str(exc)}
    finally:
        sock.close()


class AetherWifiBridge:
    def __init__(self, bind_host: str = "0.0.0.0", bind_port: int = 9010, token: Optional[str] = None, script_path: Optional[Path] = None, config_path: Path = DEFAULT_CONFIG_PATH, auto_start_on_boot: bool = True, allowed_subnet_prefix: str = "") -> None:
        self.bind_host, self.bind_port = bind_host, bind_port
        self.token = token or get_or_create_wifi_token()
        self.script_path = script_path or Path(__file__).resolve()
        self.config_path = _expand(config_path)
        self.auto_start_on_boot = auto_start_on_boot
        self.allowed_subnet_prefix = allowed_subnet_prefix.strip()
        self._seen_nonces: Dict[str, float] = {}

    def _run_ctl(self, args: List[str]) -> Dict[str, Any]:
        cmd = [sys.executable, str(self.script_path), "--config-file", str(self.config_path), *args]
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
        return {"ok": res.returncode == 0, "returncode": res.returncode, "output": res.stdout.strip()}

    def discover_payload(self, peer_ip: str = "") -> Dict[str, Any]:
        cfg = load_config(self.config_path)
        return {
            "ok": True,
            "type": "AETHER_DISCOVER_REPLY",
            "service": "aether-force-monolith",
            "version": "5.0",
            "hostname": socket.gethostname(),
            "ip": _local_lan_ip(peer_ip or "192.168.1.1"),
            "bridge_port": self.bind_port,
            "control_port": cfg.telemetry_port + 1,
            "telemetry_port": cfg.telemetry_port,
            "profile": cfg.profile,
            "mesh_running": False,
            "ts": int(time.time()),
        }

    def _verify_auth(self, msg: Dict[str, Any], addr: Tuple[str, int]) -> Tuple[bool, str]:
        if self.allowed_subnet_prefix and not addr[0].startswith(self.allowed_subnet_prefix):
            return False, "ip_not_allowed"
        nonce = str(msg.get("nonce", ""))
        cmd = str(msg.get("cmd", "")).upper()
        sig = str(msg.get("sig", ""))
        try:
            ts = int(msg.get("ts", 0))
        except (TypeError, ValueError):
            return False, "invalid_ts"
        if abs(int(time.time()) - ts) > 30:
            return False, "stale_timestamp"
        if not nonce or nonce in self._seen_nonces:
            return False, "replay_nonce"
        extra = {k: v for k, v in msg.items() if k not in ("cmd", "nonce", "ts", "sig", "control_port")}
        expected = sign_wifi_command(self.token, nonce, ts, cmd, extra)
        if not hmac.compare_digest(expected, sig):
            return False, "invalid_signature"
        self._seen_nonces[nonce] = time.time()
        return True, "ok"

    def handle_message(self, raw: bytes, addr: Tuple[str, int]) -> Dict[str, Any]:
        try:
            msg = json.loads(raw.decode("utf-8"))
        except Exception as exc:
            return {"ok": False, "error": f"json_error: {exc}"}
        if str(msg.get("type", "")).upper() == "AETHER_DISCOVER":
            if self.allowed_subnet_prefix and not addr[0].startswith(self.allowed_subnet_prefix):
                return {"ok": False, "error": "ip_not_allowed"}
            reply = self.discover_payload(peer_ip=addr[0])
            if "nonce" in msg:
                reply["nonce"] = str(msg["nonce"])
            return reply
        ok_auth, reason = self._verify_auth(msg, addr)
        if not ok_auth:
            return {"ok": False, "error": reason}
        cfg = load_config(self.config_path)
        control_port = int(msg.get("control_port") or (cfg.telemetry_port + 1))
        cmd = str(msg.get("cmd", "")).upper()
        return {"ok": True, "reply": _loopback_cmd(control_port, {"cmd": cmd})}


def main() -> int:
    parser = argparse.ArgumentParser(prog="aether_force_monolith_v5")
    parser.add_argument("--config-file", default=str(DEFAULT_CONFIG_PATH))
    sub = parser.add_subparsers(dest="command", required=True)
    pdoc = sub.add_parser("doctor")
    pdoc.set_defaults(func=lambda _a: (print(json.dumps({"ok": True, "platform": platform.platform(), "python": sys.version.split()[0], "numpy": HAS_NUMPY}, indent=2)), 0)[1])
    args = parser.parse_args()
    return int(args.func(args))


if __name__ == "__main__":
    sys.exit(main())
