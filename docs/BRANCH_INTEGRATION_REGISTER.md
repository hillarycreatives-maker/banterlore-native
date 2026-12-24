# Banterlore Native — Branch Integration Register

Updated: 2026-12-24 (UTC)
Repository: `hillarycreatives-maker/banterlore-native`
Authorized destination: `testing/banterlore-final-test-20261223`
Audit baseline destination SHA before this register: `634ccf48dd269fb7738c157b13f5b98768c110ec`

## Status definitions

Use only these evidence-based statuses: **Integrated and content-verified**, **Integrated but not runtime-tested**, **Partially integrated**, **Missing from destination**, **Conflict requiring reconciliation**, **Intentionally excluded**, **Blocked by external dependency**, **Production deployment not performed**, **Not applicable**.

A file's presence, a commit ancestor relationship, or a successful compile does not prove runtime behavior. Production migrations and Edge Function deployments are tracked separately from source integration.

## Repository and branch audit

- Repository access confirmed; all 25 inventoried branch refs were present.
- Destination at audit start: `09fd9f18f27b3dccc415e353157cc39c70190fc7`.
- All 24 source branch heads were ancestors of that destination (zero commits ahead when compared destination <- source). This proves ancestry, not that later destination edits retained each feature.
- Each source tree was recursively inspected. Trees were not truncated. The only source-only blob found was `.github/workflows/supabase-functions-check.yml` on `fix/notifications-chat-groups`; it was absent from the destination and has now been restored.
- No other source-only blob was found in the 24 source branch snapshots.
- Common-path blob differences were numerous (roughly 32–68 files per major source snapshot); these require content-level review because later destination edits can regress older functionality.
- Comparing each source branch to `main` identified the branch-specific history sizes and changed-file sets below. These are source history inventories, not claims that every individual behavior has passed tests.

| Branch | Head SHA examined | Commits ahead of main | Commits behind main | Files changed vs main | Tree entries |
|---|---|---:|---:|---:|---:|
| `backup/main-before-banterlore-testing-2026-12-22` | `ef3a00f49c26deb3e809d48b798fc81f88a2ab7c` | 0 | 0 | 0 | 617 |
| `backup/pre-unified-profile-20261223` | `f0805e29ff2cea0e27775f6b67d51c6a45113ed7` | 70 | 0 | 34 | 628 |
| `feat/unified-comments-search-position-20261223` | `d983400ce25ae258ac4877a315c2f4f1455f92db` | 73 | 0 | 35 | 628 |
| `feature/banterlore-creator-studio-20261223` | `cbccaa1818d9db5049cf773e736d12e3ea2b03da` | 402 | 0 | 147 | 709 |
| `feature/music-distribution-hardening-20261223` | `e0714852c585b73b7e19e5f104ea4b0298e5685d` | 477 | 0 | 120 | 678 |
| `fix/account-content-deletion-20261223` | `4892c7914a83b7ec0b1cbc5351d8142db4eb597d` | 85 | 0 | 43 | 630 |
| `fix/banterlore-comprehensive-repair-20261223` | `04b543710d2770c4bb015f650ec656c08da43d88` | 168 | 0 | 48 | 632 |
| `fix/banterlore-social-clean-20261223` | `cced4b4f3a6f53f3beadb63d4360b4af1fa5a99f` | 76 | 0 | 36 | 629 |
| `fix/banterlore-social-interactions-20261223` | `5236d30ca450e8a461ad896b1afa5a4c11c6c1e5` | 102 | 0 | 47 | 632 |
| `fix/feed-refresh-views-account-isolation` | `a680e070321d22d8e59e9428cef66d806374674c` | 32 | 2 | 17 | 619 |
| `fix/native-dashboard-settings-monetization-20261222` | `685e5c84bada23048c2b1026a23b5fe2edc5b2e8` | 35 | 0 | 23 | 626 |
| `fix/notification-center-and-push-20261223` | `8c08ab0304173a07c55e8796309344f5c7ddf6ae` | 78 | 0 | 36 | 628 |
| `fix/notifications-chat-groups` | `b4912209f25bf0d9f9df570b2191a71efcfa9b5b` | 73 | 2 | 22 | 624 |
| `fix/notifications-dm-groups` | `56e5655ecfea7ba03ac8dac67a0cc0d4599119e6` | 39 | 2 | 17 | 617 |
| `fix/notifications-messaging-groups-ui` | `75b768695a3713ecfb40bb02dc2704add3dae4fe` | 51 | 2 | 18 | 618 |
| `fix/notifications-profile-repairs-20261223` | `f25eecc802228145d661bd7377d1d6bc39a4b9e4` | 107 | 0 | 48 | 632 |
| `fix/profile-pin-delete-account-r2-20261223` | `1b75ac02025ce2ccdb46343daa3391f7e18f1ecb` | 83 | 0 | 38 | 630 |
| `fix/supabase-security-hardening-20261223` | `413e350a4f2985981f8b7adb868fad257525e8af` | 82 | 0 | 37 | 631 |
| `fix/unify-profile-design-20261223` | `1e6044ca80a3f7d512925f4cd50c14b23ee64806` | 75 | 0 | 38 | 626 |
| `integration/banterlore-test-lock-20261223` | `7f0b5ab8bd94685f19419ee80d9e50e0df428053` | 147 | 0 | 61 | 639 |
| `main` | `ef3a00f49c26deb3e809d48b798fc81f88a2ab7c` | 0 | 0 | 0 | 617 |
| `testing/banterlore-final-build-trigger-20261223` | `edb7630caee4c9beb1e9937d8b160548498060f1` | 134 | 0 | 60 | 637 |
| `testing/banterlore-final-integration-20261223` | `edb7630caee4c9beb1e9937d8b160548498060f1` | 134 | 0 | 60 | 637 |
| `testing/banterlore-final-test-20261223` | `09fd9f18f27b3dccc415e353157cc39c70190fc7` (audit start) | 867 | 0 | 190 | 839 (before this round's additions) |
| `testing/banterlore-internal-test` | `884d6db59314259182cbcc714abde3f357ac0610` | 417 | 0 | 105 | 666 |

The two backup/final-integration branches that share a SHA are intentionally recorded separately because they are distinct refs. `main` and the main backup point to the same commit at this audit.

## Content-level regressions confirmed and actions taken

| Finding | Source evidence | Destination finding | Action | Status |
|---|---|---|---|---|
| Missing notification Deno workflow | Present on `fix/notifications-chat-groups` | Absent from destination tree | Restored as `.github/workflows/supabase-functions-check.yml`; added `testing/**` push validation for the two notification functions | **Integrated but not runtime-tested** |
| Resumable R2 uploader methods missing | `testing/banterlore-internal-test` contains resumable multipart upload, abort, checkpoint cleanup, and creator submission methods | Destination `SupabaseClient.kt` lacked `uploadFileToBucketResumableDetailed`, `abortResumableUploadSessions`, `clearResumableUploadState`, and `submitCreatorPost`, although UploadWorker called them | Restored the supporting helper/method blocks while retaining destination auth/session code | **Integrated but not runtime-tested** |
| Social persistence return values lost | `fix/banterlore-social-interactions-20261223` returns Boolean outcomes and checks insert/delete results | Destination `toggleLike` and `toggleRepost` inferred Unit; native UI expected Boolean and failed Kotlin compilation | Restored the result-aware methods from the social-interactions branch | **Integrated but not runtime-tested** |
| Install Referrer lambda return | Destination line 179 returned non-locally from a `Thread` lambda | Kotlin compilation error | Changed to `return@Thread` | **Integrated but not runtime-tested** |
| Play Integrity request type | Destination used nonexistent `RequestStandardIntegrityTokenRequest` | Kotlin unresolved reference | Changed to `StandardIntegrityTokenRequest` | **Integrated but not runtime-tested** |
| Android release safeguard | `testing/banterlore-final-build-trigger-20261223` had manual-only release dispatch | Destination release workflow had automatic `main`/tag publishing triggers | Restored manual-only release workflow; no Play Store publishing performed | **Integrated and content-verified** |
| Android branch-test trigger | Destination pushed APK builds on every `testing/**` commit | Every file commit during repair could start another APK build | Removed `testing/**` from automatic push triggers; retained PR checks and manual dispatch for final approved build | **Integrated and content-verified** |

## Existing CI evidence and build safety

- Existing run #662 on baseline `09fd9f1` failed at `:app:compileDebugKotlin`. Errors included missing resumable upload APIs, social Boolean outcomes, invalid Thread return, and Play Integrity request class. Full failure log was inspected.
- During the five repair commits, the original testing-branch push trigger started Android runs #663–#667. Runs #663–#666 were cancelled by workflow concurrency. Run #667 (`1428932602579f7485a953f355f9b93737b3cad4`) was already in progress when the trigger was removed; the available GitHub connector did not expose a cancel operation. It is an unintended non-final run and must not be treated as the approved final APK.
- PR #16 was closed without merging to prevent further synchronize-triggered APK runs. Its branch was not deleted. The Android test workflow now requires manual dispatch for a build from the testing branch.
- Deno workflow run #6 was an earlier in-progress run at the time of the original register; it is superseded by successful all-functions run #23 described in the round-2 addendum below.
- No final APK has been approved or designated. Do not distribute any artifact from run #667.
- No PR was merged into `main`; no production release, production migration, or Edge Function deployment was performed.

## Feature-area reconciliation status

These are current evidence statuses, not a declaration that every feature is complete.

| Master checklist area | Current status | Evidence / remaining work |
|---|---|---|
| Core Android architecture, auth/session and lifecycle | **Partially integrated** | Auth/session code exists and the session-guard regression test exists; run JVM tests and inspect lifecycle/account-switch device paths. |
| Feed algorithm, recommendations and views | **Partially integrated** | Account-scoped cache, ranking, refresh, and view tracking are present in destination; compare changed feed/search/live files and verify runtime thresholds and account isolation. |
| Creator Dashboard and analytics | **Partially integrated** | Native dashboard sources are present; verify eligibility RPC, backend-authorized metrics, and exact KPI visibility. |
| Admin Dashboard / Admin Center | **Partially integrated** | Admin screens and repository exist; verify every listed panel uses real protected backend data; music report UI gap remains. |
| Settings, onboarding and unified profiles | **Partially integrated** | Unified profile/settings/onboarding sources are present; inspect navigation and identity cooldown/privacy behavior. |
| Profile pins and privacy | **Integrated but not runtime-tested** | Migration/RPC/test sources exist; migration `20261222222903` was already applied historically and must not be replayed; new privacy migration still needs disposable DB tests. |
| Creator Studio and publishing | **Partially integrated** | Creator upload Edge Function and moderation source exist; verify native bridge, moderation roundtrip and errors. |
| R2 uploads and multipart reliability | **Integrated but not runtime-tested** | Restored missing multipart methods; verify all media kinds, cancellation, resume, account binding and R2 action compatibility. |
| WorkManager reliability | **Partially integrated** | Upload worker/scheduler/checkpoint logic exists; compile and device interruption tests remain. |
| Video editor/media rendering | **Partially integrated** | Renderer and compression sources exist; test trim/sticker/soundtrack output on device. |
| Music distribution / Artist Hub | **Partially integrated** | Catalogue, artist, moderation and upload code/migrations exist; external DSP delivery is not implemented by this work. |
| Protected music playback / rights | **Partially integrated** | Private master and signed playback source exists; verify R2 authorization and unlock lifecycle; metadata is not proof of rights. |
| Music-video lifecycle | **Partially integrated** | Migrations/functions exist; full upload → moderation → signed playback → delete roundtrip not verified. |
| Search and discovery | **Partially integrated** | Search implementation and ranking files exist; verify pagination, position, account scope and private-content exclusion. |
| Comments and social interactions | **Integrated but not runtime-tested** | Boolean persistence methods restored; shared comment sheet and rollback sources exist; tests still need to pass. |
| Notification Center/history | **Partially integrated** | Durable history/read state sources exist; verify native behavior and recipient scoping. |
| Notification mutes/authorization | **Partially integrated** | Source hardening exists; staging tests remain. |
| FCM/outbox delivery | **Partially integrated** | Outbox/dispatcher/migrations exist; Deno check pending; no deployment verified. |
| Direct messaging/chat | **Partially integrated** | Native chat components exist; reported Chat-from-Feeds issue requires compile and device navigation verification. |
| Groups/membership | **Partially integrated** | Join RPC and group RLS migrations exist; staging authorization tests and runtime join flows pending. |
| Stories/gifts/sharing | **Partially integrated** | Related sources exist; verify all notification and ownership paths. |
| Livestream/recommendations | **Partially integrated** | Agora/live player sources exist; live playback, Together/Rooms and analytics require device/backend validation. |
| Monetization/badges/payments | **Partially integrated** | Checkout/webhook/ledger sources exist; Paystack credentials, payment verification, recurring/refund paths need sandbox validation. |
| Identity verification/Play Integrity | **Partially integrated** | Identity and integrity source exists; corrected API type still needs compile; server verdict and private storage need staging. |
| Invite & Win | **Blocked by external dependency** | Secure install attribution requires signed server-issued proof/attestation; do not substitute UUID-only trust. |
| Account/content deletion | **Partially integrated** | Post deletion repair source exists; account deletion intentionally remains disabled pending complete ownership/media/retention manifest and safe job/ledger. |
| Supabase migrations/RLS | **Production deployment not performed** | Security migration and related SQL tests exist in source; staging was unavailable; do not apply to production. |
| Edge Functions/backend integrations | **Production deployment not performed** | Source changes exist; deployed versions are not implied. |
| Native UI/navigation | **Partially integrated** | Components exist; verify all bottom-nav, profile-return, keyboard, back-stack and push-route paths. |
| Build/release safeguards | **Integrated but not runtime-tested** | Release workflow manual-only; testing APK auto-push removed; final manual workflow dispatch waits for approval. |

## Explicit exclusions

- PR #1 website-to-native/HCU website synchronization: **Intentionally excluded**.
- `hillarycreatives-maker/hcu-chronicle-hub`: outside authorized repository scope.
- Production migrations, Edge Function deployments, Play Store publication and account deletion: not authorized/performed.

## External and backend blockers retained

1. Supabase security hardening migration was not executed in staging or production; staging was unavailable.
2. SQL regression scripts were not run against a disposable database.
3. Notification Edge Function source changes are not proof of deployment.
4. Invite install attribution still needs signed server proof/attestation.
5. Music-video roundtrip and private playback not runtime-tested.
6. Admin music report visual panel was previously absent; backend RPC presence alone is insufficient.
7. External DSP distribution to Spotify, Apple Music and YouTube Music is not implemented by the native changes.
8. Automated audio fingerprint/rights scanning was not active; metadata alone does not prove rights.
9. Desktop browser upload resumability remains a single signed PUT; Android WebView has multipart support.
10. Cloudflare two-factor authentication must be rechecked.
11. Prior live music audit observations are historical only; recheck current state before acting. The earlier preview-only `Spirit Box` priced at one coin, duplicate unreferenced private master, and release/master inventory require fresh verification.
12. Production logs previously showed unresolved missing-column errors for `user_posts.title` and `streams.updated_at`.
13. Account deletion remains disabled pending complete ownership/media/retention manifest and safe retryable deletion job/ledger.
14. Payment, Play Integrity, private identity storage and push delivery require staging/sandbox credentials and real backend verification.

## Next required work

1. Inspect run #667 and Deno run #6 results; do not treat #667 as final.
2. Continue file-by-file content review of every changed high-risk path, prioritizing chat/group, notification, R2 upload, music, dashboard/admin, migrations and Edge Functions.
3. Reconcile migration filenames/order and duplicate timestamp collisions before any disposable DB run.
4. Run all available static checks and unit tests without triggering another APK build.
5. Update this register after every reconciliation batch.
6. Only after all possible integration and internal validation is complete, ask the user to approve one manual final APK workflow dispatch.

---

## Round 2 reconciliation addendum — 2026-12-24

**Current destination head:** `c92ecb58fb4f4cc39ad6433084c97224b6df5530`

The original branch table above is the audit-start snapshot. The destination has advanced through additional content-level reconciliation commits. The 25 known branch refs were checked again: all 25 remain present and no additional branch refs were found. The source branch heads remain as recorded in the table; the destination head is now the SHA above.

### Open PR reconciliation

- **PR #7** remains open and draft. Head: `04b543710d2770c4bb015f650ec656c08da43d88`; base: `testing/banterlore-final-integration-20261223`. Its files were compared against the destination individually. No merge was performed.
- **PR #8** remains open. Head: `4892c7914a83b7ec0b1cbc5351d8142db4eb597d`; base: `fix/banterlore-comprehensive-repair-20261223`. Its account-deletion audit is present unchanged in the destination. Its repair-register entry has been added to the destination register. No merge was performed.
- No PR was merged into `main`; source branches and PRs remain intact.

### PR #7 notification regressions found and repaired

The PR #7 content comparison found that the destination's notification implementation had regressed relative to the comprehensive-repair branch, despite the files being present.

| Item | Source | Destination action | Status |
|---|---|---|---|
| Background notification mutes | `fix/banterlore-comprehensive-repair-20261223`, PR #7 head `04b5437` | Restored category/actor mute lookup and fail-closed behavior for DMs, groups, comments, followed creators, live streams and trending content. Preserved destination install cutoff and additional friend-post dedup. | **Integrated but not runtime-tested** |
| Polling account isolation | Same source | Restored current-account guards before/after polling operations and token-probe refresh safeguards. | **Integrated but not runtime-tested** |
| Identity normalization | Same source | Restored account ID resolution and full sender profile aliases for auth/profile ID mute matching. | **Integrated but not runtime-tested** |
| Recent comment coverage | Same source | Restored media_id/post_id/song_id comment lookup and cross-column deduplication. | **Integrated but not runtime-tested** |
| Notification Center message exclusion | PR #7 model/repository sources | Added `NotificationCategory.isVisibleInNotificationCenter` and applied it to combined notification rows; direct/group messages remain in the OS push store, not the social center. | **Integrated but not runtime-tested** |
| Synthetic activity freshness | PR #7 helper/repository sources | Restored freshness checks for synthetic follows, reactions, comments and reposts. | **Integrated but not runtime-tested** |
| Recipient-scoped read updates | PR #7 helper/repository sources | Restored auth UID + legacy ID recipient scoping for single-read and mark-all-read; no unscoped fallback when aliases are unavailable. | **Integrated but not runtime-tested** |
| Native push event dedup | PR #7 helper/repository sources | Added event-identity dedup alongside the destination's richer route/content/title/time duplicate checks. | **Integrated but not runtime-tested** |
| Regression tests | PR #7 test files | Restored 8 missing AppLogicUnitTest cases and 3 missing MessagingAndAccountLogicTest cases; destination-only tests were not lost. | **Integrated but not runtime-tested** |

The PR #7 `SupabaseClient.kt` and `MainActivity.java` were not overwritten: destination versions contain additional upload, session-race and native bridge work. The destination's installation cutoff, newer notification duplicate checks, and extra friend-post dedup were preserved while restoring the missing PR #7 logic.

### PR #8 account/content deletion reconciliation

- `docs/ACCOUNT_CONTENT_DELETION_AUDIT.md` matches PR #8 source.
- The shared `docs/REPAIR_REGISTER.md` now includes the account/content deletion findings.
- Destination `delete-post` retains partial-failure/HTTP 207 handling, fail-closed ownership checks and per-record cleanup reporting, and adds private music-master and linked music-video cleanup.
- Account deletion remains intentionally disabled. No account deletion RPC, trigger or job was deployed.

### Additional destination integrations completed this round

| Item | Action | Status |
|---|---|---|
| Admin music reports | Added `AdminTab.MUSIC_REPORTS`, protected repository call to `get_music_distribution_admin_report()`, and a read-only native panel for audio/video moderation, private-master counts, unlocks and recent audit rows. The live RPC does not currently return pricing fields. | **Partially integrated** |
| Missing Edge Function source | Restored `track-video-view` and `verify-admin-pin` source files from live deployed versions. Extended track-video-view source with stream resolution, caller-scoped visibility checks and a 30-second check. | **Integrated but not runtime-tested** |
| Video view fallback | Removed the direct client INSERT fallback into `video_view_events`; retained the existing boost-aware `record_video_view` RPC for compatibility with deployed production. | **Integrated but not runtime-tested** |
| Edge Function type/syntax fixes | Fixed delete-post R2 path matching, crypto BufferSource handling, Supabase client typing and row selection; fixed creator-upload-submit R2 narrowing; fixed badge-system-health base64url encoding; added R2 multipart part types. | **Integrated and content-verified** |
| Audit documents | Added `docs/EDGE_FUNCTION_PARITY.md` and `docs/VIDEO_VIEW_TRACKING_AUDIT.md`; expanded Supabase live RLS findings in `docs/SUPABASE_MIGRATION_RECONCILIATION.md`. | **Integrated and content-verified** |

### Deno and Android validation

- **Deno all-functions workflow run #23:** success, run ID `51452959615`, head `8842b5fbf010aebde479c2f462933f7637b85340`. No Edge Function source changed after that head; subsequent commits were Android/Kotlin/tests/docs only.
- The successful Deno run validates the current Edge Function source set, including the restored functions and type fixes.
- Android Kotlin compilation/JVM tests have **not yet been run** after the PR #7 notification restoration.
- No APK build was triggered after the earlier failed run #667. No final APK exists or is approved.
- The final APK workflow remains untriggered and requires explicit user approval.

### Remaining blockers discovered or reaffirmed

1. The current live RLS policies still include permissive public SELECT/INSERT policies for comments, reactions, reposts, post_views, groups and profile pins; the hardening migrations are source-only and unapplied.
2. The current live `group_join_requests_update_admin` policy still permits self-updating the request row; self-approval remains possible until migration.
3. The live `posted_songs` public read policy does not enforce private-profile visibility.
4. The video-view RPC still trusts client-supplied watch seconds, lacks a server-side 30-second check, and does not resolve stream owners. The restored Edge Function supports streams in source but is not deployed; the client retains the existing RPC for deployed-backend compatibility. No signed playback session/heartbeat proves real playback duration.
5. The admin music report RPC lacks current pricing fields; the new panel cannot yet show the requested pricing report.
6. Invite install attribution still requires signed server-issued proof/attestation.
7. Account deletion remains blocked.
8. Production Edge Function deployments, migrations and Play Store publication remain unperformed.
9. A disposable Supabase branch was not created: the branch-creation workflow requires the user's Supabase organization ID and cost confirmation. SQL regression testing remains blocked pending staging access.
10. Android unit tests, native compile, lint and device-only checks remain pending.

### Next validation sequence

1. Complete remaining changed-file comparison for Creator Studio, dashboard/settings, music, R2 upload, chat/groups, and CI paths.
2. Run one manual **validation-only** workflow that executes JVM tests and JavaScript syntax checks without assembling or uploading an APK.
3. Review any failures and repair them on this destination branch.
4. Reconcile SQL migrations against a disposable Supabase branch when authorized; do not apply them to production.
5. Complete the integration register and internal validation.
6. Request approval before one final manual APK build from this exact destination branch.


## Round 3 — complete recursive branch-tree inventory (2026-12-24)

**Destination head for this inventory:** `7926265e0da3c2367c143c0a8eb707dc64d2fe5a`  
**Destination tree:** 747 blobs; recursive tree response was complete (not truncated).  
**Branch refs:** exactly 25 present; no additional branch refs found.

All 24 non-destination refs were recursively compared against the destination tree by blob SHA, not merely by path or commit ancestry. Result:

- **0 source-only paths** in 23 source refs.
- **1 source-only path** in `fix/notifications-chat-groups`: `.github/workflows/supabase-functions-check.yml`. This was restored to the destination, expanded to type-check every `supabase/functions/*/index.ts`, and configured to run on relevant `testing/**` pushes and changes to root `deno.json`.
- After restoration, no known source-branch path remains absent from the destination.
- All source snapshots have many common paths with differing blob SHAs because the destination contains later revisions. These differences are not evidence that the source version should replace the destination version. They must be judged by feature behavior and chronology; no blanket branch overwrite or source-branch merge was performed.
- The destination contains the expected native app, creator/admin, chat/groups, dashboard, feed/search, notifications, upload, live, music, Supabase function, migration, test, and workflow paths. Presence alone is not treated as runtime verification.
- The website-only PR #1 work remains excluded; no HCU repository was accessed.

| Source ref | Source head SHA | Source tree blobs | Paths with different SHA vs destination | Source-only paths |
|---|---|---:|---:|---:|
| `backup/main-before-banterlore-testing-2026-12-22` | `ef3a00f49c26deb3e809d48b798fc81f88a2ab7c` | 617 | 68 | 0 |
| `backup/pre-unified-profile-20261223` | `f0805e29ff2cea0e27775f6b67d51c6a45113ed7` | 628 | 65 | 0 |
| `feat/unified-comments-search-position-20261223` | `d983400ce25ae258ac4877a315c2f4f1455f92db` | 628 | 64 | 0 |
| `feature/banterlore-creator-studio-20261223` | `cbccaa1818d9db5049cf773e736d12e3ea2b03da` | 709 | 43 | 0 |
| `feature/music-distribution-hardening-20261223` | `e0714852c585b73b7e19e5f104ea4b0298e5685d` | 678 | 45 | 0 |
| `fix/account-content-deletion-20261223` | `ec3d5e017d5c69e3c777cbff329da6abf584923e` | 630 | 62 | 0 |
| `fix/banterlore-comprehensive-repair-20261223` | `04b543710d2770c4bb015f650ec656c08da43d88` | 632 | 57 | 0 |
| `fix/banterlore-social-clean-20261223` | `cced4b4f3a6f53f3beadb63d4360b4af1fa5a99f` | 629 | 65 | 0 |
| `fix/banterlore-social-interactions-20261223` | `5236d30ca450e8a461ad896b1afa5a4c11c6c1e5` | 632 | 61 | 0 |
| `fix/feed-refresh-views-account-isolation` | `a680e070321d22d8e59e9428cef66d806374674c` | 619 | 69 | 0 |
| `fix/native-dashboard-settings-monetization-20261222` | `685e5c84bada23048c2b1026a23b5fe2edc5b2e8` | 626 | 64 | 0 |
| `fix/notification-center-and-push-20261223` | `8c08ab0304173a07c55e8796309344f5c7ddf6ae` | 628 | 63 | 0 |
| `fix/notifications-chat-groups` | `b4912209f25bf0d9f9df570b2191a71efcfa9b5b` | 624 | 69 | 1 (restored) |
| `fix/notifications-dm-groups` | `56e5655ecfea7ba03ac8dac67a0cc0d4599119e6` | 617 | 69 | 0 |
| `fix/notifications-messaging-groups-ui` | `75b768695a3713ecfb40bb02dc2704add3dae4fe` | 618 | 68 | 0 |
| `fix/notifications-profile-repairs-20261223` | `f25eecc802228145d661bd7377d1d6bc39a4b9e4` | 632 | 59 | 0 |
| `fix/profile-pin-delete-account-r2-20261223` | `1b75ac02025ce2ccdb46343daa3391f7e18f1ecb` | 630 | 66 | 0 |
| `fix/supabase-security-hardening-20261223` | `413e350a4f2985981f8b7adb868fad257525e8af` | 631 | 66 | 0 |
| `fix/unify-profile-design-20261223` | `1e6044ca80a3f7d512925f4cd50c14b23ee64806` | 626 | 63 | 0 |
| `integration/banterlore-test-lock-20261223` | `7f0b5ab8bd94685f19419ee80d9e50e0df428053` | 639 | 63 | 0 |
| `main` | `ef3a00f49c26deb3e809d48b798fc81f88a2ab7c` | 617 | 68 | 0 |
| `testing/banterlore-final-build-trigger-20261223` | `edb7630caee4c9beb1e9937d8b160548498060f1` | 637 | 62 | 0 |
| `testing/banterlore-final-integration-20261223` | `edb7630caee4c9beb1e9937d8b160548498060f1` | 637 | 62 | 0 |
| `testing/banterlore-internal-test` | `884d6db59314259182cbcc714abde3f357ac0610` | 666 | 48 | 0 |

### Runtime and build status at this checkpoint

- Destination SHA: `7926265e0da3c2367c143c0a8eb707dc64d2fe5a`.
- Deno all-Edge-Functions check run #23 succeeded (run ID `51452959615`, head `8842b5fbf010aebde479c2f462933f7637b85340`). The run included the all-functions type-check step.
- Android run #669 succeeded on `fix/account-content-deletion-20261223` (not the destination branch). It ran JVM tests, assembled a debug APK, and uploaded an artifact. This is **not** the consolidated destination APK and must not be distributed as such.
- No Android validation-only workflow has run against the current destination head. The GitHub connection available in this session exposes workflow-run reads but not workflow dispatch/write, so I cannot start that workflow from here.
- No final APK workflow was dispatched. Explicit approval is still required, and the available GitHub connection does not expose the dispatch operation.
- The Android test workflow is PR/manual only for the destination (no `testing/**` push trigger). The Play release workflow is `workflow_dispatch` only. Do not dispatch the release workflow for this task.

### Remaining content-level and runtime work

The recursive tree audit proves source-path coverage, not that every one of the hundreds of differing blobs has equivalent behavior. Prior detailed reviews and repair records cover the high-risk PR #7/#8 notification, deletion, social, upload and security regressions, but a full semantic review of every differing blob and full runtime validation are not complete. No source branch has been merged wholesale because that would risk replacing newer destination fixes with older snapshots.

A further high-risk note: `MainActivity.AndroidBridge` currently returns `false` for `isWatchingLiveStream()`, ignores the `setWatchingLiveStream` argument, and implements `enterLiveStreamPiP()` as a no-op comment stating PiP is disabled by design. The same behavior is present in `testing/banterlore-internal-test`; it is not a newly discovered source-only omission. Treat PiP as intentionally disabled in current native bridge source unless the product owner explicitly reauthorizes restoration.

The remaining hard blockers are therefore:
1. No available GitHub Actions dispatch capability for destination JVM/lint/JS validation or the final APK workflow.
2. Supabase staging/disposable DB is unavailable; 20 duplicate migration version groups (56 files), 31 repository migrations unmatched to live ledger, and 17 live migrations missing source prevent safe fresh replay.
3. Production RLS/profile privacy/group authorization gaps remain until reviewed migrations are validated and deployed with approval.
4. Android device/runtime verification, including the reported Chat navigation issue, remains pending.
5. Music-video upload/moderation/signed-playback roundtrip, payment sandbox, FCM delivery and live playback remain runtime/backend dependent.
6. Invite attribution needs signed server-issued install proof/attestation.
7. Account deletion remains intentionally disabled.
8. Admin music report panel still lacks live pricing fields in the underlying RPC.
9. External DSP delivery and automated rights/fingerprint scanning are not implemented by this native consolidation.

**Disposition:** branch-path reconciliation is complete; final internal validation and final APK handover are **not complete**. Do not mark the project build-ready until the blockers above are resolved or explicitly accepted and the destination validation run passes.


### Register publication

This Round 3 audit addendum was committed to the authorized destination branch as `f1419b98ffad010b7cfcb59be82ce8e7fb986656`. No Android build or APK workflow was triggered by this documentation-only commit. The branch tree audit SHA above remains the exact source snapshot used for the 24 recursive comparisons; this commit advances only the register document.


### Round 4 — native chat system-back correction (2026-12-24)

- A direct source review of `NativeChatActivity` found that the screen maintained its own Compose `backStack` and wired in-screen Back controls to `pop()`, but did not intercept Android system Back. Nested DM/group settings, starred messages, and other nested routes could therefore exit the Activity instead of returning to the previous chat route.
- Added Compose `BackHandler(enabled = backStack.size > 1)` to route system Back through the existing `pop()` function. At the root route, normal Activity Back behavior remains unchanged.
- Commit: `0d726b2e4a1caa7cd178e8718df64abbd0e37cda`.
- Status: **Integrated but not runtime-tested**. Requires Kotlin compilation, JVM validation, and device navigation checks; no APK build was triggered.
