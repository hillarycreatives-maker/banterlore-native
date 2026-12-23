# Banterlore Native — Supabase Migration Reconciliation

Updated: 2026-12-24
Repository: `hillarycreatives-maker/banterlore-native`
Destination branch: `testing/banterlore-final-test-20261223`
Destination SHA at audit: `34e2f9fd83d77b17fea727276bd67228f6c3af0a`
Production project: Banterlore (read-only inspection only)

## Live migration ledger versus repository

- Live production migration ledger: **102 applied migrations**.
- Repository `supabase/migrations` directory: **116 SQL files**.
- **85** repository files match a live migration by migration name, but their filename version prefixes often differ from the production version.
- **31** repository files have no matching migration name in the live ledger. This includes pending migrations and older/legacy files; it is not safe to assume all should be applied.
- **17** live migration entries have no matching source file in the repository. A fresh environment cannot be reproduced from the current migration folder alone.
- Latest live migration: `20261223195730 music_video_delete_integrity`.
- No Supabase development branches are available for staging. The local Supabase CLI is not installed in the working environment.
- No migration was applied, repaired, renamed, or replayed in production.

## Duplicate migration version prefixes

The repository has **20 duplicate version prefixes covering 56 files**. Supabase migration versions must be unique; this requires resolution before a clean migration run.

### `20261111`
- `20261111_invite_verification_system.sql`
- `20261111_purge_all_posts_and_first_post_activation.sql`

### `20261114`
- `20261114_invite_eligibility_and_gateway.sql`
- `20261114_production_security_audit_and_rls.sql`

### `20261118`
- `20261118_banterlore_complete_fixes.sql`
- `20261118_fix_follows_and_notifications.sql`
- `20261118_fix_views_counting.sql`
- `20261118_views_and_photo_interactions.sql`

### `20261124`
- `20261124_fix_artist_music_distribution_and_reset.sql`
- `20261124_fix_livestream_visibility_and_rls.sql`

### `20261218`
- `20261218_lockdown_artist_claim_and_admin_reset.sql`
- `20261218_settings_dashboard_admin_fixes.sql`
- `20261218_shop_orders_and_payments.sql`

### `20261219`
- `20261219_fix_profiles_display_names_and_is_artist.sql`
- `20261219_fix_song_likes_and_comments.sql`

### `20261220`
- `20261220_groups_silent_invites_paystack2.sql`
- `20261220_public_groups_and_join_requests.sql`
- `20261220_unified_feed_rotation.sql`

### `20261222`
- `20261222_fix_group_membership_rls_and_join.sql`
- `20261222_native_group_join_rpc.sql`
- `20261222_native_public_group_join_rpc.sql`
- `20261222_notifications_legacy_type_compatibility.sql`
- `20261222_notifications_shared_header_user_id_nullable.sql`
- `20261222_notify_followers_when_song_is_published.sql`
- `20261222_unified_notification_push_outbox.sql`
- `20261222_z_song_comment_repost_notifications.sql`

### `20261223`
- `20261223_creator_sound_usage_ledger.sql`
- `20261223_creator_upload_idempotency.sql`
- `20261223_creator_upload_moderation_gate.sql`
- `20261223_enforce_post_music_usage.sql`
- `20261223_notify_followers_when_song_is_published.sql`
- `20261223_official_music_clip_usage.sql`
- `20261223_supabase_security_hardening.sql`
- `20261223_use_existing_post_music_usage.sql`

### `20261223200000`
- `20261223200000_invite_win_ip_risk_scoring.sql`
- `20261223200000_show_paused_invite_win_campaign.sql`

### `20261223201000`
- `20261223201000_expose_invite_campaign_finalization_state.sql`
- `20261223201000_remove_legacy_badge_payment_rpc.sql`

### `20261223202000`
- `20261223202000_complete_paused_invite_win_campaigns.sql`
- `20261223202000_enable_monthly_badge_at_ksh_200.sql`

### `20261223204000`
- `20261223204000_add_private_verified_profile_fields.sql`
- `20261223204000_invite_win_finalization_and_payout_guards.sql`

### `20261223205000`
- `20261223205000_badge_monthly_manual_renewal_window.sql`
- `20261223205000_protect_private_profile_fields.sql`

### `20261223207000`
- `20261223207000_protect_date_of_birth_profile_guard.sql`
- `20261223207000_require_paid_badge_order_for_identity.sql`

### `20261223221000`
- `20261223221000_idempotent_badge_subscription_webhooks.sql`
- `20261223221000_music_distribution_upload_security.sql`

### `20261223222000`
- `20261223222000_count_unresolved_badge_refunds_as_inventory.sql`
- `20261223222000_music_web_upload_moderation_compat.sql`

### `20261223223000`
- `20261223223000_music_video_feed_integration.sql`
- `20261223223000_restrict_badge_billing_column_access.sql`

### `20261223230000`
- `20261223230000_block_invite_finalization_with_held_reviews.sql`
- `20261223230000_music_distribution_report_linked_video_fix.sql`

### `20261223232000`
- `20261223232000_add_admin_badge_sales_ledgers.sql`
- `20261223232000_restrict_badge_identity_and_profile_column_access.sql`

## Repository migrations with no live ledger match (31)

- `20261111_invite_verification_system.sql`
- `20261111_purge_all_posts_and_first_post_activation.sql`
- `20261114_invite_eligibility_and_gateway.sql`
- `20261114_production_security_audit_and_rls.sql`
- `20261117_badges_social_notifs_fcm.sql`
- `20261118_banterlore_complete_fixes.sql`
- `20261118_fix_follows_and_notifications.sql`
- `20261118_fix_views_counting.sql`
- `20261118_views_and_photo_interactions.sql`
- `20261119_fix_notifications_follows_and_realtime.sql`
- `20261124_fix_artist_music_distribution_and_reset.sql`
- `20261124_fix_livestream_visibility_and_rls.sql`
- `20261218_lockdown_artist_claim_and_admin_reset.sql`
- `20261218_settings_dashboard_admin_fixes.sql`
- `20261218_shop_orders_and_payments.sql`
- `20261219_fix_profiles_display_names_and_is_artist.sql`
- `20261219_fix_song_likes_and_comments.sql`
- `20261220_groups_silent_invites_paystack2.sql`
- `20261220_public_groups_and_join_requests.sql`
- `20261220_unified_feed_rotation.sql`
- `20261221_dashboard_visits_organic_analytics.sql`
- `20261222_fix_group_membership_rls_and_join.sql`
- `20261222_native_group_join_rpc.sql`
- `20261222_native_public_group_join_rpc.sql`
- `20261222_notify_followers_when_song_is_published.sql`
- `20261222_unified_notification_push_outbox.sql`
- `20261222_z_song_comment_repost_notifications.sql`
- `20261223010000_profile_pin_privacy_and_cleanup.sql`
- `20261223207000_require_paid_badge_order_for_identity.sql`
- `20261223_notify_followers_when_song_is_published.sql`
- `20261223_supabase_security_hardening.sql`

These files must be classified individually as unapplied intended migrations, superseded/legacy files, or missing/replaced history. Do not run them against production to discover which category applies.

## Live migration entries with no matching repository file (17)

- `20261105171658_align_banterlore_backend_contracts.sql` (live ledger name: `align_banterlore_backend_contracts`)
- `20261105171720_harden_banterlore_compatibility_objects.sql` (live ledger name: `harden_banterlore_compatibility_objects`)
- `20261105173041_complete_banterlore_frontend_compatibility.sql` (live ledger name: `complete_banterlore_frontend_compatibility`)
- `20261222112234_notification_push_outbox_and_dispatch_cron.sql` (live ledger name: `notification_push_outbox_and_dispatch_cron`)
- `20261222114244_unify_post_view_cooldown_for_legacy_callers.sql` (live ledger name: `unify_post_view_cooldown_for_legacy_callers`)
- `20261222114355_fix_dashboard_post_view_count_rpc.sql` (live ledger name: `fix_dashboard_post_view_count_rpc`)
- `20261222114718_add_owner_scoped_organic_view_analytics.sql` (live ledger name: `add_owner_scoped_organic_view_analytics`)
- `20261222115814_disable_friend_activity_notifications_and_clear_old_items.sql` (live ledger name: `disable_friend_activity_notifications_and_clear_old_items`)
- `20261222120927_fix_creator_dashboard_total_view_aggregation.sql` (live ledger name: `fix_creator_dashboard_total_view_aggregation`)
- `20261222121036_add_creator_lifetime_engagement_analytics.sql` (live ledger name: `add_creator_lifetime_engagement_analytics`)
- `20261222121832_monetization_organic_views_rolling_90_days.sql` (live ledger name: `monetization_organic_views_rolling_90_days`)
- `20261222131203_add_creator_daily_analytics_rpc.sql` (live ledger name: `add_creator_daily_analytics_rpc`)
- `20261222131207_track_creator_audience_net_growth.sql` (live ledger name: `track_creator_audience_net_growth`)
- `20261222131212_add_video_view_event_cooldown.sql` (live ledger name: `add_video_view_event_cooldown`)
- `20261222131217_gate_creator_monetizable_views.sql` (live ledger name: `gate_creator_monetizable_views`)
- `20261222131221_enable_video_view_realtime.sql` (live ledger name: `enable_video_view_realtime`)
- `20261222144806_revoke_public_private_profile_select.sql` (live ledger name: `revoke_public_private_profile_select`)

These migrations need source recovery or a controlled schema-diff/export workflow. Do not fabricate replacement SQL from their names.

## Repository files matching applied production migrations (85)

The following source files match production migration names, but their repository filename prefix is not necessarily the version recorded in production. The mapping below is based on exact/suffix name matching only; it is not a checksum comparison of the SQL that was applied.

| Repository filename | Live applied version | Live migration name |
|---|---|---|
| `20261222150852_harden_creator_audience_trigger_and_private_profile_rpcs.sql` | `20261222150852` | `harden_creator_audience_trigger_and_private_profile_rpcs` |
| `20261222151326_count_registered_organic_views_for_creator_eligibility.sql` | `20261222151326` | `count_registered_organic_views_for_creator_eligibility` |
| `20261222151613_cap_automatic_recommendations_at_two_per_24h.sql` | `20261222151613` | `cap_automatic_recommendations_at_two_per_24h` |
| `20261222151700_serialize_automatic_notification_daily_cap.sql` | `20261222151700` | `serialize_automatic_notification_daily_cap` |
| `20261222152022_fix_recursive_role_and_group_rls_policies.sql` | `20261222152022` | `fix_recursive_role_and_group_rls_policies` |
| `20261222152554_restrict_group_membership_rls_helper_to_self.sql` | `20261222152554` | `restrict_group_membership_rls_helper_to_self` |
| `20261222222903_profile_pins_and_delete_safety.sql` | `20261222222903` | `profile_pins_and_delete_safety` |
| `20261222_notifications_legacy_type_compatibility.sql` | `20261222110127` | `notifications_legacy_type_compatibility` |
| `20261222_notifications_shared_header_user_id_nullable.sql` | `20261222110057` | `notifications_shared_header_user_id_nullable` |
| `20261223160000_invite_win_and_badge_entitlements.sql` | `20261223145055` | `invite_win_and_badge_entitlements` |
| `20261223160500_configure_monthly_badge_pricing.sql` | `20261223145230` | `configure_monthly_badge_pricing` |
| `20261223161000_badge_checkout_and_identity_workflow.sql` | `20261223145601` | `badge_checkout_and_identity_workflow` |
| `20261223162000_badge_entitlement_lifecycle.sql` | `20261223145716` | `badge_entitlement_lifecycle` |
| `20261223163000_invite_win_campaign_controls_and_eligibility.sql` | `20261223150410` | `invite_win_campaign_controls_and_eligibility` |
| `20261223164000_badge_mpesa_manual_and_period_renewals.sql` | `20261223150516` | `badge_mpesa_manual_and_period_renewals` |
| `20261223165000_badge_manual_payment_identity_review.sql` | `20261223150748` | `badge_manual_payment_identity_review` |
| `20261223170000_badge_subscription_secret_storage.sql` | `20261223150829` | `badge_subscription_secret_storage` |
| `20261223172000_security_onboarding_and_handle_workflows.sql` | `20261223151523` | `security_onboarding_and_handle_workflows` |
| `20261223173000_identity_submission_compatibility.sql` | `20261223151558` | `identity_submission_compatibility` |
| `20261223174000_invite_win_realtime_leaderboard.sql` | `20261223151706` | `invite_win_realtime_leaderboard` |
| `20261223175000_private_profile_rpc_and_device_link_cleanup.sql` | `20261223152102` | `private_profile_rpc_and_device_link_cleanup` |
| `20261223180000_creator_onboarding_expiry.sql` | `20261223152208` | `creator_onboarding_expiry` |
| `20261223180127_allow_service_role_creator_upload_music.sql` | `20261223180127` | `allow_service_role_creator_upload_music` |
| `20261223180229_restrict_creator_music_trigger_rpc.sql` | `20261223180229` | `restrict_creator_music_trigger_rpc` |
| `20261223181000_badge_subscription_payment_history.sql` | `20261223152627` | `badge_subscription_payment_history` |
| `20261223182000_secure_subscription_event_handling.sql` | `20261223152740` | `secure_subscription_event_handling` |
| `20261223183000_subscription_invoice_idempotency.sql` | `20261223152846` | `subscription_invoice_idempotency` |
| `20261223184000_pending_subscription_secret_storage.sql` | `20261223152909` | `pending_subscription_secret_storage` |
| `20261223185000_creator_onboarding_assessment_and_monetization_gate.sql` | `20261223153136` | `creator_onboarding_assessment_and_monetization_gate` |
| `20261223190000_badge_identity_and_onboarding_integrity.sql` | `20261223160357` | `badge_identity_and_onboarding_integrity` |
| `20261223191000_sync_verification_profile_entitlements.sql` | `20261223160531` | `sync_verification_profile_entitlements` |
| `20261223192000_gate_monetization_on_onboarding.sql` | `20261223160943` | `gate_monetization_on_onboarding` |
| `20261223193000_retire_legacy_invitation_system.sql` | `20261223161024` | `retire_legacy_invitation_system` |
| `20261223194000_remove_legacy_onboarding_rpc_overload.sql` | `20261223161549` | `remove_legacy_onboarding_rpc_overload` |
| `20261223195000_badge_refund_ledger.sql` | `20261223161739` | `badge_refund_ledger` |
| `20261223196000_recreate_paystack_plan_when_price_changes.sql` | `20261223161837` | `recreate_paystack_plan_when_price_changes` |
| `20261223197000_fix_monthly_price_plan_audit.sql` | `20261223161946` | `fix_monthly_price_plan_audit` |
| `20261223198000_drop_legacy_invitation_functions.sql` | `20261223162216` | `drop_legacy_invitation_functions` |
| `20261223199000_lock_invite_win_results_after_finalization.sql` | `20261223162519` | `lock_invite_win_results_after_finalization` |
| `20261223200000_invite_win_ip_risk_scoring.sql` | `20261223180441` | `invite_win_ip_risk_scoring` |
| `20261223200000_show_paused_invite_win_campaign.sql` | `20261223162600` | `show_paused_invite_win_campaign` |
| `20261223201000_expose_invite_campaign_finalization_state.sql` | `20261223170405` | `20261223201000_expose_invite_campaign_finalization_state` |
| `20261223201000_remove_legacy_badge_payment_rpc.sql` | `20261223162821` | `remove_legacy_badge_payment_rpc` |
| `20261223202000_complete_paused_invite_win_campaigns.sql` | `20261223162920` | `complete_paused_invite_win_campaigns` |
| `20261223202000_enable_monthly_badge_at_ksh_200.sql` | `20261223171240` | `20261223202000_enable_monthly_badge_at_ksh_200` |
| `20261223203000_start_creator_onboarding_after_badge_activation.sql` | `20261223163201` | `start_creator_onboarding_after_badge_activation` |
| `20261223204000_add_private_verified_profile_fields.sql` | `20261223163150` | `add_private_verified_profile_fields` |
| `20261223204000_invite_win_finalization_and_payout_guards.sql` | `20261223180633` | `invite_win_finalization_and_payout_guards` |
| `20261223205000_badge_monthly_manual_renewal_window.sql` | `20261223180941` | `badge_monthly_manual_renewal_window` |
| `20261223205000_protect_private_profile_fields.sql` | `20261223163226` | `protect_private_profile_fields` |
| `20261223206000_preserve_admin_profile_verification_controls.sql` | `20261223163452` | `preserve_admin_profile_verification_controls` |
| `20261223207000_protect_date_of_birth_profile_guard.sql` | `20261223164124` | `protect_date_of_birth_profile_guard` |
| `20261223208000_enforce_no_ai_on_onboarding_completion.sql` | `20261223164331` | `enforce_no_ai_on_onboarding_completion` |
| `20261223212000_badge_admin_permanent_pricing.sql` | `20261223181322` | `badge_admin_permanent_pricing` |
| `20261223213000_guard_invite_win_registration_after_finalization.sql` | `20261223181539` | `guard_invite_win_registration_after_finalization` |
| `20261223214000_prevent_overlapping_badge_entitlements.sql` | `20261223181650` | `prevent_overlapping_badge_entitlements` |
| `20261223215000_enforce_paid_badge_identity_submission.sql` | `20261223182011` | `enforce_paid_badge_identity_submission` |
| `20261223220000_badge_refund_order_states.sql` | `20261223182216` | `badge_refund_order_states` |
| `20261223221000_idempotent_badge_subscription_webhooks.sql` | `20261223182910` | `idempotent_badge_subscription_webhooks` |
| `20261223221000_music_distribution_upload_security.sql` | `20261223191922` | `music_distribution_upload_security` |
| `20261223221500_music_admin_pending_release_visibility.sql` | `20261223192134` | `music_admin_pending_release_visibility` |
| `20261223222000_count_unresolved_badge_refunds_as_inventory.sql` | `20261223183050` | `count_unresolved_badge_refunds_as_inventory` |
| `20261223222000_music_web_upload_moderation_compat.sql` | `20261223192536` | `music_web_upload_moderation_compat` |
| `20261223223000_music_video_feed_integration.sql` | `20261223193158` | `music_video_feed_integration` |
| `20261223223000_restrict_badge_billing_column_access.sql` | `20261223184047` | `restrict_badge_billing_column_access` |
| `20261223223600_music_distribution_private_masters_admin_report.sql` | `20261223193800` | `music_distribution_private_masters_admin_report` |
| `20261223224000_restrict_identity_review_state_transitions.sql` | `20261223184319` | `restrict_identity_review_state_transitions` |
| `20261223225000_restrict_invite_public_column_access.sql` | `20261223184452` | `restrict_invite_public_column_access` |
| `20261223225500_allow_payment_history_row_ids.sql` | `20261223184650` | `allow_payment_history_row_ids` |
| `20261223230000_block_invite_finalization_with_held_reviews.sql` | `20261223185043` | `block_invite_finalization_with_held_reviews` |
| `20261223230000_music_distribution_report_linked_video_fix.sql` | `20261223194821` | `music_distribution_report_linked_video_fix` |
| `20261223231000_only_publish_draft_invite_campaigns.sql` | `20261223185131` | `only_publish_draft_invite_campaigns` |
| `20261223231500_music_video_audit_linked_releases.sql` | `20261223195320` | `music_video_audit_linked_releases` |
| `20261223232000_add_admin_badge_sales_ledgers.sql` | `20261223185630` | `add_admin_badge_sales_ledgers` |
| `20261223232000_restrict_badge_identity_and_profile_column_access.sql` | `20261223190110` | `restrict_badge_identity_and_profile_column_access` |
| `20261223233000_music_video_delete_integrity.sql` | `20261223195730` | `music_video_delete_integrity` |
| `20261223235000_music_distribution_public_approval_policy.sql` | `20261223195143` | `music_distribution_public_approval_policy` |
| `20261223235500_music_can_view_song_invoker.sql` | `20261223195322` | `music_can_view_song_invoker` |
| `20261223235600_music_can_view_song_invoker_auth_guard.sql` | `20261223195424` | `music_can_view_song_invoker_auth_guard` |
| `20261223_creator_sound_usage_ledger.sql` | `20261223155904` | `creator_sound_usage_ledger` |
| `20261223_creator_upload_idempotency.sql` | `20261223160036` | `creator_upload_idempotency` |
| `20261223_creator_upload_moderation_gate.sql` | `20261223142914` | `creator_upload_moderation_gate` |
| `20261223_enforce_post_music_usage.sql` | `20261223143039` | `enforce_post_music_usage` |
| `20261223_official_music_clip_usage.sql` | `20261223143015` | `official_music_clip_usage` |
| `20261223_use_existing_post_music_usage.sql` | `20261223161358` | `use_existing_post_music_usage` |

**Do not replay these migrations.** Their SQL contents cannot be proven identical to the applied production SQL from the migration ledger alone. Before aligning filenames, recover the original applied migration files or compare against a verified database dump / migration archive.

## Live schema and security findings

Read-only production inspection confirmed:

1. `profiles.name_last_changed_at` is absent, but the live `update_user_identity(uuid,text,text)` function references it. The identity update RPC can therefore fail when it executes the missing-column query/update.
2. `can_view_song(text)` currently checks active/moderation status and blocking, but does not check whether the artist profile is private.
3. The current `posted_songs_public_read_distributed` SELECT policy exposes active, approved songs with an audio URL without checking private-profile visibility.
4. `profile_pinned_content` has a public SELECT policy with `USING (true)`; private-profile pins are not protected by the current live policy.
5. `groups` currently has a SELECT policy `groups_select_member_or_public` with `USING (true)`, so private group metadata is exposed by that policy.
6. `group_join_requests_update_admin` currently allows the requester to update their own row, including status; the intended hardening migration replaces this with admin-only update and allows requester cancellation through DELETE.
7. `approve_group_join_request(uuid)` is SECURITY DEFINER and currently executable by `anon`; the hardening migration revokes anon execution.
8. `user_posts.title`, `streams.updated_at`, and `profiles.name_last_changed_at` are absent from the live schema. `posted_songs.is_published` is also absent; `user_posts.is_published` exists.
9. The profile privacy/pin migration `20261223010000_profile_pin_privacy_and_cleanup.sql` is not in the live migration ledger. It adds the missing cooldown column, fixes `can_view_song`, protects pin reads, and adds atomic post/song pin updates.
10. The security migration `20261223_supabase_security_hardening.sql` is not in the live migration ledger. Its two malformed dollar-quote blocks have been corrected in repository source. Live function signatures and key text-replacement markers were checked and matched, but the migration has not been parser-tested or applied.

## Notification outbox deployment state

- `pg_cron` and `pg_net` are installed.
- Active cron job 1 runs every minute and calls `notification-push-dispatch` using the Vault secret `push_dispatch_token`.
- The live project has `notification-push-dispatch` v2; the repository source has the safer `UNREGISTERED`-only FCM token deletion behavior, while deployed v2 still deletes on `INVALID_ARGUMENT`.
- `dispatch-notification-outbox` is present in repository source but is not listed as a deployed Edge Function.
- The active cron schedule is every minute, not the desired 30-second cadence.
- No Edge Function was deployed or changed in production.

## Safe next steps

1. Recover the missing 17 applied migration sources from the original deployment archive or a controlled schema export.
2. Classify the 31 unmatched repository migrations; do not assume they are all pending.
3. Use the Supabase CLI to reconcile unique migration versions and verify the exact applied-file mapping in a disposable/staging project.
4. Run SQL parser, role, RLS, and regression tests in staging before any production migration.
5. Apply the profile privacy and security migrations only after staging validation and explicit approval.
6. Deploy Edge Function source changes only after independent review and explicit approval.

## Additional live RLS and view-tracking findings (2026-12-24)

A second read-only policy audit found the following live policies. PostgreSQL combines permissive policies with OR, so a permissive `USING (true)` policy overrides narrower visibility policies on the same command.

### Confirmed permissive policies that defeat visibility checks

- `comments`: `bl_comments_select_all` and `comments_select_all` both grant public SELECT with `USING (true)`, overriding the target-visibility policies.
- `reactions`: `bl_reactions_select_all` and `reactions_select_all` grant public SELECT with `USING (true)`, overriding target-visibility checks.
- `reposts`: `reposts_select_all` grants public SELECT with `USING (true)`, overriding the visible-parent policies.
- `post_views`: `bl_post_views_insert_any` allows anon/authenticated INSERT with `WITH CHECK (true)`; `bl_post_views_select_all` and `post_views_select_all` allow public SELECT with `USING (true)`.
- `groups`: `groups_select_member_or_public` still has `USING (true)`, exposing private group metadata.
- `profile_pinned_content`: `Profile pins are publicly readable` still has `USING (true)`.
- `posted_songs`: the public distributed-song policy checks active/approved/audio URL but not private-profile visibility.
- `group_join_requests`: `group_join_requests_update_admin` still permits the requester to update their own row, including the status field, so self-approval remains possible.

### Policies that were appropriately scoped in the same audit

- `notifications` SELECT is recipient/admin scoped through `user_notifications`.
- `user_notifications` SELECT/UPDATE/DELETE policies are recipient/profile-ID scoped or admin scoped.
- `video_view_events` has an owner/admin SELECT policy and no direct INSERT policy; direct client inserts are default-denied.
- The `chat-attachments` Storage bucket is private. Its read policy checks chat participation; upload and delete policies are owner/path scoped.

### View RPC behavior

- `record_post_view(text,uuid,text,text,boolean)` is SECURITY DEFINER and executable by anon/authenticated. It derives the authenticated viewer from `auth.uid()`, supports a device ID for anonymous viewers, excludes self-views, derives active boost attribution server-side, deduplicates for 30 minutes, and writes to `post_views`. The legacy UUID overload routes to this canonical function.
- `get_posts_view_counts(uuid[])` is SECURITY DEFINER and executable by anon/authenticated. It returns aggregate counts, but its current live definition uses `search_path=public` and does not itself enforce that each requested post is visible.
- `record_video_view(text,uuid,text,text,boolean)` is SECURITY DEFINER and executable by anon/authenticated. It derives authenticated identity and boost attribution, deduplicates for 60 seconds and caps time per hour, but it accepts any positive client-supplied watch duration and resolves only post/song owners, not streams.
- `record_video_view_event` is service-only, enforces a 30-second minimum and a 30-minute dedupe window. `video_view_events` has owner-scoped reads and no direct insert policy.
- The app bundle's direct table-insert fallback for `video_view_events` has been removed from the destination source. It now logs the RPC failure instead.
- The restored `track-video-view` source adds stream owner resolution and visibility checks, but production remains at v1 and no deployment was performed. The active app bundle retains the boost-aware `record_video_view` RPC for compatibility. Server-side proof of actual playback duration remains unresolved.

### Admin music report

- Production already has `get_music_distribution_admin_report()`, SECURITY DEFINER with an empty search path, executable by authenticated users and not anon; it checks platform-admin status.
- The report returns audio release status/private-master counts, linked music-video status/private-master counts, unlock totals and recent audit rows.
- The destination now has a read-only **Music Reports** tab in Native Admin Center connected to this RPC.
- The current RPC does not return current audio/video pricing fields. The pricing portion of the requested admin report remains incomplete; no migration was created or applied to extend it.

### Migration safety

All of these findings are read-only production observations. The profile/privacy and security migrations remain unapplied. Do not apply or replay migrations until a disposable staging branch exists and the migration version/source reconciliation is complete.
