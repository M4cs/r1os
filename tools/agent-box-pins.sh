# What the agent box is built from, shared by tools/agent-box.sh and tools/pack-setup.sh. Source, don't run.
ALPINE_VER=3.24.2
ALPINE_TGZ=alpine-minirootfs-$ALPINE_VER-aarch64.tar.gz
ALPINE_URL=https://dl-cdn.alpinelinux.org/alpine/v${ALPINE_VER%.*}/releases/aarch64/$ALPINE_TGZ
ALPINE_SHA256=9bf70a7f18ea44094cbb5f70c58f9af129c8214745743db0e68e5502cc2ce773
CODEX_ASSET=codex-aarch64-unknown-linux-musl.tar.gz
# Codex 0.16x runs its tools through a companion binary; without it, MCP tools "fail closed".
CODE_MODE_ASSET=codex-code-mode-host-aarch64-unknown-linux-musl.tar.gz
