#!/usr/bin/env bash
#
# Fetches Termux's proot build and installs it as native libraries so the APK
# can execute it from nativeLibraryDir (Android 10+ forbids exec from app data).
#
# The binaries are built by the Termux project from proot 5.1.107 with Android
# patches (--link2symlink, /proc/self/exe handling) and are linked against
# bionic only.
set -euo pipefail

if ! command -v patchelf >/dev/null 2>&1; then
    echo "error: patchelf is required to rewrite proot's RUNPATH and libtalloc's SONAME" >&2
    exit 1
fi

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="${PROOT_VERSION:-5.1.107.102}"
BASE_URL="https://packages.termux.dev/apt/termux-main/pool/main/p/proot"
# Termux's proot is dynamically linked against these two bionic libraries.
# Android only extracts jniLibs entries named lib*.so, so libtalloc's SONAME
# is rewritten to libtalloc.so and proot's NEEDED entry is patched to match.
TALLOC_VERSION="${TALLOC_VERSION:-2.5.0}"
SHMEM_VERSION="${SHMEM_VERSION:-0.7}"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs"
LOCK_FILE="$ROOT_DIR/toolchain/proot.lock"

TMP_DIR="$(mktemp -d "$ROOT_DIR/.proot-fetch.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT

fetch_dep() {
    local pkg="$1"
    local version="$2"
    local pool_dir="$3"
    local termux_arch="$4"
    local work="$5"
    local deb="$TMP_DIR/${pkg}_${version}_${termux_arch}.deb"

    echo "    dep $pkg $version"
    curl -fsSL -o "$deb" \
        "https://packages.termux.dev/apt/termux-main/pool/main/${pool_dir}/${pkg}_${version}_${termux_arch}.deb"
    mkdir -p "$work"
    (
        cd "$work"
        ar p "$deb" data.tar.xz | tar xJ
    )
    printf '%s  %s\n' "$(sha256sum "$deb" | cut -d' ' -f1)" "${pkg}_${version}_${termux_arch}.deb" >> "$LOCK_FILE"
}

fetch_one() {
    local termux_arch="$1"
    local abi="$2"
    local deb="$TMP_DIR/proot-$abi.deb"
    local work="$TMP_DIR/$abi"

    echo "==> $abi ($termux_arch)"
    curl -fsSL -o "$deb" "$BASE_URL/proot_${VERSION}_${termux_arch}.deb"
    mkdir -p "$work"
    (
        cd "$work"
        ar x "$deb"
        tar xf data.tar.xz
    )

    fetch_dep libtalloc "$TALLOC_VERSION" libt/libtalloc "$termux_arch" "$work"
    fetch_dep libandroid-shmem "$SHMEM_VERSION" liba/libandroid-shmem "$termux_arch" "$work"

    local src="$work/data/data/com.termux/files/usr"
    local libdir="$src/lib"
    mkdir -p "$OUT_DIR/$abi"
    install -m 0755 "$src/bin/proot" "$OUT_DIR/$abi/libproot.so"
    install -m 0755 "$src/libexec/proot/loader" "$OUT_DIR/$abi/libproot-loader.so"

    # Android only extracts jniLibs entries matching lib*.so, so publish
    # libtalloc under that name and make its SONAME agree.
    install -m 0755 "$libdir/libtalloc.so.$TALLOC_VERSION" "$OUT_DIR/$abi/libtalloc.so"
    patchelf --page-size 16384 --set-soname libtalloc.so --set-rpath '$ORIGIN' "$OUT_DIR/$abi/libtalloc.so"

    install -m 0755 "$libdir/libandroid-shmem.so" "$OUT_DIR/$abi/libandroid-shmem.so"
    patchelf --page-size 16384 --set-rpath '$ORIGIN' "$OUT_DIR/$abi/libandroid-shmem.so"

    # Resolve both dependencies from proot's own directory instead of the
    # Termux prefix, which does not exist on Android.
    patchelf --page-size 16384 --replace-needed libtalloc.so.2 libtalloc.so --set-rpath '$ORIGIN' "$OUT_DIR/$abi/libproot.so"

    printf '%s  %s\n' "$(sha256sum "$deb" | cut -d' ' -f1)" "proot_${VERSION}_${termux_arch}.deb" >> "$LOCK_FILE"
}

rm -f "$LOCK_FILE"
case "${1:-all}" in
    all)
        fetch_one aarch64 arm64-v8a
        fetch_one x86_64 x86_64
        ;;
    arm64|arm64-v8a)
        fetch_one aarch64 arm64-v8a
        ;;
    amd64|x86_64)
        fetch_one x86_64 x86_64
        ;;
    *)
        echo "usage: fetch-proot.sh [all|arm64|amd64]" >&2
        exit 2
        ;;
esac

echo
echo "==> verification"
for abi in arm64-v8a x86_64; do
    proot="$OUT_DIR/$abi/libproot.so"
    loader="$OUT_DIR/$abi/libproot-loader.so"
    printf '%-12s %s | %s\n' "$abi" "$(file -b "$proot" | cut -d, -f1-2)" "$(du -h "$proot" | cut -f1)"
    if ! readelf -lW "$proot" | grep -q '0x4000'; then
        echo "warning: $abi proot segments are not 16 KB aligned" >&2
    fi
    if ! file -b "$loader" | grep -q 'statically linked'; then
        echo "warning: $abi loader does not look static" >&2
    fi
    for lib in libtalloc.so libandroid-shmem.so; do
        if [[ ! -f "$OUT_DIR/$abi/$lib" ]]; then
            echo "error: missing $OUT_DIR/$abi/$lib" >&2
            exit 1
        fi
    done
    if readelf -d "$proot" | grep -q 'libtalloc\.so\.2'; then
        echo "error: $abi proot still requires libtalloc.so.2" >&2
        exit 1
    fi
    if ! readelf -d "$proot" | grep -q 'Library runpath: \[\$ORIGIN\]'; then
        echo "error: $abi proot RUNPATH is not \$ORIGIN" >&2
        exit 1
    fi
done

echo
echo "done:"
find "$OUT_DIR" -name 'libproot*' -printf '%p  %s bytes\n' | sort
