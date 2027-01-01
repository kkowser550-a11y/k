#!/data/data/com.termux/files/usr/bin/bash
set -e

cd /storage/emulated/0/Jarvis
USER="kkowser550-a11y"
REPO="K"

: "${GH_TOKEN:?GH_TOKEN সেট করুন: export GH_TOKEN='YOUR_NEW_TOKEN'}"

git remote set-url origin "https://${USER}:${GH_TOKEN}@github.com/${USER}/${REPO}.git"
git add -A
git reset -- .github/workflows/ 2>/dev/null || true
git commit -m "Sync Jarvis $(date '+%Y-%m-%d %H:%M:%S')" --allow-empty
git branch -M main
git push -u origin main --force
