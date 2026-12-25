#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Downloads the pinned Aether core (CluvexStudio/Aether v2.5.0, AGPL-3.0)
# official Android binaries, verifies each archive against the SHA-256
# published with the upstream release, and installs only the `aether`
# executable as V2rayNG/app/libs/<abi>/libaether.so (the app's jniLibs
# source set; legacy packaging extracts it at install time so it stays
# executable). There is no upstream 32-bit x86 Android binary, so the
# x86 split ships without Aether and the app uses its built-in
# WireGuard/MASQUE fallback there. Source: see NOTICE.md.
# ---------------------------------------------------------------------------
set -euo pipefail
cd "$(dirname "$0")/.."
AETHER_VERSION="${AETHER_VERSION:-v2.5.0}"

# abi archive sha256 (from the release's published checksums)
assets=(
    "arm64-v8a aether-android-arm64.tar.gz 24e5ada7cab528da4c876c6686c3b67f3500a70e4a146139f18a620800c12c5f"
    "armeabi-v7a aether-android-armv7.tar.gz 15b30531c8357da2181f693cd4d5cc99f17db03b1b8c0f1f3493b41e73ea4581"
    "x86_64 aether-android-x86_64.tar.gz 5e821701ff77fb083f36101e3a7ed8417a38c407e204e5ff4b270c08221652df"
)

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
for entry in "${assets[@]}"; do
    read -r abi archive digest <<<"$entry"
    curl --fail --location --retry 3 --max-time 600 \
        "https://github.com/CluvexStudio/Aether/releases/download/$AETHER_VERSION/$archive" \
        -o "$tmp/$archive"
    echo "$digest  $tmp/$archive" | sha256sum --check --status || {
        echo "Aether archive checksum mismatch: $archive" >&2
        exit 1
    }
    mkdir -p "V2rayNG/app/libs/$abi"
    tar xOzf "$tmp/$archive" aether >"V2rayNG/app/libs/$abi/libaether.so"
    chmod 755 "V2rayNG/app/libs/$abi/libaether.so"
    test -s "V2rayNG/app/libs/$abi/libaether.so"
    echo "Installed libaether.so ($abi) $AETHER_VERSION ($(stat -c%s "V2rayNG/app/libs/$abi/libaether.so") bytes)"
done
