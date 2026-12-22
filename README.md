# PS5 Philco 40" TV GameHub v4.0 (Aether-Vault + Dados Games Live)

Compatível com **Termux (Android)**, **GitHub** e **Google AI Studio Build** (React + Vite + TypeScript).

## 1. Extrair e rodar no Termux
```bash
unzip PS5_Philco40_v4.0_Termux_GitHub.zip -d ps5-philco40-tv
cd ps5-philco40-tv
chmod +x *.sh
./termux_setup.sh
./start_termux.sh
```

## 2. Enviar para o GitHub direto pelo Termux
```bash
./push_to_github.sh https://github.com/SEU_USUARIO/SEU_REPO.git
```
*(Se o GitHub pedir senha via HTTPS, cole seu Personal Access Token — PAT.)*

## 3. Estrutura principal
- `public/ps5-philco40-tv-standalone.html` — App TV v4.0 completo (Dados Games DGM1 Live, Pendrive USB Zero-Copy, Save-Only Vault SAV1, Aether-Force v5, Pareamento TV-40).
- `pc_streaming_server/` — Servidores Python de pareamento (`pair_ws_server.py`), sync (`ps5_live_sync_server.py`) e banco USB (`usb_game_bank.py`).
- `aether_force_v5/` e `usb_game_vault_v3/` — Motores Python + testes automatizados.
- `tv_app_android_philco40/` e `phone_app_android/` — Projetos nativos Android em Kotlin.
- `package.json`, `vite.config.ts`, `metadata.json`, `src/` — Estrutura pronta para **Google AI Studio Build**.
