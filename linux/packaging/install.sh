#!/bin/bash
# Installs EcoLink for this user only. "install.sh --remove" removes it again; settings and received files stay.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
data=${XDG_DATA_HOME:-$HOME/.local/share}
app=$data/ecolink-app
entry=$data/applications/ecolink.desktop
icon=$data/icons/hicolor/256x256/apps/ecolink.png
link=$HOME/.local/bin/ecolink
if [ "${1:-}" = --remove ]; then
    rm -rf "$app"
    rm -f "$entry" "$icon" "$link"
    echo "EcoLink was removed."
    exit
fi
if [ "$here" = "$app" ]; then
    echo "EcoLink is already installed here."
    exit
fi
rm -rf "$app"
mkdir -p "$app" "$(dirname "$entry")" "$(dirname "$icon")" "$(dirname "$link")"
cp -r "$here/." "$app/"
cp "$here/ecolink.png" "$icon"
sed "s|^Exec=ecolink|Exec=\"$app/ecolink\"|" "$here/ecolink.desktop" > "$entry"
ln -sf "$app/ecolink" "$link"
echo "EcoLink is installed. Start it from the menu or with: ecolink"
