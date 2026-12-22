# PS5 Philco 40" TV — Sistema Completo Unificado v3.0 (Aether-Vault USB Edition)

Pacote mestre consolidando o **PS5 Philco 40" TV GameHub**, o **Banco de Jogos USB Zero-Copy**, o **Aether-Force v5** e o **USB Game Vault v3 + VPU**.

## Estrutura do Pacote
- **`tv_web_app_philco40/ps5-philco40-tv-standalone.html`**: App completo da TV Philco 40" com:
  - **Banco de Jogos (Pendrive USB — Zero-Copy)**: lista arquivos direto do pendrive, salva apenas painel/fases/regras (`SAVE_ONLY_VAULT_V1`), fingerprint leve de 64 KB, busca/filtro por plataforma, bloqueio automático ao remover o USB e **Exportar/Importar Save-Vault (.PNG SAV1 + CRC32)**.
  - **Aba `⚡ Aether v5 & VPU`**: perfis de afinidade VPU (`tv_bridge`, `termux`, `linux_mint`, `auto`), benchmark DigitalRAMv2 (64 KB / 50 TB), `AetherBotMesh`, **Gate Pré-Ejeção (`.sha256`)** e assinatura **HMAC-SHA256** (`AetherWifiBridge`).
  - **Pareamento TV (`TV-40` + código `XXX-XXX`)**: WebSocket Wi-Fi (`porta 5000`), `BroadcastChannel`, Gamepad HID nativo, Controle Remoto TV (`F4`/`F8`) e Controle Virtual Multi-Touch.
- **`aether_force_v5/`**: `aether_force_monolith_v5.py`, `aether_ps5_unified_bridge.py`, `test_aether_force_v5.py`, `test_unified_v3.py`, `Makefile`, `CONVERSATION_ARCHIVE_INDEX.json`.
- **`usb_game_vault_v3/`**: `save_only_image_vault.py`, `game_image_packer.py`, `virtual_ram_50tb_img.py`, `cli_ram_50tb_img.py`, `virtual_game_multiprocessor.py`, `vpu_profiles.py`, `examples/save_input.json`.
- **`pc_streaming_server/`**: `ps5_live_sync_server.py`, `pair_ws_server.py`, `usb_game_bank.py`, `setup_firewall_windows.ps1`.
- **`tv_app_android_philco40/`**: `UsbPendriveGameBank.kt` (com `UsbMountReceiver`), `TvMainActivity.kt`, `GamepadBridgeV8Pro.kt`, `LiveLibraryClient.kt`.
- **`phone_app_android/`**: `TvPairingClient.kt`, `MainActivity.kt`, `LiveDbServer.kt`, `LibraryScanner.kt`, `SyncClient.kt`.
- **`linux_automation/`**: regras `udev`, units `systemd --user`, `.desktop` e scripts `mount`/`eject`/`run`/`install`.
