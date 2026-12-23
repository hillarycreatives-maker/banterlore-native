# Banterlore repair register

Updated: 2026-12-23

| Area | Branch / PR | Status | Notes |
|---|---|---|---|
| Account and content deletion | `fix/account-content-deletion-20261223` (draft PR pending) | Partial; account deletion blocked | Confirmed live `delete-post` v7; no live `burn-user`, account-deletion RPC, or deletion trigger. Read-only catalog audit found mixed profile/auth ID ownership, non-FK references, polymorphic arrays, financial records, and a storage inventory mismatch. Reconcile now surfaces partial failures and ownership lookup errors fail closed. See [audit](ACCOUNT_CONTENT_DELETION_AUDIT.md). |
| Existing hardening / delete-post source | PR #7 | Draft / separate workstream | Comprehensive repair branch contains cleanup logic not yet verified live. Repository source must not be treated as deployed source. |
| Profile pins and prior delete safety | PR #6 | Open | Review with PR #7 before merge. |

## Safety gates

- Never merge or deploy from this repair task.
- Never perform production deletion or destructive verification.
- Account deletion remains disabled until dependency, media, and retention inventories are complete and the full staging test suite passes.
- Live staging verification is blocked until an isolated staging project with disposable users and media is available.
