#!/usr/bin/env python3
"""Perfis de afinidade de CPU para VirtualGameMultiprocessorPool."""

from __future__ import annotations

import os
from typing import Dict, List

from virtual_game_multiprocessor import WorkerSpec


def _available_cores() -> List[int]:
    if hasattr(os, "sched_getaffinity"):
        cores = sorted(os.sched_getaffinity(0))
        if cores:
            return cores
    count = os.cpu_count() or 1
    return list(range(count))


def build_specs_for_profile(profile: str = "auto", workers: int = 4) -> List[WorkerSpec]:
    """Monta WorkerSpec ajustados ao ambiente (linux_mint, termux, tv_bridge, auto)."""
    cores = _available_cores()
    n_cores = len(cores)

    selected = profile
    if profile == "auto":
        if os.path.exists("/data/data/com.termux"):
            selected = "termux"
        elif n_cores >= 4:
            selected = "linux_mint"
        else:
            selected = "tv_bridge"

    def pick(indices: List[int]) -> List[int]:
        mapped = [cores[i % n_cores] for i in indices]
        return sorted(set(mapped))

    if selected == "termux":
        return [
            WorkerSpec("vpu_pad_0", "input_pad", cpu_quota_ms=3.0, cpu_cores=pick([0]), max_restarts=5),
            WorkerSpec("vpu_io_0", "asset_stream", cpu_quota_ms=8.0, cpu_cores=pick([1]), max_restarts=3),
            WorkerSpec("vpu_save_0", "save_vault", cpu_quota_ms=12.0, cpu_cores=pick([0, 1]), max_restarts=3),
            WorkerSpec("vpu_sim_0", "sim_tick", cpu_quota_ms=10.0, cpu_cores=pick([1]), max_restarts=5),
        ]

    if selected == "tv_bridge":
        return [
            WorkerSpec("vpu_pad_0", "input_pad", cpu_quota_ms=2.0, cpu_cores=pick([0]), max_restarts=5),
            WorkerSpec("vpu_tv_0", "tv_bridge", cpu_quota_ms=4.0, cpu_cores=pick([0]), max_restarts=5),
            WorkerSpec("vpu_save_0", "save_vault", cpu_quota_ms=10.0, cpu_cores=pick([0]), max_restarts=3),
        ]

    sim_count = max(1, workers - 3)
    specs: List[WorkerSpec] = [
        WorkerSpec("vpu_pad_0", "input_pad", cpu_quota_ms=2.0, cpu_cores=pick([0]), max_restarts=5),
        WorkerSpec("vpu_io_0", "asset_stream", cpu_quota_ms=6.0, cpu_cores=pick([n_cores - 1]), max_restarts=3),
        WorkerSpec("vpu_save_0", "save_vault", cpu_quota_ms=10.0, cpu_cores=pick([n_cores - 1]), max_restarts=3),
        WorkerSpec("vpu_tv_0", "tv_bridge", cpu_quota_ms=4.0, cpu_cores=pick([0]), max_restarts=5),
    ]
    for i in range(sim_count):
        core_idx = 1 + (i % max(1, n_cores - 1))
        specs.append(
            WorkerSpec(
                f"vpu_sim_{i}",
                "sim_tick",
                cpu_quota_ms=8.0,
                cpu_cores=pick([core_idx]),
                max_restarts=5,
            )
        )
    return specs


def profile_summary(profile: str = "auto", workers: int = 4) -> Dict[str, List[int]]:
    return {s.name: (s.cpu_cores or []) for s in build_specs_for_profile(profile, workers)}
