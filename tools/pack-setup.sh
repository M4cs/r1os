#!/usr/bin/env bash
# Packs the companion's first-setup files (r1d, the shell, speech-to-text, the agent box's downloads) into a
# folder anyone can point the companion at, so its install wizard doesn't need an r1os checkout with everything
# built in it. CI runs it for a release (.github/workflows/companion.yml); it runs on Linux or Git Bash.
#
# The folder keeps a checkout's layout (r1_usb::setup::Inputs::from_checkout reads both alike), with
# `r1os-setup.json` at its top, which the companion takes as the sign of setup files:
#   target/aarch64-linux-android/release/r1d   tools/build-r1d.sh
#   shell/dist/                                the shell's build
#   out/speech/lib/arm64-v8a/, out/speech/stt-r1/   tools/fetch-speech.sh
#   firmware/agent-box/                        Alpine, Codex and its code-mode host (tools/agent-box-pins.sh),
#                                              and a static BusyBox from Magisk's APK, for r1os's image
#   NOTICE.md, BUSYBOX.md                      the licences
# The models (System One, the Translator) stay optional and aren't packed.
#
# Needs: cargo, the Android NDK (ANDROID_NDK_HOME or an SDK), bun, uv, curl, gh (signed in, or GH_TOKEN), unzip, zip.
# Usage: tools/pack-setup.sh [version]     → out/r1os-setup-<version>.zip (version: the companion's by default)
# Writes nothing to any device.
set -euo pipefail
source "$(dirname "$0")/lib.sh"
source "$(dirname "$0")/agent-box-pins.sh"
for t in cargo bun uv curl gh unzip zip sha256sum; do need "$t"; done

VERSION=${1:-$(sed -n 's/^  "version": "\(.*\)",$/\1/p' "$ROOT/companion/src-tauri/tauri.conf.json" | head -1)}
[ -n "$VERSION" ] || die "No version given and none in companion/src-tauri/tauri.conf.json"
CACHE="$FIRMWARE/agent-box"
PACK="$OUT/r1os-setup"
ZIP="$OUT/r1os-setup-$VERSION.zip"

fetch() { # <url> <file> <sha256>
  local url=$1 file=$2 want=$3
  if [ ! -f "$file" ] || [ "$(sha256sum "$file" | cut -d' ' -f1)" != "$want" ]; then
    say "Downloading $(basename "$file")"
    curl -fSL --retry 3 -o "$file.part" "$url"
    mv "$file.part" "$file"
  fi
  [ "$(sha256sum "$file" | cut -d' ' -f1)" = "$want" ] || die "$(basename "$file"): checksum mismatch"
}
# The SHA-256 GitHub publishes for a release's asset: <repo> <tag> <asset>.
digest() { gh api "repos/$1/releases/tags/$2" --jq ".assets[] | select(.name==\"$3\") | .digest" | sed 's/^sha256://'; }

say "Speech-to-text"
bash "$ROOT/tools/fetch-speech.sh"
say "r1d for the R1"
bash "$ROOT/tools/build-r1d.sh"
say "The shell"
(cd "$ROOT" && bun run --cwd shell build)

mkdir -p "$CACHE"
say "The agent box's downloads"
fetch "$ALPINE_URL" "$CACHE/$ALPINE_TGZ" "$ALPINE_SHA256"
CODEX_TAG=${CODEX_TAG:-$(gh api repos/openai/codex/releases/latest --jq .tag_name)}
CODEX_SHA=$(digest openai/codex "$CODEX_TAG" "$CODEX_ASSET")
[ -n "$CODEX_SHA" ] || die "No $CODEX_ASSET in Codex $CODEX_TAG"
fetch "https://github.com/openai/codex/releases/download/$CODEX_TAG/$CODEX_ASSET" "$CACHE/codex-$CODEX_TAG.tar.gz" "$CODEX_SHA"
HOST_SHA=$(digest openai/codex "$CODEX_TAG" "$CODE_MODE_ASSET")
[ -n "$HOST_SHA" ] || die "No $CODE_MODE_ASSET in Codex $CODEX_TAG"
fetch "https://github.com/openai/codex/releases/download/$CODEX_TAG/$CODE_MODE_ASSET" "$CACHE/codex-code-mode-host-$CODEX_TAG.tar.gz" "$HOST_SHA"
# r1os's image has no Magisk, so the box needs a static BusyBox: the same build Magisk ships (agent-box.sh).
MAGISK_TAG=${MAGISK_TAG:-$(gh api repos/topjohnwu/Magisk/releases/latest --jq .tag_name)}
MAGISK_APK="Magisk-$MAGISK_TAG.apk"
MAGISK_SHA=$(digest topjohnwu/Magisk "$MAGISK_TAG" "$MAGISK_APK")
[ -n "$MAGISK_SHA" ] || die "No $MAGISK_APK in Magisk $MAGISK_TAG"
fetch "https://github.com/topjohnwu/Magisk/releases/download/$MAGISK_TAG/$MAGISK_APK" "$FIRMWARE/$MAGISK_APK" "$MAGISK_SHA"
unzip -p "$FIRMWARE/$MAGISK_APK" lib/arm64-v8a/libbusybox.so >"$CACHE/busybox-arm64"
[ -s "$CACHE/busybox-arm64" ] || die "No lib/arm64-v8a/libbusybox.so in $MAGISK_APK"

say "Packing $PACK"
rm -rf "$PACK" "$ZIP"
mkdir -p "$PACK/target/aarch64-linux-android/release" "$PACK/shell" "$PACK/out/speech/lib" "$PACK/firmware/agent-box"
cp "$ROOT/target/aarch64-linux-android/release/r1d" "$PACK/target/aarch64-linux-android/release/"
cp -r "$ROOT/shell/dist" "$PACK/shell/"
cp -r "$OUT/speech/lib/arm64-v8a" "$PACK/out/speech/lib/"
cp -r "$OUT/speech/stt-r1" "$PACK/out/speech/"
cp "$CACHE/$ALPINE_TGZ" "$CACHE/codex-$CODEX_TAG.tar.gz" "$CACHE/codex-code-mode-host-$CODEX_TAG.tar.gz" "$CACHE/busybox-arm64" "$PACK/firmware/agent-box/"
cp "$ROOT/NOTICE.md" "$ROOT/LICENSE" "$PACK/"
cat >"$PACK/BUSYBOX.md" <<EOF
# BusyBox

\`firmware/agent-box/busybox-arm64\` is BusyBox (GPL-2.0), the static arm64 build in Magisk $MAGISK_TAG
(\`lib/arm64-v8a/libbusybox.so\` in https://github.com/topjohnwu/Magisk/releases/tag/$MAGISK_TAG), unchanged.
Its source is Magisk's: https://github.com/topjohnwu/ndk-busybox
EOF
COMMIT=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo unknown)
cat >"$PACK/r1os-setup.json" <<EOF
{
  "version": "$VERSION",
  "commit": "$COMMIT",
  "alpine": "$ALPINE_VER",
  "codex": "$CODEX_TAG",
  "busybox_from": "Magisk $MAGISK_TAG"
}
EOF
(cd "$PACK" && zip -qr -X "$ZIP" .)
say "Setup files in $ZIP ($(( $(stat -c %s "$ZIP") / 1024 / 1024 )) MiB)"
