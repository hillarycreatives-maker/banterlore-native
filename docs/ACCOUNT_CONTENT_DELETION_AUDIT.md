# Account and content deletion repair audit

Date: 2026-12-24  
Repository branch: `fix/account-content-deletion-20261223`  
Supabase project: `yjninmwqalgwkqbqythw`

## Scope and safety

Repository-side only. Production inspection was read-only. No production rows, users, storage objects, migrations, or functions were changed. No function was deployed. No destructive tests were run.

## Confirmed live state

- Supabase reports `delete-post` ACTIVE at version 11 with JWT verification enabled (observed 2026-12-24).
- The live Edge Function inventory contains no `burn-user` function.
- The live migration ledger ends with `20261222222903 / profile_pins_and_delete_safety`; no account-deletion migration/RPC was identified.
- The live trigger inventory contains no account-deletion trigger.
- The deployed `delete-post` v11 function was retrieved separately from repository source. A fresh comparison confirms the deployed source and this branch's repository source are not byte-identical. The repository branch contains explicit cleanup references for `video_view_events`, `shop_campaigns`, and `content_reports`; those references were not present in the fetched v11 source. This is a source-drift finding only: do not infer that all other logic is identical, and do not deploy until the complete diff and dependencies have been reconciled.
- The native settings flow was previously audited as sign-out-only. No complete account-delete client flow was present in the reviewed scope.

## Database dependency findings (read-only production catalog)

The public schema has a mixed ownership model: many content and interaction rows point to `profiles.id`, while some tables store `auth.users.id` in `user_id`. Foreign keys include CASCADE, SET NULL, and references that are not represented by foreign keys.

- CASCADE relationships include posts, songs, comments, reactions, reposts, favorites, notifications, messages, streams, group membership, and selected financial/engagement tables.
- SET NULL relationships include story authors, notification actors, post-view users, gift transaction post/comment references, and invite-device ledger references.
- `gift_transactions` preserves financial/audit rows while nulling selected content references. These records must not be indiscriminately deleted.
- `notifications.target_user_ids` is an array/polymorphic reference; FK cascade cannot clean it.
- Ownership-bearing tables without an evident FK to `profiles` include `burned_users`, `fcm_tokens`, `live_streams`, `music_video_unlocks`, `notification_rate_limits`, `online_presence`, `photo_item_interactions`, `profile_views`, `public_profiles`, `public_streams`, `saved_accounts`, `security_questions`, `user_activity_summary`, `user_fcm_tokens`, `user_notification_mutes`, `user_streaks`, and `verification_requests`. Their semantics and ID namespace must be mapped before deletion.
- The live storage bucket inventory returned only the private `chat-attachments` bucket. Repository post cleanup references `media-uploads`; this mismatch must be reconciled with actual app uploads and the R2 inventory before destructive cleanup.
- Storage RLS has owner-scoped deletion for `chat-attachments`. A service-role cleanup bypasses RLS and therefore must use a verified per-user object manifest, not broad bucket deletion.

## Account deletion: implementation gate

A direct `auth.admin.deleteUser` call or broad `profiles` delete would be unsafe with this schema. The remaining prerequisites are a complete inventory of user-owned and user-referencing tables, explicit mapping of profile UUIDs versus auth UUIDs, preservation rules for financial/audit/legal records, and a complete Supabase Storage/R2 object manifest. The existing content URL columns are not a complete historical media inventory.

The safe target design is a server-owned deletion job/ledger with unique auth user ID, server-generated job ID, explicit state transitions, and a bounded retryable cleanup manifest. The endpoint must derive the target only from the verified JWT, require recent reauthentication or equivalent server-verifiable confirmation, revoke sessions, reject caller-supplied target IDs, and keep service-role credentials server-side. Final Auth deletion occurs only after cleanup succeeds. Retained financial records are anonymized where appropriate, not blindly deleted.

No speculative account endpoint, migration, RPC, or UI call was added: doing so without the complete dependency and media manifest risks permanent orphaned data or deletion of another user's/shared/financial records.

## delete-post repository repair

The repository source was updated so reconcile query failures and per-record cleanup failures are surfaced as partial failure, rather than silently reported as success. Profile lookup errors now fail closed before authorizing ownership. The soft-deleted post query includes video/audio media columns previously omitted from cleanup selection.

The per-record flow attempts media cleanup before dependent rows and the parent row. Failed media/dependent-row cleanup retains the parent content row so a retry can continue. R2 deletion treats an already-missing object as success. The existing content cleanup still needs a full schema-backed pass over all polymorphic references and a staging test suite.

## Verification and blockers

- Read-only live Edge Function inventory/version check: completed; `delete-post` is ACTIVE v11 with JWT verification enabled.
- Live v11 versus repository source comparison: completed; source drift confirmed. Repository-only cleanup references include `video_view_events`, `shop_campaigns`, and `content_reports`; absent from fetched v11 source. Full reconciliation is outstanding.
- Read-only FK, trigger, ownership-column, storage-bucket and storage-policy inspection: completed.
- Repository source update: committed on this isolated branch.
- Runtime tests for unauthorized deletion, ownership, repeated requests, partial failures, storage and related-record cleanup: not run; no isolated staging project/disposable accounts are available in this task context.
- Account deletion implementation: blocked pending complete ownership/media/retention manifest.
- Live end-to-end verification and deployment: blocked. Do not deploy or run destructive production tests.
