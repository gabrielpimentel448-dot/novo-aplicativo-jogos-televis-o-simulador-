#!/usr/bin/env bash
set -euo pipefail

USB_MOUNT="${USB_MOUNT:-/media/$USER/USB_JOGO}"
GAME_ID="${GAME_ID:-jogo_pendrive_01}"
GAME_ENTRY="${GAME_ENTRY:-Game/start.sh}"
VAULT_DIR="${VAULT_DIR:-$HOME/saves_png_vault}"
VAULT_SCRIPT="${VAULT_SCRIPT:-$HOME/save_only_image_vault.py}"
SAVE_DEST="${SAVE_DEST:-}"
PYTHON_BIN="${PYTHON_BIN:-python3}"
WAIT_SECONDS="${WAIT_SECONDS:-15}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --usb-mount) USB_MOUNT="$2"; shift 2 ;;
    --game-id) GAME_ID="$2"; shift 2 ;;
    --game-entry) GAME_ENTRY="$2"; shift 2 ;;
    --vault-dir) VAULT_DIR="$2"; shift 2 ;;
    --vault-script) VAULT_SCRIPT="$2"; shift 2 ;;
    --save-dest) SAVE_DEST="$2"; shift 2 ;;
    --wait) WAIT_SECONDS="$2"; shift 2 ;;
    *) echo "Opcao desconhecida: $1" >&2; exit 2 ;;
  esac
done

elapsed=0
while ! mountpoint -q "$USB_MOUNT" 2>/dev/null && [[ ! -d "$USB_MOUNT" ]]; do
  (( elapsed >= WAIT_SECONDS )) && { echo "ERRO: pendrive ausente em $USB_MOUNT" >&2; exit 1; }
  sleep 1; elapsed=$((elapsed + 1))
done

[[ -z "$SAVE_DEST" ]] && SAVE_DEST="$USB_MOUNT/saves/${GAME_ID}_active_save.json"
if [[ -d "$VAULT_DIR/$GAME_ID" && -f "$VAULT_SCRIPT" ]]; then
  mkdir -p "$(dirname "$SAVE_DEST")"
  tmp="${SAVE_DEST}.tmp.$$"
  "$PYTHON_BIN" "$VAULT_SCRIPT" --vault-dir "$VAULT_DIR" load "$GAME_ID" --output-json "$tmp"
  mv "$tmp" "$SAVE_DEST"
fi

GAME_BIN="$USB_MOUNT/$GAME_ENTRY"
cd "$USB_MOUNT"
"$GAME_BIN"
