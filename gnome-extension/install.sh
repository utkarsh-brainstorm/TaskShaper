#!/usr/bin/env bash
set -euo pipefail

UUID="taskshaper@utkarsh-brainstorm.github.io"
EXT_DIR="${HOME}/.local/share/gnome-shell/extensions/${UUID}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [[ "${1:-}" == "--pack" ]]; then
    OUT_ZIP="${SCRIPT_DIR}/${UUID}.shell-extension.zip"
    rm -f "${OUT_ZIP}"
    (cd "${SCRIPT_DIR}" && zip -r "${OUT_ZIP}" \
        metadata.json constants.js extension.js prefs.js stylesheet.css \
        sync_crypto.py sqlite_sync_engine.py taskshaper_sync_daemon.py README.md)
    echo "Packaged: ${OUT_ZIP}"
    exit 0
fi

echo "Installing TaskShaper GNOME Shell Extension -> ${EXT_DIR}"
mkdir -p "${EXT_DIR}"

cp "${SCRIPT_DIR}/metadata.json" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/constants.js" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/extension.js" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/prefs.js" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/stylesheet.css" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/sync_crypto.py" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/sqlite_sync_engine.py" "${EXT_DIR}/"
cp "${SCRIPT_DIR}/taskshaper_sync_daemon.py" "${EXT_DIR}/"
chmod +x "${EXT_DIR}/taskshaper_sync_daemon.py"

if command -v gnome-extensions >/dev/null 2>&1; then
    gnome-extensions enable "${UUID}" || true
fi

echo "Done! Restart GNOME Shell (X11: Alt+F2 -> r -> Enter; Wayland: log out and log back in)."
echo "If you previously installed TaskMan or HabitShaper, your old JSON data will migrate automatically on first launch."
