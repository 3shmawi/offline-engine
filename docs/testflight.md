# TestFlight for the iOS spike app

The workflow `.github/workflows/testflight.yml` builds `spikes/ios-spike`, signs it and uploads it to TestFlight. There is no Mac on your side and no certificates to export: signing is **Xcode cloud-managed signing driven by your App Store Connect API key**.

Run it from **Actions → "TestFlight (iOS spike)" → Run workflow**. A build reaches the TestFlight app about 10–30 minutes after the run finishes, once Apple has processed it.

## One-time setup (≈15 minutes)

The test apps' ID on both platforms is **`com.mohager.oespike`** (the Android `applicationId` and the iOS bundle ID).

### 1–2. Secrets and variables: run the script (recommended)

On your Mac, the script uploads everything from the same `~/.app-secrets/shared.env` your flutter-project-kit apps use: `APPLE_TEAM_ID`, `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8_PATH`.

```bash
gh repo clone 3shmawi/offline-engine && cd offline-engine
```

```bash
tool/setup_test_distribution.sh --ios --dry-run
```

```bash
tool/setup_test_distribution.sh --ios
```

Leave out `--ios` to set up [Play internal testing](play-internal.md) at the same time.

- `--dry-run` checks every value and uploads nothing.
- The real run sets 3 **secrets** (`ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8_BASE64`) and 2 **variables** (`APPLE_TEAM_ID`, `SPIKE_APP_ID = com.mohager.oespike`, shared with Android).
- It never prints secret values. It needs `gh auth login`.
- To use another bundle ID, put `SPIKE_APP_ID=...` in `~/.app-secrets/apps/offline-engine/app.env`.

**Key role:** cloud-managed signing has to create a distribution certificate, which needs an App Store Connect API key with the **Admin** role. If your existing key is "App Manager", create an Admin key, point `ASC_KEY_*` at it, and run the script again.

<details>
<summary>Without the script: set them by hand</summary>

In GitHub, go to **3shmawi/offline-engine → Settings → Secrets and variables → Actions**.

| Kind | Name | Value |
|---|---|---|
| Secret | `ASC_KEY_ID` | the key's ID, 10 characters |
| Secret | `ASC_ISSUER_ID` | the issuer ID (App Store Connect → Users and Access → Integrations) |
| Secret | `ASC_KEY_P8_BASE64` | `base64 -i AuthKey_XXXXXXXXXX.p8 \| pbcopy`, then paste |
| Variable | `APPLE_TEAM_ID` | your 10-character Team ID |
| Variable | `SPIKE_APP_ID` | `com.mohager.oespike` |

</details>

### 3. Register the bundle ID with the Hotspot capability

1. Go to **developer.apple.com → Certificates, IDs & Profiles → Identifiers → +**.
2. Choose **App IDs → App**, then **Explicit**, and enter **`com.mohager.oespike`**.
3. Under **Capabilities**, tick **Hotspot**. The app needs it to join the Android phone's hotspot in the Wi-Fi quick test.
4. Continue → Register.

### 4. Create the app record

1. Go to **App Store Connect → Apps → + → New App**.
2. Fill it in:
   - **Platform:** iOS.
   - **Name:** must be unique on the whole App Store, so try something like "OE Spike <yourcompany>". Nobody outside TestFlight sees it.
   - **Primary language:** any.
   - **Bundle ID:** `com.mohager.oespike` (from step 3).
   - **SKU:** anything, e.g. `oespike`.
3. You don't need to fill in anything else. Internal TestFlight builds need no review and no store listing.

### 5. Add yourself as an internal tester

1. In the app, open the **TestFlight** tab → **Internal Testing → +** and create a group (e.g. "Spike").
2. Add yourself and anyone else testing. Internal testers must be users of your App Store Connect team.

## Each time

1. **Actions → "TestFlight (iOS spike)" → Run workflow** (branch `main`). The script prints a one-line `gh` command that does the same and follows the run.
2. When the run is green and Apple has processed the build (≈10–30 min), install it on the iPhone through the **TestFlight** app.
3. Open **OE Spike**, allow Bluetooth, Local Network and Microphone, and run the quick test (`docs/testing.md`).

Every run gets a new build number (the run number), so you can re-run it as often as you like.

## Troubleshooting

| Error in the run | Fix |
|---|---|
| `Missing: ASC_KEY_ID …` | Run `tool/setup_test_distribution.sh --ios`, or check the names (steps 1–2) |
| "Cloud signing permission error" / cannot create a distribution certificate | The key needs the **Admin** role (step 1). The Account Holder may also need to accept new agreements in App Store Connect |
| "No suitable application records were found" | Step 4: the app record doesn't exist, or its bundle ID differs from `SPIKE_APP_ID` |
| Provisioning error mentioning Hotspot | Step 3: enable the Hotspot capability on the App ID |
| Build uploaded but not in TestFlight | Wait for Apple's processing email; check the TestFlight tab for "Missing compliance" (shouldn't happen: the app declares `ITSAppUsesNonExemptEncryption = false`) |

## Security notes

- The `.p8` key reaches the runner only through `env:`. It is written with `umask 077` to the runner's temp folder and deleted in an `always()` step. GitHub masks secret values in logs.
- The workflow only runs by hand (`workflow_dispatch`), with read-only repository permissions, and its actions are pinned to commit SHAs. `zizmor 1.31.1` reports no findings.
- **Export compliance:** the spike app declares no non-exempt encryption. That's true today: probe packets are unencrypted and only OS crypto is used. **Revisit this before any app ships the engine's ChaCha20-Poly1305** (assessment, Deliverable 3, conflict 2).
