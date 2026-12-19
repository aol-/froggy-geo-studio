#!/usr/bin/env bash
set -euo pipefail

# Installer for froggy-geo-studio
# Works natively inside Pixel 11 Pro Android Linux Terminal (AVF Debian VM / droid@debian),
# Termux, and desktop Linux with zero external Python packages required.

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if ! command -v python3 >/dev/null 2>&1; then
  echo "error: python3 is required. Run:" >&2
  echo "  sudo apt update && sudo apt install -y python3" >&2
  exit 1
fi

chmod +x "$REPO_DIR/froggy_geo_studio.py"

# 1. Local in-repo convenience symlinks (./froggy and ./froggy-geo-studio)
ln -sf "$REPO_DIR/froggy_geo_studio.py" "$REPO_DIR/froggy"
ln -sf "$REPO_DIR/froggy_geo_studio.py" "$REPO_DIR/froggy-geo-studio"

# 2. User bin directory (~/.local/bin or Termux $PREFIX/bin)
BIN_DIR="${HOME}/.local/bin"
if [ -n "${PREFIX:-}" ] && [ -d "${PREFIX}/bin" ] && [ -w "${PREFIX}/bin" ]; then
  BIN_DIR="${PREFIX}/bin"
else
  mkdir -p "$BIN_DIR"
fi

ln -sf "$REPO_DIR/froggy_geo_studio.py" "$BIN_DIR/froggy-geo-studio"
ln -sf "$REPO_DIR/froggy_geo_studio.py" "$BIN_DIR/froggy"
echo "Installed CLI -> $BIN_DIR/froggy-geo-studio"
echo "Installed short alias -> $BIN_DIR/froggy"

# 3. Immediate global /usr/local/bin install so droid@debian works right away
#    in the current shell without needing 'source ~/.bashrc' or a new tab.
GLOBAL_OK=0
if [ "${FROGGY_SKIP_SYSTEM_BIN:-0}" != "1" ] && [ -d "/usr/local/bin" ]; then
  if [ -w "/usr/local/bin" ]; then
    ln -sf "$REPO_DIR/froggy_geo_studio.py" /usr/local/bin/froggy-geo-studio
    ln -sf "$REPO_DIR/froggy_geo_studio.py" /usr/local/bin/froggy
    GLOBAL_OK=1
  elif command -v sudo >/dev/null 2>&1 && sudo -n true 2>/dev/null; then
    if sudo -n ln -sf "$REPO_DIR/froggy_geo_studio.py" /usr/local/bin/froggy-geo-studio \
       && sudo -n ln -sf "$REPO_DIR/froggy_geo_studio.py" /usr/local/bin/froggy; then
      GLOBAL_OK=1
    fi
  fi
fi

if [ "$GLOBAL_OK" = "1" ]; then
  echo "Linked globally -> /usr/local/bin/froggy"
fi

# 4. Idempotently ensure ~/.local/bin is in ~/.bashrc (and ~/.profile if present)
PATH_LINE='export PATH="$HOME/.local/bin:$PATH"'
for rc in "$HOME/.bashrc" "$HOME/.profile"; do
  if [ "$rc" = "$HOME/.bashrc" ] || [ -f "$rc" ]; then
    touch "$rc"
    if ! grep -Fq '$HOME/.local/bin' "$rc" 2>/dev/null; then
      printf '\n# Added by froggy-geo-studio installer\n%s\n' "$PATH_LINE" >> "$rc"
      echo "Added ~/.local/bin to $rc"
    fi
  fi
done

# 5. Export offline HTML5 Touch Studio to /mnt/shared if mounted & writable
if [ -d "/mnt/shared" ] && [ -w "/mnt/shared" ]; then
  python3 "$REPO_DIR/froggy_geo_studio.py" studio --export-only --out /mnt/shared/froggy-geo-studio.html >/dev/null
  echo "Exported Touch Studio -> /mnt/shared/froggy-geo-studio.html"
fi

echo ""
if [ "$GLOBAL_OK" = "1" ] || echo ":$PATH:" | grep -Fq ":$BIN_DIR:"; then
  echo "Ready now! Type:"
  echo "  froggy          (interactive phone menu)"
  echo "  froggy studio   (web Touch Studio :8765)"
  echo "  froggy demo     (terminal isometric map)"
else
  echo "Run right now in this tab:"
  echo "  ./froggy studio"
  echo "Or reload PATH once:"
  echo "  source ~/.bashrc && froggy"
fi
