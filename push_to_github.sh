#!/usr/bin/env bash
set -euo pipefail

echo "=========================================="
echo "  GitHub Push Helper (Termux / Linux)"
echo "=========================================="

if ! command -v git >/dev/null 2>&1; then
  echo "[!] Git não encontrado. Instalando no Termux..."
  pkg install -y git
fi

if [ ! -d ".git" ]; then
  git init -b main
fi

if [ -z "$(git config user.name || true)" ]; then
  read -r -p "Seu nome para o Git: " GIT_NAME
  git config user.name "$GIT_NAME"
fi

if [ -z "$(git config user.email || true)" ]; then
  read -r -p "Seu e-mail do GitHub: " GIT_EMAIL
  git config user.email "$GIT_EMAIL"
fi

REPO_URL="${1:-}"
if [ -z "$REPO_URL" ]; then
  CURRENT_REMOTE="$(git remote get-url origin 2>/dev/null || true)"
  if [ -n "$CURRENT_REMOTE" ]; then
    REPO_URL="$CURRENT_REMOTE"
    echo "[i] Usando origin existente: $REPO_URL"
  else
    read -r -p "Cole a URL do repositório GitHub (ex: https://github.com/usuario/repo.git): " REPO_URL
  fi
fi

if [ -z "$REPO_URL" ]; then
  echo "[erro] URL do repositório não informada."
  exit 1
fi

if git remote get-url origin >/dev/null 2>&1; then
  git remote set-url origin "$REPO_URL"
else
  git remote add origin "$REPO_URL"
fi

git add -A
if git diff --cached --quiet; then
  echo "[i] Nenhuma alteração nova para commitar."
else
  COMMIT_MSG="${2:-feat: upload inicial compativel com Termux, GitHub e Google AI Studio}"
  git commit -m "$COMMIT_MSG"
fi

echo "[*] Enviando branch main para $REPO_URL..."
echo "[i] Se pedir senha em HTTPS, use seu Personal Access Token (PAT) do GitHub."
git push -u origin main
echo "[OK] Repositório enviado com sucesso!"
