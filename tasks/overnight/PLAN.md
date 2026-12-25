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
- Emulator `Pixel_API_35`. Test accounts owner@ / viewer@vitals.test made by me on the local backend (see Decisions 01:30). Fake computers: `fake-agent.mjs` in the session scratchpad (pairs and sends summaries to the local backend only).

## Tasks (in order)
| # | Task | Status | Verified how |
|---|------|--------|--------------|
| 0 | Test setup: configurable Convex URL for debug, local backend, emulator, test account | done | Local backend answers; debug APK signs in as owner@vitals.test on emulator-5556 (Home: "Hello, Test owner!") |
| 1 | Lock down `testPushToAll` (internal / signed-in only) | done 3e106a5 | fcm.test (isInternal); local backend refuses the public call ("Could not find public function") |
| 2 | Fix broken CI (backend tsc errors, Linux agent rustup step) | done bcd2837 | tsc clean, vitest pass, cargo fmt/clippy clean; GitHub CI run 51661235320 green on PR #16 (all jobs) |
| 3 | Offline alerts: device silent ~3 min → `online=false` + offline alert + push | done 264e5e8 | vitest 98/98; emulator: switch off/on saved on server; fake Old-Laptop offline after ~4 min → alert in sheet + Alerts tab; Home 1 online / 1 offline; back online after a summary. Push itself not seen (no FCM key locally) |
| 4 | Widget freshness: refresh `latest` from per-minute summaries when no one is watching | done 6dabdf6 | vitest 99/99; app force-stopped, widget job forced → CPU 53°C / RAM 53% = server; widget tap opens app. Also fixed "RAM 0%" when no GB detail |
| 5 | Log export: per device, readings (7 days) + alert history → CSV / Excel (.xlsx) / JSON, saved on the phone | done b4e106a | vitest 102/102, LogExportTest 5/5; emulator with ~10k seeded minutes: 3 formats saved (10042 readings, 14 alerts), pulled + parsed on PC (openpyxl, json, csv); cancel path; NOT opened in real Excel. Also fixed prod bug: History empty for PCs on > ~5.7 of 7 days (8192 array limit) |
| 6 | Device sharing: owner invites another account (email/share code); viewer sees live data + gets alerts at owner's limits; only owner changes settings | done 41b32e3, fixes in next commit | vitest 109/109 (7 sharing tests). Emulator, all in the UI unless noted: Invite someone → code; Send code opens share sheet; New code replaces it and the old code is refused; viewer: wrong code refused, real code added Gaming-PC; viewer saw live readings (92°C) and the phone raised NO local alert, while the owner's phone did ("above your 90°C limit", positive control); viewer limits screen read-only "Set by Test owner"; viewer Remove from my account → gone for viewer, owner keeps it; owner Remove in People with access → share gone; owner Revert to Global Defaults. Via the local API: setting the owner limit to 75, the 82°C summary (both accounts got the alert at 75, viewer text "above the 75°C limit"), and the first revoke. Not seen: FCM push (no key locally). |
| 7 | Follow-up (asked by the watching session): widget said "Loading your computers…" forever for an account with no computers / a removed viewer | done 2b18301 | WidgetEmptyTest 4/4 + app unit tests + build. Emulator-5556 (4 GB free after stopping my Gradle daemon): viewer with no computers → widget "No computers yet. Open Vitals → Add device to pair one, or type a share code."; owner → widget shows Gaming-PC and Old-Laptop. The "Couldn't reach Vitals" case is unit-tested only, not checked on screen. |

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
- 01:58 Offline alerts default ON with one account-wide switch (not per device): simplest to undo/extend; laptops that sleep can turn it off. Outages older than 1 hour are marked offline without an alert, so the first cron run after a deploy doesn't alert for computers that have been off for weeks.
- 02:03 Fixed alert subtitles while there: disk alerts showed "% left" as °C.
- 02:14 Widget freshness done on the server (summaries refresh `latest`), not with more frequent phone polling: Android won't run background jobs more often than every 15 min, and this also fixes phones already on 1.1.11. RAM detail is recomputed from the minute's % so old app versions show the right RAM.
- 02:20 Export lives on the History screen. CSV = one time-sorted table with a Row column (reading / alert:type), not two files: one file the user can open; offline alerts have no reading minute to join to. Excel = two sheets. Built in cache first, then "Save as" (no empty file on failure).
- 02:22 7 days of test minutes seeded straight into the LOCAL database with a temporary internalMutation (deleted, never committed): the 50 s summary limit would make 10k minutes take hours through the API.
- 02:30 History chart downsampled on the server (≤2000 points + a minutes count) instead of paging in the app: fixes phones already on 1.1.11 once deployed. Old apps will show a lower "Total uptime" (points × 1 min) until updated; before, they showed nothing.
- 02:48 Sharing uses a one-time 8-character code (24 h, single use, a new code replaces the old one), not an email lookup: an email search would let anyone test which emails have accounts. Undo: drop sharing.ts + shareInvites.
- 02:48 Alerts on a shared computer use the owner's limits for everyone; the owner's offline switch off mutes everyone, a viewer can also turn offline alerts off just for themselves.
- 02:48 The phone no longer raises its own local CPU/GPU/RAM notification for a shared computer (it only knows the viewer's limits); the server push covers it. Local text now matches the server wording.
- 02:48 deleteAccount now also deletes shares and share codes of the account's computers (left behind before: a pre-existing bug).
- 03:30 Widget empty state uses a list state (loading / loaded / failed) from the device repository rather than a timer: "Loading" only until the server answers. A failed refresh after a good load keeps the shown list.
- 03:30 The four modified files in convex/convex/_generated were line-ending changes only (empty diff ignoring CR/whitespace): restored, not committed. api.d.ts (real change: sharing module) was committed in 41b32e3.
