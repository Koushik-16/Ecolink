#!/bin/bash
# Builds target/aarch64-pc-windows-gnullvm/release/ecolink_core.dll on Linux (or in WSL), for Windows on ARM64.
# For releases from a PC without the ARM64 tools of Visual Studio; see windows/scripts/release.ps1.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
tools=$root/.tools
mingw=20261215
sha=7f4e94c4c3a22644d55d161c15c3c0cb4aae2373a83af87e460bb8c0af7058be
target=aarch64-pc-windows-gnullvm
if [ ! -d "$tools/llvm-mingw/bin" ]; then
    mkdir -p "$tools/llvm-mingw"
    curl -sSL --fail -o "$tools/mingw.tar.xz" "https://github.com/mstorsjo/llvm-mingw/releases/download/$mingw/llvm-mingw-$mingw-ucrt-ubuntu-22.04-x86_64.tar.xz"
    echo "$sha  $tools/mingw.tar.xz" | sha256sum -c --quiet
    tar -xJf "$tools/mingw.tar.xz" -C "$tools/llvm-mingw" --strip-components=1
    rm "$tools/mingw.tar.xz"
fi
export PATH="$tools/llvm-mingw/bin:$PATH"
rustup target add $target
cd "$root"
jobs=${CARGO_BUILD_JOBS:-$(nproc)}

# The crate openssl-src does not know this target, but OpenSSL itself does. The same source is used.
cargo fetch --locked --manifest-path core/Cargo.toml
version=$(tr -d '\r' < core/Cargo.lock | grep -A1 '^name = "openssl-src"' | sed -n 's/^version = "\(.*\)"/\1/p')
source=$(echo "${CARGO_HOME:-$HOME/.cargo}"/registry/src/*/openssl-src-"$version"/openssl)
ssl=$root/target/openssl-$version-$target
if [ ! -f "$ssl/lib/libcrypto.a" ]; then
    rm -rf "$ssl-build"
    cp -r "$source" "$ssl-build"
    (cd "$ssl-build"
     ./Configure mingwarm64 --cross-compile-prefix=aarch64-w64-mingw32- --prefix=/ecolink --openssldir=/ecolink/ssl --libdir=lib \
         no-shared no-tests no-apps no-docs no-module no-legacy no-engine no-comp no-zlib no-ssl3
     make -j"$jobs" build_libs
     make install_dev DESTDIR="$ssl-out")
    rm -rf "$ssl"
    mv "$ssl-out/ecolink" "$ssl"
    rm -rf "$ssl-out" "$ssl-build"
fi

export OPENSSL_NO_VENDOR=1 OPENSSL_STATIC=1 OPENSSL_DIR=$ssl
export CC_aarch64_pc_windows_gnullvm=aarch64-w64-mingw32-clang AR_aarch64_pc_windows_gnullvm=llvm-ar
export CARGO_TARGET_AARCH64_PC_WINDOWS_GNULLVM_LINKER=aarch64-w64-mingw32-clang
export RUSTFLAGS="-C target-feature=+crt-static --remap-path-prefix=$HOME=~ --remap-path-prefix=$root=." CFLAGS="-ffile-prefix-map=$HOME=~"
cargo build --locked --manifest-path core/Cargo.toml -p ecolink-core --lib --features store --target-dir target --release --target $target
dll=target/$target/release/ecolink_core.dll
llvm-readobj --file-headers --coff-imports "$dll" | grep -E "Machine|Name:" | sort -u
ls -l "$dll"
