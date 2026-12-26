# TestFlight for the iOS spike app

The workflow `.github/workflows/testflight.yml` builds `spikes/ios-spike`, signs it and uploads it to TestFlight. There is no Mac on your side. Signing works **like your flutter-project-kit apps**:
1. Your **Apple Distribution certificate** (`.p12`) goes into a temporary keychain on the runner.
2. `tool/ci/asc_profile.py` uses your App Store Connect API key to:
   - check that the App ID `com.mohager.oespike` exists with the Hotspot capability (and register it or enable the capability if it can)
   - find your certificate
   - create a fresh **App Store provisioning profile**
3. The build is signed **manually** with that certificate and profile.

Xcode's automatic "cloud signing" is not used. It needs an Admin API key, which is why the first runs failed with "Cloud signing permission error".

Run it from **Actions → "TestFlight (iOS spike)" → Run workflow**. A build reaches the TestFlight app about 10–30 minutes after the run finishes, once Apple has processed it.

## One-time setup (≈15 minutes)

The test apps' ID on both platforms is **`com.mohager.oespike`** (the Android `applicationId` and the iOS bundle ID).

### 1–2. Secrets and variables: run the script (recommended)

On your Mac, the script uploads everything from the same `~/.app-secrets/shared.env` your flutter-project-kit apps use: `APPLE_TEAM_ID`, `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8_PATH`, `IOS_CERTIFICATE_P12_PATH`, `IOS_CERTIFICATE_PASSWORD`.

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
- The real run sets 5 **secrets** (`ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8_BASE64`, `IOS_CERTIFICATE_P12_BASE64`, `IOS_CERTIFICATE_PASSWORD`) and 2 **variables** (`APPLE_TEAM_ID`, `SPIKE_APP_ID = com.mohager.oespike`, shared with Android).
- It never prints secret values. It needs `gh auth login`.
- To use another bundle ID, put `SPIKE_APP_ID=...` in `~/.app-secrets/apps/offline-engine/app.env`.

**Certificate:** the script checks that the `.p12` is an **Apple Distribution** certificate and opens with your password. Without a certificate, Xcode would have to create one in the cloud, which needs an Admin API key. That was the first run's "Cloud signing permission error".

<details>
<summary>Without the script: set them by hand</summary>

In GitHub, go to **3shmawi/offline-engine → Settings → Secrets and variables → Actions**.

| Kind | Name | Value |
|---|---|---|
| Secret | `ASC_KEY_ID` | the key's ID, 10 characters |
| Secret | `ASC_ISSUER_ID` | the issuer ID (App Store Connect → Users and Access → Integrations) |
| Secret | `ASC_KEY_P8_BASE64` | `base64 -i AuthKey_XXXXXXXXXX.p8 \| pbcopy`, then paste |
| Secret | `IOS_CERTIFICATE_P12_BASE64` | `base64 -i ios_distribution.p12 \| pbcopy`, then paste |
| Secret | `IOS_CERTIFICATE_PASSWORD` | the `.p12` password |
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
| "Cloud signing permission error" | The certificate secrets are missing, so Xcode tried cloud signing. Run `tool/setup_test_distribution.sh --ios` with `IOS_CERTIFICATE_P12_PATH` set |
| "holds no Apple Distribution identity" | The `.p12` is a development certificate, or it was exported without its private key. Export the **Apple Distribution** certificate *with* its key from Keychain Access |
| "No profiles for 'com.mohager.oespike' were found" | Fixed by the profile step: the build now uses an API-created profile. If you see it again, read the "Create the App Store profile" step's output |
| "The bundle version must be higher than the previously uploaded version" | The app was built with a fixed build number. `CFBundleVersion` in `spikes/ios-spike/project.yml` must be `$(CURRENT_PROJECT_VERSION)` |
| App Store Connect: "bundle ID … is not registered" / "Hotspot capability is off" | The key may not change identifiers. Do step 3 by hand, then rerun |
| App Store Connect: "certificate is not among this team's distribution certificates" | The `.p12` is revoked or from another team. Export the current Apple Distribution certificate, then run `tool/setup_test_distribution.sh --ios` again |
| "No suitable application records were found" | Step 4: the app record doesn't exist, or its bundle ID differs from `SPIKE_APP_ID` |
| Provisioning error mentioning Hotspot | Step 3: enable the Hotspot capability on the App ID |
| Build uploaded but not in TestFlight | Wait for Apple's processing email; check the TestFlight tab for "Missing compliance" (shouldn't happen: the app declares `ITSAppUsesNonExemptEncryption = false`) |

## Security notes

- The `.p8` key and the `.p12` reach the runner only through `env:`. They are written with `umask 077` to the runner's temp folder. The `.p12` goes into a temporary keychain with a random, masked password, and is deleted right after import. The key and the keychain are deleted in an `always()` step. GitHub masks secret values in logs.
- The workflow only runs by hand (`workflow_dispatch`), with read-only repository permissions, and its actions are pinned to commit SHAs. `zizmor 1.31.1` reports no findings.
- **Export compliance:** the spike app declares no non-exempt encryption. That's true today: probe packets are unencrypted and only OS crypto is used. **Revisit this before any app ships the engine's ChaCha20-Poly1305** (assessment, Deliverable 3, conflict 2).
