import hashlib
import json
import threading
import time
import uuid
import zlib
from pathlib import Path
from types import SimpleNamespace

import aether_force_monolith_v5 as m5


class _StubRAM:
    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._regions = []
        self._meta = {}
        self.quarantine_ids = []

    def _meta_for(self, pid: int):
        return self._meta.setdefault(pid, SimpleNamespace(crc32=0, quarantined=False))

    def register_region(self, region_id: str, start: int, length: int) -> None:
        self._regions.append(SimpleNamespace(region_id=region_id, start=start, length=length))


def test_config_roundtrip(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    m5.save_config(m5.AetherConfig(profile="termux", arena_mb=64), cfg_path)
    loaded = m5.load_config(cfg_path)
    assert loaded.profile == "termux"
    assert loaded.arena_mb == 64


def test_wifi_bridge_discover_and_hmac(tmp_path: Path, monkeypatch) -> None:
    cfg_path = tmp_path / "config.json"
    m5.save_config(m5.AetherConfig(telemetry_port=19405, bridge_port=19410), cfg_path)
    token = "secret-token-v5"
    bridge = m5.AetherWifiBridge(bind_host="127.0.0.1", bind_port=19410, token=token, config_path=cfg_path, auto_start_on_boot=False)
    monkeypatch.setattr(m5, "_loopback_cmd", lambda port, payload, timeout=1.5: {"ok": True, "pong": True})
    disc = bridge.handle_message(json.dumps({"type": "AETHER_DISCOVER", "nonce": "n1"}).encode(), ("192.168.1.10", 50000))
    assert disc["ok"] is True and token not in json.dumps(disc)
    nonce = uuid.uuid4().hex
    ts = int(time.time())
    sig = m5.sign_wifi_command(token, nonce, ts, "PING", {})
    raw = json.dumps({"cmd": "PING", "nonce": nonce, "ts": ts, "sig": sig}).encode()
    ok = bridge.handle_message(raw, ("192.168.1.10", 50000))
    assert ok["ok"] is True and ok["reply"]["pong"] is True
    replay = bridge.handle_message(raw, ("192.168.1.10", 50000))
    assert replay["error"] == "replay_nonce"
