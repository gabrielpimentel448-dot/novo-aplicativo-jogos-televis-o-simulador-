#!/usr/bin/env bash
set -euo pipefail
MOUNT_POINT="${1:-/media/$USER/USB_GAME_VAULT}"
VAULT_DIR="${2:-$MOUNT_POINT/save_only_vault}"
SNAPSHOT_PATH="${3:-$MOUNT_POINT/.aether/ram_snapshot.json}"
python3 "$HOME/bin/aether_force_monolith_v5.py" restore --mount "$MOUNT_POINT" --vault-dir "$VAULT_DIR" --snapshot "$SNAPSHOT_PATH"
