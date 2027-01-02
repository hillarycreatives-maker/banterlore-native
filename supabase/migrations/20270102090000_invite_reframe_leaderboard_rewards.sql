-- BanterLore Invite & Win reframe: referral leaderboard rewards, no draw.
-- Prepared 2027-01-02 against live project yjninmwqalgwkqbqythw.
-- NOT YET DEPLOYED by this package; campaign stays DRAFT (this migration
-- never publishes). Apply only on Hillary's explicit go-ahead.
--
-- Model (deterministic, no chance element):
--   * Monthly campaign period = 30 days from publish (starts_at..ends_at).
--   * Counted invite = invite_win_attributions status='registered'
--     AND credited_at IS NOT NULL (anti-fraud counted invites only;
--     installed/under_review/rejected never count).
--   * Minimum 5 counted invites to qualify. Exactly the Top 5 qualifiers
--     earn fixed rewards, ranked by: counted invites DESC, then earliest
--     time that inviter reached that counted total (max credited_at) ASC,
--     then inviter_user_id ASC. No tie-splitting, no random selection.
--   * Fixed rewards KES by rank: 1=18000, 2=13000, 3=9000, 4=5000,
--     5=5000 (pool 50000). Fewer than 5 qualifiers => fewer rewards paid.
--   * Rewards credit the monetization balance ledger
--     (creator_earnings_ledger, earning_category='invite_prize'),
--     idempotent on (source_type, source_transaction_id, earning_category)
--     and on winner payout_status='paid'. No withdrawal/payout record.
-- Removed: sponsor legal name, free-entry URL/mechanism, draw timing and
-- the legal-rules publish gate. Publishing needs only a super admin and a
-- draft campaign (no other published campaign). Eligible countries /
-- min age / contact email / claim days remain as informational rules and
-- no longer gate publishing.
-- Wording: DB strings/notifications say leaderboard/rewards, not draw.
-- Compatibility: RPC names/signatures kept. invite_win_submit_free_entry
-- becomes a graceful 'not_available' stub; admin_configure_invite_rules
-- keeps its signature and ignores the removed sponsor/free-entry/draw
-- parameters. Dashboard drops draw_state/free_entry_url/sponsor_legal_name/
-- draw_within_days keys and adds leaderboard_state/rewards/my_reward.
-- Idempotent while every campaign is still draft (preflight fails closed
-- otherwise, so live terms can never be rewritten mid-campaign).

begin;

-- ------------------------------------------------------------------
-- 0. Preflight: fail closed if live shape/state drifted.
-- ------------------------------------------------------------------
do $$
declare v_free bigint;
begin
  if to_regclass('public.invite_win_campaigns') is null
     or to_regclass('public.invite_win_attributions') is null
     or to_regclass('public.invite_win_winners') is null
     or to_regclass('public.creator_earnings_ledger') is null
     or to_regclass('public.badge_admin_audit') is null
     or to_regclass('public.notifications') is null then
    raise exception 'invite reframe preflight: expected tables missing';
  end if;
  if exists (select 1 from public.invite_win_campaigns
             where status <> 'draft') then
    raise exception 'invite reframe preflight: a non-draft Invite & Win campaign exists; refusing to rewrite campaign terms';
  end if;
  if exists (select 1 from public.invite_win_winners) then
    raise exception 'invite reframe preflight: winner records already exist; refusing to reframe';
  end if;
  if to_regclass('public.invite_win_free_entries') is not null then
    execute 'select count(*) from public.invite_win_free_entries'
      into v_free;
    if v_free > 0 then
      raise exception 'invite reframe preflight: % free entries exist; refusing to drop them', v_free;
    end if;
  end if;
end $$;

-- Super-admin + notification helpers (same bodies as live; recreated so
-- the migration is self-contained and reviewable).
create or replace function public.bl_is_super_admin()
returns boolean language sql stable security definer set search_path to ''
as $$ select exists (select 1 from public.user_roles
                     where user_id = auth.uid() and role = 'super_admin') $$;

create or replace function public.bl_require_super_admin()
returns void language plpgsql stable security definer set search_path to ''
as $$
begin
  if auth.uid() is null or not public.bl_is_super_admin() then
    raise exception 'Super administrator privileges required' using errcode = '42501';
  end if;
end $$;

create or replace function public.bl_notify_user(
  p_user_id uuid, p_type text, p_title text, p_message text,
  p_action_url text, p_dedupe_key text)
returns uuid language plpgsql security definer set search_path to ''
as $$
declare v_profile_id uuid; v_id uuid;
begin
  select id into v_profile_id from public.profiles where user_id = p_user_id;
  if v_profile_id is null then return null; end if;
  insert into public.notifications
    (user_id, type, title, message, original_message, content,
     action_url, target_type, target_user_ids, event_type, dedupe_key)
  values
    (v_profile_id, p_type, p_title, p_message, p_message, p_message,
     p_action_url, 'individual', array[v_profile_id], p_type, p_dedupe_key)
  on conflict (dedupe_key) where dedupe_key is not null do nothing
  returning id into v_id;
  if v_id is not null then
    insert into public.user_notifications
      (user_id, notification_id, is_read, personalized_message)
    values (v_profile_id, v_id, false, p_message)
    on conflict (notification_id, user_id) do nothing;
  end if;
  return v_id;
end $$;
revoke all on function public.bl_notify_user(uuid,text,text,text,text,text)
  from public, anon, authenticated;
grant execute on function public.bl_notify_user(uuid,text,text,text,text,text)
  to service_role;

-- ------------------------------------------------------------------
-- 1. Fixed monthly leaderboard terms on the draft campaign(s).
--    Draft only (preflight); status, starts_at, ends_at untouched,
--    so the campaign remains unpublished.
-- ------------------------------------------------------------------
update public.invite_win_campaigns set
  name = case when name ilike '%60-day%' or name ilike '%60 day%'
              then 'BanterLore Invite & Win — Monthly Leaderboard'
              else name end,
  duration_days = 30,
  referral_target = 5,
  prize_pool_kes = 50000,
  prizes = '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb,
  rules_version = rules_version + 1,
  rules_updated_at = now(),
  updated_at = now()
where status = 'draft';

alter table public.invite_win_campaigns
  alter column duration_days set default 30,
  alter column referral_target set default 5,
  alter column prize_pool_kes set default 50000;

do $$
begin
  if not exists (select 1 from pg_constraint
                 where conname = 'invite_win_fixed_monthly_terms') then
    alter table public.invite_win_campaigns
      add constraint invite_win_fixed_monthly_terms check (
        duration_days = 30 and referral_target = 5
        and prize_pool_kes = 50000
        and prizes = '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb);
  end if;
end $$;

-- Winners must have met the 5 counted-invite minimum.
alter table public.invite_win_winners
  drop constraint if exists invite_win_winners_referrals_range;
alter table public.invite_win_winners
  add constraint invite_win_winners_referrals_range
  check (referrals_count >= 5);

-- Prize validation trigger now enforces the exact fixed reward table.
create or replace function public.bl_validate_invite_prizes()
returns trigger language plpgsql security definer set search_path to ''
as $$
begin
  if new.duration_days <> 30 or new.referral_target <> 5
     or new.prize_pool_kes <> 50000
     or new.prizes is distinct from
        '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb then
    raise exception 'Invite & Win rewards are fixed: 30 days, minimum 5 counted invites, ranks 1-5 earn KSh 18,000 / 13,000 / 9,000 / 5,000 / 5,000';
  end if;
  return new;
end $$;
revoke all on function public.bl_validate_invite_prizes()
  from public, anon, authenticated;
drop trigger if exists trg_validate_invite_prizes
  on public.invite_win_campaigns;
create trigger trg_validate_invite_prizes
  before insert or update of prizes, prize_pool_kes, duration_days,
    referral_target
  on public.invite_win_campaigns
  for each row execute function public.bl_validate_invite_prizes();

-- Normalize helper kept for admin-panel compatibility.
create or replace function public.bl_normalize_invite_prizes(p_prizes jsonb)
returns jsonb language plpgsql immutable set search_path to ''
as $$
declare v_out jsonb;
begin
  if p_prizes is null or jsonb_typeof(p_prizes) <> 'array'
     or jsonb_array_length(p_prizes) <> 5 then
    raise exception 'Rewards must list exactly 5 amounts (ranks 1 to 5)'
      using errcode = '22023';
  end if;
  if jsonb_typeof(p_prizes->0) = 'object' then
    select jsonb_agg(jsonb_build_object(
             'rank', (x->>'rank')::integer,
             'amount_kes', (x->>'amount_kes')::numeric)
           order by (x->>'rank')::integer)
      into v_out from jsonb_array_elements(p_prizes) x;
  else
    select jsonb_agg(jsonb_build_object(
             'rank', ord::integer, 'amount_kes', val::numeric)
           order by ord)
      into v_out
    from jsonb_array_elements_text(p_prizes) with ordinality as t(val, ord);
  end if;
  if v_out is distinct from
     '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb then
    raise exception 'Invite & Win rewards are fixed at KSh 18,000 / 13,000 / 9,000 / 5,000 / 5,000 for ranks 1 to 5'
      using errcode = '22023';
  end if;
  return v_out;
end $$;
revoke all on function public.bl_normalize_invite_prizes(jsonb)
  from public, anon, authenticated;
grant execute on function public.bl_normalize_invite_prizes(jsonb)
  to service_role;

-- Configure a DRAFT campaign: signature kept, fixed terms enforced.
create or replace function public.admin_configure_invite_campaign(
  p_campaign_id text, p_target_referrals integer default 5,
  p_prize_pool_kes numeric default 50000,
  p_prizes jsonb default '[18000,13000,9000,5000,5000]'::jsonb,
  p_duration_days integer default 30, p_reason text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_campaign public.invite_win_campaigns%rowtype; v_prizes jsonb;
begin
  perform public.bl_require_super_admin();
  if p_target_referrals <> 5 or p_prize_pool_kes <> 50000
     or p_duration_days <> 30 then
    raise exception 'Invite & Win terms are fixed: monthly 30-day leaderboard, minimum 5 counted invites, KSh 50,000 reward pool'
      using errcode = '22023';
  end if;
  v_prizes := public.bl_normalize_invite_prizes(p_prizes);
  select * into v_campaign from public.invite_win_campaigns
  where id::text = p_campaign_id for update;
  if not found then raise exception 'Campaign not found' using errcode = 'P0002'; end if;
  if v_campaign.status <> 'draft' then
    raise exception 'Only a draft campaign can be reconfigured; create the next monthly campaign to change terms';
  end if;
  update public.invite_win_campaigns set
    referral_target = 5, prize_pool_kes = 50000, prizes = v_prizes,
    duration_days = 30, updated_at = now()
  where id = v_campaign.id returning * into v_campaign;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_campaign_configured', 'invite_win_campaign',
    v_campaign.id,
    jsonb_build_object('model', 'leaderboard_rewards',
      'referral_target', 5, 'prize_pool_kes', 50000,
      'prizes', v_prizes, 'duration_days', 30, 'reason', p_reason));
  return jsonb_build_object('success', true,
    'campaign_id', v_campaign.id, 'status', v_campaign.status,
    'model', 'leaderboard_rewards',
    'target_referrals', v_campaign.referral_target,
    'referral_target', v_campaign.referral_target,
    'prize_pool_kes', v_campaign.prize_pool_kes,
    'prizes', v_campaign.prizes, 'rewards', v_campaign.prizes,
    'duration_days', v_campaign.duration_days);
end $$;
revoke all on function public.admin_configure_invite_campaign(
  text,integer,numeric,jsonb,integer,text) from public, anon;
grant execute on function public.admin_configure_invite_campaign(
  text,integer,numeric,jsonb,integer,text) to authenticated, service_role;

-- ------------------------------------------------------------------
-- 2. Remove sponsor / free-entry / draw-timing and the publish gate.
--    Functions are replaced first (no references to removed columns),
--    then the columns and the empty free-entries table are dropped.
-- ------------------------------------------------------------------

-- Informational only now: never consulted by publish.
create or replace function public.bl_invite_rules_complete(
  p_c public.invite_win_campaigns)
returns boolean language sql immutable as $$
  select coalesce(array_length(p_c.eligible_countries,1),0) > 0
     and p_c.min_age >= 18
$$;
revoke all on function public.bl_invite_rules_complete(public.invite_win_campaigns)
  from public, anon, authenticated;
grant execute on function
  public.bl_invite_rules_complete(public.invite_win_campaigns) to service_role;

-- Same signature for admin-panel compatibility; removed parameters
-- (p_free_entry_url, p_draw_within_days, p_sponsor_legal_name) are
-- accepted and ignored, and nothing here gates publishing.
create or replace function public.admin_configure_invite_rules(
  p_campaign_id uuid, p_eligible_countries text[] default null,
  p_min_age integer default null, p_free_entry_url text default null,
  p_draw_within_days integer default null, p_claim_days integer default null,
  p_sponsor_legal_name text default null, p_contact_email text default null,
  p_reason text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_c public.invite_win_campaigns%rowtype;
begin
  perform public.bl_require_super_admin();
  select * into v_c from public.invite_win_campaigns
   where id = p_campaign_id for update;
  if not found then
    raise exception 'Campaign not found' using errcode = 'P0002';
  end if;
  if v_c.status in ('published','completed') then
    raise exception 'Published campaign rules are locked; pause or create the next monthly campaign';
  end if;
  update public.invite_win_campaigns set
    eligible_countries = coalesce(
      (select array_agg(upper(btrim(c))) from unnest(p_eligible_countries) c
        where btrim(c) ~ '^[A-Za-z]{2}$'), eligible_countries),
    min_age = coalesce(p_min_age, min_age),
    claim_days = coalesce(p_claim_days, claim_days),
    contact_email = coalesce(nullif(btrim(p_contact_email),''), contact_email),
    rules_version = rules_version + 1,
    rules_updated_at = now(), updated_at = now()
   where id = p_campaign_id returning * into v_c;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_campaign_rules_configured',
    'invite_win_campaign', p_campaign_id,
    jsonb_build_object('model', 'leaderboard_rewards',
                       'rules_version', v_c.rules_version,
                       'reason', p_reason));
  return jsonb_build_object('success', true, 'campaign_id', v_c.id,
    'model', 'leaderboard_rewards',
    'eligible_countries', v_c.eligible_countries, 'min_age', v_c.min_age,
    'claim_days', v_c.claim_days, 'contact_email', v_c.contact_email,
    'rules_version', v_c.rules_version,
    'rules_updated_at', v_c.rules_updated_at,
    'rules_complete', public.bl_invite_rules_complete(v_c));
end $$;
revoke all on function public.admin_configure_invite_rules(
  uuid,text[],integer,text,integer,integer,text,text,text) from public, anon;
grant execute on function public.admin_configure_invite_rules(
  uuid,text[],integer,text,integer,integer,text,text,text)
  to authenticated, service_role;

-- Free entry no longer exists: leaderboard rewards are earned only by
-- counted invites. Graceful stub so older clients fail soft.
create or replace function public.invite_win_submit_free_entry()
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  return jsonb_build_object('success', false, 'code', 'not_available',
    'error', 'Invite & Win rewards are earned on the monthly invite leaderboard: invite at least 5 friends and finish in the Top 5 counted invites');
end $$;
revoke all on function public.invite_win_submit_free_entry()
  from public, anon;
grant execute on function public.invite_win_submit_free_entry()
  to authenticated, service_role;

-- Create (draft by default) / publish with NO sponsor, free-entry or
-- legal-rules gate. Publishing remains an explicit super-admin action;
-- this migration itself never calls either function.
create or replace function public.invite_win_create_campaign(
  p_name text default 'BanterLore Invite & Win — Monthly Leaderboard',
  p_starts_at timestamptz default null)
returns uuid language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_id uuid;
begin
  perform public.bl_require_super_admin();
  if exists (select 1 from public.invite_win_campaigns where status = 'published') then
    raise exception 'A published Invite & Win campaign already exists';
  end if;
  insert into public.invite_win_campaigns
    (name, status, duration_days, referral_target, prize_pool_kes, prizes,
     starts_at, ends_at, published_by, created_by)
  values (coalesce(nullif(trim(p_name),''),
                   'BanterLore Invite & Win — Monthly Leaderboard'),
          'draft', 30, 5, 50000,
          '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb,
          null, null, null, auth.uid())
  returning id into v_id;
  if p_starts_at is not null then
    update public.invite_win_campaigns set
      status = 'published', starts_at = p_starts_at,
      ends_at = p_starts_at + make_interval(days => 30),
      published_by = auth.uid(), updated_at = now()
    where id = v_id;
  end if;
  return v_id;
end $$;
revoke all on function public.invite_win_create_campaign(text,timestamptz)
  from public, anon;
grant execute on function public.invite_win_create_campaign(text,timestamptz)
  to authenticated, service_role;

create or replace function public.invite_win_publish_campaign(p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_start timestamptz := now(); v_campaign public.invite_win_campaigns%rowtype;
begin
  perform public.bl_require_super_admin();
  if exists (select 1 from public.invite_win_campaigns where status = 'published') then
    raise exception 'Another Invite & Win campaign is already published';
  end if;
  update public.invite_win_campaigns set
    status = 'published', starts_at = v_start,
    ends_at = v_start + make_interval(days => 30),
    published_by = auth.uid(), updated_at = now()
  where id = p_campaign_id and status = 'draft'
  returning * into v_campaign;
  if not found then
    raise exception 'Campaign not found or cannot be published';
  end if;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_win_published', 'invite_win_campaign',
    p_campaign_id, jsonb_build_object('model', 'leaderboard_rewards',
      'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
      'prizes', v_campaign.prizes,
      'referral_target', v_campaign.referral_target));
  return jsonb_build_object('success', true, 'campaign_id', p_campaign_id,
    'model', 'leaderboard_rewards',
    'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
    'duration_days', v_campaign.duration_days);
end $$;
revoke all on function public.invite_win_publish_campaign(uuid)
  from public, anon;
grant execute on function public.invite_win_publish_campaign(uuid)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 3. Dashboard: leaderboard/rewards wording, deterministic ranking.
-- ------------------------------------------------------------------
create or replace function public.invite_win_get_dashboard()
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_campaign public.invite_win_campaigns%rowtype;
  v_count integer := 0;
  v_rank integer;
  v_top100 jsonb := '[]'::jsonb;
  v_top5 jsonb := '[]'::jsonb;
  v_winners jsonb := '[]'::jsonb;
  v_my_prize jsonb;
  v_state text;
  v_rewards constant jsonb :=
    '[{"rank":1,"amount_kes":18000},{"rank":2,"amount_kes":13000},{"rank":3,"amount_kes":9000},{"rank":4,"amount_kes":5000},{"rank":5,"amount_kes":5000}]'::jsonb;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_campaign from public.invite_win_campaigns
  where status = 'published' and now() >= starts_at and now() < ends_at
  order by starts_at desc limit 1;
  if not found then
    select * into v_campaign from public.invite_win_campaigns
    where status in ('published','paused','completed')
    order by starts_at desc nulls last limit 1;
  end if;
  if v_campaign.id is null then
    return jsonb_build_object('campaign', null, 'referral_count', 0,
      'model', 'leaderboard_rewards',
      'target_referrals', 5, 'rank', null, 'qualified', false,
      'headline', 'Invite 5 friends to climb the monthly leaderboard',
      'leaderboard_state', 'not_started', 'rewards_state', 'not_started',
      'rewards', v_rewards,
      'leaderboard', '[]'::jsonb, 'qualifiers_top100', '[]'::jsonb,
      'qualifiers_top5', '[]'::jsonb, 'winners', '[]'::jsonb,
      'my_prize', null, 'my_reward', null);
  end if;

  select count(*) into v_count from public.invite_win_attributions
  where campaign_id = v_campaign.id and inviter_user_id = v_uid
    and status = 'registered' and credited_at is not null;

  with counts as (
    select a.inviter_user_id user_id, count(*)::integer referrals,
           max(a.credited_at) reached_at
    from public.invite_win_attributions a
    where a.campaign_id = v_campaign.id and a.status = 'registered'
      and a.credited_at is not null
    group by a.inviter_user_id
  ), ranked as (
    select c.user_id, c.referrals, c.reached_at,
           row_number() over (order by c.referrals desc, c.reached_at asc,
                              c.user_id asc)::integer leaderboard_rank
    from counts c where c.referrals >= 5
  ), listed as (
    select r.user_id, r.referrals, r.leaderboard_rank,
           p.username,
           coalesce(nullif(p.display_name,''), p.username,
                    'BanterLore creator') display_name,
           p.avatar_url
    from ranked r left join public.profiles p on p.user_id = r.user_id
  )
  select
    (select leaderboard_rank from listed where user_id = v_uid),
    coalesce((select jsonb_agg(jsonb_build_object(
        'user_id', user_id, 'username', username,
        'display_name', display_name, 'avatar_url', avatar_url,
        'referrals', referrals, 'rank', leaderboard_rank)
      order by leaderboard_rank)
      from (select * from listed order by leaderboard_rank limit 100) t),
      '[]'::jsonb),
    coalesce((select jsonb_agg(jsonb_build_object(
        'user_id', user_id, 'username', username,
        'display_name', display_name, 'avatar_url', avatar_url,
        'referrals', referrals, 'rank', leaderboard_rank)
      order by leaderboard_rank)
      from listed where leaderboard_rank <= 5), '[]'::jsonb)
  into v_rank, v_top100, v_top5;

  select coalesce(jsonb_agg(jsonb_build_object(
      'user_id', w.user_id, 'rank', w.competition_rank,
      'referrals', w.referrals_count, 'prize_kes', w.prize_amount_kes,
      'reward_kes', w.prize_amount_kes,
      'payout_status', w.payout_status)
    order by w.competition_rank, w.user_id), '[]'::jsonb)
  into v_winners from public.invite_win_winners w
  where w.campaign_id = v_campaign.id
    and w.payout_status in ('approved','paid');

  select jsonb_build_object('winner_id', w.id, 'rank', w.competition_rank,
      'referrals', w.referrals_count, 'prize_kes', w.prize_amount_kes,
      'reward_kes', w.prize_amount_kes,
      'payout_status', w.payout_status, 'paid_at', w.paid_at)
  into v_my_prize from public.invite_win_winners w
  where w.campaign_id = v_campaign.id and w.user_id = v_uid;

  v_state := case
    when v_campaign.finalized_at is not null
         and exists (select 1 from public.invite_win_winners w
                     where w.campaign_id = v_campaign.id
                       and w.payout_status = 'paid')
         and not exists (select 1 from public.invite_win_winners w
                         where w.campaign_id = v_campaign.id
                           and w.payout_status in ('pending','approved'))
      then 'credited'
    when v_campaign.finalized_at is not null then 'rewards_confirmed'
    when v_campaign.status = 'published' and now() < v_campaign.ends_at
      then 'live'
    when v_campaign.ends_at is not null and now() >= v_campaign.ends_at
      then 'ended_awaiting_rewards'
    else v_campaign.status end;

  return jsonb_build_object(
    'campaign', jsonb_build_object('id', v_campaign.id,
      'name', v_campaign.name, 'status', v_campaign.status,
      'model', 'leaderboard_rewards',
      'starts_at', v_campaign.starts_at, 'ends_at', v_campaign.ends_at,
      'duration_days', v_campaign.duration_days,
      'referral_target', v_campaign.referral_target,
      'prize_pool_kes', v_campaign.prize_pool_kes,
      'prizes', v_campaign.prizes, 'rewards', v_campaign.prizes,
      'finalized_at', v_campaign.finalized_at,
      'eligible_countries', v_campaign.eligible_countries,
      'min_age', v_campaign.min_age,
      'claim_days', v_campaign.claim_days,
      'contact_email', v_campaign.contact_email,
      'rules_version', v_campaign.rules_version,
      'rules_updated_at', v_campaign.rules_updated_at,
      'rules_complete', public.bl_invite_rules_complete(v_campaign)),
    'model', 'leaderboard_rewards',
    'headline', 'Invite 5 friends to climb the monthly leaderboard',
    'leaderboard_state', v_state, 'rewards_state', v_state,
    'rewards', v_rewards,
    'referral_count', v_count,
    'target_referrals', 5,
    'invites_remaining', greatest(5 - v_count, 0),
    'qualified', v_count >= 5,
    'rank', v_rank,
    'leaderboard', v_top100,
    'qualifiers_top100', v_top100,
    'qualifiers_top5', v_top5,
    'winners', v_winners,
    'my_prize', v_my_prize, 'my_reward', v_my_prize);
end $$;
revoke all on function public.invite_win_get_dashboard() from public, anon;
grant execute on function public.invite_win_get_dashboard()
  to authenticated, service_role;

-- Now safe to drop the removed columns/table (preflight proved the
-- free-entries table empty; sponsor/free-entry values are discarded).
alter table public.invite_win_campaigns
  drop column if exists free_entry_url,
  drop column if exists sponsor_legal_name,
  drop column if exists draw_within_days;
drop table if exists public.invite_win_free_entries;

-- ------------------------------------------------------------------
-- 4. Finalize: exactly the deterministic Top 5, fixed rewards.
--    Idempotent after finalization. Admin confirms after period end
--    and after under-review attributions are resolved.
-- ------------------------------------------------------------------
create or replace function public.invite_win_finalize_campaign(
  p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_campaign public.invite_win_campaigns%rowtype;
  v_count integer;
  v_winners jsonb;
begin
  perform public.bl_require_super_admin();
  select * into v_campaign from public.invite_win_campaigns
  where id = p_campaign_id for update;
  if not found then raise exception 'Campaign not found'; end if;

  if v_campaign.finalized_at is not null then
    select coalesce(jsonb_agg(jsonb_build_object(
        'winner_id', id, 'user_id', user_id, 'rank', competition_rank,
        'referrals', referrals_count, 'prize_kes', prize_amount_kes,
        'reward_kes', prize_amount_kes,
        'payout_status', payout_status)
      order by competition_rank, user_id), '[]'::jsonb)
    into v_winners from public.invite_win_winners
    where campaign_id = p_campaign_id;
    return jsonb_build_object('success', true, 'idempotent', true,
      'model', 'leaderboard_rewards',
      'campaign_id', p_campaign_id,
      'winner_records', jsonb_array_length(v_winners),
      'finalized_at', v_campaign.finalized_at, 'winners', v_winners,
      'rewards', v_winners);
  end if;

  if exists (select 1 from public.invite_win_attributions
             where campaign_id = p_campaign_id and status = 'under_review') then
    raise exception 'Resolve all referrals under review before confirming leaderboard rewards';
  end if;
  if v_campaign.status = 'draft'
     or (v_campaign.ends_at is not null and now() < v_campaign.ends_at) then
    raise exception 'Leaderboard rewards cannot be confirmed before the monthly campaign period ends';
  end if;

  with counts as (
    select inviter_user_id user_id, count(*)::integer referrals,
           max(credited_at) reached_at
    from public.invite_win_attributions
    where campaign_id = p_campaign_id and status = 'registered'
      and credited_at is not null
    group by inviter_user_id
    having count(*) >= 5
  ), allocated as (
    select user_id, referrals,
           row_number() over (order by referrals desc, reached_at asc,
                              user_id asc)::integer leaderboard_rank
    from counts
    order by referrals desc, reached_at asc, user_id asc
    limit 5
  ), stale as (
    delete from public.invite_win_winners w
    where w.campaign_id = p_campaign_id and w.payout_status = 'pending'
      and w.user_id not in (select user_id from allocated)
    returning w.id
  )
  insert into public.invite_win_winners
    (campaign_id, user_id, competition_rank, referrals_count,
     tied_users, prize_amount_kes, payout_status)
  select p_campaign_id, user_id, leaderboard_rank, referrals, 1,
         case leaderboard_rank
           when 1 then 18000 when 2 then 13000 when 3 then 9000
           when 4 then 5000 when 5 then 5000 end,
         'pending'
  from allocated
  on conflict (campaign_id, user_id) do update set
    competition_rank = excluded.competition_rank,
    referrals_count = excluded.referrals_count,
    tied_users = 1,
    prize_amount_kes = excluded.prize_amount_kes
  where public.invite_win_winners.payout_status = 'pending';
  get diagnostics v_count = row_count;

  update public.invite_win_campaigns
  set status = 'completed', finalized_at = now(), updated_at = now()
  where id = p_campaign_id and finalized_at is null
  returning * into v_campaign;

  select coalesce(jsonb_agg(jsonb_build_object(
      'winner_id', id, 'user_id', user_id, 'rank', competition_rank,
      'referrals', referrals_count, 'prize_kes', prize_amount_kes,
      'reward_kes', prize_amount_kes,
      'payout_status', payout_status)
    order by competition_rank, user_id), '[]'::jsonb)
  into v_winners from public.invite_win_winners
  where campaign_id = p_campaign_id;

  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_win_finalized', 'invite_win_campaign',
    p_campaign_id, jsonb_build_object('model', 'leaderboard_rewards',
      'winner_records', v_count, 'referral_target', 5,
      'prizes', v_campaign.prizes));
  return jsonb_build_object('success', true, 'idempotent', false,
    'model', 'leaderboard_rewards',
    'campaign_id', p_campaign_id, 'winner_records', v_count,
    'finalized_at', v_campaign.finalized_at, 'winners', v_winners,
    'rewards', v_winners);
end $$;
revoke all on function public.invite_win_finalize_campaign(uuid)
  from public, anon;
grant execute on function public.invite_win_finalize_campaign(uuid)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 5. Reward credit to the monetization balance ledger, idempotent.
--    KES reward converted with the active admin KES rate; missing
--    rate fails closed. Notification wording: leaderboard reward.
-- ------------------------------------------------------------------
alter table public.creator_earnings_ledger
  drop constraint if exists creator_earnings_ledger_earning_category_check;
do $$
begin
  if not exists (select 1 from pg_constraint
                 where conname = 'creator_earnings_ledger_earning_category_check') then
    alter table public.creator_earnings_ledger
      add constraint creator_earnings_ledger_earning_category_check check (
        earning_category in ('post_video_gift','livestream_gift',
          'creator_subscription','song_unlock','content_monetization',
          'invite_prize'));
  end if;
end $$;

create or replace function public.bl_credit_invite_winner(
  p_winner_id uuid, p_actor uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare
  v_winner public.invite_win_winners%rowtype;
  v_rate numeric;
  v_rate_id uuid;
  v_ledger_id uuid;
  v_usd numeric;
  v_expected numeric;
begin
  select * into v_winner from public.invite_win_winners
  where id = p_winner_id for update;
  if not found then raise exception 'Reward record not found'; end if;
  v_expected := case v_winner.competition_rank
    when 1 then 18000 when 2 then 13000 when 3 then 9000
    when 4 then 5000 when 5 then 5000 end;
  if v_expected is null or v_winner.prize_amount_kes <> v_expected
     or v_winner.referrals_count < 5 then
    raise exception 'Leaderboard reward does not match the fixed rank reward; credit stopped';
  end if;
  if v_winner.payout_status = 'paid' then
    select id into v_ledger_id from public.creator_earnings_ledger
    where source_type = 'invite_win_campaign'
      and source_transaction_id =
            v_winner.campaign_id::text || ':' || v_winner.user_id::text
      and earning_category = 'invite_prize';
    return jsonb_build_object('success', true, 'idempotent', true,
      'winner_id', v_winner.id, 'user_id', v_winner.user_id,
      'rank', v_winner.competition_rank,
      'prize_kes', v_winner.prize_amount_kes,
      'reward_kes', v_winner.prize_amount_kes,
      'ledger_id', v_ledger_id, 'payout_status', 'paid');
  end if;
  if v_winner.payout_status not in ('pending','approved') then
    raise exception 'Leaderboard reward is % and cannot be credited',
      v_winner.payout_status;
  end if;
  if not exists (select 1 from public.invite_win_campaigns
                 where id = v_winner.campaign_id
                   and finalized_at is not null) then
    raise exception 'Leaderboard rewards must be confirmed before rewards are credited';
  end if;

  select id, configured_rate into v_rate_id, v_rate
  from public.bl_exchange_rates
  where currency_code = 'KES' and is_active and effective_at <= now()
  order by effective_at desc limit 1;
  if v_rate is null or v_rate <= 0 then
    raise exception 'Active KES exchange rate is not configured; reward credit stopped';
  end if;
  v_usd := round(v_winner.prize_amount_kes / v_rate, 8);

  insert into public.creator_earnings_ledger
    (creator_id, earning_category, source_type, source_transaction_id,
     original_amount, original_currency, usd_amount,
     display_currency_code, display_amount, exchange_rate_id,
     transaction_status)
  values
    (v_winner.user_id, 'invite_prize', 'invite_win_campaign',
     v_winner.campaign_id::text || ':' || v_winner.user_id::text,
     v_winner.prize_amount_kes, 'KES', v_usd,
     'KES', v_winner.prize_amount_kes, v_rate_id, 'confirmed')
  on conflict (source_type, source_transaction_id, earning_category)
  do nothing
  returning id into v_ledger_id;
  if v_ledger_id is null then
    select id into v_ledger_id from public.creator_earnings_ledger
    where source_type = 'invite_win_campaign'
      and source_transaction_id =
            v_winner.campaign_id::text || ':' || v_winner.user_id::text
      and earning_category = 'invite_prize';
  end if;

  update public.invite_win_winners set
    payout_status = 'paid',
    payout_reference = 'ledger:' || v_ledger_id::text,
    approved_by = coalesce(p_actor, approved_by), paid_at = now()
  where id = v_winner.id;

  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (p_actor, v_winner.user_id, 'invite_prize_credited',
    'invite_win_winner', v_winner.id,
    jsonb_build_object('model', 'leaderboard_rewards',
      'campaign_id', v_winner.campaign_id,
      'rank', v_winner.competition_rank,
      'prize_kes', v_winner.prize_amount_kes, 'usd_amount', v_usd,
      'kes_rate', v_rate, 'ledger_id', v_ledger_id));

  perform public.bl_notify_user(v_winner.user_id, 'invite_prize_credited',
    'Invite & Win leaderboard reward credited',
    'Congratulations! Your monthly Invite & Win leaderboard reward of KSh '
      || trim(to_char(v_winner.prize_amount_kes, 'FM999,999,990.00'))
      || ' has been credited to your BanterLore monetization balance.',
    '/dashboard', 'invite_prize_credited:' || v_winner.id::text);

  return jsonb_build_object('success', true, 'idempotent', false,
    'winner_id', v_winner.id, 'user_id', v_winner.user_id,
    'rank', v_winner.competition_rank,
    'prize_kes', v_winner.prize_amount_kes,
    'reward_kes', v_winner.prize_amount_kes, 'usd_amount', v_usd,
    'ledger_id', v_ledger_id, 'payout_status', 'paid');
end $$;
revoke all on function public.bl_credit_invite_winner(uuid,uuid)
  from public, anon, authenticated;
grant execute on function public.bl_credit_invite_winner(uuid,uuid)
  to service_role;

create or replace function public.invite_win_admin_credit_winners(
  p_campaign_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_winner record; v_results jsonb := '[]'::jsonb; v_total numeric := 0;
begin
  perform public.bl_require_super_admin();
  if not exists (select 1 from public.invite_win_campaigns
                 where id = p_campaign_id and finalized_at is not null) then
    raise exception 'Confirm the leaderboard rewards (finalize) before crediting rewards';
  end if;
  for v_winner in
    select id from public.invite_win_winners
    where campaign_id = p_campaign_id
      and payout_status in ('pending','approved','paid')
    order by competition_rank, user_id
  loop
    v_results := v_results ||
      public.bl_credit_invite_winner(v_winner.id, auth.uid());
  end loop;
  select coalesce(sum(prize_amount_kes),0) into v_total
  from public.invite_win_winners
  where campaign_id = p_campaign_id and payout_status = 'paid';
  return jsonb_build_object('success', true, 'campaign_id', p_campaign_id,
    'model', 'leaderboard_rewards',
    'credited_total_kes', v_total, 'winners', v_results,
    'rewards', v_results);
end $$;
revoke all on function public.invite_win_admin_credit_winners(uuid)
  from public, anon;
grant execute on function public.invite_win_admin_credit_winners(uuid)
  to authenticated, service_role;

create or replace function public.invite_win_admin_set_payout(
  p_winner_id uuid, p_status text, p_reference text default null)
returns jsonb language plpgsql security definer
set search_path to 'public', 'pg_temp'
as $$
declare v_winner public.invite_win_winners%rowtype;
begin
  perform public.bl_require_super_admin();
  if p_status not in ('approved','paid','held','cancelled') then
    raise exception 'Invalid reward status';
  end if;
  if p_status = 'paid' then
    return public.bl_credit_invite_winner(p_winner_id, auth.uid())
           || jsonb_build_object('status', 'paid');
  end if;
  select * into v_winner from public.invite_win_winners
  where id = p_winner_id for update;
  if not found then raise exception 'Reward record not found'; end if;
  if v_winner.payout_status = 'paid' then
    raise exception 'A credited leaderboard reward cannot be changed';
  end if;
  update public.invite_win_winners set
    payout_status = p_status,
    approved_by = case when p_status = 'approved' then auth.uid()
                       else approved_by end
  where id = p_winner_id;
  insert into public.badge_admin_audit
    (actor_user_id, target_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), v_winner.user_id, 'invite_payout_' || p_status,
    'invite_win_winner', p_winner_id,
    jsonb_build_object('model', 'leaderboard_rewards',
      'reference', nullif(trim(coalesce(p_reference,'')),'')));
  return jsonb_build_object('success', true, 'status', p_status,
    'winner_id', p_winner_id);
end $$;
revoke all on function public.invite_win_admin_set_payout(uuid,text,text)
  from public, anon;
grant execute on function public.invite_win_admin_set_payout(uuid,text,text)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 6. Existing DB notification strings: draw -> leaderboard/rewards.
--    (Live at preparation: 0 such rows; kept for other environments.)
-- ------------------------------------------------------------------
update public.notifications set
  title = replace(replace(title,
            'join the draw', 'climb the monthly leaderboard'),
            'monthly draw', 'monthly leaderboard'),
  message = case when message is null then null else replace(replace(message,
            'join the draw', 'climb the monthly leaderboard'),
            'monthly draw', 'monthly leaderboard') end,
  original_message = case when original_message is null then null else replace(replace(original_message,
            'join the draw', 'climb the monthly leaderboard'),
            'monthly draw', 'monthly leaderboard') end,
  content = case when content is null then null else replace(replace(content,
            'join the draw', 'climb the monthly leaderboard'),
            'monthly draw', 'monthly leaderboard') end
where (type ilike '%invite%' or title ilike '%invite%')
  and (title ilike '%draw%' or message ilike '%draw%'
       or content ilike '%draw%');

notify pgrst, 'reload schema';
commit;
