#!/usr/bin/env bash
# Runs the storeshots CLI from this directory: ./run.sh frame --lang en --platform android
set -euo pipefail
cd "$(dirname "$0")"
# fetch-fonts.sh copies only missing or newer files (cp -u), so a changed fonts.yaml is picked up
# A missing font only fails the languages that need it (at framing, naming the font), not every command.
if [ -x ../../store-screenshots/style/fetch-fonts.sh ]; then
  ../../store-screenshots/style/fetch-fonts.sh || echo "run.sh: some caption fonts are missing (see above); languages that need them fail at framing" >&2
fi
uv run --no-project --with pillow python -c "import sys; from PIL import features; sys.exit(0 if features.check('raqm') else 'Pillow lacks libraqm: captions in Arabic/Indic scripts cannot be shaped')"
if [ "${1:-}" = "test" ]; then  # ./run.sh test [pytest args]
  shift
  exec uv run --no-project --with pillow --with pyyaml --with fonttools --with websocket-client --with pytest python -m pytest "$@"
fi
exec uv run --no-project --with pillow --with pyyaml --with fonttools --with websocket-client python -m storeshots.cli "$@"
