# syntax=docker/dockerfile:1
#
# Alkaid0 Android runtime image.
#
# Produces a self-contained Alpine Linux root filesystem that contains:
#   * Python 3.14 (Alpine's python3 package)
#   * the alkaid0 server binary for the target architecture
#   * a pre-warmed IPython / openai / dynworkflow virtualenv so the first run
#     works without network access to PyPI
#   * core shell tooling (git, vim, curl, ripgrep, ...); PROFILE=full adds
#     the GCC toolchain, node and cmake for in-container builds
#
# The filesystem is exported with `docker export` by tools/build-rootfs.sh and
# shipped inside the APK; the app extracts it and starts it under proot.

FROM alpine:3.24

ARG TARGETARCH=arm64
# Required: the alkaid0 release tag to download. build-rootfs.sh fills it from
# toolchain/alkaid0.version; there is intentionally no default so a typo or a
# missing --build-arg fails the build instead of silently embedding another
# version.
ARG ALKAID0_VERSION
# SLIM=1 removes the large optional packages (node/npm, cmake, vim/nano) at the
# end of the build to shrink the shipped asset. The app itself does not need
# them; they are only convenience tooling for the agent.
ARG SLIM=0
# PROFILE selects how much userland to ship:
#   full    - current kitchen sink (compilers, node, cmake, vim, ...)
#   slim    - full minus node/npm/cmake/vim
#   minimal - python3 + venv + git + vim + core utilities; drops the GCC
#             toolchain, headers, static libs, node, cmake and git-lfs.
#             Expected asset size: under 100 MB.
ARG PROFILE=full

ENV LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    TZ=Asia/Shanghai \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PYTHONDONTWRITEBYTECODE=1

# Fail fast with an actionable message when the caller forgot the pinned tag.
RUN test -n "$ALKAID0_VERSION" \
 || { echo "error: ALKAID0_VERSION build-arg is required (see toolchain/alkaid0.version)" >&2; exit 1; }

# Runtime + development tooling. Keep this list explicit: every package here is
# also what the coding agent can rely on inside the container.
RUN apk upgrade --no-cache \
 && apk add --no-cache \
        alpine-baselayout alpine-keys apk-tools busybox musl musl-utils \
        bash bash-completion \
        python3 py3-pip py3-virtualenv python3-dev \
        git git-lfs curl wget ca-certificates \
        tar gzip xz zstd bzip2 zip unzip \
        coreutils findutils grep sed gawk diffutils patch \
        util-linux procps psmisc \
        less nano vim \
        ncurses-terminfo-base ncurses-terminfo \
        openssh-client \
        tzdata \
        build-base make cmake \
        ripgrep fd jq \
        libffi-dev openssl-dev zlib-dev \
        nodejs npm \
    && if [ "$SLIM" = "1" ] || [ "$PROFILE" = "slim" ]; then \
           apk del nodejs npm cmake cmake-bash-completion \
                   npm-bash-completion vim cmake-vim nano; \
       fi \
    && if [ "$PROFILE" = "minimal" ]; then \
           apk del nodejs npm cmake cmake-bash-completion npm-bash-completion \
                   git-lfs nano build-base make python3-dev wget \
                   util-linux procps psmisc; \
           rm -rf /usr/include /usr/lib/pkgconfig /usr/share/misc/magic.mgc \
                  /usr/lib/python3.14/idlelib /usr/lib/python3.14/test \
                  /usr/lib/python3.14/tkinter /usr/lib/python3.14/turtledemo \
                  /usr/lib/python3.14/lib2to3 /usr/lib/python3.14/pydoc_data \
                  /usr/lib/python3.14/config-*; \
           find /usr -name '*.a' -delete; \
       fi \
    && rm -rf /var/cache/apk/* /tmp/* /root/.cache

# alkaid0 server binary (statically linked Go, released for linux/arm64 and
# linux/amd64).
#
# The binary is never vendored in this repository: every image build downloads
# the release asset of the exact tag pinned in toolchain/alkaid0.version
# (v<version>). Docker fails the build when the tag or asset does not exist, so
# a wrong pin cannot silently produce an APK with another server version.
RUN set -eu; \
    url="https://github.com/cxykevin/alkaid0/releases/download/v${ALKAID0_VERSION}/alkaid0-linux-${TARGETARCH}"; \
    echo "==> downloading ${url}"; \
    curl -fL --retry 5 --retry-delay 3 --retry-all-errors -o /usr/local/bin/alkaid0 "$url"; \
    chmod 0755 /usr/local/bin/alkaid0; \
    test -s /usr/local/bin/alkaid0; \
    /usr/local/bin/alkaid0 version | head -n 12

# Pre-warmed virtualenv. alkaid0 creates <config dir>/venv on first start and
# installs these packages; doing it at image build time makes the container
# usable offline and removes the ~1 minute first-run delay.
RUN mkdir -p /root/.config/alkaid0 \
 && python3 -m venv /root/.config/alkaid0/venv \
 && if [ "$PROFILE" != "minimal" ]; then \
        /root/.config/alkaid0/venv/bin/python -m pip install --no-cache-dir --upgrade pip setuptools wheel; \
    fi \
 && /root/.config/alkaid0/venv/bin/python -m pip install --no-cache-dir \
        ipython openai 'dynworkflow>=0.1.4' \
 && /root/.config/alkaid0/venv/bin/python - <<'PY'
import IPython, openai, dynworkflow, sys
print("python:", sys.version.split()[0])
print("ipython:", IPython.__version__)
print("openai:", openai.__version__)
print("dynworkflow: ok")
PY

# Runtime layout expected by the Android launcher.
RUN mkdir -p /workspace /root/.config/alkaid0 /etc/alkaid0 \
 && ln -sf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime

# Marker consumed by the Android side to validate a rootfs before use.
RUN printf '%s\n' \
        "alkaid0-android-rootfs" \
        "alpine=3.24" \
        "python=$(python3 -c 'import platform;print(platform.python_version())')" \
        "alkaid0=${ALKAID0_VERSION}" \
        "arch=${TARGETARCH}" \
        > /etc/alkaid0-android-release

# proot bind-mounts the real /dev, /proc and /sys at runtime; keep the mount
# points present so tools that stat them early do not fail.
RUN mkdir -p /dev /proc /sys /tmp /run \
 && chmod 1777 /tmp \
 && rm -rf /root/.cache /var/cache/apk /usr/share/man /usr/share/doc

WORKDIR /workspace
CMD ["/bin/sh"]
