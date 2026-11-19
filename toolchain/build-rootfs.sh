#!/usr/bin/env bash
#
# Build the Alpine root filesystem that ships inside the APK.
#
#   ./toolchain/build-rootfs.sh amd64      # host-native, usable for local tests
#   ./toolchain/build-rootfs.sh arm64      # requires qemu binfmt (CI does this)
#   ./toolchain/build-rootfs.sh all
#
# Output:
#   app/src/main/assets/rootfs/<abi>.rootfs
#   app/src/main/assets/rootfs/<abi>.info
#
# The image is built from toolchain/rootfs/Dockerfile and exported as a plain
# tar stream, so the result is a normal Linux root filesystem (no container
# runtime metadata, no whiteouts).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION_FILE="$ROOT_DIR/toolchain/alkaid0.version"
OUT_DIR="$ROOT_DIR/app/src/main/assets/rootfs"
DOCKER="${DOCKER:-docker}"

# The alkaid0 release tag is pinned in toolchain/alkaid0.version. CI and local
# builds both read it from there, so the APK, the rootfs marker and the release
# asset downloaded inside the image can never drift apart.
if [[ -z "${ALKAID0_VERSION:-}" ]]; then
    if [[ ! -f "$VERSION_FILE" ]]; then
        echo "error: $VERSION_FILE is missing" >&2
        exit 1
    fi
    ALKAID0_VERSION="$(tr -d '[:space:]' < "$VERSION_FILE")"
fi
if [[ ! "$ALKAID0_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$ ]]; then
    echo "error: invalid alkaid0 version '$ALKAID0_VERSION' (expected e.g. 0.7.1)" >&2
    exit 1
fi

usage() {
    cat <<'EOF'
usage: build-rootfs.sh <arm64|amd64|all> [--no-cache]

env:
  ALKAID0_VERSION   alkaid0 release tag to embed; when unset, read from
                    toolchain/alkaid0.version (single source of truth)
  DOCKER            container CLI (default: docker)
  SLIM=1            drop node/npm, cmake and vim/nano to shrink the asset
  PROFILE           full (default) | slim | minimal; minimal is a
                    runner-only image (~90 MB compressed)
EOF
}

if [[ $# -lt 1 ]]; then
    usage
    exit 2
fi

TARGET="$1"
shift || true
NO_CACHE=""
for arg in "$@"; do
    case "$arg" in
        --no-cache) NO_CACHE="--no-cache" ;;
        *) echo "unknown option: $arg" >&2; usage; exit 2 ;;
    esac
done

case "$TARGET" in
    arm64) TARGETS=(arm64) ;;
    amd64) TARGETS=(amd64) ;;
    all) TARGETS=(arm64 amd64) ;;
    *) usage; exit 2 ;;
esac

if ! command -v "$DOCKER" >/dev/null 2>&1; then
    echo "error: $DOCKER not found" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"

build_one() {
    local arch="$1"
    local platform targetarch abi
    case "$arch" in
        arm64) platform="linux/arm64"; targetarch="arm64"; abi="arm64-v8a" ;;
        amd64) platform="linux/amd64"; targetarch="amd64"; abi="x86_64" ;;
        *) echo "error: unsupported arch $arch" >&2; return 1 ;;
    esac

    local image="alkaid0-android-rootfs:${arch}"

    echo "==> checking ${platform} emulation"
    if ! "$DOCKER" run --rm --platform "$platform" alpine:3.24 /bin/true >/dev/null 2>&1; then
        echo "error: cannot run ${platform} containers on this host." >&2
        echo "       install qemu-user-static + binfmt, or build this arch in CI." >&2
        return 1
    fi

    echo "==> building ${image} (alkaid0 ${ALKAID0_VERSION})"
    "$DOCKER" build \
        --platform "$platform" \
        $NO_CACHE \
        --build-arg "TARGETARCH=${targetarch}" \
        --build-arg "ALKAID0_VERSION=${ALKAID0_VERSION}" \
        --build-arg "SLIM=${SLIM:-0}" \
        --build-arg "PROFILE=${PROFILE:-full}" \
        -t "$image" \
        "$ROOT_DIR/toolchain/rootfs"

    echo "==> exporting ${image}"
    local cid tmp
    cid="$("$DOCKER" create --platform "$platform" "$image" /bin/true)"
    tmp="$(mktemp -d "$ROOT_DIR/.rootfs-export.XXXXXX")/rootfs.tar"
    # `docker export` writes a flat tar with numeric uid/gid, preserving
    # symlinks, device nodes and permissions.
    "$DOCKER" export "$cid" > "$tmp"
    "$DOCKER" rm "$cid" >/dev/null

    # NOTE: the asset must NOT end in .gz — AGP's asset merge gunzips such files,
    # which would turn the 300 MB archive into a 800 MB plain tar in the APK.
    local out="$OUT_DIR/${abi}.rootfs"
    gzip -9 -c "$tmp" > "$out"
    rm -rf "$(dirname "$tmp")"

    {
        echo "rootfs=alkaid0-android"
        echo "abi=${abi}"
        echo "arch=${targetarch}"
        echo "alpine=3.24"
        echo "python=$("$DOCKER" run --rm --platform "$platform" "$image" python3 -c 'import platform;print(platform.python_version())')"
        echo "alkaid0=${ALKAID0_VERSION}"
        echo "profile=${PROFILE:-full}"
        echo "built=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
        echo "sha256=$(sha256sum "$out" | cut -d' ' -f1)"
        echo "size=$(stat -c %s "$out")"
    } > "$OUT_DIR/${abi}.info"

    echo "    -> $out ($(du -h "$out" | cut -f1))"
    cat "$OUT_DIR/${abi}.info" | sed 's/^/       /'
}

for arch in "${TARGETS[@]}"; do
    build_one "$arch"
done

echo
echo "done. assets:"
ls -lh "$OUT_DIR"
