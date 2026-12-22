#!/usr/bin/env python3
"""
pair_ws_server.py — Ponte WebSocket Wi-Fi (porta 5000, rota /ws/pair)
Pareia a Philco 40" TV (TV-40 + código XXX-XXX) com o Controle Remoto Virtual (celular)
e repassa comandos 'input' em tempo real na mesma rede Wi-Fi.

Instalação: pip install websockets
Execução:   python pair_ws_server.py
"""
import asyncio
import json
import logging
from typing import Dict, Set
import websockets

logging.basicConfig(level=logging.INFO, format="[%(asctime)s] %(message)s")

# tv_key = "<TV_NUMBER>:<6_DIGITS>" -> {"tv": ws, "controllers": set(ws)}
TV_SESSIONS: Dict[str, dict] = {}


def norm_code(raw: str) -> str:
    return "".join(ch for ch in str(raw or "") if ch.isdigit())


async def handler(ws):
    role = None
    session_key = None
    try:
        async for raw_msg in ws:
            try:
                msg = json.loads(raw_msg)
            except json.JSONDecodeError:
                continue

            mtype = msg.get("type")
            tv_num = str(msg.get("tv") or "TV-40").strip()
            code = norm_code(msg.get("code"))
            key = f"{tv_num}:{code}"

            if mtype == "register_tv" and len(code) == 6:
                role = "tv"
                session_key = key
                entry = TV_SESSIONS.setdefault(key, {"tv": None, "controllers": set()})
                entry["tv"] = ws
                logging.info("TV registrada: %s (código %s)", tv_num, code)
                await ws.send(json.dumps({"type": "tv_registered", "ok": True, "tv": tv_num, "code": code}))

            elif mtype in ("pair_request", "pair"):
                entry = TV_SESSIONS.get(key)
                if entry and entry["tv"] is not None:
                    role = "controller"
                    session_key = key
                    entry["controllers"].add(ws)
                    logging.info("Controle pareado em %s (%s)", tv_num, msg.get("device", "Celular"))
                    await ws.send(json.dumps({"type": "pair_ack", "ok": True, "tv": tv_num, "code": code}))
                    await entry["tv"].send(raw_msg)
                else:
                    await ws.send(json.dumps({"type": "pair_ack", "ok": False, "error": "TV ou código não encontrado."}))

            elif mtype == "pair_ack" and role == "tv" and session_key in TV_SESSIONS:
                for ctrl in list(TV_SESSIONS[session_key]["controllers"]):
                    await ctrl.send(raw_msg)

            elif mtype == "input" and session_key in TV_SESSIONS:
                tv_ws = TV_SESSIONS[session_key].get("tv")
                if tv_ws is not None:
                    await tv_ws.send(raw_msg)

    except websockets.ConnectionClosed:
        pass
    finally:
        if session_key and session_key in TV_SESSIONS:
            entry = TV_SESSIONS[session_key]
            if role == "tv" and entry.get("tv") is ws:
                entry["tv"] = None
                logging.info("TV desconectada: %s", session_key)
            elif role == "controller":
                entry["controllers"].discard(ws)
                logging.info("Controle desconectado de: %s", session_key)
            if entry["tv"] is None and not entry["controllers"]:
                TV_SESSIONS.pop(session_key, None)


async def main():
    async with websockets.serve(handler, "0.0.0.0", 5000):
        logging.info("Servidor de pareamento WS ativo em ws://0.0.0.0:5000/ws/pair")
        await asyncio.Future()


if __name__ == "__main__":
    asyncio.run(main())
