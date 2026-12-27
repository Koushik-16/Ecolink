#!/bin/bash
# Fetches the build tools of this project into .tools in the main folder. Nothing is installed system-wide.
# Needed before: the .NET 10 SDK, Rust (rustup), python3, a C compiler, make, perl.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
tools=$root/.tools
zig=0.17.1
bindgen=v0.12.1+v0.32.2   # must match the uniffi version in core/Cargo.toml
mkdir -p "$tools"

if [ ! -x "$tools/bin/uniffi-bindgen-cs" ]; then
    cargo install uniffi-bindgen-cs --git https://github.com/NordSecurity/uniffi-bindgen-cs --tag "$bindgen" --root "$tools" --locked
fi
if [ ! -x "$tools/bin/cargo-zigbuild" ]; then
    cargo install cargo-zigbuild --root "$tools" --locked
fi
# Zig is the C compiler for packages: it builds for older systems and for ARM64.
if [ ! -x "$tools/zig/zig" ]; then
    python3 - "$zig" "$(uname -m)" "$tools/zig.tar.xz" <<'P'
import hashlib, json, sys, urllib.request
version, machine, file = sys.argv[1:]
index = json.load(urllib.request.urlopen('https://ziglang.org/download/index.json'))
found = index[version][machine + '-linux']
data = urllib.request.urlopen(urllib.request.Request(found['tarball'], headers={'User-Agent': 'curl/8'})).read()
if hashlib.sha256(data).hexdigest() != found['shasum']:
    sys.exit('Zig does not match its published SHA-256.')
open(file, 'wb').write(data)
P
    mkdir -p "$tools/zig"
    tar -xJf "$tools/zig.tar.xz" -C "$tools/zig" --strip-components=1
    rm "$tools/zig.tar.xz"
fi
rustup target add x86_64-unknown-linux-gnu aarch64-unknown-linux-gnu
echo "Ready."
