#!/usr/bin/env python3
"""Pool de multiprocessadores virtuais (VPUs) aprimorado para suporte a jogos e TV."""

from __future__ import annotations

import multiprocessing as mp
import os
import queue
import socket
import time
from dataclasses import dataclass
from typing import Any, Dict, List, Optional


@dataclass
class WorkerSpec:
    name: str
    role: str
    cpu_quota_ms: float = 8.0
    cpu_cores: Optional[List[int]] = None
    max_restarts: int = 3


@dataclass
class DispatchResult:
    worker: str
    role: str
    task_id: str
    ok: bool
    elapsed_ms: float
    payload: Optional[Dict[str, Any]] = None
    error: Optional[str] = None


@dataclass
class WorkerTelemetry:
    name: str
    role: str
    pid: Optional[int] = None
    alive: bool = False
    submitted: int = 0
    completed: int = 0
    failed: int = 0
    restarts: int = 0
    avg_ms: float = 0.0
    max_ms: float = 0.0
    queue_depth: int = 0
    last_error: Optional[str] = None


def _apply_affinity(cores: Optional[List[int]]) -> None:
    if not cores or not hasattr(os, "sched_setaffinity"):
        return
    try:
        avail = os.sched_getaffinity(0)
        target = set(cores) & avail
        if target:
            os.sched_setaffinity(0, target)
    except OSError:
        pass


def _send_udp_best_effort(host: Optional[str], port: int, packet: bytes) -> bool:
    if not host or port <= 0:
        return False
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.settimeout(0.15)
            sock.sendto(packet, (host, port))
        return True
    except OSError:
        return False


def _worker_entry(
    spec: WorkerSpec,
    task_q: "mp.Queue[Optional[tuple[str, str, Dict[str, Any]]]]",
    result_q: "mp.Queue[DispatchResult]",
) -> None:
    _apply_affinity(spec.cpu_cores)
    while True:
        item = task_q.get()
        if item is None:
            break
        task_id, op, args = item
        t0 = time.perf_counter()
        try:
            if op == "ping":
                out = {"pid": os.getpid(), "role": spec.role, "echo": args}
            elif op == "tick_batch":
                steps = int(args.get("steps", 1))
                dt = float(args.get("dt", 1 / 60))
                acc = 0.0
                for i in range(max(1, min(steps, 64))):
                    acc += dt * (1.0 + (i % 3) * 1e-4)
                out = {"steps": steps, "dt": dt, "simulated_time": acc}
            elif op == "pad_normalize":
                deadzone = float(args.get("deadzone", 0.08))
                anti_drift = bool(args.get("anti_drift", True))
                axes = args.get("axes", {})
                norm: Dict[str, float] = {}
                for k, v in axes.items():
                    fv = float(v)
                    if abs(fv) < deadzone:
                        norm[k] = 0.0
                    elif anti_drift:
                        sign = 1.0 if fv > 0 else -1.0
                        norm[k] = sign * min(1.0, (abs(fv) - deadzone) / max(1e-6, 1.0 - deadzone))
                    else:
                        norm[k] = fv
                out = {"axes": norm, "anti_drift": anti_drift}
            elif op == "tv_udp_frame":
                tv_host = args.get("tv_host")
                tv_port = int(args.get("tv_port", 9001))
                tag = str(args.get("tag", "HB"))
                sent = _send_udp_best_effort(tv_host, tv_port, f"{tag}:{task_id}".encode("utf-8"))
                out = {"tv_host": tv_host, "tv_port": tv_port, "udp_sent": sent}
            elif op == "save_stage_meta":
                out = {
                    "queued_game_id": args.get("game_id"),
                    "categories": args.get("categories", []),
                    "checkpoint": args.get("checkpoint"),
                }
            else:
                raise ValueError(f"Operacao desconhecida: {op}")
            elapsed = (time.perf_counter() - t0) * 1000.0
            result_q.put(DispatchResult(spec.name, spec.role, task_id, True, elapsed, payload=out))
        except Exception as exc:
            elapsed = (time.perf_counter() - t0) * 1000.0
            result_q.put(DispatchResult(spec.name, spec.role, task_id, False, elapsed, error=str(exc)))


class VirtualGameMultiprocessorPool:
    def __init__(
        self,
        specs: Optional[List[WorkerSpec]] = None,
        ctx_method: str = "spawn",
        tv_host: Optional[str] = None,
        tv_udp_port: int = 9001,
    ) -> None:
        self.specs = specs or [
            WorkerSpec("vpu_pad_0", "input_pad", cpu_quota_ms=2.0),
            WorkerSpec("vpu_io_0", "asset_stream", cpu_quota_ms=6.0),
            WorkerSpec("vpu_save_0", "save_vault", cpu_quota_ms=10.0),
            WorkerSpec("vpu_tv_0", "tv_bridge", cpu_quota_ms=4.0),
            WorkerSpec("vpu_sim_0", "sim_tick", cpu_quota_ms=8.0),
            WorkerSpec("vpu_sim_1", "sim_tick", cpu_quota_ms=8.0),
        ]
        self.tv_host = tv_host
        self.tv_udp_port = tv_udp_port
        self._ctx = mp.get_context(ctx_method)
        self._queues: Dict[str, mp.Queue] = {}
        self._procs: Dict[str, mp.Process] = {}
        self._results: mp.Queue = self._ctx.Queue()
        self._rr_index: Dict[str, int] = {}
        self._telemetry: Dict[str, WorkerTelemetry] = {
            s.name: WorkerTelemetry(name=s.name, role=s.role) for s in self.specs
        }
        self._running = False

    def _spawn_worker(self, spec: WorkerSpec, is_restart: bool = False) -> None:
        tq = self._ctx.Queue(maxsize=256)
        proc = self._ctx.Process(target=_worker_entry, args=(spec, tq, self._results), name=spec.name, daemon=True)
        proc.start()
        self._queues[spec.name] = tq
        self._procs[spec.name] = proc
        tel = self._telemetry[spec.name]
        tel.pid = proc.pid
        tel.alive = True
        if is_restart:
            tel.restarts += 1

    def start(self) -> None:
        self._running = True
        for spec in self.specs:
            proc = self._procs.get(spec.name)
            if proc is None or not proc.is_alive():
                self._spawn_worker(spec, is_restart=False)

    def heal_workers(self) -> List[str]:
        if not self._running:
            return []
        healed: List[str] = []
        for spec in self.specs:
            proc = self._procs.get(spec.name)
            tel = self._telemetry[spec.name]
            if proc is None or not proc.is_alive():
                tel.alive = False
                if tel.restarts < spec.max_restarts:
                    self._spawn_worker(spec, is_restart=True)
                    healed.append(spec.name)
        return healed

    def _pick_worker(self, role: str) -> str:
        candidates = [s.name for s in self.specs if s.role == role]
        if not candidates:
            raise KeyError(f"Nenhum VPU registrado para o papel '{role}'.")
        idx = self._rr_index.get(role, 0) % len(candidates)
        self._rr_index[role] = idx + 1
        return candidates[idx]

    def submit(
        self,
        role: str,
        task_id: str,
        op: str,
        args: Optional[Dict[str, Any]] = None,
        drop_if_full: bool = False,
    ) -> Optional[str]:
        self.heal_workers()
        name = self._pick_worker(role)
        payload = dict(args or {})
        if op == "tv_udp_frame":
            payload.setdefault("tv_host", self.tv_host)
            payload.setdefault("tv_port", self.tv_udp_port)
        tq = self._queues[name]
        try:
            if drop_if_full:
                tq.put_nowait((task_id, op, payload))
            else:
                tq.put((task_id, op, payload), timeout=0.5)
        except queue.Full:
            return None
        self._telemetry[name].submitted += 1
        return name

    def collect(self, timeout: float = 0.05, max_items: int = 128) -> List[DispatchResult]:
        out: List[DispatchResult] = []
        deadline = time.monotonic() + timeout
        while len(out) < max_items:
            rem = deadline - time.monotonic()
            if rem <= 0 and out:
                break
            try:
                res = self._results.get(timeout=max(0.0, rem))
                out.append(res)
                tel = self._telemetry.get(res.worker)
                if tel is not None:
                    tel.completed += 1
                    if not res.ok:
                        tel.failed += 1
                        tel.last_error = res.error
                    total = max(1, tel.completed)
                    tel.avg_ms = ((tel.avg_ms * (total - 1)) + res.elapsed_ms) / total
                    tel.max_ms = max(tel.max_ms, res.elapsed_ms)
            except queue.Empty:
                break
        return out

    def telemetry(self) -> Dict[str, Dict[str, Any]]:
        snap: Dict[str, Dict[str, Any]] = {}
        for spec in self.specs:
            proc = self._procs.get(spec.name)
            tq = self._queues.get(spec.name)
            tel = self._telemetry[spec.name]
            tel.alive = bool(proc and proc.is_alive())
            tel.pid = proc.pid if proc else None
            try:
                tel.queue_depth = tq.qsize() if tq is not None else 0
            except NotImplementedError:
                tel.queue_depth = -1
            snap[spec.name] = {
                "role": tel.role,
                "pid": tel.pid,
                "alive": tel.alive,
                "submitted": tel.submitted,
                "completed": tel.completed,
                "failed": tel.failed,
                "restarts": tel.restarts,
                "avg_ms": round(tel.avg_ms, 3),
                "max_ms": round(tel.max_ms, 3),
                "queue_depth": tel.queue_depth,
                "last_error": tel.last_error,
            }
        return snap

    def shutdown(self, grace_sec: float = 2.0) -> None:
        self._running = False
        for tq in self._queues.values():
            try:
                tq.put_nowait(None)
            except Exception:
                pass
        for proc in self._procs.values():
            proc.join(timeout=grace_sec)
            if proc.is_alive():
                proc.terminate()
        self._procs.clear()
        self._queues.clear()

    def __enter__(self) -> "VirtualGameMultiprocessorPool":
        self.start()
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.shutdown()
