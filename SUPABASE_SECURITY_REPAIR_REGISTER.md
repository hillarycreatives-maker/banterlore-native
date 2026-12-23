# Banterlore Supabase Security Repair Register

**Project:** `yjninmwqalgwkqbqythw`  
**Repository base:** `testing/banterlore-internal-test`  
**Repair branch:** `fix/supabase-security-hardening-20261223`  
**Environment boundary:** Production inspected read-only. No production SQL, migrations, settings changes, or Edge Function deployments were performed.

## Evidence captured (2026-12-23)

- Live Supabase security advisor: 14 RLS-enabled tables without policies; 3 mutable function search paths; 52 SECURITY DEFINER functions executable by anon/PUBLIC.
- Live performance advisor: 22 unindexed foreign-key findings, 29 auth/RLS initialization-plan warnings, 27 unused-index warnings, 51 multiple-permissive-policy findings, 12 duplicate-index findings, and 1 Auth DB connection-strategy finding. These are performance/maintenance findings, not automatically vulnerabilities. No index was dropped or created without workload/constraint verification. The migration removes overlapping SELECT policies only on the specifically audited tables.
- Confirmed unrestricted SELECT policies: `profiles`, `comments`, `groups`, `post_views`, `reactions`, and `reposts`. Follows also require visibility review.
- `get_public_profile(uuid)` did not filter private profiles.
- `group_join_requests_update_admin` admitted the requester in both USING and WITH CHECK.
- `get_dynamic_trending_bundle(uuid,uuid[])` trusted `p_viewer_id`, included posts without publication/moderation/visibility filters, and derived hashtags from similarly insufficiently filtered posts.
- `can_view_post(text)` did not reject unpublished posts for non-owners.
- `get_posts_view_counts(uuid[])` could return aggregate view counts for arbitrary post IDs without checking target visibility.
- `post_views` also had a permissive INSERT policy; direct writes could supply arbitrary viewer/device fields. Existing SECURITY DEFINER `record_post_view` overloads derive authenticated identity from `auth.uid()` and are the intended write path.
- `approve_group_join_request(uuid)` performed an administrator check, but its policy/RPC boundary needed hardening against self-approval and anonymous invocation.
- `record_device_invite_install(text,text)` accepts caller-supplied inviter and device hash. No cryptographic proof/attestation is present in the inspected implementation. A safe complete fix requires a trusted signed invite/install assertion and a compatible client/server flow; do not claim this is solved by validating UUID syntax.
- RLS-without-policy advisor examples include internal/operational tables (notification queues, rate limits, verification requests, security questions, etc.). They are currently deny-by-default under RLS; likely service-role/trigger-only surfaces, but each still needs owner confirmation before a policy is added.
- Duplicate-index and unindexed-FK findings require full constraint/index definitions and workload review before destructive index changes.
- Leaked-password protection is an Auth dashboard setting; this task did not change production Auth settings.

## Repository implementation

Migration: `supabase/migrations/20261223_supabase_security_hardening.sql`

It replaces permissive SELECT policies on the reviewed social/content tables, gates profile RPC visibility, prevents requester status updates, adds a safe post-view aggregate RPC, hardens the three mutable search paths, tightens the approval RPC, and rewrites trending viewer/visibility filters with fail-closed source-shape checks.

## Explicitly unresolved / blocked

1. **Staging execution and integration tests:** no staging project/database was made available. Migration remains unapplied. Validate every migration statement against a disposable/staging clone before deployment.
2. **Invite install proof:** needs signed server-issued invite token and platform/device attestation or equivalent anti-abuse proof; a client-provided hash is not proof.
3. **52 SECURITY DEFINER advisor findings:** do not blanket-revoke. The full function inventory and each caller contract must be reviewed; this batch hardens the identified approval function only.
4. **14 RLS-without-policy tables:** preserve deny-by-default until each table's intended client access is documented.
5. **29 performance findings, duplicate indexes, unindexed FKs:** require per-finding plans, cardinality and workload evidence; avoid blanket changes.
6. **Leaked password protection:** verify and enable through a controlled Auth configuration change after staging validation.

## Required staging test matrix

- Anonymous user cannot select private profile rows or retrieve them via `get_public_profile`.
- Profile owner can retrieve their own private profile; public profile discovery still works.
- Phone, date-of-birth, device hash and FCM token are not granted to anon/authenticated clients.
- Comment reads fail whenever the parent post/song/story/chapter is not visible.
- Anonymous discovery returns public groups only; private groups are visible to members/admins.
- Raw `post_views` reads fail for anon/authenticated; `get_post_view_count` returns only an aggregate for viewable content.
- Reactions/reposts/follows cannot expose activity for inaccessible targets.
- Requester cannot approve/decline by UPDATE or approval RPC; requester can cancel pending request; group admin can approve/decline.
- Caller-supplied trending viewer UUID has no effect; private, unpublished, muted, unapproved and inaccessible posts never enter results.
- All RPC grants are tested under anon/authenticated/service_role identities.
- Verify no unintended regressions in feed, search, profile, groups, comments and analytics.

## Deployment state

**BLOCKED — staging validation required.** No merge, production mutation, migration execution, or deployment was performed.
