import time
from pathlib import Path
from aether_ps5_unified_bridge import Ps5PhilcoAetherVaultBridge


def test_unified_save_only_vault_and_vpu_and_hmac(tmp_path: Path):
    bridge = Ps5PhilcoAetherVaultBridge(tmp_path / "vault", profile="tv_bridge")

    # 1. VPU profile check
    vpu = bridge.get_vpu_layout()
    assert vpu["profile"] == "tv_bridge"
    assert "vpu_pad_0" in vpu["workers"] and "vpu_tv_0" in vpu["workers"]

    # 2. Save-Only PNG Vault round-trip (zero game binary copied)
    fake_usb_file = tmp_path / "god_of_war.iso"
    fake_usb_file.write_bytes(b"PS5_TEST_HEADER" * 1024)
    usb_entry = {
        "volume": "PENDRIVE_PS5",
        "file_name": fake_usb_file.name,
        "full_path": str(fake_usb_file),
    }
    rep = bridge.save_usb_game_only_progress(
        game_id="gow_usb_01",
        usb_entry=usb_entry,
        stages={"current_stage": "ato_03_ruinas", "checkpoint": "altar_sul", "completed": ["ato_01"]},
        levels={"level": 27, "xp": 148200},
        skill_manual={"skill_points": 3, "unlocked": ["corte_vazio"]},
        game_config={"difficulty": "hard", "subtitle_lang": "pt-BR"},
        pad_config={"profile": "DualSense_Philco_TV", "deadzone": 0.08, "anti_drift": True},
    )
    assert rep["total_png_bytes"] > 0 and len(rep["bundle_sha256"]) == 64

    loaded = bridge.load_and_verify_progress("gow_usb_01")
    assert loaded["data"]["stages"]["current_stage"] == "ato_03_ruinas"
    assert loaded["data"]["levels"]["level"] == 27

    # 3. HMAC-SHA256 signing + Pre-eject gate (present -> removed)
    sig = bridge.sign_tv_command("token-v3", "nonce123", int(time.time()), "PING", "TV-40")
    assert len(sig) == 64

    gate_ok = bridge.pre_eject_check(usb_entry)
    assert gate_ok["launch_check"]["ok"] is True

    fake_usb_file.unlink()  # Simula remoção do pendrive
    gate_removed = bridge.pre_eject_check(usb_entry)
    assert gate_removed["launch_check"]["ok"] is False
