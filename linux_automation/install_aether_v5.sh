#!/usr/bin/env bash
set -euo pipefail
mkdir -p "$HOME/bin" "$HOME/.config/aether-force" "$HOME/.config/systemd/user"
install -m 0755 aether_force_monolith_v5.py "$HOME/bin/aether_force_monolith_v5.py"
install -m 0755 mount_usb_game_vault.sh "$HOME/bin/mount_usb_game_vault.sh"
install -m 0755 eject_usb_game.sh "$HOME/bin/eject_usb_game.sh"
install -m 0644 vault-restore@.service aether-bot-mesh.service aether-wifi-bridge.service "$HOME/.config/systemd/user/"
python3 "$HOME/bin/aether_force_monolith_v5.py" doctor
