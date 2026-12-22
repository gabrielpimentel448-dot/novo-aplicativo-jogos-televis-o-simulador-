#!/usr/bin/env bash
set -euo pipefail

USB_MOUNT="${USB_MOUNT:-/media/$USER/USB_JOGO}"
GAME_ID="${GAME_ID:-jogo_pendrive_01}"
VAULT_DIR="${VAULT_DIR:-$HOME/saves_png_vault}"
VAULT_SCRIPT="${VAULT_SCRIPT:-$HOME/save_only_image_vault.py}"
SAVE_JSON="${SAVE_JSON:-}"
PYTHON_BIN="${PYTHON_BIN:-python3}"
GAME_PROC_PATTERN="${GAME_PROC_PATTERN:-}"
EJECT_HISTORY_LOG="${EJECT_HISTORY_LOG:-$HOME/.cache/usb_game_vault_ejects.log}"
TELEMETRY_DIR="${TELEMETRY_DIR:-$HOME/.cache}"
VPU_PROFILE="${VPU_PROFILE:-auto}"
VPU_WORKERS="${VPU_WORKERS:-4}"
START_TS="$(date +%s)"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --usb-mount) USB_MOUNT="$2"; shift 2 ;;
    --game-id) GAME_ID="$2"; shift 2 ;;
    --save-json) SAVE_JSON="$2"; shift 2 ;;
    --vault-dir) VAULT_DIR="$2"; shift 2 ;;
    --vault-script) VAULT_SCRIPT="$2"; shift 2 ;;
    --proc-pattern) GAME_PROC_PATTERN="$2"; shift 2 ;;
    *) echo "Opcao desconhecida: $1" >&2; exit 2 ;;
  esac
done

notify_user() {
  local urgency="$1" title="$2" body="$3" icon="${4:-media-eject}"
  command -v notify-send >/dev/null 2>&1 || return 0
  if [[ -z "${DBUS_SESSION_BUS_ADDRESS:-}" && -S "/run/user/$(id -u)/bus" ]]; then
    export DBUS_SESSION_BUS_ADDRESS="unix:path=/run/user/$(id -u)/bus"
  fi
  export DISPLAY="${DISPLAY:-:0}"
  notify-send -u "$urgency" -i "$icon" -a "SaveOnlyImageVault" "$title" "$body" 2>/dev/null || true
}

get_short_manifest_hash() {
  local m="$VAULT_DIR/$GAME_ID/manifest.json"
  [[ -f "$m" ]] || { echo "sem-hash"; return 0; }
  "$PYTHON_BIN" - "$m" 2>/dev/null <<'PY' || echo "sem-hash"
import json, sys
try:
    d = json.load(open(sys.argv[1], "r", encoding="utf-8"))
    h = str(d.get("bundle_sha256") or d.get("sha256") or "")
    print(h[:12] if h else "sem-hash")
except Exception:
    print("sem-hash")
PY
}

dump_pre_eject_telemetry() {
  local out_file="$TELEMETRY_DIR/usb_game_vault_telemetry_${GAME_ID}.json"
  local tmp_file="${out_file}.tmp.$$"
  local manifest_path="$VAULT_DIR/$GAME_ID/manifest.json"
  mkdir -p "$TELEMETRY_DIR"
  "$PYTHON_BIN" - "$GAME_ID" "$USB_MOUNT" "$manifest_path" "$VPU_PROFILE" "$VPU_WORKERS" "$tmp_file" <<'PY' 2>/dev/null || return 0
import datetime, json, os, sys
game_id, usb_mount, manifest_path, profile, workers, tmp_file = sys.argv[1:]
manifest_exists = os.path.isfile(manifest_path)
manifest_sha256 = None
manifest_sha256_short = "sem-hash"
categories = []
if manifest_exists:
    try:
        data = json.load(open(manifest_path, "r", encoding="utf-8"))
        manifest_sha256 = data.get("bundle_sha256") or data.get("sha256")
        if manifest_sha256:
            manifest_sha256_short = str(manifest_sha256)[:12]
        categories = sorted((data.get("categories") or {}).keys())
    except Exception:
        manifest_sha256_short = "erro-json"
profile_cores = {}
try:
    sys.path.insert(0, os.path.expanduser("~"))
    from vpu_profiles import profile_summary
    profile_cores = profile_summary(profile=profile, workers=int(workers))
except Exception:
    profile_cores = {}
payload = {
    "captured_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    "stage": "pre_eject",
    "game_id": game_id,
    "usb_mount": usb_mount,
    "manifest_exists": manifest_exists,
    "manifest_sha256": manifest_sha256,
    "manifest_sha256_short": manifest_sha256_short,
    "categories": categories,
    "vpu_profile": profile,
    "vpu_workers": int(workers),
    "vpu_affinity": profile_cores,
}
with open(tmp_file, "w", encoding="utf-8") as f:
    json.dump(payload, f, indent=2, ensure_ascii=False)
    f.write("\n")
os.replace(tmp_file, out_file)
PY
}

append_eject_log() {
  local status="$1" elapsed_sec="$2" short_hash="$3"
  local ts line lock_file
  ts="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  mkdir -p "$(dirname "$EJECT_HISTORY_LOG")"
  lock_file="${EJECT_HISTORY_LOG}.lock"
  line="${ts} status=${status} game_id=${GAME_ID} elapsed=${elapsed_sec}s sha256=${short_hash} mount=${USB_MOUNT}"
  (
    flock -w 5 9 || true
    printf '%s\n' "$line" >> "$EJECT_HISTORY_LOG"
    tail -n 500 "$EJECT_HISTORY_LOG" > "${EJECT_HISTORY_LOG}.tmp" && mv "${EJECT_HISTORY_LOG}.tmp" "$EJECT_HISTORY_LOG"
  ) 9>"$lock_file" 2>/dev/null || printf '%s\n' "$line" >> "$EJECT_HISTORY_LOG"
}

[[ -z "$SAVE_JSON" ]] && SAVE_JSON="$USB_MOUNT/saves/${GAME_ID}_active_save.json"

if [[ -n "$GAME_PROC_PATTERN" ]] && pgrep -f "$GAME_PROC_PATTERN" >/dev/null 2>&1; then
  elapsed=$(( $(date +%s) - START_TS )); (( elapsed < 0 )) && elapsed=0
  append_eject_log "blocked_running" "$elapsed" "$(get_short_manifest_hash)"
  notify_user "critical" "Ejecao bloqueada ($GAME_ID)" "Feche o jogo antes de remover o pendrive." "dialog-warning"
  exit 1
fi

if [[ -f "$SAVE_JSON" && -f "$VAULT_SCRIPT" ]]; then
  "$PYTHON_BIN" "$VAULT_SCRIPT" --vault-dir "$VAULT_DIR" save "$GAME_ID" --input-json "$SAVE_JSON"
fi
dump_pre_eject_telemetry
sync

if mountpoint -q "$USB_MOUNT" 2>/dev/null; then
  umount "$USB_MOUNT" 2>/dev/null || udisksctl unmount -b "$(findmnt -rn -T "$USB_MOUNT" -o SOURCE)" --no-user-interaction || true
  if mountpoint -q "$USB_MOUNT" 2>/dev/null; then
    elapsed=$(( $(date +%s) - START_TS )); (( elapsed < 0 )) && elapsed=0
    append_eject_log "unmount_failed" "$elapsed" "$(get_short_manifest_hash)"
    notify_user "critical" "Falha ao desmontar ($GAME_ID)" "O pendrive em $USB_MOUNT ainda esta em uso." "dialog-error"
    exit 1
  fi
fi

elapsed=$(( $(date +%s) - START_TS )); (( elapsed < 0 )) && elapsed=0
short_hash="$(get_short_manifest_hash)"
append_eject_log "ok" "$elapsed" "$short_hash"
msg="${GAME_ID} salvo em PNG (${elapsed}s | sha256:${short_hash}). Seguro para remover ${USB_MOUNT}."
echo "[4/4] $msg"
notify_user "normal" "Save concluido e pendrive ejetado" "$msg" "media-eject"
