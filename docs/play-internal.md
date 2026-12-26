# Google Play internal testing for the Android spike app

The Android counterpart of [TestFlight](testflight.md).

The workflow `.github/workflows/play-internal.yml` builds `spikes/android-spike` as a signed AAB and uploads it to the **internal testing** track of Google Play. Testers install it from the Play Store through an opt-in link and get updates automatically. Internal testing needs no Google review.

Run it from **Actions → "Play internal testing (Android spike)" → Run workflow**.

It follows your flutter-project-kit conventions: the same secret names, the same per-app upload keystore layout, and the same pinned `upload-google-play` action.

## One-time setup (≈20 minutes)

App ID: **`com.mohager.oespike`**, the same as the iOS app.

### 1. Secrets: run the script

On your Mac, from your clone of the repo (`gh auth login` done):

```bash
tool/setup_test_distribution.sh --android --dry-run
```

```bash
tool/setup_test_distribution.sh --android
```

Leave out `--android` to set up TestFlight at the same time. What the script does:

- **Upload keystore:** creates it **once** at `~/.app-secrets/apps/offline-engine/upload.jks`, alias `offline-engine-upload`, with random passwords saved in `~/.app-secrets/apps/offline-engine/app.env`. It uses `KEYSTORE_DNAME` from `shared.env` if you have it. **Back up that folder: Google needs the same upload key for every update.**
- **Play key:** reads `PLAY_SERVICE_ACCOUNT_JSON_PATH` from `~/.app-secrets/shared.env`, the same service account your Kit apps use.
- **Uploads** the secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEY_ALIAS`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_PASSWORD`, `PLAY_SERVICE_ACCOUNT_JSON`, and the variable `SPIKE_APP_ID`.

### 2. Create the app in Play Console

**Play Console → Create app**:
- **Name:** e.g. "OE Spike". Nobody outside internal testing sees it.
- **App or game:** App.
- **Free or paid:** Free.
- Accept the declarations.

### 3. Give your service account access to it

**Play Console → Users and permissions**: find the service account's email (the `client_email` in your JSON key).
- If it already has access to **all apps**, there's nothing to do.
- Otherwise, add this app with at least **Release to testing tracks** and **View app information**.

### 4. First upload: once, by hand

Google requires an app's first AAB to be uploaded in Play Console, not through the API:

1. Run the workflow. It **fails at the upload step on purpose** ("Package not found") and keeps the signed AAB as the artifact **`play-aab-for-manual-upload`**.
2. Download that artifact and unzip it.
3. **Play Console → the app → Test and release → Testing → Internal testing → Create new release.** Upload `app-release.aab`, accept **Play App Signing** if asked (Google keeps the app signing key, your keystore is the upload key), then save and **roll out**.

### 5. Add testers

1. **Internal testing → Testers:** create an email list with the Google accounts of everyone testing (yours first). Save.
2. Copy the **opt-in link** shown there.
3. On each Android phone, open the link while signed in with that Google account, accept, then install **OE Spike** from the Play Store.

## Each time

1. **Actions → "Play internal testing (Android spike)" → Run workflow** (branch `main`), or `gh workflow run play-internal.yml`.
2. New builds arrive as a **draft** release. Open **Play Console → Internal testing** and roll it out; testers get the update within minutes.
3. **Optional, after the first release:** to skip the manual roll-out, set the repository variable `PLAY_RELEASE_STATUS` to `completed`:
   ```bash
   gh variable set PLAY_RELEASE_STATUS --body completed
   ```

Every run gets a higher version code (the run number), so you can re-run as often as you like.

## Troubleshooting

| Error in the run | Fix |
|---|---|
| `Missing: KEYSTORE_BASE64 …` / `PLAY_SERVICE_ACCOUNT_JSON` | Run `tool/setup_test_distribution.sh --android` |
| "Package not found: com.mohager.oespike" | Expected on the very first run: do step 4. Later, it means the app ID differs from the Play app |
| "The caller does not have permission" | Step 3: give the service account access to this app |
| "Only releases with status draft may be created on draft app" | Leave `PLAY_RELEASE_STATUS` unset (draft) until the app's first release is rolled out |
| "APK specifies a version code that has already been used" | Someone uploaded a higher version code by hand; re-run the workflow until the run number passes it |
| "Received status code 429" from `repo.maven.apache.org` | Maven Central is limiting GitHub's runners. Run the CI workflow on the same branch first, so its Android job saves the downloads, then re-run |
| "The Android App Bundle was signed with the wrong key" | Play remembers the first upload key. Use the keystore from that first upload (check your `~/.app-secrets/apps/offline-engine/` backup) |

## Security notes

- Secrets reach the runner only through `env:`. The keystore is written with `umask 077` to the runner's temp folder and deleted in an `always()` step.
- Each line of the private key inside the Play JSON is masked explicitly (`::add-mask::`), because GitHub only masks a secret's exact full text.
- The workflow only runs by hand (`workflow_dispatch`), with read-only repository permissions, and its actions are pinned to commit SHAs. `zizmor 1.31.1` reports no findings.
- Without these secrets, release builds stay debug-signed, so the sideload APK from regular CI keeps working.
