#!/usr/bin/env bash
set -euo pipefail

LOCAL_IP="$(ip route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i=="src") print $(i+1)}' | head -n1 || true)"
[ -z "$LOCAL_IP" ] && LOCAL_IP="127.0.0.1"

echo "=========================================="
echo "  PS5 Philco 40 TV v4.0 — Termux Launcher"
echo "=========================================="
echo "  IP Local na rede Wi-Fi : $LOCAL_IP"
echo "  Pareamento Controle    : ws://$LOCAL_IP:5000/ws/pair"
echo "  Live Sync Server       : http://$LOCAL_IP:8765"
echo "  App TV Standalone      : http://$LOCAL_IP:8080/ps5-philco40-tv-standalone.html"
echo "=========================================="

python3 pc_streaming_server/pair_ws_server.py &
PID_PAIR=$!
python3 pc_streaming_server/ps5_live_sync_server.py &
PID_SYNC=$!
python3 -m http.server 8080 --directory public &
PID_HTTP=$!

trap 'kill $PID_PAIR $PID_SYNC $PID_HTTP 2>/dev/null || true' EXIT INT TERM
wait
