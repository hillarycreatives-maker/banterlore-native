# Banterlore repair register

Updated: 2026-12-24

| Area | Branch / PR | Status | Notes |
|---|---|---|---|
| Account and content deletion | `fix/account-content-deletion-20261223` (draft PR pending) | Partial; account deletion blocked | Confirmed live `delete-post` v11 (JWT verification enabled); no live `burn-user`, account-deletion RPC, or deletion trigger found. Read-only catalog audit found mixed profile/auth ID ownership, non-FK references, polymorphic arrays, financial records, and a storage inventory mismatch. Reconcile source now surfaces partial failures and ownership lookup errors fail closed. A fresh comparison on 2026-12-24 confirms the deployed v11 source differs from this branch: repository-only cleanup references for `video_view_events`, `shop_campaigns`, and `content_reports` were not present in the fetched live source. The live v11 source also selects `posted_songs.video_url` in both reconciliation and direct-delete reads, while this repository branch omitted that column even though the shared media-key collector supports `video_url`; that omission would skip music-video media cleanup. Both repository queries now include `video_url`. Reconcile remaining source drift before any deployment. See [audit](ACCOUNT_CONTENT_DELETION_AUDIT.md). |
| Existing hardening / delete-post source | PR #7 | Draft / separate workstream | Comprehensive repair branch contains cleanup logic not yet verified live. Repository source must not be treated as deployed source. |
| Profile pins and prior delete safety | PR #6 | Open | Review with PR #7 before merge. |

## Safety gates

- Never merge or deploy from this repair task.
- Never perform production deletion or destructive verification.
- Account deletion remains disabled until dependency, media, and retention inventories are complete and the full staging test suite passes.
- Live staging verification is blocked until an isolated staging project with disposable users and media is available.
