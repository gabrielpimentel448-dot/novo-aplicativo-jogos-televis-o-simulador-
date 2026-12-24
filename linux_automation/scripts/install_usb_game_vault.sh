#!/usr/bin/env bash
set -euo pipefail
BUNDLE_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cp "$BUNDLE_ROOT/python/"*.py "$HOME/"
cp "$BUNDLE_ROOT/scripts/run_usb_game.sh" "$BUNDLE_ROOT/scripts/eject_usb_game.sh" "$BUNDLE_ROOT/scripts/usb-game-vault-launch.sh" "$HOME/"
chmod +x "$HOME/"*.sh "$HOME/cli_ram_50tb_img.py" "$HOME/save_only_image_vault.py" "$HOME/game_image_packer.py" "$HOME/virtual_game_multiprocessor.py" "$HOME/vpu_profiles.py"

mkdir -p "$HOME/.local/share/applications" "$HOME/.config/systemd/user"
cp "$BUNDLE_ROOT/linux/desktop/eject-usb-game.desktop" "$HOME/.local/share/applications/"
cp "$BUNDLE_ROOT/linux/systemd/user/usb-game-vault@.service" "$HOME/.config/systemd/user/"

DESKTOP_DIR="$HOME/Area de Trabalho"
[[ -d "$DESKTOP_DIR" ]] || DESKTOP_DIR="$HOME/Desktop"
if [[ -d "$DESKTOP_DIR" ]]; then
  cp "$BUNDLE_ROOT/linux/desktop/eject-usb-game.desktop" "$DESKTOP_DIR/"
  chmod +x "$DESKTOP_DIR/eject-usb-game.desktop"
  gio set "$DESKTOP_DIR/eject-usb-game.desktop" metadata::trusted true 2>/dev/null || true
fi

echo "Instalado em $HOME. Para ativar a regra udev:"
echo "  sudo cp $BUNDLE_ROOT/linux/udev/99-usb-game-vault.rules /etc/udev/rules.d/"
echo "  sudo udevadm control --reload-rules && systemctl --user daemon-reload"
