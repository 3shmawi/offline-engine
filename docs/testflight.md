# TestFlight for the iOS spike app

The workflow `.github/workflows/testflight.yml` builds `spikes/ios-spike`, signs it and uploads it to TestFlight. There is no Mac on your side and no certificates to export: signing is **Xcode cloud-managed signing driven by your App Store Connect API key**.

Run it from **Actions → "TestFlight (iOS spike)" → Run workflow**. A build reaches the TestFlight app about 10–30 minutes after the run finishes, once Apple has processed it.

## One-time setup (≈15 minutes)

### 1. App Store Connect API key → 3 repository secrets

Use the **same key as your Flutter Kit apps**; the secret names are identical.

In GitHub, go to **3shmawi/offline-engine → Settings → Secrets and variables → Actions → Secrets → New repository secret**:

| Secret | Value |
|---|---|
| `ASC_KEY_ID` | the key's ID, 10 characters |
| `ASC_ISSUER_ID` | the issuer ID (a UUID, shown above the keys list in App Store Connect → Users and Access → Integrations) |
| `ASC_KEY_P8_BASE64` | the `.p8` file, base64-encoded. On a Mac: `base64 -i AuthKey_XXXXXXXXXX.p8 \| pbcopy`, then paste |

If you have the GitHub CLI, you can set them from the terminal instead of the web page:

```bash
gh secret set ASC_KEY_ID -R 3shmawi/offline-engine
```

```bash
gh secret set ASC_ISSUER_ID -R 3shmawi/offline-engine
```

```bash
base64 -i AuthKey_XXXXXXXXXX.p8 | gh secret set ASC_KEY_P8_BASE64 -R 3shmawi/offline-engine
```

**Key role:** cloud-managed signing has to create a distribution certificate, which needs a key with the **Admin** role. If your existing key is "App Manager", create an Admin key for this, or see Troubleshooting below.

### 2. Two repository variables

On the same page, **Variables** tab → **New repository variable**:

| Variable | Value |
|---|---|
| `APPLE_TEAM_ID` | your 10-character Team ID (developer.apple.com → Membership details) |
| `IOS_SPIKE_BUNDLE_ID` | a bundle ID of your choice for the test app, e.g. `com.<yourcompany>.oespike` |

### 3. Register the bundle ID with the Hotspot capability

1. Go to **developer.apple.com → Certificates, IDs & Profiles → Identifiers → +**.
2. Choose **App IDs → App**, then **Explicit**, and enter the same bundle ID as `IOS_SPIKE_BUNDLE_ID`.
3. Under **Capabilities**, tick **Hotspot**. The app needs it to join the Android phone's hotspot in the Wi-Fi quick test.
4. Continue → Register.

### 4. Create the app record

1. Go to **App Store Connect → Apps → + → New App**.
2. Fill it in:
   - **Platform:** iOS.
   - **Name:** must be unique on the whole App Store, so try something like "OE Spike <yourcompany>". Nobody outside TestFlight sees it.
   - **Primary language:** any.
   - **Bundle ID:** the one from step 3.
   - **SKU:** anything, e.g. `oespike`.
3. You don't need to fill in anything else. Internal TestFlight builds need no review and no store listing.

### 5. Add yourself as an internal tester

1. In the app, open the **TestFlight** tab → **Internal Testing → +** and create a group (e.g. "Spike").
2. Add yourself and anyone else testing. Internal testers must be users of your App Store Connect team.

## Each time

1. **Actions → "TestFlight (iOS spike)" → Run workflow** (branch `main`).
2. When the run is green and Apple has processed the build (≈10–30 min), install it on the iPhone through the **TestFlight** app.
3. Open **OE Spike**, allow Bluetooth, Local Network and Microphone, and run the quick test (`docs/testing.md`).

Every run gets a new build number (the run number), so you can re-run it as often as you like.

## Troubleshooting

| Error in the run | Fix |
|---|---|
| `Missing: ASC_KEY_ID …` | Step 1 or 2 isn't done, or a name is misspelled |
| "Cloud signing permission error" / cannot create a distribution certificate | The key needs the **Admin** role (step 1). The Account Holder may also need to accept new agreements in App Store Connect |
| "No suitable application records were found" | Step 4: the app record doesn't exist, or its bundle ID differs from `IOS_SPIKE_BUNDLE_ID` |
| Provisioning error mentioning Hotspot | Step 3: enable the Hotspot capability on the App ID |
| Build uploaded but not in TestFlight | Wait for Apple's processing email; check the TestFlight tab for "Missing compliance" (shouldn't happen: the app declares `ITSAppUsesNonExemptEncryption = false`) |

## Security notes

- The `.p8` key reaches the runner only through `env:`. It is written with `umask 077` to the runner's temp folder and deleted in an `always()` step. GitHub masks secret values in logs.
- The workflow only runs by hand (`workflow_dispatch`), with read-only repository permissions, and its actions are pinned to commit SHAs. `zizmor 1.31.1` reports no findings.
- **Export compliance:** the spike app declares no non-exempt encryption. That's true today: probe packets are unencrypted and only OS crypto is used. **Revisit this before any app ships the engine's ChaCha20-Poly1305** (assessment, Deliverable 3, conflict 2).
