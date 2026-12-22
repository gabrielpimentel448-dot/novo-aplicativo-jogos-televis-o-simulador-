#!/usr/bin/env python3
"""
aether_ps5_unified_bridge.py — Ponte Unificada v3.0
Integra:
  1. Aether-Force v5 (AetherConfig, HMAC-SHA256, DigitalRAMv2)
  2. USB Game Vault v3 (SaveOnlyImageVault SAV1 PNG, zero-copy)
  3. VPU Multiprocessor Profiles (tv_bridge / termux / linux_mint / auto)
  4. USB Game Bank (fingerprint 64KB, can_launch gate)
"""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path
from typing import Any, Dict

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "aether_force_v5"))
sys.path.insert(0, str(ROOT / "usb_game_vault_v3" / "python"))
sys.path.insert(0, str(ROOT / "pc_streaming_server"))

import aether_force_monolith_v5 as aether_v5  # noqa: E402
from save_only_image_vault import SaveOnlyImageVault  # noqa: E402
from vpu_profiles import profile_summary  # noqa: E402
import usb_game_bank  # noqa: E402


class Ps5PhilcoAetherVaultBridge:
    def __init__(self, vault_dir: Path, profile: str = "tv_bridge") -> None:
        self.vault_dir = Path(vault_dir)
        self.vault_dir.mkdir(parents=True, exist_ok=True)
        self.profile = profile
        self.vault = SaveOnlyImageVault(str(self.vault_dir))

    def get_vpu_layout(self) -> Dict[str, Any]:
        return {
            "profile": self.profile,
            "workers": profile_summary(self.profile, workers=4),
        }

    def save_usb_game_only_progress(
        self,
        game_id: str,
        usb_entry: Dict[str, Any],
        stages: Dict[str, Any],
        levels: Dict[str, Any],
        skill_manual: Dict[str, Any],
        game_config: Dict[str, Any],
        pad_config: Dict[str, Any],
    ) -> Dict[str, Any]:
        """Salva apenas progresso, fases e regras em PNG SAV1 (zero cópia do binário do jogo)."""
        report = self.vault.save_game_progress(
            game_id,
            stages=stages,
            levels=levels,
            skill_manual=skill_manual,
            game_config=game_config,
            pad_config=pad_config,
            usb_launcher=usb_entry,
        )
        return {
            "game_id": report.game_id,
            "saved_categories": report.saved_categories,
            "total_png_bytes": report.total_png_bytes,
            "bundle_sha256": report.sha256,
        }

    def load_and_verify_progress(self, game_id: str) -> Dict[str, Any]:
        return self.vault.load_game_progress(game_id)

    def sign_tv_command(self, token: str, nonce: str, ts: int, cmd: str, tv: str = "TV-40") -> str:
        return aether_v5.sign_wifi_command(token, nonce, ts, cmd, {"tv": tv})

    def pre_eject_check(self, panel: Dict[str, Any]) -> Dict[str, Any]:
        launch = usb_game_bank.can_launch(panel)
        raw = json.dumps({"panel": panel, "launch": launch}, sort_keys=True).encode("utf-8")
        return {
            "launch_check": launch,
            "manifest_sha256": hashlib.sha256(raw).hexdigest(),
        }
