# Flutter Kit reuse

**Kit:** [3shmawi/flutter-project-kit](https://github.com/3shmawi/flutter-project-kit). Audited at commit `d78e6ac` (2026-11-24). Re-check its `CHANGELOG.md` when the Kit moves on.

The full audit is in [assessment.md → Deliverable 3](assessment.md#deliverable-3--flutter-kit-audit).

## The decision in one paragraph

The Kit generates **apps**. It is not a library.
- **This repository (the engine) is not generated with the Kit and does not depend on it.**
- The **Cycling Intercom app** is generated with the Kit, in its own repository, at Stage 5.

## What this repo takes from the Kit (when the relevant stage starts)

| Item | When |
|---|---|
| `very_good_analysis` config with strict casts, plus `public_member_api_docs: true` | Stage 4 (Flutter packages) |
| Git hooks (format + analyze, conventional commits) and the PR-title check | When the first code lands |
| CI `checks` job pattern (format, analyze, tests, coverage gate at 80 %) | Stage 2 (Dart) / Stage 4 |
| CI `security` job (gitleaks, OSV, zizmor; actions pinned to SHAs) | When the first workflow lands |
| `.fvmrc` Flutter pin, `setup-flutter` action pattern, Dependabot | Stage 4 |
| EGM design-review settings (`.claude/settings.json`) | Before the Stage 2 wire spec |

Copy only small generic config, or write it fresh. The Kit's licence forbids republishing it.

## What this repo does not take

The store release workflows, flavors, backend, analytics, monitoring vendors (Sentry/Clarity), website and store-listing tooling. The engine emits `diagnostics` events instead, and the app forwards them to its own monitoring.

## Intercom app: changes needed after generation

See [assessment.md → Conflicts and required changes](assessment.md#conflicts-and-required-changes-found-in-the-code):
- replace `OfflineBanner`
- review export compliance
- merge `UIBackgroundModes`
- add the Android permissions and foreground service
- update the privacy manifest, Data Safety and App Review notes
- use a fake engine in CI integration tests
