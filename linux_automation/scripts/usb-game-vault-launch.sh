#!/usr/bin/env bash
set -euo pipefail
DEV_NODE="${1:-}"
LOCK_FILE="/tmp/usb_game_vault_${GAME_ID:-jogo_pendrive_01}.lock"
exec 9>"$LOCK_FILE"
flock -n 9 || exit 0
MOUNT_POINT="/media/$USER/USB_JOGO"
for _ in $(seq 1 25); do
  CANDIDATE="$(findmnt -rn -S "/dev/${DEV_NODE}" -o TARGET 2>/dev/null | head -n 1 || true)"
  if [[ -n "$CANDIDATE" && -d "$CANDIDATE" ]]; then MOUNT_POINT="$CANDIDATE"; break; fi
  sleep 1
done
exec "$HOME/run_usb_game.sh" --usb-mount "$MOUNT_POINT" --game-id "${GAME_ID:-jogo_pendrive_01}" --game-entry "${GAME_ENTRY:-Game/start.sh}"
