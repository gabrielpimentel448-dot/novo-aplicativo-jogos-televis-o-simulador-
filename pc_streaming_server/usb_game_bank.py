#!/usr/bin/env python3
"""
usb_game_bank.py — v2.2 Zero-Copy USB Pendrive Game Bank
Inclui fingerprint leve de 64 KB (zero cópia completa), filtro por plataforma/busca
e exportação/importação de catálogo JSON.
"""
import json
from pathlib import Path
from typing import Dict, List, Optional

SUPPORTED_EXTS = {
    ".iso": "PS2/PS3", ".bin": "PS2/PS4", ".img": "PS2", ".chd": "PS2/Retrô",
    ".pkg": "PS3/PS4/PS5", ".elf": "PS4/PS5", ".zar": "PS4/PS5",
    ".cue": "Retrô", ".zip": "Retrô", ".7z": "Retrô", ".smc": "Retrô", ".gba": "Retrô"
}
DB_FILE = Path("usb_game_panels.json")


def compute_fingerprint(path: Path) -> str:
    st = path.stat()
    h = 2166136261
    with path.open("rb") as f:
        head = f.read(65536)
    for b in head[::16]:
        h ^= b
        h = (h * 16777619) & 0xFFFFFFFF
    return f"{st.st_size:x}-{int(st.st_mtime):x}-{h:08x}"


def scan_usb(mount_path: str, volume_label: str = "PENDRIVE USB", platform: str = "ALL", query: str = "") -> List[dict]:
    root = Path(mount_path)
    if not root.exists():
        return []
    q = query.strip().lower()
    found = []
    for f in root.rglob("*"):
        if not (f.is_file() and f.suffix.lower() in SUPPORTED_EXTS):
            continue
        plat = SUPPORTED_EXTS[f.suffix.lower()]
        title = f.stem.replace("_", " ").replace("-", " ").strip()
        if platform != "ALL" and platform.lower() not in plat.lower():
            continue
        if q and q not in title.lower() and q not in f.name.lower():
            continue
        found.append({
            "title": title,
            "platform": plat,
            "file_name": f.name,
            "full_path": str(f),
            "volume_label": volume_label,
            "size_mb": round(f.stat().st_size / (1024 * 1024), 1),
            "fingerprint": compute_fingerprint(f),
        })
    return found


def load_panels() -> List[dict]:
    return json.loads(DB_FILE.read_text(encoding="utf-8")) if DB_FILE.exists() else []


def save_panel(entry: dict, rules: Optional[dict] = None) -> dict:
    panels = load_panels()
    gid = f"usb-{abs(hash(entry['full_path'])) % 10_000_000}"
    panel = {
        "id": gid,
        "title": entry["title"],
        "platform": entry["platform"],
        "file_name": entry["file_name"],
        "full_path": entry["full_path"],
        "volume_label": entry.get("volume_label", "PENDRIVE USB"),
        "size_mb": entry.get("size_mb", 0),
        "fingerprint": entry.get("fingerprint", ""),
        "rules": rules or {
            "quality": "1080p60",
            "deadzone": 0.08,
            "stage": "Fase 1 (Início)",
            "notes": "Philco 40 TV · Zero-Copy USB",
        },
    }
    panels = [p for p in panels if p["id"] != gid]
    panels.append(panel)
    DB_FILE.write_text(json.dumps(panels, indent=2, ensure_ascii=False), encoding="utf-8")
    return panel


def can_launch(panel: dict) -> Dict[str, object]:
    target = Path(panel.get("full_path", ""))
    if target.exists() and target.is_file():
        return {"ok": True, "path": str(target), "fingerprint": compute_fingerprint(target)}
    return {
        "ok": False,
        "reason": f"Pendrive '{panel.get('volume_label', 'USB')}' desconectado. Painel, fases e regras preservados.",
    }
