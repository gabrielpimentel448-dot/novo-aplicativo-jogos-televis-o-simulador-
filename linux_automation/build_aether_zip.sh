#!/usr/bin/env bash
set -euo pipefail
pytest -q test_aether_force_v5.py
zip -r aether_force_v5_complete_conversation_bundle.zip *.py *.sh *.service *.rules Makefile README.md CONVERSATION_ARCHIVE_INDEX.json
sha256sum aether_force_v5_complete_conversation_bundle.zip > aether_force_v5_complete_conversation_bundle.zip.sha256
