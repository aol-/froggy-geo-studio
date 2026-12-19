#!/usr/bin/env bash
set -euo pipefail

# Installer for froggy-geo-studio
# Works natively inside Pixel 11 Pro Android Linux Terminal (AVF Debian VM),
# Termux, and desktop Linux with zero external Python packages required.

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if ! command -v python3 >/dev/null 2>&1; then
  echo "error: python3 is required. Inside Pixel AVF Debian Terminal run:" >&2
  echo "  sudo apt update && sudo apt install -y python3" >&2
  exit 1
fi

chmod +x "$REPO_DIR/froggy_geo_studio.py"

BIN_DIR="${HOME}/.local/bin"
if [ -n "${PREFIX:-}" ] && [ -d "${PREFIX}/bin" ] && [ -w "${PREFIX}/bin" ]; then
  # Termux native bin dir
  BIN_DIR="${PREFIX}/bin"
else
  mkdir -p "$BIN_DIR"
fi

TARGET="$BIN_DIR/froggy-geo-studio"
ln -sf "$REPO_DIR/froggy_geo_studio.py" "$TARGET"
echo "Installed CLI launcher -> $TARGET"

# If running inside Pixel 11 Pro Android AVF Debian Terminal, drop an offline
# Touch Studio HTML directly into /mnt/shared (Android Downloads) for instant Chrome access.
if [ -d "/mnt/shared" ] && [ -w "/mnt/shared" ]; then
  python3 "$REPO_DIR/froggy_geo_studio.py" studio --export-only --out /mnt/shared/froggy-geo-studio.html
  echo "Ready! Open Pixel Files > Downloads > froggy-geo-studio.html in Chrome."
fi

case ":$PATH:" in
  *":$BIN_DIR:"*) ;;
  *)
    echo ""
    echo "Note: $BIN_DIR is not currently on your PATH. Add it with:"
    echo "  echo 'export PATH=\"\$HOME/.local/bin:\$PATH\"' >> ~/.bashrc && source ~/.bashrc"
    ;;
esac

echo ""
echo "Quick start:"
echo "  froggy-geo-studio demo --pattern concentric"
echo "  froggy-geo-studio studio"
