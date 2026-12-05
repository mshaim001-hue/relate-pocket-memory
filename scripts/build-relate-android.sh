#!/usr/bin/env bash
# Build Relate's Android FFI library (librelate_ffi.so) for arm64-v8a and
# stage the Java client sources the app compiles against.
#
# The native build is upstream's scripts/build-android.sh at a pinned commit:
# cargo-ndk, NDK r28 (16 KB ELF alignment by default; cargo-ndk 4.1.2 also
# passes -Wl,-z,max-page-size=16384 on older NDKs), strip, then an alignment
# check of every PT_LOAD segment. The shared library is copied into the app's
# jniLibs directory and is gitignored.
#
# Usage:
#   scripts/build-relate-android.sh
#   SKIP_NATIVE=1 scripts/build-relate-android.sh   # Java sources only
#
# Env:
#   RELATE_REV            upstream commit (default below; Java client 1.5.1)
#   RELATE_SRC            checkout directory (default: <repo>/.cache/relate)
#   ANDROID_HOME          Android SDK, used to install the pinned NDK
#   ANDROID_NDK_HOME      NDK root, if already installed
#   NDK_VERSION           default 28.2.13676358
#   CARGO_NDK_VERSION     default 4.1.2
#   ANDROID_API           default 26
#   CARGO_BUILD_JOBS      default 2
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RELATE_REV="${RELATE_REV:-787c69e99e4f323b7abe79de79ccd066aa63cd54}"
RELATE_SRC="${RELATE_SRC:-$ROOT/.cache/relate}"
NDK_VERSION="${NDK_VERSION:-28.2.13676358}"
CARGO_NDK_VERSION="${CARGO_NDK_VERSION:-4.1.2}"
ANDROID_API="${ANDROID_API:-26}"
export ANDROID_API
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-2}"
export CARGO_INCREMENTAL="${CARGO_INCREMENTAL:-0}"
export PATH="${HOME}/.cargo/bin:${PATH}"

stage_java() {
  local src="$RELATE_SRC/clients/java/src/main/java"
  local dest="$ROOT/android/relate-client/src/main/java"
  [ -d "$src/ai/relatedb" ] || { echo "missing Java client at $src" >&2; exit 1; }
  rm -rf "$dest"
  mkdir -p "$dest"
  cp -a "$src/." "$dest/"
  python3 - "$dest/ai/relatedb/NativeLoader.java" <<'PY'
import pathlib, sys
path = pathlib.Path(sys.argv[1])
text = path.read_text()
old_import = "import java.util.HexFormat;\n"
if old_import not in text:
    sys.exit("HexFormat import not found; the pinned Relate Java client changed")
text = text.replace(old_import, "", 1)
old = """    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }"""
new = """    // android.jar has no java.util.HexFormat. Same lowercase hex, no separators.
    private static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = digits[v >>> 4];
            out[i * 2 + 1] = digits[v & 0x0f];
        }
        return new String(out);
    }"""
if old not in text:
    sys.exit("hex() not found; the pinned Relate Java client changed")
path.write_text(text.replace(old, new, 1))
PY
  echo "staged Java client -> $dest"
}

fetch_relate() {
  mkdir -p "$(dirname "$RELATE_SRC")"
  if [ ! -d "$RELATE_SRC/.git" ]; then
    git init "$RELATE_SRC"
    git -C "$RELATE_SRC" remote add origin https://github.com/relatedb/relate.git
  fi
  local head
  head="$(git -C "$RELATE_SRC" rev-parse HEAD 2>/dev/null || true)"
  if [ "$head" != "$RELATE_REV" ]; then
    git -C "$RELATE_SRC" fetch --depth 1 origin "$RELATE_REV"
    git -C "$RELATE_SRC" checkout --force FETCH_HEAD
  fi
  echo "relate $RELATE_REV"
}

ensure_ndk() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -n "$sdk" ]; then
    ANDROID_NDK_HOME="$sdk/ndk/$NDK_VERSION"
  fi
  if [ ! -d "${ANDROID_NDK_HOME:-}" ]; then
    [ -n "$sdk" ] || { echo "Set ANDROID_HOME or ANDROID_NDK_HOME" >&2; exit 1; }
    local sm=""
    if [ -x "$sdk/cmdline-tools/latest/bin/sdkmanager" ]; then
      sm="$sdk/cmdline-tools/latest/bin/sdkmanager"
    else
      sm="$(find "$sdk/cmdline-tools" -name sdkmanager -type f 2>/dev/null | head -1 || true)"
    fi
    [ -n "$sm" ] || { echo "sdkmanager not found under $sdk" >&2; exit 1; }
    yes | "$sm" --sdk_root="$sdk" --licenses >/dev/null || true
    "$sm" --sdk_root="$sdk" "ndk;$NDK_VERSION"
    ANDROID_NDK_HOME="$sdk/ndk/$NDK_VERSION"
  fi
  [ -d "$ANDROID_NDK_HOME" ] || { echo "NDK not found at $ANDROID_NDK_HOME" >&2; exit 1; }
  export ANDROID_NDK_HOME
  if [ -n "$sdk" ]; then
    export ANDROID_HOME="$sdk"
  fi
  echo "NDK $ANDROID_NDK_HOME"
}

ensure_rust() {
  command -v rustup >/dev/null || { echo "rustup is required" >&2; exit 1; }
  rustup toolchain install 1.99.1 --profile minimal
  rustup target add aarch64-linux-android --toolchain 1.99.1
  if ! cargo ndk --version >/dev/null 2>&1; then
    cargo +1.99.1 install cargo-ndk --version "$CARGO_NDK_VERSION" --locked
  fi
}

fetch_relate
stage_java

if [ "${SKIP_NATIVE:-0}" = "1" ]; then
  echo "SKIP_NATIVE=1, not building librelate_ffi.so"
  exit 0
fi

ensure_ndk
ensure_rust

lib="$(bash "$RELATE_SRC/scripts/build-android.sh" aarch64-linux-android)"
[ -f "$lib" ] || { echo "missing $lib" >&2; exit 1; }
python3 "$RELATE_SRC/scripts/check_elf_alignment.py" "$lib"

dest="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$dest"
cp "$lib" "$dest/librelate_ffi.so"
python3 "$RELATE_SRC/scripts/check_elf_alignment.py" "$dest/librelate_ffi.so"
echo "$dest/librelate_ffi.so"
