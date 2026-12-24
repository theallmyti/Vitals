# OVERNIGHT: started Fri 25 Dec 2026, 01:23 IST

Work one task at a time: build → test → fix → verify (backend tests + emulator) → local commit → journal.
Each task gets its own branch off `main` (`night/<task>`), pushed with a PR, **not merged**.

## Allowed without asking
- Local commits, pushing branches, opening PRs (no merge, no tag, no release)
- Local Convex backend + emulator for testing (no prod deploys, no prod data changes)
- Choosing between two designs (written in Decisions)

## Waits for the morning
Merging, prod `convex deploy`, releases/tags, anything on prod data, accounts, passwords.

## Test setup
- Local Convex backend on the laptop (`npx convex dev --local`), port 3210.
- Debug APK built with `-PconvexUrl=http://127.0.0.1:3210` (+ `adb reverse tcp:3210 tcp:3210`). Release builds keep prod.
- Emulator `Pixel_API_35`. Test account: created by the owner before leaving.

## Tasks (in order)
| # | Task | Status | Verified how |
|---|------|--------|--------------|
| 0 | Test setup: configurable Convex URL for debug, local backend, emulator, test account | done | Local backend answers; debug APK signs in as owner@vitals.test on emulator-5556 (Home: "Hello, Test owner!") |
| 1 | Lock down `testPushToAll` (internal / signed-in only) | todo | |
| 2 | Fix broken CI (backend tsc errors, Linux agent rustup step) | todo | |
| 3 | Offline alerts: device silent ~3 min → `online=false` + offline alert + push | todo | |
| 4 | Widget freshness: refresh `latest` from per-minute summaries when no one is watching | todo | |
| 5 | Log export: per device, readings (7 days) + alert history → CSV / Excel (.xlsx) / JSON, saved on the phone | todo | |
| 6 | Device sharing: owner invites another account (email/share code); viewer sees live data + gets alerts at owner's limits; only owner changes settings | todo | |

## Per-task checklist
- [ ] Code + unit tests (`convex: npx tsc --noEmit -p . && npx vitest run`; `android: gradlew testDebugUnitTest assembleDebug`; `agent: cargo test`)
- [ ] Emulator: open every screen touched, press every button touched, screenshot
- [ ] Backend: call the new functions on the local deployment
- [ ] Local commit, push branch, PR (no merge)
- [ ] Journal entry

## Decisions
(what · why · how to undo)
- 01:30 Test accounts made directly on the local backend (`users:create` with a scrypt hash), because sign-up needs a Cloudflare bot check that fails closed without prod secrets. Two throwaway accounts (owner@ / viewer@vitals.test), passwords only in the session scratchpad. I sign them in on the emulator myself: they're local test accounts, not the owner's. Undo: delete the local deployment.
- 01:36 Debug builds read the Convex URL from `-PconvexUrl` (BuildConfig.CONVEX_URL); default and release stay prod. Undo: revert ConvexHttp.kt + build.gradle.kts.
- 01:50 Another session reported only ~1.1 GB free with two emulators up (emulator-5554 is Manga Toshokan's; never touch it). Doing code-only tasks 1–2 with my emulator (emulator-5556) closed; restart it to check screens.

## Not tested / blocked
