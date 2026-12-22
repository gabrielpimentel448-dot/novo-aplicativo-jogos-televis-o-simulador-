#!/usr/bin/env python3
"""
PS5 LiveDB & Streaming Sync Server v1.0 (PC Host)
- Recebe biblioteca + configuracoes dos simuladores do App Celular (POST /sync)
- Atualiza automaticamente Sunshine apps.json com backup versionado
- Grava shadps4-flags-user.txt (v1.1.1 CUSA00004-v111) antes de iniciar jogos PS4
- Serve biblioteca ao vivo (GET /api/library) e configuracoes (GET/POST /api/config) para o App TV Philco 40"
- Inicia emuladores PS2 (PCSX2), PS3 (RPCS3), PS4 (shadPS4) e PS5 (KytyPS5) via POST /api/launch
- Receptor UDP porta 5000 para controle remoto/virtual V8 Pro 16-Byte (0xA5 + CRC-8 0x07)
"""

import json
import os
import shutil
import socket
import struct
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BASE_DIR = Path(__file__).parent
STATE_FILE = BASE_DIR / "live_state.json"
SUNSHINE_APPS = Path(os.environ.get("SUNSHINE_APPS", r"C:\Program Files\Sunshine\config\apps.json"))
BACKUP_DIR = Path(os.environ.get("SUNSHINE_BACKUP_DIR", str(BASE_DIR / "backups")))
HTTP_PORT = int(os.environ.get("PS5_SYNC_PORT", "8765"))
UDP_PAD_PORT = int(os.environ.get("PS5_PAD_PORT", "5000"))

EMULATORS = {
    "ps1": {"exe": r"C:\Emulators\duckstation\duckstation-qt-x64-ReleaseLTCG.exe", "args": ["-fullscreen", "-batch", "--"]},
    "ps2": {"exe": r"C:\Emulators\pcsx2\pcsx2-qt.exe", "args": ["-fullscreen", "-batch", "--"]},
    "ps3": {"exe": r"C:\Emulators\rpcs3\rpcs3.exe", "args": ["--no-gui"]},
    "ps4": {"exe": r"C:\Emulators\shadPS4\shadPS4.exe", "args": ["-g"]},
    "ps5": {"exe": r"C:\Emulators\Kyty\kyty_emulator.exe", "args": ["--game"]},
}

VALID_EXTS = {
    "ps1": {".bin", ".cue", ".chd", ".iso"},
    "ps2": {".iso", ".bin", ".img", ".chd"},
    "ps3": {".iso", ".pkg", ".elf"},
    "ps4": {".elf", ".pkg", ".sfo"},
    "ps5": {".elf", ".zar", ".eboot"},
}

DEFAULT_CONFIG = {
    "profile": "jogo1080",
    "tvModel": "Philco 40 Android TV",
    "overscanPct": 2,
    "touchOverlay": False,
    "quality": "1080p60",
    "codec": "HEVC",
    "transport": "WiFi-UDP-5000",
    "abr": True,
    "fec": True,
    "audioPipeline": "opus192",
    "captureBackend": "vkkhr",
    "gopMode": "idr1s",
    "shadps4": {
        "SHADPS4_DLSS": 1,
        "SHADPS4_DLSS_UPSCALE": 1,
        "SHADPS4_DLSS_PRESET": 13,
        "SHADPS4_SCREEN_PERCENT": 100,
        "SHADPS4_VSYNC_DIVIDER": 1,
        "SHADPS4_PERF_MODE": "off",
        "SHADPS4_SSR_DITHER": 1,
        "SHADPS4_ASPECT": "auto",
        "SHADPS4_STICK_DEADZONE": 7.5,
        "SHADPS4_PADSPK_VOLUME": 25,
    },
}

state_lock = threading.Lock()
last_pad_packet = {"seq": 0, "mask": 0, "lx": 0, "ly": 0, "rx": 0, "ry": 0, "l2": 0, "r2": 0, "ts": 0.0}


def crc8_poly07(data: bytes) -> int:
    crc = 0
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = ((crc << 1) ^ 0x07) & 0xFF if (crc & 0x80) else (crc << 1) & 0xFF
    return crc


def parse_v8pro_16b_packet(pkt: bytes):
    if len(pkt) != 16 or pkt[0] != 0xA5:
        return None
    if crc8_poly07(pkt[:15]) != pkt[15]:
        return None
    seq, mask, lx, ly, rx, ry, l2, r2 = struct.unpack("<HHhhhhBB", pkt[1:15])
    return {"seq": seq, "mask": mask, "lx": lx, "ly": ly, "rx": rx, "ry": ry, "l2": l2, "r2": r2, "ts": time.time()}


def load_state():
    if STATE_FILE.exists():
        try:
            return json.loads(STATE_FILE.read_text(encoding="utf-8"))
        except Exception:
            pass
    return {
        "version": 1,
        "updatedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "pairingCode": "482-915",
        "games": [],
        "config": DEFAULT_CONFIG,
    }


def save_state(st):
    st["version"] = int(st.get("version", 0)) + 1
    st["updatedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    STATE_FILE.write_text(json.dumps(st, indent=2, ensure_ascii=False), encoding="utf-8")
    return st


def write_shadps4_user_flags(cfg_shad: dict, out_dir: Path):
    lines = ["# shadps4-flags-user.txt — Gerado automaticamente pelo PS5 LiveDB Sync Server"]
    for k, v in cfg_shad.items():
        if k == "SHADPS4_PERF_MODE" and str(v).lower() == "off":
            continue
        lines.append(f"{k}={v}")
    out_dir.mkdir(parents=True, exist_ok=True)
    target = out_dir / "shadps4-flags-user.txt"
    target.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return str(target)


def update_sunshine_apps(games, apps_path: Path = SUNSHINE_APPS):
    backup_path = None
    if apps_path.exists():
        BACKUP_DIR.mkdir(parents=True, exist_ok=True)
        ts = time.strftime("%Y%m%d-%H%M%S")
        backup_path = str(BACKUP_DIR / f"apps.json.bak-{ts}")
        shutil.copy2(apps_path, backup_path)
        data = json.loads(apps_path.read_text(encoding="utf-8"))
    else:
        data = {"apps": []}

    prefixes = ("PS1 - ", "PS2 - ", "PS3 - ", "PS4 - ", "PS5 - ")
    non_game_apps = [a for a in data.get("apps", []) if not a.get("name", "").startswith(prefixes)]
    added, skipped, errors = 0, 0, []
    new_entries = []

    for g in games:
        sys_id = str(g.get("system", "")).lower()
        name = str(g.get("name", "")).strip()
        path = str(g.get("pcPath") or g.get("path") or "").strip()
        if not sys_id or not name or not path:
            errors.append(f"{name or '?'}: campos obrigatorios ausentes")
            skipped += 1
            continue
        if sys_id not in EMULATORS:
            errors.append(f"{name}: sistema nao suportado ({sys_id})")
            skipped += 1
            continue
        ext = Path(path).suffix.lower()
        if ext and ext not in VALID_EXTS.get(sys_id, set()):
            errors.append(f"{name}: extensao invalida ({ext})")
            skipped += 1
            continue

        emu = EMULATORS[sys_id]
        args = " ".join(emu["args"])
        arg_target = Path(path).stem if sys_id == "ps4" else path
        cmd = f'"{emu["exe"]}" {args} "{arg_target}"'.replace("  ", " ")
        entry = {
            "name": f"{sys_id.upper()} - {name}",
            "cmd": cmd,
            "working-dir": str(Path(emu["exe"]).parent),
        }
        if g.get("cover"):
            entry["image-path"] = g["cover"]
        new_entries.append(entry)
        added += 1

    data["apps"] = non_game_apps + new_entries
    try:
        apps_path.parent.mkdir(parents=True, exist_ok=True)
        apps_path.write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding="utf-8")
    except Exception as exc:
        errors.append(f"Sunshine apps.json aviso: {exc}")

    return {"added": added, "skipped": skipped, "errors": errors, "backup": backup_path}


def launch_game(game: dict, cfg: dict):
    sys_id = str(game.get("system", "")).lower()
    emu = EMULATORS.get(sys_id)
    if not emu:
        return False, f"Sistema desconhecido: {sys_id}"
    exe = Path(emu["exe"])
    if sys_id == "ps4":
        write_shadps4_user_flags(cfg.get("shadps4", DEFAULT_CONFIG["shadps4"]), exe.parent if exe.parent.exists() else BASE_DIR)
    if not exe.exists():
        return False, f"Emulador nao encontrado em {exe} (ajuste EMULATORS no servidor)"
    target = Path(game.get("pcPath") or game.get("path", ""))
    arg_val = target.stem if sys_id == "ps4" else str(target)
    cmd = [str(exe)] + emu["args"] + [arg_val]
    subprocess.Popen(cmd, cwd=str(exe.parent))
    return True, f"Iniciado: {sys_id.upper()} - {game.get('name')}"


def udp_gamepad_listener():
    global last_pad_packet
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("0.0.0.0", UDP_PAD_PORT))
    except OSError as exc:
        print(f"[UDP {UDP_PAD_PORT}] Aviso: {exc}")
        return
    print(f"[UDP {UDP_PAD_PORT}] Receptor V8 Pro 16B DualSense ativo")
    while True:
        pkt, addr = sock.recvfrom(64)
        parsed = parse_v8pro_16b_packet(pkt)
        if parsed:
            last_pad_packet = parsed
            # Envia ACK leve de 4 bytes (0xAC + SEQ + CRC)
            ack = struct.pack("<BH", 0xAC, parsed["seq"])
            sock.sendto(ack + bytes([crc8_poly07(ack)]), addr)


class LiveSyncHandler(BaseHTTPRequestHandler):
    def _send_json(self, code: int, payload: dict):
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.end_headers()

    def do_GET(self):
        with state_lock:
            st = load_state()
        if self.path in ("/", "/api/status"):
            self._send_json(200, {
                "ok": True,
                "version": st["version"],
                "updatedAt": st["updatedAt"],
                "gamesCount": len(st["games"]),
                "pairingCode": st["pairingCode"],
                "lastPadSeq": last_pad_packet["seq"],
            })
        elif self.path == "/api/library":
            self._send_json(200, {"version": st["version"], "updatedAt": st["updatedAt"], "games": st["games"]})
        elif self.path == "/api/config":
            self._send_json(200, {"version": st["version"], "config": st["config"]})
        else:
            self._send_json(404, {"error": "Rota nao encontrada"})

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8")) if length > 0 else {}
        except json.JSONDecodeError:
            self._send_json(400, {"error": "JSON invalido"})
            return

        if self.path in ("/sync", "/api/sync"):
            with state_lock:
                st = load_state()
                games = body.get("games", st["games"])
                if "config" in body and isinstance(body["config"], dict):
                    st["config"].update(body["config"])
                st["games"] = games
                st = save_state(st)
                sunshine_res = update_sunshine_apps(games)
                flags_path = write_shadps4_user_flags(st["config"].get("shadps4", DEFAULT_CONFIG["shadps4"]), BASE_DIR)
            self._send_json(200, {
                "ok": True,
                "version": st["version"],
                "gamesCount": len(games),
                "sunshine": sunshine_res,
                "flagsFile": flags_path,
            })
        elif self.path == "/api/config":
            with state_lock:
                st = load_state()
                if isinstance(body, dict):
                    st["config"].update(body)
                st = save_state(st)
                flags_path = write_shadps4_user_flags(st["config"].get("shadps4", DEFAULT_CONFIG["shadps4"]), BASE_DIR)
            self._send_json(200, {"ok": True, "version": st["version"], "config": st["config"], "flagsFile": flags_path})
        elif self.path == "/api/launch":
            with state_lock:
                st = load_state()
            ok, msg = launch_game(body, st["config"])
            self._send_json(200 if ok else 400, {"ok": ok, "message": msg})
        else:
            self._send_json(404, {"error": "Rota nao encontrada"})

    def log_message(self, fmt, *args):
        print(f"[HTTP] {self.address_string()} - {fmt % args}")


if __name__ == "__main__":
    threading.Thread(target=udp_gamepad_listener, daemon=True).start()
    print(f"[PS5 LiveDB Server] HTTP em 0.0.0.0:{HTTP_PORT} | Sunshine: {SUNSHINE_APPS}")
    ThreadingHTTPServer(("0.0.0.0", HTTP_PORT), LiveSyncHandler).serve_forever()
