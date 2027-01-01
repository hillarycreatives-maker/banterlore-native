-- READ-ONLY preflight queries to run against live Supabase BEFORE applying
-- 20270101150000 or deploying the Edge Functions. Prepared 2027-01-01.
-- They only SELECT. Paste results back into the package notes; fix any
-- mismatch first (the migration itself also fails closed on missing columns).

-- 1. Columns the migration depends on (compare with its preflight list),
--    plus the unknown-shape tables (gifts, invite campaigns, subscriptions).
select table_name, column_name, data_type, udt_name
from information_schema.columns
where table_schema = 'public'
  and table_name in ('virtual_gifts','invite_win_campaigns','invite_win_winners',
                     'badge_subscriptions','badge_purchase_orders','streams',
                     'site_settings','platform_economy_settings','posted_songs',
                     'verification_badges','withdrawal_requests','profiles')
order by table_name, ordinal_position;

-- 2. Exact signatures + bodies of functions this package replaces, calls,
--    or still needs to fix (unlock pricing, artist claim reset, badge
--    identity approval, badge plan config).
select p.proname,
       pg_get_function_identity_arguments(p.oid) as args,
       pg_get_functiondef(p.oid) as definition
from pg_proc p join pg_namespace n on n.oid = p.pronamespace
where n.nspname = 'public'
  and p.proname in ('admin_set_verification_badge','unlock_music_with_coins',
                    'increment_external_post_share','admin_reset_artist_claim',
                    'badge_admin_review_identity',
                    'badge_admin_confirm_payment_identity',
                    'badge_admin_configure_plans','invite_win_create_campaign',
                    'is_platform_admin','is_super_admin','bl_is_finance_admin')
order by p.proname;

-- 3. Who holds which role today (expect 1 row, Hillary, role 'admin'
--    before promotion). Confirm the user_id for the guarded promotion file.
select user_id, role from public.user_roles order by role;

-- 4. stream_key exposure + view definition before revoking.
select table_name, grantee, privilege_type
from information_schema.column_privileges
where table_schema = 'public' and column_name = 'stream_key';
select pg_get_viewdef('public.live_streams'::regclass, true) as live_streams_def;
select polname, polcmd, pg_get_expr(polqual, polrelid) as using_expr
from pg_policy where polrelid = 'public.streams'::regclass;

-- 5. rate_limits shape (verify-admin-pin replacement must keep rate limiting)
--    and current cron jobs / extensions (rates refresh prerequisites).
select column_name, data_type from information_schema.columns
where table_schema = 'public' and table_name = 'rate_limits'
order by ordinal_position;
select jobname, schedule, active from cron.job order by jobname;
select extname from pg_extension where extname in ('pg_cron','pg_net');

-- 6. Current money values that must not change silently on apply.
select coin_to_ksh, gift_receiver_percent, song_unlock_cost_coins,
       song_owner_share_coins, withdrawals_enabled
from public.platform_economy_settings;
select currency_code, reference_rate, configured_rate, adjustment_percent,
       source, effective_at
from public.bl_exchange_rates
where currency_code in ('USD','KES') and is_active
order by currency_code, effective_at desc;
select entitlement_type, count(*) from public.verification_badges
group by entitlement_type;
select status, count(*) from public.invite_win_campaigns group by status;
