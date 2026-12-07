#!/usr/bin/env bash
# Uploads what the TestFlight workflow (.github/workflows/testflight.yml) needs to this
# GitHub repo, from the same ~/.app-secrets/shared.env your flutter-project-kit apps use:
#
#   secrets:   ASC_KEY_ID, ASC_ISSUER_ID, ASC_KEY_P8_BASE64 (from ASC_KEY_P8_PATH)
#   variables: APPLE_TEAM_ID, IOS_SPIKE_BUNDLE_ID
#
# Usage (on your Mac, from the repo root, with `gh auth login` done):
#   tool/setup_testflight.sh            # upload
#   tool/setup_testflight.sh --dry-run  # check everything, upload nothing
#
# The bundle ID defaults to com.mohager.oespike (also the Android app's ID); to use another,
# set IOS_SPIKE_BUNDLE_ID in ~/.app-secrets/apps/offline-engine/app.env.
# Secret values are never printed. Full guide: docs/testflight.md.
set -euo pipefail

DRY_RUN=0
[ "${1:-}" = "--dry-run" ] && DRY_RUN=1

DIR="${APP_SECRETS_DIR:-$HOME/.app-secrets}"
SHARED="$DIR/shared.env"
APP_DIR="$DIR/apps/offline-engine"
APP_ENV="$APP_DIR/app.env"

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
set -a
# shellcheck source=/dev/null
. "$SHARED"
if [ -f "$APP_ENV" ]; then
    # shellcheck source=/dev/null
    . "$APP_ENV"
fi
set +a

# --- values --------------------------------------------------------------------
step "Checking values from $SHARED"
P8="${ASC_KEY_P8_PATH:-}"
P8="${P8/#\~/$HOME}"
ok=1
check() { # check <name> <value> <regex> <problem>
    if [[ "$2" =~ $3 ]]; then green "✓ $1"; else red "✗ $1 $4"; ok=0; fi
}
check APPLE_TEAM_ID "${APPLE_TEAM_ID:-}" '^[A-Z0-9]{10}$' "missing or not 10 characters"
check ASC_KEY_ID "${ASC_KEY_ID:-}" '^[A-Z0-9]{10}$' "missing or not 10 characters"
check ASC_ISSUER_ID "${ASC_ISSUER_ID:-}" '^[0-9a-fA-F-]{36}$' "missing or not a UUID"
if [ -f "$P8" ] && grep -q "BEGIN PRIVATE KEY" "$P8"; then
    green "✓ ASC_KEY_P8_PATH → $P8"
else
    red "✗ ASC_KEY_P8_PATH must point to your AuthKey_XXXXXXXXXX.p8 (now: '${ASC_KEY_P8_PATH:-}')"; ok=0
fi
[ "$ok" = 1 ] || die "Fix the values above in $SHARED and run again."

# The spike apps' ID on both platforms (Android applicationId, iOS bundle ID). Override in app.env.
IOS_SPIKE_BUNDLE_ID="${IOS_SPIKE_BUNDLE_ID:-com.mohager.oespike}"
[[ "$IOS_SPIKE_BUNDLE_ID" =~ ^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$ ]] || die "'$IOS_SPIKE_BUNDLE_ID' is not a valid bundle ID."
green "✓ IOS_SPIKE_BUNDLE_ID = $IOS_SPIKE_BUNDLE_ID"

if [ "$DRY_RUN" = 1 ]; then
    step "Dry run: would set in $REPO"
    echo "  secrets:   ASC_KEY_ID ASC_ISSUER_ID ASC_KEY_P8_BASE64"
    echo "  variables: APPLE_TEAM_ID IOS_SPIKE_BUNDLE_ID"
    exit 0
fi

# Remember the bundle ID for next time (only that line is replaced).
mkdir -p "$APP_DIR"
touch "$APP_ENV"
(
    umask 077
    grep -v '^IOS_SPIKE_BUNDLE_ID=' "$APP_ENV" > "$APP_ENV.tmp" || true
    echo "IOS_SPIKE_BUNDLE_ID=$IOS_SPIKE_BUNDLE_ID" >> "$APP_ENV.tmp"
)
mv "$APP_ENV.tmp" "$APP_ENV"
chmod 600 "$APP_ENV"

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
set_var() { gh variable set "$1" --body "$2" --repo "$REPO" >/dev/null; }

step "Uploading to $REPO"
retry ASC_KEY_ID set_secret ASC_KEY_ID "$ASC_KEY_ID"
retry ASC_ISSUER_ID set_secret ASC_ISSUER_ID "$ASC_ISSUER_ID"
retry ASC_KEY_P8_BASE64 set_secret ASC_KEY_P8_BASE64 "$(base64 < "$P8" | tr -d '\n')"
retry APPLE_TEAM_ID set_var APPLE_TEAM_ID "$APPLE_TEAM_ID"
retry IOS_SPIKE_BUNDLE_ID set_var IOS_SPIKE_BUNDLE_ID "$IOS_SPIKE_BUNDLE_ID"

step "Done. Still to do once, in Apple's web pages (docs/testflight.md):"
echo "  3. developer.apple.com → Identifiers → + → App ID '$IOS_SPIKE_BUNDLE_ID' with the Hotspot capability"
echo "  4. App Store Connect → Apps → + New App with that bundle ID"
echo "  5. App Store Connect → the app → TestFlight → Internal Testing → add yourself"
echo
echo "Then build and upload:"
echo "  gh workflow run testflight.yml --repo $REPO && sleep 5 && gh run watch --repo $REPO \$(gh run list --workflow testflight.yml --repo $REPO --limit 1 --json databaseId -q '.[0].databaseId')"
