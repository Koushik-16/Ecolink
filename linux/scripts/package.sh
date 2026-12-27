#!/bin/bash
# package.sh [x64|arm64]: builds artifacts/EcoLink-<version>-linux-<x64|arm64>.tar.gz and .deb with .NET inside.
# Both also run on older systems: they need glibc 2.31 (Debian 11, Ubuntu 20.04) or later.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
arch=${1:-x64}
case $arch in
    x64) platform=x64 debian=amd64 ;;
    arm64) platform=ARM64 debian=arm64 ;;
    *) echo "Usage: package.sh [x64|arm64]" >&2; exit 1 ;;
esac
cd "$root"
version=$(sed -n 's:.*<Version>\(.*\)</Version>.*:\1:p' windows/Directory.Build.props)
export PATH="$root/.tools/bin:$root/.tools/zig:$PATH"
# Keeps the name of the user out of the files.
export RUSTFLAGS="--remap-path-prefix=$HOME=~ --remap-path-prefix=$root=." CFLAGS="-ffile-prefix-map=$HOME=~"

work=artifacts/linux-$arch
rm -rf "$work"
dotnet publish linux/EcoLink.Linux -c Release -nologo -v:q -p:Package=true "-p:Platform=$platform" -o "$work/ecolink"
rm -f "$work"/ecolink/*.pdb "$work"/ecolink/*.xml "$work/ecolink/createdump"
# OpenSSL keeps its compiler command as a text, with the folder of the user in it.
python3 - "$work/ecolink/libecolink_core.so" "$HOME" <<'P'
import sys
file, home = sys.argv[1], sys.argv[2].encode()
data = open(file, 'rb').read()
open(file, 'wb').write(data.replace(home, b'~' + b'/' * (len(home) - 1)))
P
cp LICENSE "$work/ecolink/LICENSE.txt"
cp linux/THIRD-PARTY-NOTICES.txt "$work/ecolink/"
cp linux/EcoLink.Linux/Assets/EcoLink.png "$work/ecolink/ecolink.png"
cp linux/packaging/ecolink.desktop linux/packaging/install.sh "$work/ecolink/"
find "$work/ecolink" -type d -exec chmod 755 {} + -o -type f -exec chmod 644 {} +
chmod 755 "$work/ecolink/ecolink" "$work/ecolink/install.sh"
name=EcoLink-$version-linux-$arch
tar -C "$work" --owner=0 --group=0 --numeric-owner -czf "artifacts/$name.tar.gz" ecolink

deb=$work/deb
mkdir -p "$deb/DEBIAN" "$deb/usr/lib" "$deb/usr/bin" "$deb/usr/share/applications" "$deb/usr/share/icons/hicolor/256x256/apps" "$deb/usr/share/doc/ecolink"
cp -r "$work/ecolink" "$deb/usr/lib/ecolink"
rm "$deb/usr/lib/ecolink/install.sh" "$deb/usr/lib/ecolink/ecolink.desktop"
mv "$deb/usr/lib/ecolink/ecolink.png" "$deb/usr/share/icons/hicolor/256x256/apps/"
mv "$deb/usr/lib/ecolink/LICENSE.txt" "$deb/usr/share/doc/ecolink/copyright"
mv "$deb/usr/lib/ecolink/THIRD-PARTY-NOTICES.txt" "$deb/usr/share/doc/ecolink/"
install -m 644 linux/packaging/ecolink.desktop "$deb/usr/share/applications/"
ln -s ../lib/ecolink/ecolink "$deb/usr/bin/ecolink"
sed -e "s/@VERSION@/$version/" -e "s/@ARCH@/$debian/" -e "s/@SIZE@/$(du -sk "$deb/usr" | cut -f1)/" linux/packaging/control > "$deb/DEBIAN/control"
dpkg-deb --root-owner-group -Zxz --build "$deb" "artifacts/$name.deb" > /dev/null
(cd artifacts && sha256sum "$name.tar.gz" "$name.deb" && ls -l "$name.tar.gz" "$name.deb")
