# Banterlore repair register

Updated: 2026-12-26

| Area | Branch / PR | Status | Notes |
|---|---|---|---|
| Account and content deletion | `fix/account-content-deletion-20261223` (draft PR pending) | Partial; account deletion blocked | Confirmed live `delete-post` v11 (JWT verification enabled); no live `burn-user`, account-deletion RPC, or deletion trigger found. Read-only catalog audit found mixed profile/auth ID ownership, non-FK references, polymorphic arrays, financial records, and a storage inventory mismatch. Reconcile source now surfaces partial failures and ownership lookup errors fail closed. A fresh comparison on 2026-12-24 confirms the deployed v11 source differs from this branch: repository-only cleanup references for `video_view_events`, `shop_campaigns`, and `content_reports` were not present in the fetched live source. The live v11 source also selects `posted_songs.video_url` in both reconciliation and direct-delete reads, while this repository branch omitted that column even though the shared media-key collector supports `video_url`; that omission would skip music-video media cleanup. Both repository queries now include `video_url`. Reconcile remaining source drift before any deployment. See [audit](ACCOUNT_CONTENT_DELETION_AUDIT.md). |
| Existing hardening / delete-post source | PR #7 | Draft / separate workstream | Comprehensive repair branch contains cleanup logic not yet verified live. Repository source must not be treated as deployed source. |
| Profile pins and prior delete safety | PR #6 | Open | Review with PR #7 before merge. |

## Verification update (2026-12-26)

- GitHub Actions run [51699359234](https://github.com/hillarycreatives-maker/banterlore-native/actions/runs/51699359234) tested head `42ceb072733c968b1a8b205a6be83b8650a97449`: JVM regression tests passed and `:app:assembleDebug` passed; the final `Upload test APK` step failed. The workflow run therefore concluded `failure`, and no artifact is associated with this head. The available run/job metadata does not expose the artifact-upload error text, so the cause is unconfirmed; do not label this a source/build failure or change workflow configuration without the actual error.
- PR #8 remains draft and open; head is `42ceb072733c968b1a8b205a6be83b8650a97449`, base is `fix/banterlore-comprehensive-repair-20261223`, and GitHub currently reports `mergeable: false`. PR #7 remains draft and open, targeting `testing/banterlore-final-integration-20261223`; it also reports `mergeable: false`.
- No new application-code change was made in this run. The next safe step is to obtain the upload step's detailed runner log (or rerun the same workflow after confirming the cause), then reconcile PR base conflicts without merging.

## Safety gates

- Never merge or deploy from this repair task.
- Never perform production deletion or destructive verification.
- Account deletion remains disabled until dependency, media, and retention inventories are complete and the full staging test suite passes.
- Live staging verification is blocked until an isolated staging project with disposable users and media is available.


## Verification update (2026-12-28 — delete-post schema reconciliation)

- Read-only production schema inspection of `information_schema.columns` confirmed that `video_view_events` exists with `content_id text`, while no `shop_campaigns` or `content_reports` table exists in the current `public` schema. A repository migration-tree inspection found no migration creating either table.
- The repository `delete-post` source had added `shop_campaigns.video_post_id` deletion and `content_reports` update operations to a `Promise.all` cleanup block. Because these relations are not provisioned in the inspected schema, those operations would return relation/column errors and cause the whole cleanup operation to fail before deleting content. Removed only those two unprovisioned relation operations; retained `video_view_events.content_id` cleanup because the table and column are confirmed present. Source commit: `aa9611f6547224f5eeec0e88fb472c1d7d895fa1`.
- This is a repository-source correction only. No production writes, migrations, or Edge Function deployment were performed. The deployed function remains unchanged.
- PR #21 workflow verification: run [52033342725](https://github.com/hillarycreatives-maker/banterlore-native/actions/runs/52033342725) succeeded on PR head `860d7c2f58f989c4b6c2da6f6adeb7a652378d34`; JVM tests and APK assembly passed, and APK upload was skipped as intended for a pull-request event. Register-only commit: `951b90f6e026fc2fecf8cb04dbff2c8f45ec7a6d`.
