#!/usr/bin/env bash
# Uploads what the test-distribution workflows need to this GitHub repo, from the same
# ~/.app-secrets files your flutter-project-kit apps use:
#
#   TestFlight (.github/workflows/testflight.yml)
#     secrets:   ASC_KEY_ID, ASC_ISSUER_ID, ASC_KEY_P8_BASE64     ← shared.env (ASC_*, ASC_KEY_P8_PATH)
#                IOS_CERTIFICATE_P12_BASE64, IOS_CERTIFICATE_PASSWORD
#                                                                ← shared.env (IOS_CERTIFICATE_P12_PATH, _PASSWORD)
#     variable:  APPLE_TEAM_ID                                   ← shared.env
#   Play internal testing (.github/workflows/play-internal.yml)
#     secrets:   ANDROID_KEYSTORE_BASE64, ANDROID_KEY_ALIAS,
#                ANDROID_STORE_PASSWORD, ANDROID_KEY_PASSWORD     ← apps/offline-engine/ (created once)
#                PLAY_SERVICE_ACCOUNT_JSON                        ← shared.env (PLAY_SERVICE_ACCOUNT_JSON_PATH)
#   both
#     variable:  SPIKE_APP_ID = com.mohager.oespike (Android applicationId and iOS bundle ID)
#
# Usage (on your Mac, from the repo root, with `gh auth login` done):
#   tool/setup_test_distribution.sh              # iOS and Android
#   tool/setup_test_distribution.sh --ios        # TestFlight only
#   tool/setup_test_distribution.sh --android    # Play internal testing only
#   add --dry-run to check everything and upload nothing
#
# The Android upload keystore follows the Kit's layout: created once (keytool) at
# ~/.app-secrets/apps/offline-engine/upload.jks, alias offline-engine-upload, random passwords
# saved in apps/offline-engine/app.env. Back that folder up: Play needs the same upload key for
# every update. Secret values are never printed. Guides: docs/testflight.md, docs/play-internal.md.
set -euo pipefail

DRY_RUN=0 DO_IOS=1 DO_ANDROID=1
for arg in "$@"; do
    case "$arg" in
        --dry-run) DRY_RUN=1 ;;
        --ios) DO_ANDROID=0 ;;
        --android) DO_IOS=0 ;;
        *) echo "Unknown option: $arg"; exit 2 ;;
    esac
done

DIR="${APP_SECRETS_DIR:-$HOME/.app-secrets}"
SHARED="$DIR/shared.env"
APP_DIR="$DIR/apps/offline-engine"
APP_ENV="$APP_DIR/app.env"
KEYSTORE="$APP_DIR/upload.jks"

red() { printf '\033[31m%s\033[0m\n' "$*"; }
green() { printf '\033[32m%s\033[0m\n' "$*"; }
step() { printf '\n\033[1m%s\033[0m\n' "$*"; }
die() { red "✗ $*"; exit 1; }

# --- prerequisites -------------------------------------------------------------
command -v gh >/dev/null || die "GitHub CLI not found: brew install gh && gh auth login"
gh auth status >/dev/null 2>&1 || die "Not logged in to GitHub: gh auth login"
REPO="$(gh repo view --json nameWithOwner -q .nameWithOwner 2>/dev/null || true)"
[ -n "$REPO" ] || die "Run this from inside your clone of offline-engine."
case "$REPO" in */offline-engine) ;; *) die "This clone is $REPO, expected .../offline-engine." ;; esac
[ -f "$SHARED" ] || die "$SHARED not found. It is the file your flutter-project-kit setup created (kit.conf → setup_kit_repo.sh)."

load() {
    set -a
    # shellcheck source=/dev/null
    . "$SHARED"
    if [ -f "$APP_ENV" ]; then
        # shellcheck source=/dev/null
        . "$APP_ENV"
    fi
    set +a
}
load
expand() { printf '%s' "${1/#\~/$HOME}"; }

ok=1
check() { # check <name> <value> <regex> <problem>
    if [[ "$2" =~ $3 ]]; then green "✓ $1"; else red "✗ $1 $4"; ok=0; fi
}

# The spike apps' ID on both platforms. Override with SPIKE_APP_ID in app.env.
SPIKE_APP_ID="${SPIKE_APP_ID:-com.mohager.oespike}"
step "Checking values ($SHARED)"
check SPIKE_APP_ID "$SPIKE_APP_ID" '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$' "is not a valid app ID"

if [ "$DO_IOS" = 1 ]; then
    P8="$(expand "${ASC_KEY_P8_PATH:-}")"
    check APPLE_TEAM_ID "${APPLE_TEAM_ID:-}" '^[A-Z0-9]{10}$' "missing or not 10 characters"
    check ASC_KEY_ID "${ASC_KEY_ID:-}" '^[A-Z0-9]{10}$' "missing or not 10 characters"
    check ASC_ISSUER_ID "${ASC_ISSUER_ID:-}" '^[0-9a-fA-F-]{36}$' "missing or not a UUID"
    if [ -f "$P8" ] && grep -q "BEGIN PRIVATE KEY" "$P8"; then green "✓ ASC_KEY_P8_PATH"; else red "✗ ASC_KEY_P8_PATH must point to your AuthKey_XXXXXXXXXX.p8"; ok=0; fi
    P12="$(expand "${IOS_CERTIFICATE_P12_PATH:-}")"
    if [ ! -f "$P12" ]; then
        red "✗ IOS_CERTIFICATE_P12_PATH must point to your Apple Distribution certificate (.p12)"; ok=0
    else
        export IOS_CERTIFICATE_PASSWORD="${IOS_CERTIFICATE_PASSWORD:-}"
        subject="$( { openssl pkcs12 -in "$P12" -nokeys -clcerts -passin env:IOS_CERTIFICATE_PASSWORD 2>/dev/null \
            || openssl pkcs12 -legacy -in "$P12" -nokeys -clcerts -passin env:IOS_CERTIFICATE_PASSWORD 2>/dev/null; } \
            | openssl x509 -noout -subject 2>/dev/null || true)"
        if [[ "$subject" =~ (Apple|iPhone)\ Distribution ]]; then
            green "✓ IOS_CERTIFICATE_P12_PATH (Apple Distribution, opens with IOS_CERTIFICATE_PASSWORD)"
        elif [ -n "$subject" ]; then
            red "✗ IOS_CERTIFICATE_P12_PATH is not an Apple Distribution certificate ($subject)"; ok=0
        else
            red "✗ IOS_CERTIFICATE_P12_PATH does not open with IOS_CERTIFICATE_PASSWORD"; ok=0
        fi
    fi
fi

if [ "$DO_ANDROID" = 1 ]; then
    PLAY_JSON="$(expand "${PLAY_SERVICE_ACCOUNT_JSON_PATH:-}")"
    if [ -f "$PLAY_JSON" ] && python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(0 if d.get("type")=="service_account" and d.get("private_key") else 1)' "$PLAY_JSON" 2>/dev/null; then
        green "✓ PLAY_SERVICE_ACCOUNT_JSON_PATH"
    else
        red "✗ PLAY_SERVICE_ACCOUNT_JSON_PATH must point to your Play service-account JSON key"; ok=0
    fi
    if [ -f "$KEYSTORE" ]; then
        if [ -n "${ANDROID_KEY_ALIAS:-}" ] && [ -n "${ANDROID_STORE_PASSWORD:-}" ] && [ -n "${ANDROID_KEY_PASSWORD:-}" ]; then
            green "✓ upload keystore $KEYSTORE"
        else
            red "✗ $KEYSTORE exists but its ANDROID_* passwords are missing from $APP_ENV"; ok=0
        fi
    else
        if ! command -v keytool >/dev/null || ! command -v openssl >/dev/null; then
            red "✗ creating the upload keystore needs keytool (any JDK) and openssl"; ok=0
        fi
        echo "• upload keystore will be created: $KEYSTORE"
    fi
fi
[ "$ok" = 1 ] || die "Fix the values above and run again."

if [ "$DRY_RUN" = 1 ]; then
    step "Dry run: would set in $REPO"
    [ "$DO_IOS" = 1 ] && echo "  TestFlight:  secrets ASC_KEY_ID ASC_ISSUER_ID ASC_KEY_P8_BASE64 IOS_CERTIFICATE_P12_BASE64 IOS_CERTIFICATE_PASSWORD; variable APPLE_TEAM_ID"
    [ "$DO_ANDROID" = 1 ] && echo "  Play:        secrets ANDROID_KEYSTORE_BASE64 ANDROID_KEY_ALIAS ANDROID_STORE_PASSWORD ANDROID_KEY_PASSWORD PLAY_SERVICE_ACCOUNT_JSON"
    echo "  both:        variable SPIKE_APP_ID=$SPIKE_APP_ID"
    exit 0
fi

# --- local files -----------------------------------------------------------------
mkdir -p "$APP_DIR"
chmod 700 "$APP_DIR"
touch "$APP_ENV"
chmod 600 "$APP_ENV"
set_env_lines() { # replaces the given KEY=VALUE lines in app.env, keeps everything else
    local tmp="$APP_ENV.tmp" pattern
    pattern="^($(printf '%s\n' "$@" | cut -d= -f1 | paste -sd'|' -))="
    ( umask 077; grep -vE "$pattern" "$APP_ENV" > "$tmp" || true; printf '%s\n' "$@" >> "$tmp" )
    mv "$tmp" "$APP_ENV"
    chmod 600 "$APP_ENV"
}
set_env_lines "SPIKE_APP_ID=$SPIKE_APP_ID"

if [ "$DO_ANDROID" = 1 ] && [ ! -f "$KEYSTORE" ]; then
    step "Creating the Android upload keystore"
    alias_name="offline-engine-upload"
    pass="$(openssl rand -hex 24)"
    if ! out="$(keytool -genkeypair -storetype JKS -keyalg RSA -keysize 2048 -validity 10000 \
        -alias "$alias_name" -keystore "$KEYSTORE" -storepass "$pass" -keypass "$pass" \
        -dname "${KEYSTORE_DNAME:-CN=Android Upload}" 2>&1)"; then
        rm -f "$KEYSTORE"
        die "keytool failed (check KEYSTORE_DNAME in shared.env, e.g. \"CN=Your Name, O=Your Company, C=EG\"): ${out//$pass/***}"
    fi
    chmod 600 "$KEYSTORE"
    set_env_lines "ANDROID_KEY_ALIAS=$alias_name" "ANDROID_STORE_PASSWORD=$pass" "ANDROID_KEY_PASSWORD=$pass"
    load
    green "✓ created $KEYSTORE (alias $alias_name). Back up $APP_DIR: Play needs this key for every update."
fi

# --- upload --------------------------------------------------------------------
retry() { # retry <label> <command…>: up to 3 tries, for network blips
    local label="$1"; shift
    for i in 1 2 3; do
        if "$@"; then green "✓ $label"; return 0; fi
        [ "$i" = 3 ] || sleep 2
    done
    die "Could not set $label"
}
set_secret() { printf '%s' "$2" | gh secret set "$1" --repo "$REPO" >/dev/null; }
set_secret_file() { gh secret set "$1" --repo "$REPO" < "$2" >/dev/null; }
set_var() { gh variable set "$1" --body "$2" --repo "$REPO" >/dev/null; }

step "Uploading to $REPO"
retry SPIKE_APP_ID set_var SPIKE_APP_ID "$SPIKE_APP_ID"
if [ "$DO_IOS" = 1 ]; then
    retry ASC_KEY_ID set_secret ASC_KEY_ID "$ASC_KEY_ID"
    retry ASC_ISSUER_ID set_secret ASC_ISSUER_ID "$ASC_ISSUER_ID"
    retry ASC_KEY_P8_BASE64 set_secret ASC_KEY_P8_BASE64 "$(base64 < "$P8" | tr -d '\n')"
    retry IOS_CERTIFICATE_P12_BASE64 set_secret IOS_CERTIFICATE_P12_BASE64 "$(base64 < "$P12" | tr -d '\n')"
    retry IOS_CERTIFICATE_PASSWORD set_secret IOS_CERTIFICATE_PASSWORD "$IOS_CERTIFICATE_PASSWORD"
    retry APPLE_TEAM_ID set_var APPLE_TEAM_ID "$APPLE_TEAM_ID"
fi
if [ "$DO_ANDROID" = 1 ]; then
    retry ANDROID_KEYSTORE_BASE64 set_secret ANDROID_KEYSTORE_BASE64 "$(base64 < "$KEYSTORE" | tr -d '\n')"
    retry ANDROID_KEY_ALIAS set_secret ANDROID_KEY_ALIAS "$ANDROID_KEY_ALIAS"
    retry ANDROID_STORE_PASSWORD set_secret ANDROID_STORE_PASSWORD "$ANDROID_STORE_PASSWORD"
    retry ANDROID_KEY_PASSWORD set_secret ANDROID_KEY_PASSWORD "$ANDROID_KEY_PASSWORD"
    retry PLAY_SERVICE_ACCOUNT_JSON set_secret_file PLAY_SERVICE_ACCOUNT_JSON "$PLAY_JSON"
fi

step "Done. Still to do once, in the stores' web pages:"
if [ "$DO_IOS" = 1 ]; then
    echo "  iOS (docs/testflight.md):"
    echo "    • developer.apple.com → Identifiers → + → App ID '$SPIKE_APP_ID' with the Hotspot capability"
    echo "    • App Store Connect → Apps → + New App with that bundle ID; TestFlight → Internal Testing → add yourself"
fi
if [ "$DO_ANDROID" = 1 ]; then
    echo "  Android (docs/play-internal.md):"
    echo "    • Play Console → Create app; give your service account access to it"
    echo "    • First run fails on purpose ('Package not found'): upload its AAB artifact by hand once"
    echo "    • Testing → Internal testing → Testers: add your Google account, open the opt-in link on the phone"
fi
echo
echo "Then build and upload (each prints its run, then follows it):"
[ "$DO_IOS" = 1 ] && echo "  gh workflow run testflight.yml --repo $REPO"
[ "$DO_ANDROID" = 1 ] && echo "  gh workflow run play-internal.yml --repo $REPO"
echo "  gh run watch --repo $REPO \$(gh run list --repo $REPO --limit 1 --json databaseId -q '.[0].databaseId')"
