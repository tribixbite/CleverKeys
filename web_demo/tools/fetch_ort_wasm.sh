#!/usr/bin/env bash
# Place onnxruntime-web's SIMD WebAssembly binary at web_demo/demo/vendor/ort/.
#
# Why this exists: F-Droid's source scanner rejects any `.wasm` file by name
# (fdroidserver 56d5f360, 2024-11-20), so the 10.6 MB binary is not tracked in
# git (see .gitignore). The deploy workflow (.github/workflows/deploy-web-demo.yml)
# and local demo use (web_demo/serve.py) run this script instead. It is the same
# pattern as demo/models/ctc_vocab.bin, which is committed as base64 and decoded
# at deploy time.
#
# The binary comes from the onnxruntime-web npm package at the exact version the
# committed demo/vendor/ort/ort.wasm.min.js was taken from. Both files are pinned
# by sha256, so a different version, a corrupted download or a tampered registry
# response fails the script (exit 1) instead of shipping a mismatched runtime.
#
# Sources, in order:
#   1. the file already in place, if its hash matches (no-op);
#   2. web_demo/tests/node_modules/onnxruntime-web (package.json pins 1.18.0);
#   3. the npm registry tarball.
#
# Usage: bash web_demo/tools/fetch_ort_wasm.sh
set -euo pipefail

# Pinned runtime. Bump all three together, and replace ort.wasm.min.js with the
# new package's dist/ort.wasm.min.js in the same commit.
readonly ORT_VERSION="1.18.0"
readonly WASM_SHA256="f533b5f21790563d7556c611c3835ac65848ee326da2689aac54ed7d9cc8c6a4"
readonly JS_SHA256="90533a3fd7006df7f897c0d63c468996da5c8e430e39964d92ebe586c4996614"

readonly WEB_DEMO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
readonly VENDOR_DIR="${WEB_DEMO}/demo/vendor/ort"
readonly WASM_DEST="${VENDOR_DIR}/ort-wasm-simd.wasm"
readonly JS_FILE="${VENDOR_DIR}/ort.wasm.min.js"
readonly NODE_PKG="${WEB_DEMO}/tests/node_modules/onnxruntime-web"
readonly TARBALL_URL="https://registry.npmjs.org/onnxruntime-web/-/onnxruntime-web-${ORT_VERSION}.tgz"

# Prints the sha256 of $1 (sha256sum on Linux/Termux, shasum on macOS).
sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

# Returns 0 when file $1 exists and hashes to $2.
hash_matches() {
    [[ -f "$1" ]] && [[ "$(sha256_of "$1")" == "$2" ]]
}

# The JS loader is committed; check it is the pinned version so the wasm placed
# below always pairs with it.
if ! hash_matches "${JS_FILE}" "${JS_SHA256}"; then
    echo "error: ${JS_FILE} is not onnxruntime-web ${ORT_VERSION}'s ort.wasm.min.js" >&2
    echo "       (expected sha256 ${JS_SHA256})" >&2
    exit 1
fi

if hash_matches "${WASM_DEST}" "${WASM_SHA256}"; then
    echo "ort-wasm-simd.wasm already in place (onnxruntime-web ${ORT_VERSION}, sha256 verified)"
    exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

candidate=""
if [[ -f "${NODE_PKG}/dist/ort-wasm-simd.wasm" ]] \
    && awk -v v="\"${ORT_VERSION}\"" '/"version"/ { found = index($0, v) > 0; exit } END { exit !found }' \
        "${NODE_PKG}/package.json"; then
    candidate="${NODE_PKG}/dist/ort-wasm-simd.wasm"
    echo "using ${candidate}"
else
    echo "downloading ${TARBALL_URL}"
    curl -fsSL --retry 3 -o "${work}/ort.tgz" "${TARBALL_URL}"
    tar -xzf "${work}/ort.tgz" -C "${work}" package/dist/ort-wasm-simd.wasm package/dist/ort.wasm.min.js
    # The tarball's JS must equal the committed one, or the version pin is wrong.
    if ! hash_matches "${work}/package/dist/ort.wasm.min.js" "${JS_SHA256}"; then
        echo "error: the ${ORT_VERSION} tarball's ort.wasm.min.js does not match the committed copy" >&2
        exit 1
    fi
    candidate="${work}/package/dist/ort-wasm-simd.wasm"
fi

actual="$(sha256_of "${candidate}")"
if [[ "${actual}" != "${WASM_SHA256}" ]]; then
    echo "error: ort-wasm-simd.wasm sha256 mismatch" >&2
    echo "       expected ${WASM_SHA256}" >&2
    echo "       got      ${actual}" >&2
    exit 1
fi

# Copy then rename, so a reader never sees a half-written file.
mkdir -p "${VENDOR_DIR}"
cp "${candidate}" "${WASM_DEST}.tmp"
mv "${WASM_DEST}.tmp" "${WASM_DEST}"
echo "placed ${WASM_DEST} (onnxruntime-web ${ORT_VERSION}, sha256 verified)"
