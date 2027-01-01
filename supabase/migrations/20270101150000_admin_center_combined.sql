-- BanterLore Admin Center combined wiring (prepared 2027-01-01, NOT applied)
-- Supersedes work/admin-center-fix 20270101140000 (do not apply both).
-- Decisions built in: existing Admin Center only; super-admin only for every
-- new writer/reader here (Hillary); payout approve/reject; exchange rates
-- auto-refresh (service RPC) + super-admin adjustment; Invite & Win defaults
-- KSh 50,000 pool / 5 referrals; badge holders granted-vs-purchased and
-- monthly-vs-permanent.
-- Additive + idempotent. Whole file is one transaction: the preflight below
-- fails closed (nothing changes) if the live schema differs from the audit
-- evidence in admin-center-audit-2027-01-01.md / notes-supabase.md.
-- Apply order: after 20270101130000_stops2_5_combined.sql. Promote Hillary
-- to super_admin FIRST (see 20270101151000 guarded file) or she is locked
-- out of these RPCs by design.

begin;

-- ---------------------------------------------------------------- preflight
do $$
declare
  v_missing text;
begin
  select string_agg(req.tbl || '.' || req.col, ', ' order by req.tbl, req.col)
    into v_missing
  from (values
    ('platform_economy_settings','id'),('platform_economy_settings','coin_to_ksh'),
    ('platform_economy_settings','gift_receiver_percent'),
    ('platform_economy_settings','song_unlock_cost_coins'),
    ('platform_economy_settings','song_owner_share_coins'),
    ('platform_economy_settings','movie_creator_pool_percent'),
    ('platform_economy_settings','withdrawals_enabled'),
    ('site_settings','key'),('site_settings','value'),
    ('virtual_gifts','id'),
    ('streams','id'),('streams','stream_key'),
    ('verification_badges','id'),('verification_badges','user_id'),
    ('verification_badges','granted_by'),('verification_badges','granted_at'),
    ('verification_badges','entitlement_type'),('verification_badges','expires_at'),
    ('verification_badges','purchase_order_id'),('verification_badges','notes'),
    ('withdrawal_requests','id'),('withdrawal_requests','user_id'),
    ('withdrawal_requests','payout_account_id'),('withdrawal_requests','status'),
    ('withdrawal_requests','amount_usd'),('withdrawal_requests','amount_local'),
    ('withdrawal_requests','currency_code'),('withdrawal_requests','provider_reference'),
    ('withdrawal_requests','failure_reason'),('withdrawal_requests','created_at'),
    ('withdrawal_requests','updated_at'),
    ('creator_payout_accounts','id'),('creator_payout_accounts','masked_destination'),
    ('creator_payout_accounts','provider'),('creator_payout_accounts','country_code'),
    ('creator_payout_accounts','verification_status'),
    ('profiles','user_id'),('profiles','username'),('profiles','display_name'),
    ('user_roles','user_id'),('user_roles','role'),
    ('admin_audit_logs','actor_id'),('admin_audit_logs','actor_roles'),
    ('admin_audit_logs','action'),('admin_audit_logs','target_type'),
    ('admin_audit_logs','target_count'),('admin_audit_logs','title'),
    ('admin_audit_logs','metadata'),
    ('bl_exchange_rates','currency_code'),('bl_exchange_rates','reference_rate'),
    ('bl_exchange_rates','configured_rate'),('bl_exchange_rates','adjustment_percent'),
    ('bl_exchange_rates','source'),('bl_exchange_rates','effective_at'),
    ('bl_exchange_rates','is_active'),('bl_exchange_rates','change_reason'),
    ('bl_exchange_rates','created_at'),('bl_exchange_rates','created_by'),
    ('bl_exchange_rates','source_updated_at'),
    ('bl_currency_catalog','currency_code'),('bl_currency_catalog','is_active'),
    ('bl_currency_catalog','rate_status'),
    ('posted_songs','id'),('posted_songs','is_active'),
    ('posted_songs','moderation_status'),
    ('coin_transactions','id'),
    ('invite_win_campaigns','id')
  ) as req(tbl, col)
  where not exists (
    select 1 from information_schema.columns c
    where c.table_schema = 'public' and c.table_name = req.tbl
      and c.column_name = req.col);
  if v_missing is not null then
    raise exception 'Admin Center migration preflight: missing columns: %', v_missing
      using errcode = '42703';
  end if;

  -- admin_set_verification_badge is replaced below; refuse to create an
  -- overload if the live signature is not (uuid, boolean, text).
  if exists (
    select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public' and p.proname = 'admin_set_verification_badge'
      and pg_get_function_identity_arguments(p.oid) <> 'p_target_user_id uuid, p_grant boolean, p_badge_type text'
      and pg_get_function_identity_arguments(p.oid) <> 'uuid, boolean, text'
  ) then
    raise exception 'admin_set_verification_badge live signature differs; inspect pg_get_function_identity_arguments before applying'
      using errcode = '42703';
  end if;
end $$;

-- ------------------------------------------------------------- super admin
-- Decision: Admin Center access is Hillary as super_admin only for now.
-- Every new RPC in this file gates on this, NOT is_platform_admin()
-- (admin+super_admin) and NOT bl_is_finance_admin().
create or replace function public.bl_is_super_admin()
returns boolean language sql stable security definer set search_path = ''
as $$
  select exists (
    select 1 from public.user_roles
    where user_id = auth.uid() and role = 'super_admin')
$$;
revoke all on function public.bl_is_super_admin() from public, anon;
grant execute on function public.bl_is_super_admin() to authenticated;

create or replace function public.bl_require_super_admin()
returns void language plpgsql stable security definer set search_path = ''
as $$
begin
  if not public.bl_is_super_admin() then
    raise exception 'Super administrator privileges required' using errcode = '42501';
  end if;
end $$;
revoke all on function public.bl_require_super_admin() from public, anon, authenticated;

create or replace function public.bl_admin_audit(
  p_action text, p_target_type text, p_title text, p_metadata jsonb)
returns void language plpgsql security definer set search_path = ''
as $$
begin
  insert into public.admin_audit_logs
    (actor_id, actor_roles, action, target_type, target_count, title, metadata)
  values (auth.uid(), array['super_admin'], p_action, p_target_type, 1,
          p_title, coalesce(p_metadata, '{}'::jsonb));
end $$;
revoke all on function public.bl_admin_audit(text,text,text,jsonb)
  from public, anon, authenticated;

-- ---------------------------------------------------------- safety: columns
-- Unblocks unlock_music_with_coins (inserts coin_transactions.status) and
-- increment_external_post_share song branch (posted_songs.shares_count).
alter table public.coin_transactions
  add column if not exists status text not null default 'completed';
alter table public.posted_songs
  add column if not exists shares_count bigint not null default 0;

-- ------------------------------------------- safety: stream_key not public
-- Audit: streams has public SELECT true + anon column grant incl stream_key;
-- live_streams view repeats it. Revoke the column everywhere client-facing.
-- NOTE: owners/hosts must read their own key via a definer RPC or Edge
-- Function after this (see docs/SAFETY_FIXES.md); rotate existing keys,
-- they have been publicly readable.
-- A column-level REVOKE does nothing while a table-level SELECT grant
-- exists, so: revoke table SELECT, then re-grant every column EXCEPT
-- stream_key. RLS policies still apply on top. (Future columns added to
-- streams will need an explicit grant — deliberate fail-closed.)
do $$
declare v_rel text; v_cols text;
begin
  foreach v_rel in array array['streams', 'live_streams'] loop
    if exists (select 1 from information_schema.columns
               where table_schema = 'public' and table_name = v_rel
                 and column_name = 'stream_key') then
      select string_agg(quote_ident(column_name), ', ' order by ordinal_position)
        into v_cols
      from information_schema.columns
      where table_schema = 'public' and table_name = v_rel
        and column_name <> 'stream_key';
      execute format('revoke select on public.%I from anon, authenticated', v_rel);
      execute format('grant select (%s) on public.%I to anon, authenticated',
                     v_cols, v_rel);
    end if;
  end loop;
end $$;

-- Owner-only stream key read (replacement path for hosts).
create or replace function public.get_own_stream_key(p_stream_id text)
returns text language plpgsql stable security definer set search_path = ''
as $$
declare v_key text; v_owner uuid;
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  -- owner column name is not in audit evidence; resolve dynamically.
  select (to_jsonb(s) ->> 'stream_key'),
         coalesce((to_jsonb(s) ->> 'user_id')::uuid,
                  (to_jsonb(s) ->> 'host_id')::uuid,
                  (to_jsonb(s) ->> 'owner_id')::uuid)
    into v_key, v_owner
  from public.streams s where s.id::text = p_stream_id;
  if not found then raise exception 'Stream not found' using errcode = 'P0002'; end if;
  if v_owner is distinct from auth.uid() and not public.bl_is_super_admin() then
    raise exception 'Not your stream' using errcode = '42501';
  end if;
  return v_key;
end $$;
revoke all on function public.get_own_stream_key(text) from public, anon;
grant execute on function public.get_own_stream_key(text) to authenticated;

-- ------------------------------------------------------------- economy writer
-- platform_economy_settings is a singleton (id=1): update, never insert.
-- Supersedes the coin-only admin_set_economy_settings from stops2-5 for the
-- Admin Center panel; both may coexist (different names/signatures).
create or replace function public.admin_update_economy_settings(
  p_coin_to_ksh numeric default null,
  p_gift_receiver_percent numeric default null,
  p_song_unlock_cost_coins numeric default null,
  p_song_owner_share_coins numeric default null,
  p_movie_creator_pool_percent numeric default null,
  p_withdrawals_enabled boolean default null,
  p_reason text default null,
  p_finance_confirmation boolean default false
) returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_row public.platform_economy_settings%rowtype; v_count int;
begin
  perform public.bl_require_super_admin();
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode = '42501';
  end if;
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  if p_coin_to_ksh is not null and (p_coin_to_ksh <= 0 or p_coin_to_ksh > 100) then
    raise exception 'coin_to_ksh out of bounds (0,100]' using errcode = '22023';
  end if;
  if p_gift_receiver_percent is not null
     and (p_gift_receiver_percent < 0 or p_gift_receiver_percent > 100) then
    raise exception 'gift_receiver_percent out of bounds [0,100]' using errcode = '22023';
  end if;
  if p_movie_creator_pool_percent is not null
     and (p_movie_creator_pool_percent < 0 or p_movie_creator_pool_percent > 100) then
    raise exception 'movie_creator_pool_percent out of bounds [0,100]' using errcode = '22023';
  end if;
  if coalesce(p_song_unlock_cost_coins, 0) < 0
     or coalesce(p_song_owner_share_coins, 0) < 0 then
    raise exception 'Song unlock cost/share cannot be negative' using errcode = '22023';
  end if;

  select * into v_row from public.platform_economy_settings order by id limit 1 for update;
  if not found then raise exception 'platform_economy_settings singleton missing'; end if;
  if coalesce(p_song_owner_share_coins, v_row.song_owner_share_coins)
       > coalesce(p_song_unlock_cost_coins, v_row.song_unlock_cost_coins) then
    raise exception 'Song owner share cannot exceed unlock cost' using errcode = '22023';
  end if;

  update public.platform_economy_settings set
    coin_to_ksh = coalesce(p_coin_to_ksh, coin_to_ksh),
    gift_receiver_percent = coalesce(p_gift_receiver_percent, gift_receiver_percent),
    song_unlock_cost_coins = coalesce(p_song_unlock_cost_coins, song_unlock_cost_coins),
    song_owner_share_coins = coalesce(p_song_owner_share_coins, song_owner_share_coins),
    movie_creator_pool_percent = coalesce(p_movie_creator_pool_percent, movie_creator_pool_percent),
    withdrawals_enabled = coalesce(p_withdrawals_enabled, withdrawals_enabled)
  where id = v_row.id;
  get diagnostics v_count = row_count;
  if v_count <> 1 then raise exception 'Economy update touched % rows', v_count; end if;

  perform public.bl_admin_audit('economy.settings.updated', 'platform_economy_settings',
    'Platform economy settings updated',
    jsonb_build_object('reason', p_reason,
      'before', jsonb_build_object('coin_to_ksh', v_row.coin_to_ksh,
        'gift_receiver_percent', v_row.gift_receiver_percent,
        'song_unlock_cost_coins', v_row.song_unlock_cost_coins,
        'song_owner_share_coins', v_row.song_owner_share_coins),
      'after', jsonb_build_object(
        'coin_to_ksh', coalesce(p_coin_to_ksh, v_row.coin_to_ksh),
        'gift_receiver_percent', coalesce(p_gift_receiver_percent, v_row.gift_receiver_percent),
        'song_unlock_cost_coins', coalesce(p_song_unlock_cost_coins, v_row.song_unlock_cost_coins),
        'song_owner_share_coins', coalesce(p_song_owner_share_coins, v_row.song_owner_share_coins))));

  return jsonb_build_object('success', true,
    'settings', (select to_jsonb(e) from public.platform_economy_settings e where e.id = v_row.id),
    -- The enforcing withdrawal switches are bl_financial_policy +
    -- bl_withdrawal_country_settings (admin_set_financial_policy /
    -- admin_set_withdrawal_minimum). This legacy flag alone changes nothing.
    'warning', case when p_withdrawals_enabled is not null
      then 'withdrawals_enabled is not the enforcing switch; use financial policy + country payout settings'
      else null end);
end $$;
revoke all on function public.admin_update_economy_settings(numeric,numeric,numeric,numeric,numeric,boolean,text,boolean) from public, anon;
grant execute on function public.admin_update_economy_settings(numeric,numeric,numeric,numeric,numeric,boolean,text,boolean) to authenticated;

-- --------------------------------------------------------------- site writer
-- site_settings is public-SELECT: never allow secret-looking keys in it.
create or replace function public.admin_set_site_setting(p_key text, p_value jsonb)
returns jsonb language plpgsql security definer set search_path = ''
as $$
begin
  perform public.bl_require_super_admin();
  if p_key is null or p_key !~ '^[a-z][a-z0-9_]{1,63}$' then
    raise exception 'Invalid site setting key' using errcode = '22023';
  end if;
  if p_key ~ '(secret|token|password|api_key|private|credential)' then
    raise exception 'Refusing to store secret-like key in public-read site_settings'
      using errcode = '22023';
  end if;
  if p_value is null then
    raise exception 'Value required (use admin_delete_site_setting to remove)'
      using errcode = '22023';
  end if;
  insert into public.site_settings(key, value) values (p_key, p_value)
  on conflict (key) do update set value = excluded.value;
  perform public.bl_admin_audit('site_setting.updated', 'site_settings',
    'Site setting updated', jsonb_build_object('key', p_key,
      'value_bytes', octet_length(p_value::text)));
  return jsonb_build_object('success', true, 'key', p_key);
end $$;
revoke all on function public.admin_set_site_setting(text,jsonb) from public, anon;
grant execute on function public.admin_set_site_setting(text,jsonb) to authenticated;

create or replace function public.admin_delete_site_setting(p_key text)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_count int;
begin
  perform public.bl_require_super_admin();
  delete from public.site_settings where key = p_key;
  get diagnostics v_count = row_count;
  perform public.bl_admin_audit('site_setting.deleted', 'site_settings',
    'Site setting deleted', jsonb_build_object('key', p_key, 'deleted', v_count));
  return jsonb_build_object('success', true, 'key', p_key, 'deleted', v_count);
end $$;
revoke all on function public.admin_delete_site_setting(text) from public, anon;
grant execute on function public.admin_delete_site_setting(text) to authenticated;

-- ---------------------------------------------------------------- gift writer
-- virtual_gifts column names are not in audit evidence beyond the catalog
-- itself, so the writer is allowlist-dynamic: only known-safe field names
-- that actually exist on the table can be written, values type-cast from
-- jsonb. Unknown keys are rejected, never silently dropped.
create or replace function public.admin_list_virtual_gifts()
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
begin
  perform public.bl_require_super_admin();
  return coalesce((select jsonb_agg(to_jsonb(g)) from public.virtual_gifts g), '[]'::jsonb);
end $$;
revoke all on function public.admin_list_virtual_gifts() from public, anon;
grant execute on function public.admin_list_virtual_gifts() to authenticated;

create or replace function public.admin_upsert_virtual_gift(
  p_id text, p_patch jsonb, p_reason text default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_allowed text[] := array['name','title','description','icon','icon_url',
    'image_url','emoji','price_coins','coin_price','price','cost_coins','coins',
    'is_active','active','sort_order','category','animation_url','receiver_percent'];
  v_cols text; v_vals text; v_assign text; v_bad text; v_new_id text; v_count int;
  v_price numeric;
begin
  perform public.bl_require_super_admin();
  if p_patch is null or jsonb_typeof(p_patch) <> 'object' or p_patch = '{}'::jsonb then
    raise exception 'Gift patch object required' using errcode = '22023';
  end if;
  select string_agg(k, ', ') into v_bad
  from jsonb_object_keys(p_patch) k
  where k <> all (v_allowed)
     or not exists (select 1 from information_schema.columns c
                    where c.table_schema = 'public' and c.table_name = 'virtual_gifts'
                      and c.column_name = k);
  if v_bad is not null then
    raise exception 'Unknown or non-writable gift fields: %', v_bad using errcode = '22023';
  end if;
  v_price := coalesce((p_patch ->> 'price_coins')::numeric,
                      (p_patch ->> 'coin_price')::numeric,
                      (p_patch ->> 'price')::numeric,
                      (p_patch ->> 'cost_coins')::numeric,
                      (p_patch ->> 'coins')::numeric);
  if v_price is not null and v_price <= 0 then
    raise exception 'Gift price must be positive' using errcode = '22023';
  end if;
  if p_patch ? 'name' and length(btrim(coalesce(p_patch ->> 'name', ''))) = 0 then
    raise exception 'Gift name cannot be blank' using errcode = '22023';
  end if;

  select string_agg(quote_ident(c.column_name), ', ' order by c.column_name),
         string_agg(case when c.data_type = 'jsonb'
                    then format('($1 -> %L)', c.column_name)
                    else format('($1 ->> %L)::%s', c.column_name, c.udt_name) end,
                    ', ' order by c.column_name),
         string_agg(case when c.data_type = 'jsonb'
                    then format('%I = ($1 -> %L)', c.column_name, c.column_name)
                    else format('%I = ($1 ->> %L)::%s', c.column_name, c.column_name, c.udt_name) end,
                    ', ' order by c.column_name)
    into v_cols, v_vals, v_assign
  from information_schema.columns c
  where c.table_schema = 'public' and c.table_name = 'virtual_gifts'
    and c.column_name in (select jsonb_object_keys(p_patch));

  if p_id is null or btrim(p_id) = '' then
    execute format('insert into public.virtual_gifts (%s) values (%s) returning id::text',
                   v_cols, v_vals) using p_patch into v_new_id;
  else
    execute format('update public.virtual_gifts set %s where id::text = $2', v_assign)
      using p_patch, p_id;
    get diagnostics v_count = row_count;
    if v_count <> 1 then raise exception 'Gift % not found', p_id using errcode = 'P0002'; end if;
    v_new_id := p_id;
  end if;
  perform public.bl_admin_audit('gift.upserted', 'virtual_gifts', 'Gift catalog updated',
    jsonb_build_object('gift_id', v_new_id, 'fields', (select jsonb_agg(k) from jsonb_object_keys(p_patch) k),
                       'reason', p_reason));
  return jsonb_build_object('success', true, 'gift_id', v_new_id,
    'gift', (select to_jsonb(g) from public.virtual_gifts g where g.id::text = v_new_id));
end $$;
revoke all on function public.admin_upsert_virtual_gift(text,jsonb,text) from public, anon;
grant execute on function public.admin_upsert_virtual_gift(text,jsonb,text) to authenticated;

-- ------------------------------------------------- badge grant fix + holders
-- Replaces the broken grant path (referenced non-existent badge_type column).
-- entitlement_type is the real column: monthly | permanent | legacy.
-- Admin grants default to 'legacy' (standard verified, no monetization
-- pathway) unless the panel explicitly chooses monthly/permanent.
-- Purchased badges (purchase_order_id set) cannot be revoked here; that is
-- the refund flow, so money and entitlement never diverge silently.
create or replace function public.admin_set_verification_badge(
  p_target_user_id uuid, p_grant boolean, p_badge_type text default 'verified')
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_entitlement text; v_existing public.verification_badges%rowtype;
begin
  perform public.bl_require_super_admin();
  if p_target_user_id is null or p_grant is null then
    raise exception 'Target user and grant flag required' using errcode = '22023';
  end if;
  select * into v_existing from public.verification_badges
   where user_id = p_target_user_id for update;

  if p_grant then
    v_entitlement := case lower(coalesce(p_badge_type, 'verified'))
      when 'monthly' then 'monthly'
      when 'permanent' then 'permanent'
      else 'legacy' end;
    if found and v_existing.purchase_order_id is not null then
      raise exception 'User holds a purchased badge; use the badge refund/transfer flow'
        using errcode = '22023';
    end if;
    insert into public.verification_badges
      (user_id, granted_by, granted_at, meets_criteria, notes, entitlement_type, expires_at)
    values (p_target_user_id, auth.uid(), now(), true,
            'Admin-granted (' || coalesce(p_badge_type, 'verified') || ')',
            v_entitlement,
            case when v_entitlement = 'monthly' then now() + interval '30 days' end)
    on conflict (user_id) do update set
      granted_by = excluded.granted_by, granted_at = excluded.granted_at,
      meets_criteria = true, notes = excluded.notes,
      entitlement_type = excluded.entitlement_type, expires_at = excluded.expires_at;
  else
    if not found then
      return jsonb_build_object('success', true, 'changed', false,
                                'note', 'No badge to revoke');
    end if;
    if v_existing.purchase_order_id is not null then
      raise exception 'Purchased badge cannot be revoked here; use the badge refund flow'
        using errcode = '22023';
    end if;
    delete from public.verification_badges where user_id = p_target_user_id;
  end if;

  perform public.bl_admin_audit(
    case when p_grant then 'badge.granted' else 'badge.revoked' end,
    'verification_badges', 'Verification badge ' || case when p_grant then 'granted' else 'revoked' end,
    jsonb_build_object('target_user_id', p_target_user_id, 'badge_type', p_badge_type,
                       'entitlement_type', v_entitlement));
  return jsonb_build_object('success', true, 'changed', true,
    'target_user_id', p_target_user_id, 'granted', p_grant,
    'entitlement_type', v_entitlement);
end $$;
revoke all on function public.admin_set_verification_badge(uuid,boolean,text) from public, anon;
grant execute on function public.admin_set_verification_badge(uuid,boolean,text) to authenticated;

-- Badge holders list: admin-granted vs purchased, monthly vs permanent.
-- Legacy rows (neither purchase_order_id nor granted_by) are labelled
-- legacy_unknown rather than guessed.
create or replace function public.admin_list_badge_holders(
  p_source text default null,        -- purchased | admin_granted | legacy_unknown
  p_entitlement text default null,   -- monthly | permanent | legacy
  p_search text default null,
  p_limit int default 200,
  p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
declare v_limit int := least(greatest(coalesce(p_limit, 200), 1), 1000);
        v_offset int := greatest(coalesce(p_offset, 0), 0);
begin
  perform public.bl_require_super_admin();
  if p_source is not null and p_source not in ('purchased','admin_granted','legacy_unknown') then
    raise exception 'Invalid source filter' using errcode = '22023';
  end if;
  if p_entitlement is not null and p_entitlement not in ('monthly','permanent','legacy') then
    raise exception 'Invalid entitlement filter' using errcode = '22023';
  end if;
  return (
    with holders as (
      select b.id, b.user_id, b.granted_by, b.granted_at, b.entitlement_type,
             b.expires_at, b.purchase_order_id, b.notes,
             case when b.purchase_order_id is not null then 'purchased'
                  when b.granted_by is not null then 'admin_granted'
                  else 'legacy_unknown' end as source,
             (b.expires_at is null or b.expires_at > now()) as is_active,
             p.username, p.display_name
      from public.verification_badges b
      left join public.profiles p on p.user_id = b.user_id
    ), filtered as (
      select * from holders h
      where (p_source is null or h.source = p_source)
        and (p_entitlement is null or h.entitlement_type = p_entitlement)
        and (p_search is null or btrim(p_search) = ''
             or h.username ilike '%' || btrim(p_search) || '%'
             or h.display_name ilike '%' || btrim(p_search) || '%'
             or h.user_id::text = btrim(p_search))
    )
    select jsonb_build_object(
      'total', (select count(*) from filtered),
      'counts', (select jsonb_build_object(
          'purchased', count(*) filter (where source = 'purchased'),
          'admin_granted', count(*) filter (where source = 'admin_granted'),
          'legacy_unknown', count(*) filter (where source = 'legacy_unknown'),
          'monthly', count(*) filter (where entitlement_type = 'monthly'),
          'permanent', count(*) filter (where entitlement_type = 'permanent'),
          'legacy', count(*) filter (where entitlement_type = 'legacy'),
          'active', count(*) filter (where is_active))
        from holders),
      'holders', coalesce((select jsonb_agg(to_jsonb(f) order by f.granted_at desc nulls last)
        from (select * from filtered order by granted_at desc nulls last
              limit v_limit offset v_offset) f), '[]'::jsonb))
  );
end $$;
revoke all on function public.admin_list_badge_holders(text,text,text,int,int) from public, anon;
grant execute on function public.admin_list_badge_holders(text,text,text,int,int) to authenticated;

-- ------------------------------------------------------------- music approval
-- set_song_status in admin-mobile-api toggled only is_active, so approving a
-- pending song never published it (public read needs moderation_status =
-- 'approved' AND is_active). This RPC sets both, atomically, audited.
create or replace function public.admin_set_song_status(
  p_song_id text, p_decision text, p_reason text default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_active boolean; v_status text; v_count int;
begin
  perform public.bl_require_super_admin();
  case lower(coalesce(p_decision, ''))
    when 'approve' then v_active := true;  v_status := 'approved';
    when 'hold'    then v_active := false; v_status := 'pending';
    when 'reject'  then v_active := false; v_status := 'rejected';
    else raise exception 'Decision must be approve, hold or reject' using errcode = '22023';
  end case;
  update public.posted_songs
     set is_active = v_active, moderation_status = v_status
   where id::text = p_song_id;
  get diagnostics v_count = row_count;
  if v_count <> 1 then raise exception 'Song % not found', p_song_id using errcode = 'P0002'; end if;
  perform public.bl_admin_audit('song.status_changed', 'posted_songs',
    'Song ' || v_status, jsonb_build_object('song_id', p_song_id,
      'decision', lower(p_decision), 'reason', p_reason));
  return jsonb_build_object('success', true, 'song_id', p_song_id,
    'is_active', v_active, 'moderation_status', v_status);
end $$;
revoke all on function public.admin_set_song_status(text,text,text) from public, anon;
grant execute on function public.admin_set_song_status(text,text,text) to authenticated;

-- ---------------------------------------------------------------- invite controls
-- Existing backend: invite_win_create/publish/pause/finalize_campaign,
-- invite_win_admin_get_overview/review_attribution/set_payout. Missing was
-- any way to set target/pool/prizes (column defaults only). Column names
-- for those are not in audit evidence, so map semantics to whichever known
-- candidate column exists; fail loudly if target/pool have no column.
create or replace function public.admin_list_invite_campaigns()
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
begin
  perform public.bl_require_super_admin();
  return coalesce((select jsonb_agg(to_jsonb(c)) from public.invite_win_campaigns c),
                  '[]'::jsonb);
end $$;
revoke all on function public.admin_list_invite_campaigns() from public, anon;
grant execute on function public.admin_list_invite_campaigns() to authenticated;

create or replace function public.admin_configure_invite_campaign(
  p_campaign_id text,
  p_target_referrals int default 5,
  p_prize_pool_kes numeric default 50000,
  p_prizes jsonb default '[18000,13000,9000,5000,5000]'::jsonb,
  p_duration_days int default 60,
  p_reason text default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_target_col text; v_pool_col text; v_prizes_col text; v_duration_col text;
  v_sets text[] := '{}'; v_applied text[] := '{}'; v_count int; v_prize_sum numeric;
begin
  perform public.bl_require_super_admin();
  if coalesce(p_target_referrals, 0) < 1 then
    raise exception 'Referral target must be at least 1' using errcode = '22023';
  end if;
  if coalesce(p_prize_pool_kes, 0) <= 0 then
    raise exception 'Prize pool must be positive' using errcode = '22023';
  end if;
  if p_prizes is not null then
    if jsonb_typeof(p_prizes) <> 'array' or jsonb_array_length(p_prizes) = 0 then
      raise exception 'Prizes must be a non-empty JSON array of KES amounts'
        using errcode = '22023';
    end if;
    select sum((x)::numeric) into v_prize_sum from jsonb_array_elements_text(p_prizes) x;
    if v_prize_sum is distinct from p_prize_pool_kes then
      raise exception 'Prizes sum (%) must equal prize pool (%)', v_prize_sum, p_prize_pool_kes
        using errcode = '22023';
    end if;
  end if;

  select column_name into v_target_col from information_schema.columns
   where table_schema = 'public' and table_name = 'invite_win_campaigns'
     and column_name in ('target_referrals','referral_target','required_referrals',
                         'target_count','invites_required','referrals_required')
   order by array_position(array['target_referrals','referral_target','required_referrals',
                         'target_count','invites_required','referrals_required'], column_name)
   limit 1;
  select column_name into v_pool_col from information_schema.columns
   where table_schema = 'public' and table_name = 'invite_win_campaigns'
     and column_name in ('prize_pool_kes','prize_pool','total_prize_kes',
                         'reward_pool_kes','prize_pool_amount','total_prizes_kes')
   order by array_position(array['prize_pool_kes','prize_pool','total_prize_kes',
                         'reward_pool_kes','prize_pool_amount','total_prizes_kes'], column_name)
   limit 1;
  if v_target_col is null or v_pool_col is null then
    raise exception 'invite_win_campaigns has no recognisable target/pool column (target=%, pool=%); inspect live columns and extend candidate lists',
      v_target_col, v_pool_col using errcode = '42703';
  end if;
  select column_name into v_prizes_col from information_schema.columns
   where table_schema = 'public' and table_name = 'invite_win_campaigns'
     and column_name in ('prizes','prize_breakdown','prize_structure','rewards','prize_amounts')
   limit 1;
  select column_name into v_duration_col from information_schema.columns
   where table_schema = 'public' and table_name = 'invite_win_campaigns'
     and column_name in ('duration_days','campaign_duration_days')
   limit 1;

  v_sets := v_sets || format('%I = %s', v_target_col, p_target_referrals);
  v_applied := v_applied || v_target_col;
  v_sets := v_sets || format('%I = %s', v_pool_col, p_prize_pool_kes);
  v_applied := v_applied || v_pool_col;
  if v_prizes_col is not null and p_prizes is not null then
    v_sets := v_sets || format('%I = %L::jsonb', v_prizes_col, p_prizes::text);
    v_applied := v_applied || v_prizes_col;
  end if;
  if v_duration_col is not null and p_duration_days is not null then
    v_sets := v_sets || format('%I = %s', v_duration_col, p_duration_days);
    v_applied := v_applied || v_duration_col;
  end if;

  execute format('update public.invite_win_campaigns set %s where id::text = $1',
                 array_to_string(v_sets, ', ')) using p_campaign_id;
  get diagnostics v_count = row_count;
  if v_count <> 1 then
    raise exception 'Campaign % not found', p_campaign_id using errcode = 'P0002';
  end if;
  perform public.bl_admin_audit('invite.campaign_configured', 'invite_win_campaigns',
    'Invite & Win campaign configured',
    jsonb_build_object('campaign_id', p_campaign_id,
      'target_referrals', p_target_referrals, 'prize_pool_kes', p_prize_pool_kes,
      'prizes', p_prizes, 'duration_days', p_duration_days,
      'applied_columns', v_applied, 'reason', p_reason));
  return jsonb_build_object('success', true, 'campaign_id', p_campaign_id,
    'target_referrals', p_target_referrals, 'prize_pool_kes', p_prize_pool_kes,
    'applied_columns', v_applied,
    'prizes_column_found', v_prizes_col is not null,
    'duration_column_found', v_duration_col is not null);
end $$;
revoke all on function public.admin_configure_invite_campaign(text,int,numeric,jsonb,int,text) from public, anon;
grant execute on function public.admin_configure_invite_campaign(text,int,numeric,jsonb,int,text) to authenticated;

-- ---------------------------------------------------------------- payouts
-- Approve/reject built on the existing status vocabulary so every existing
-- consumer keeps working without a constraint change:
--   approve: pending -> processing (hold retained; provider dispatch next)
--   reject:  pending -> cancelled  (hold released: creator_get_earnings_
--            summary subtracts only pending/processing/completed)
-- 'completed' remains provider-webhook-only. Reject is blocked once a
-- provider_reference exists (money may already be moving).
alter table public.withdrawal_requests
  add column if not exists admin_review_decision text
    check (admin_review_decision in ('approved','rejected')),
  add column if not exists admin_reviewed_by uuid,
  add column if not exists admin_reviewed_at timestamptz,
  add column if not exists admin_review_reason text;

create or replace function public.admin_list_payout_queue(
  p_status text default 'pending', p_limit int default 100, p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = ''
as $$
declare v_limit int := least(greatest(coalesce(p_limit, 100), 1), 500);
        v_offset int := greatest(coalesce(p_offset, 0), 0);
begin
  perform public.bl_require_super_admin();
  if p_status is not null and p_status not in
     ('pending','processing','completed','failed','reversed','cancelled') then
    raise exception 'Invalid payout status filter' using errcode = '22023';
  end if;
  return jsonb_build_object(
    'total', (select count(*) from public.withdrawal_requests w
              where p_status is null or w.status = p_status),
    'counts', (select jsonb_object_agg(status, n) from (
                 select status, count(*) n from public.withdrawal_requests
                 group by status) s),
    'payouts', coalesce((
      select jsonb_agg(row_to_json(q)) from (
        select w.id, w.user_id, p.username, p.display_name,
               w.amount_usd, w.amount_local, w.currency_code, w.status,
               w.provider_reference, w.failure_reason,
               w.admin_review_decision, w.admin_reviewed_at,
               w.created_at,
               a.provider, a.masked_destination, a.country_code,
               a.verification_status as payout_account_status
        from public.withdrawal_requests w
        left join public.profiles p on p.user_id = w.user_id
        left join public.creator_payout_accounts a on a.id = w.payout_account_id
        where p_status is null or w.status = p_status
        order by w.created_at asc
        limit v_limit offset v_offset) q), '[]'::jsonb));
end $$;
revoke all on function public.admin_list_payout_queue(text,int,int) from public, anon;
grant execute on function public.admin_list_payout_queue(text,int,int) to authenticated;

create or replace function public.admin_review_payout(
  p_withdrawal_id uuid, p_decision text, p_reason text,
  p_finance_confirmation boolean default false)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_w public.withdrawal_requests%rowtype; v_decision text := lower(coalesce(p_decision, ''));
begin
  perform public.bl_require_super_admin();
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode = '42501';
  end if;
  if v_decision not in ('approve','reject') then
    raise exception 'Decision must be approve or reject' using errcode = '22023';
  end if;
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  select * into v_w from public.withdrawal_requests
   where id = p_withdrawal_id for update;
  if not found then
    raise exception 'Withdrawal % not found', p_withdrawal_id using errcode = 'P0002';
  end if;

  if v_decision = 'approve' then
    if v_w.admin_review_decision = 'approved' and v_w.status = 'processing' then
      return jsonb_build_object('success', true, 'changed', false,
        'withdrawal_id', v_w.id, 'status', v_w.status, 'decision', 'approved');
    end if;
    if v_w.status <> 'pending' then
      raise exception 'Only a pending withdrawal can be approved (current: %)', v_w.status
        using errcode = '22023';
    end if;
    update public.withdrawal_requests set
      status = 'processing', admin_review_decision = 'approved',
      admin_reviewed_by = auth.uid(), admin_reviewed_at = now(),
      admin_review_reason = btrim(p_reason), updated_at = now()
    where id = v_w.id;
  else
    if v_w.admin_review_decision = 'rejected' and v_w.status = 'cancelled' then
      return jsonb_build_object('success', true, 'changed', false,
        'withdrawal_id', v_w.id, 'status', v_w.status, 'decision', 'rejected');
    end if;
    if v_w.status <> 'pending' then
      raise exception 'Only a pending withdrawal can be rejected (current: %)', v_w.status
        using errcode = '22023';
    end if;
    if v_w.provider_reference is not null then
      raise exception 'Provider already engaged (reference present); cannot reject, use provider reversal'
        using errcode = '22023';
    end if;
    update public.withdrawal_requests set
      status = 'cancelled', admin_review_decision = 'rejected',
      admin_reviewed_by = auth.uid(), admin_reviewed_at = now(),
      admin_review_reason = btrim(p_reason),
      failure_reason = 'Admin rejected: ' || btrim(p_reason), updated_at = now()
    where id = v_w.id;
  end if;

  perform public.bl_admin_audit('payout.' || v_decision || 'd', 'withdrawal_requests',
    'Payout ' || v_decision || 'd',
    jsonb_build_object('withdrawal_id', v_w.id, 'user_id', v_w.user_id,
      'amount_usd', v_w.amount_usd, 'amount_local', v_w.amount_local,
      'currency_code', v_w.currency_code, 'reason', btrim(p_reason)));
  return jsonb_build_object('success', true, 'changed', true,
    'withdrawal_id', v_w.id,
    'status', case when v_decision = 'approve' then 'processing' else 'cancelled' end,
    'decision', case when v_decision = 'approve' then 'approved' else 'rejected' end,
    'next_step', case when v_decision = 'approve'
      then 'Dispatch to payout provider; completed only via signed provider webhook'
      else 'Hold released to creator withdrawable balance' end);
end $$;
revoke all on function public.admin_review_payout(uuid,text,text,boolean) from public, anon;
grant execute on function public.admin_review_payout(uuid,text,text,boolean) to authenticated;

-- ------------------------------------------------------- exchange rates
-- Admin adjustment: super-admin sets adjustment_percent; configured rate is
-- always reference * (1 + adjustment/100), versioned like existing rates.
create or replace function public.admin_adjust_exchange_rate(
  p_currency_code text, p_adjustment_percent numeric, p_reason text,
  p_finance_confirmation boolean default false)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare v_code text := upper(btrim(coalesce(p_currency_code, '')));
        v_ref numeric; v_configured numeric; v_id uuid;
begin
  perform public.bl_require_super_admin();
  if p_finance_confirmation is not true then
    raise exception 'Finance confirmation required' using errcode = '42501';
  end if;
  if length(btrim(coalesce(p_reason, ''))) < 8 then
    raise exception 'Reason of at least 8 characters required' using errcode = '22023';
  end if;
  if p_adjustment_percent is null or p_adjustment_percent < -50 or p_adjustment_percent > 50 then
    raise exception 'Adjustment percent out of bounds [-50,50]' using errcode = '22023';
  end if;
  select reference_rate into v_ref from public.bl_exchange_rates
   where currency_code = v_code and is_active and effective_at <= now()
   order by effective_at desc, created_at desc limit 1;
  if v_ref is null then
    raise exception 'No active reference rate for %', v_code using errcode = 'P0002';
  end if;
  v_configured := v_ref * (1 + p_adjustment_percent / 100);
  insert into public.bl_exchange_rates
    (currency_code, reference_rate, configured_rate, adjustment_percent,
     source, effective_at, created_at, created_by, change_reason, is_active)
  values (v_code, v_ref, v_configured, p_adjustment_percent,
          'admin_adjustment', now(), clock_timestamp(), auth.uid(), btrim(p_reason), true)
  returning id into v_id;
  perform public.bl_admin_audit('currency.rate_adjusted', 'bl_exchange_rates',
    'Exchange rate adjustment set',
    jsonb_build_object('currency', v_code, 'reference_rate', v_ref,
      'configured_rate', v_configured, 'adjustment_percent', p_adjustment_percent,
      'reason', btrim(p_reason)));
  return jsonb_build_object('success', true, 'rate_id', v_id, 'currency_code', v_code,
    'reference_rate', v_ref, 'configured_rate', v_configured,
    'adjustment_percent', p_adjustment_percent);
end $$;
revoke all on function public.admin_adjust_exchange_rate(text,numeric,text,boolean) from public, anon;
grant execute on function public.admin_adjust_exchange_rate(text,numeric,text,boolean) to authenticated;

-- Auto-refresh apply step. SERVICE ROLE ONLY (called by the
-- exchange-rates-refresh Edge Function after fetching a free provider).
-- Preserves each currency's admin adjustment_percent across refreshes, so
-- e.g. KES configured 131 vs reference ~130.02 (+0.75%) survives refresh.
-- Safety: unknown codes ignored; missing codes keep old rate; a >25% jump
-- vs previous reference is rejected and flagged requires_review (bad
-- provider data must not silently reprice the app); unchanged references
-- (within 0.01%) are skipped to limit history growth.
create or replace function public.bl_apply_exchange_rate_refresh(
  p_rates jsonb, p_source text, p_source_updated_at timestamptz default null)
returns jsonb language plpgsql security definer set search_path = ''
as $$
declare
  v_updated int := 0; v_unchanged int := 0; v_rejected int := 0; v_missing int := 0;
  r record; v_new_ref numeric; v_old_ref numeric; v_adj numeric;
begin
  if p_rates is null or jsonb_typeof(p_rates) <> 'object' then
    raise exception 'Rates object required' using errcode = '22023';
  end if;
  if nullif(btrim(coalesce(p_source, '')), '') is null then
    raise exception 'Source required' using errcode = '22023';
  end if;
  for r in
    select c.currency_code from public.bl_currency_catalog c where c.is_active
  loop
    v_new_ref := nullif(p_rates ->> r.currency_code, '')::numeric;
    if v_new_ref is null or v_new_ref <= 0 then
      v_missing := v_missing + 1;
      continue;
    end if;
    select reference_rate, adjustment_percent into v_old_ref, v_adj
    from public.bl_exchange_rates
    where currency_code = r.currency_code and is_active and effective_at <= now()
    order by effective_at desc, created_at desc limit 1;
    v_adj := coalesce(v_adj, 0);
    if v_old_ref is not null and v_old_ref > 0
       and abs(v_new_ref / v_old_ref - 1) > 0.25 then
      update public.bl_currency_catalog
         set rate_status = 'requires_review', updated_at = now()
       where currency_code = r.currency_code;
      v_rejected := v_rejected + 1;
      continue;
    end if;
    if v_old_ref is not null and abs(v_new_ref / v_old_ref - 1) < 0.0001 then
      v_unchanged := v_unchanged + 1;
      continue;
    end if;
    insert into public.bl_exchange_rates
      (currency_code, reference_rate, configured_rate, adjustment_percent,
       source, source_updated_at, effective_at, created_at, created_by, change_reason, is_active)
    values (r.currency_code, v_new_ref, v_new_ref * (1 + v_adj / 100), v_adj,
            p_source, p_source_updated_at, now(), clock_timestamp(), null,
            'Automatic refresh from ' || p_source, true);
    update public.bl_currency_catalog
       set rate_status = 'active', updated_at = now()
     where currency_code = r.currency_code and rate_status = 'requires_review';
    v_updated := v_updated + 1;
  end loop;
  return jsonb_build_object('success', true, 'source', p_source,
    'updated', v_updated, 'unchanged', v_unchanged,
    'rejected_jump', v_rejected, 'missing', v_missing);
end $$;
revoke all on function public.bl_apply_exchange_rate_refresh(jsonb,text,timestamptz)
  from public, anon, authenticated;
-- service_role bypasses grants via BYPASSRLS/owner paths in Supabase; grant
-- explicitly where the role exists (stub harness may not have it).
do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    execute 'grant execute on function public.bl_apply_exchange_rate_refresh(jsonb,text,timestamptz) to service_role';
  end if;
end $$;

commit;
