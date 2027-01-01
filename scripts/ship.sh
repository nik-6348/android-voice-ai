#!/usr/bin/env bash
# ==============================================================================
# Shiv (android-voice) — Personal Production Pipeline CLI
#
# Usage:
#   ./scripts/ship.sh                     # Test -> Signed R8 Release -> Verify Cert -> Archive -> ADB Install (if connected)
#   ./scripts/ship.sh local               # Same as above (skip git push / GitHub release)
#   ./scripts/ship.sh release [v1.x.y]    # Test -> Build -> Tag -> Push -> Publish GitHub Release + update-manifest.json
#   ./scripts/ship.sh init-keystore       # Mint a fresh RSA-4096 release .jks at keystore.properties' storeFile (if missing)
#   ./scripts/ship.sh setup-ci-secrets    # Sync local keystore.properties + .jks to GitHub Actions Secrets via `gh`
# ==============================================================================
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB_BIN="${ANDROID_SDK}/platform-tools/adb"
if [ ! -x "$ADB_BIN" ]; then
  ADB_BIN="$(command -v adb || true)"
fi

GREEN='\033[0;32m'
CYAN='\033[0;36m'
YELLOW='\033[1;33m'
RED='\033[0;31m'
NC='\033[0m'

info()  { printf "${CYAN}[ship]${NC} %s\n" "$*"; }
ok()    { printf "${GREEN}[ ok ]${NC} %s\n" "$*"; }
warn()  { printf "${YELLOW}[warn]${NC} %s\n" "$*"; }
die()   { printf "${RED}[fail]${NC} %s\n" "$*" >&2; exit 1; }

MODE="${1:-local}"
CUSTOM_TAG="${2:-}"

read_prop() {
  local key="$1"
  local file="$2"
  [ -f "$file" ] || return 0
  grep -E "^${key}=" "$file" | head -n 1 | cut -d'=' -f2- | tr -d '\r'
}

init_keystore() {
  [ -f "keystore.properties" ] || die "keystore.properties not found at $ROOT_DIR/keystore.properties"
  local store_file store_pass key_alias key_pass
  store_file="$(read_prop storeFile keystore.properties)"
  store_pass="$(read_prop storePassword keystore.properties)"
  key_alias="$(read_prop keyAlias keystore.properties)"
  key_pass="$(read_prop keyPassword keystore.properties)"

  [ -n "$store_file" ] || die "storeFile is empty in keystore.properties"
  if [ -f "$store_file" ]; then
    die "Keystore already exists at '$store_file' — refusing to overwrite."
  fi

  mkdir -p "$(dirname "$store_file")"
  info "Generating RSA-4096 production release keystore at: $store_file"
  keytool -genkeypair \
    -v \
    -keystore "$store_file" \
    -storetype PKCS12 \
    -alias "$key_alias" \
    -keyalg RSA \
    -keysize 4096 \
    -validity 10000 \
    -storepass "$store_pass" \
    -keypass "$key_pass" \
    -dname "CN=Nik's voice, O=nik6348, C=IN"
  chmod 600 "$store_file"
  ok "Created release keystore at $store_file"
  warn "Note: If your phone currently has an APK signed by an older key, uninstall once before installing with this new key, and run './scripts/ship.sh setup-ci-secrets' to back it up to GitHub Secrets."
}

setup_ci_secrets() {
  [ -f "keystore.properties" ] || die "keystore.properties not found at $ROOT_DIR/keystore.properties"
  local store_file store_pass key_alias key_pass
  store_file="$(read_prop storeFile keystore.properties)"
  store_pass="$(read_prop storePassword keystore.properties)"
  key_alias="$(read_prop keyAlias keystore.properties)"
  key_pass="$(read_prop keyPassword keystore.properties)"

  [ -f "$store_file" ] || die "Keystore file '$store_file' is missing on disk! Restore your backup .jks or run './scripts/ship.sh init-keystore' first."

  if ! command -v gh >/dev/null 2>&1; then
    warn "GitHub CLI ('gh') is not installed. Install with 'brew install gh' && 'gh auth login', or paste these secrets manually in GitHub > Settings > Secrets > Actions:"
    echo "  - ANDROID_KEYSTORE_BASE64  (output of: base64 -i \"$store_file\" | tr -d '\\n')"
    echo "  - ANDROID_KEYSTORE_PASSWORD"
    echo "  - ANDROID_KEY_ALIAS"
    echo "  - ANDROID_KEY_PASSWORD"
    exit 1
  fi

  info "Uploading encrypted signing secrets to GitHub Actions..."
  base64 -i "$store_file" | tr -d '\n\r ' | gh secret set ANDROID_KEYSTORE_BASE64
  printf "%s" "$store_pass" | gh secret set ANDROID_KEYSTORE_PASSWORD
  printf "%s" "$key_alias"  | gh secret set ANDROID_KEY_ALIAS
  printf "%s" "$key_pass"   | gh secret set ANDROID_KEY_PASSWORD
  ok "All 4 Android signing secrets uploaded to GitHub Actions!"
}

case "$MODE" in
  init-keystore)
    init_keystore
    exit 0
    ;;
  setup-ci-secrets)
    setup_ci_secrets
    exit 0
    ;;
  local|release)
    ;;
  *)
    die "Unknown mode '$MODE'. Supported: local | release [vX.Y.Z] | init-keystore | setup-ci-secrets"
    ;;
esac

# Check signing keystore availability upfront
CONFIGURED_KEYSTORE="${ANDROID_KEYSTORE_PATH:-$(read_prop storeFile keystore.properties)}"
HAS_SIGNING_KEY=false
if [ -n "$CONFIGURED_KEYSTORE" ] && [ -f "$CONFIGURED_KEYSTORE" ]; then
  HAS_SIGNING_KEY=true
elif [ "$MODE" = "release" ]; then
  die "Signing keystore '$CONFIGURED_KEYSTORE' is missing! Restore your backup .jks or run './scripts/ship.sh init-keystore' before publishing a release."
else
  warn "Signing keystore '$CONFIGURED_KEYSTORE' not found on disk — building R8 release in unsigned verification mode."
  warn "Restore '$CONFIGURED_KEYSTORE' (or run './scripts/ship.sh init-keystore') to produce signed installable APKs."
fi

# 1. Compute deterministic version metadata
COMMIT_COUNT="$(git rev-list --count HEAD)"
GIT_SHA="$(git rev-parse --short=8 HEAD)"

if [ -n "$CUSTOM_TAG" ]; then
  VERSION_NAME="${CUSTOM_TAG#v}"
  RELEASE_TAG="v${VERSION_NAME}"
else
  EXACT_TAG="$(git describe --tags --exact-match 2>/dev/null || true)"
  if [ -n "$EXACT_TAG" ]; then
    VERSION_NAME="${EXACT_TAG#v}"
    RELEASE_TAG="v${VERSION_NAME}"
  else
    VERSION_NAME="1.0.${COMMIT_COUNT}"
    RELEASE_TAG="v${VERSION_NAME}"
  fi
fi

VERSION_CODE="$((COMMIT_COUNT + 40))"

info "Pipeline target: Shiv ${RELEASE_TAG} (versionCode=${VERSION_CODE}, sha=${GIT_SHA}, mode=${MODE})"

if [ -n "$(git status --porcelain)" ]; then
  if [ "$MODE" = "release" ]; then
    die "Working tree has uncommitted changes. Commit or stash before running './scripts/ship.sh release'."
  else
    warn "Working tree has uncommitted modifications (local build will include them)."
  fi
fi

# 2. Run unit test suite
info "Step 1/4: Running JUnit unit test suite..."
./gradlew testDebugUnitTest -q
ok "All unit tests passed."

# 3. Build R8-minified release APK
info "Step 2/4: Building R8-obfuscated release APK..."
rm -f app/build/outputs/apk/release/app-release.apk app/build/outputs/apk/release/app-release-unsigned.apk
./gradlew assembleRelease \
  -PversionCode="${VERSION_CODE}" \
  -PversionName="${VERSION_NAME}" \
  -q

SIGNED_APK="app/build/outputs/apk/release/app-release.apk"
UNSIGNED_APK="app/build/outputs/apk/release/app-release-unsigned.apk"

if [ -f "$SIGNED_APK" ]; then
  RAW_APK="$SIGNED_APK"
  IS_SIGNED=true
elif [ "$MODE" = "local" ] && [ -f "$UNSIGNED_APK" ]; then
  RAW_APK="$UNSIGNED_APK"
  IS_SIGNED=false
else
  die "Release APK not found in app/build/outputs/apk/release/"
fi

# 4. Verify cryptographic v2/v3 APK signature
if [ "$IS_SIGNED" = true ]; then
  info "Step 3/4: Verifying release APK cryptographic signature..."
  APKSIGNER=""
  if [ -d "${ANDROID_SDK}/build-tools" ]; then
    APKSIGNER="$(find "${ANDROID_SDK}/build-tools" -name apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
  if [ -n "$APKSIGNER" ] && [ -x "$APKSIGNER" ]; then
    "$APKSIGNER" verify --print-certs "$RAW_APK" | head -n 4
    ok "APK signature verified."
  else
    warn "apksigner not found under ${ANDROID_SDK}/build-tools; skipping local cert dump."
  fi
else
  warn "Step 3/4: Skipping apksigner check (unsigned R8 verification artifact)."
fi

# 5. Archive release bundle (APK + R8 mapping.txt + update-manifest.json + SHA256SUMS.txt)
BUNDLE_DIR="dist/releases/${RELEASE_TAG}-${GIT_SHA}"
mkdir -p "$BUNDLE_DIR"
if [ "$IS_SIGNED" = true ]; then
  APK_FILENAME="Shiv-v${VERSION_NAME}-${GIT_SHA}.apk"
else
  APK_FILENAME="Shiv-v${VERSION_NAME}-${GIT_SHA}-unsigned.apk"
fi
OUT_APK="${BUNDLE_DIR}/${APK_FILENAME}"
cp "$RAW_APK" "$OUT_APK"

MAPPING_SRC="app/build/outputs/mapping/release/mapping.txt"
if [ -f "$MAPPING_SRC" ]; then
  cp "$MAPPING_SRC" "${BUNDLE_DIR}/mapping-v${VERSION_NAME}-${GIT_SHA}.txt"
fi

APK_SHA256="$(shasum -a 256 "$OUT_APK" | awk '{print $1}')"
APK_SIZE="$(stat -f%z "$OUT_APK")"
PUBLISHED_AT="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

ORIGIN_URL="$(git remote get-url origin 2>/dev/null || echo "https://github.com/nik-6348/android-voice-ai.git")"
REPO_SLUG="$(echo "$ORIGIN_URL" | sed -E 's#^(https://github\.com/|git@github\.com:)##; s#\.git$##')"
DOWNLOAD_URL="https://github.com/${REPO_SLUG}/releases/download/${RELEASE_TAG}/${APK_FILENAME}"

PREV_TAG="$(git describe --tags --abbrev=0 HEAD^ 2>/dev/null || true)"
if [ -n "$PREV_TAG" ]; then
  NOTES="$(git log "${PREV_TAG}..HEAD" --pretty=format:"• %s (%h)" -n 15)"
else
  NOTES="$(git log -n 8 --pretty=format:"• %s (%h)")"
fi

python3 - "$BUNDLE_DIR/update-manifest.json" "$VERSION_CODE" "$VERSION_NAME" "$GIT_SHA" "$DOWNLOAD_URL" "$APK_SHA256" "$APK_SIZE" "$PUBLISHED_AT" "$NOTES" "$IS_SIGNED" <<'PY'
import json, sys
out_path, vc, vn, sha, url, digest, size, pub, notes, signed = sys.argv[1:11]
manifest = {
    "versionCode": int(vc),
    "versionName": vn,
    "gitSha": sha,
    "apkUrl": url,
    "sha256": digest,
    "sizeBytes": int(size),
    "signed": signed == "true",
    "releaseNotes": notes.strip(),
    "publishedAt": pub,
}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2)
PY

(cd "$BUNDLE_DIR" && shasum -a 256 * > SHA256SUMS.txt)
ok "Archived production bundle -> ${BUNDLE_DIR}"
info "SHA-256: ${APK_SHA256} (${APK_SIZE} bytes, signed=${IS_SIGNED})"

# 6. Install to connected Android device (auto-discovering mDNS Wi-Fi ADB if needed, preserving all app data via -r)
info "Step 4/4: Checking for connected Android device..."
if [ "$IS_SIGNED" = true ] && [ -x "$ADB_BIN" ]; then
  CONNECTED_DEV="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  if [ -z "$CONNECTED_DEV" ]; then
    # Auto-discover Moto (ZA222...) or any wireless _adb._tcp / _adb-tls-connect._tcp mDNS endpoint
    MDNS_TARGET="$("$ADB_BIN" mdns services 2>/dev/null | awk '/_adb\._tcp/ && /ZA222SGKL6/ {print $3; exit}')"
    if [ -z "$MDNS_TARGET" ]; then
      MDNS_TARGET="$("$ADB_BIN" mdns services 2>/dev/null | awk '/_adb-tls-connect\._tcp/ && /ZA222SGKL6/ {print $3; exit}')"
    fi
    if [ -n "$MDNS_TARGET" ]; then
      info "Discovered phone over Wi-Fi mDNS (${MDNS_TARGET}) — connecting..."
      if command -v timeout >/dev/null 2>&1; then
        timeout 4 "$ADB_BIN" connect "$MDNS_TARGET" >/dev/null 2>&1 || true
      else
        "$ADB_BIN" connect "$MDNS_TARGET" >/dev/null 2>&1 || true
      fi
      CONNECTED_DEV="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
    fi
  fi
  if [ -n "$CONNECTED_DEV" ]; then
    info "Installing signed release over existing app on ${CONNECTED_DEV} (data preserved)..."
    "$ADB_BIN" -s "$CONNECTED_DEV" install -r -d "$OUT_APK"
    ok "Installed ${RELEASE_TAG} onto ${CONNECTED_DEV}!"
  else
    info "No ADB device currently attached — skipping direct USB/Wireless install."
  fi
elif [ "$IS_SIGNED" = false ]; then
  warn "Skipping ADB install because APK is unsigned (restore '$CONFIGURED_KEYSTORE' or run './scripts/ship.sh init-keystore')."
fi

# 7. Optional Cloud Release Tag & GitHub OTA Publish
if [ "$MODE" = "release" ]; then
  info "Publishing OTA release ${RELEASE_TAG}..."
  if ! git rev-parse "$RELEASE_TAG" >/dev/null 2>&1; then
    git tag -a "$RELEASE_TAG" -m "Shiv Release ${RELEASE_TAG} (versionCode ${VERSION_CODE})"
  fi
  git push origin HEAD
  git push origin "$RELEASE_TAG"

  if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
    info "Uploading pre-verified local release assets directly to GitHub Release ${RELEASE_TAG}..."
    gh release create "$RELEASE_TAG" \
      "$OUT_APK" \
      "${BUNDLE_DIR}/update-manifest.json" \
      "${BUNDLE_DIR}/SHA256SUMS.txt" \
      ${MAPPING_SRC:+"${BUNDLE_DIR}/mapping-v${VERSION_NAME}-${GIT_SHA}.txt"} \
      --title "Shiv ${RELEASE_TAG} (${GIT_SHA})" \
      --notes "$(printf "versionCode: %s\nsha256: %s\n\n%s" "$VERSION_CODE" "$APK_SHA256" "$NOTES")" || \
      warn "GitHub Release already exists or is being published by GitHub Actions."
    ok "OTA Release ${RELEASE_TAG} is live! Open Shiv > Settings > Check for Update."
  else
    ok "Tag ${RELEASE_TAG} pushed — GitHub Actions 'release.yml' will publish the OTA artifacts."
  fi
fi
