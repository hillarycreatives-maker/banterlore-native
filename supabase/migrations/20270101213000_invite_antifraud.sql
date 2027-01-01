-- BanterLore Invite & Win anti-fraud hardening (2027-01-01).
--
-- Signals (privacy-safe, no raw identifiers stored):
--   * The app sends SHA-256("banterlore:device:" || ANDROID_ID) only.
--     ANDROID_ID is scoped to this app's signing key + device user, so it
--     survives delete/reinstall of BanterLore but is not a hardware serial,
--     IMEI, phone number or advertising ID, and resets on factory reset.
--   * The invite-win-attribution Edge Function re-hashes that client hash
--     with a server-side HMAC salt before calling these RPCs, so the value
--     stored here (p_device_hash) cannot be matched against hashes from
--     any other service. p_legacy_device_hash is the pre-salt client hash,
--     passed only to recognise rows linked before this migration; it is
--     never stored in new rows, and matched legacy rows are migrated to
--     the salted value on sight.
--   * Play Install Referrer timestamps + Play Integrity verdicts prove a
--     first-time Play install of the genuine app on a real device.
--   * A salted IP hash (Edge-side HMAC, raw IP never stored) only feeds a
--     shared-IP cluster risk flag; it never blocks on its own below the
--     review threshold.
--
-- Rules enforced here:
--   * Qualify only at >= campaign referral_target (5) counted invites:
--     dashboard/finalize already count status='registered' only and rank
--     only inviters at/above target; under_review invites do not count.
--   * One qualifying invite per device, ever: attributions.device_hash is
--     globally unique and the device ledger's counted_as_valid is never
--     reset, so delete/reinstall + same invite link cannot count again.
--   * One qualifying invite per account, ever (checked across campaigns).
--   * Self-invite blocked at capture AND at registration (same account,
--     or the inviter's own linked device), closing the link-after-capture
--     race.
--   * New account on a device already linked to an existing account does
--     not count; a genuinely new device does.
--   * Every blocked/flagged attempt is logged to invite_win_fraud_events
--     with a plain reason for the admin list. Blocked attempts create no
--     attribution and never move any count.

-- ------------------------------------------------------------------
-- 1. Fraud event log + ledger/attribution classification columns.
-- ------------------------------------------------------------------
create table if not exists public.invite_win_fraud_events (
  id uuid primary key default gen_random_uuid(),
  campaign_id uuid references public.invite_win_campaigns(id) on delete set null,
  inviter_user_id uuid,
  invitee_user_id uuid,
  device_hash text,
  event_type text not null,
  reason text not null,
  risk_flags text[] not null default '{}',
  created_at timestamptz not null default now()
);
alter table public.invite_win_fraud_events enable row level security;
revoke all on public.invite_win_fraud_events from public, anon, authenticated;
grant select, insert, update, delete on public.invite_win_fraud_events to service_role;
create index if not exists idx_invite_fraud_events_created
  on public.invite_win_fraud_events (created_at desc);
create index if not exists idx_invite_fraud_events_inviter
  on public.invite_win_fraud_events (inviter_user_id, created_at desc);

alter table public.invite_device_ledger
  add column if not exists last_seen_at timestamptz not null default now(),
  add column if not exists seen_count integer not null default 1,
  add column if not exists classification text,
  add column if not exists flag_reason text,
  add column if not exists counted_campaign_id uuid;
alter table public.invite_win_attributions
  add column if not exists device_classification text;

create or replace function public.bl_invite_log_fraud(
  p_campaign_id uuid, p_inviter uuid, p_invitee uuid, p_device_hash text,
  p_event_type text, p_reason text, p_risk_flags text[] default '{}')
returns void language sql security definer set search_path to 'public','pg_temp'
as $$
  insert into public.invite_win_fraud_events
    (campaign_id, inviter_user_id, invitee_user_id, device_hash,
     event_type, reason, risk_flags)
  values (p_campaign_id, p_inviter, p_invitee, p_device_hash,
          p_event_type, p_reason, coalesce(p_risk_flags,'{}'));
$$;
revoke all on function public.bl_invite_log_fraud(uuid,uuid,uuid,text,text,text,text[])
  from public, anon, authenticated;
grant execute on function public.bl_invite_log_fraud(uuid,uuid,uuid,text,text,text,text[])
  to service_role;

-- Migrate a legacy (unsalted) ledger row to the salted hash on sight so
-- the same physical device keeps one ledger identity across the change.
create or replace function public.bl_invite_migrate_legacy_device(
  p_device_hash text, p_legacy_device_hash text)
returns void language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
begin
  if p_legacy_device_hash is null or p_legacy_device_hash = p_device_hash then
    return;
  end if;
  update public.invite_device_ledger set device_hash = p_device_hash
   where device_hash = p_legacy_device_hash
     and not exists (select 1 from public.invite_device_ledger
                      where device_hash = p_device_hash);
  update public.invite_win_attributions set device_hash = p_device_hash
   where device_hash = p_legacy_device_hash
     and not exists (select 1 from public.invite_win_attributions
                      where device_hash = p_device_hash);
end $$;
revoke all on function public.bl_invite_migrate_legacy_device(text,text)
  from public, anon, authenticated;
grant execute on function public.bl_invite_migrate_legacy_device(text,text)
  to service_role;

-- ------------------------------------------------------------------
-- 2. Capture install: classify the device before attributing.
--    New signature (legacy hash); the old overload is dropped so no
--    caller can bypass classification. Campaign is draft, so the brief
--    deploy window before the Edge update loses no live attribution.
-- ------------------------------------------------------------------
drop function if exists public.invite_win_capture_install(
  uuid,text,timestamptz,timestamptz,text,text,text,text,text);

create or replace function public.invite_win_capture_install(
  p_inviter_user_id uuid, p_device_hash text,
  p_install_begin_at timestamptz, p_referrer_click_at timestamptz,
  p_integrity_verdict text, p_app_recognition_verdict text,
  p_licensing_verdict text, p_source text default 'play_install_referrer',
  p_ip_hash text default null, p_legacy_device_hash text default null)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare
  v_campaign public.invite_win_campaigns%rowtype;
  v_id uuid;
  v_ip_count integer := 0;
  v_risk_score integer := 0;
  v_risk_flags text[] := '{}';
  v_hashes text[];
begin
  if auth.role() <> 'service_role' then
    raise exception 'Service role required' using errcode='42501';
  end if;
  if p_inviter_user_id is null or p_device_hash is null
     or length(p_device_hash) <> 64 then
    return jsonb_build_object('success',false,'status','invalid_attribution',
      'counted',false);
  end if;
  v_hashes := array[p_device_hash];
  if p_legacy_device_hash is not null and length(p_legacy_device_hash) = 64
     and p_legacy_device_hash <> p_device_hash then
    v_hashes := v_hashes || p_legacy_device_hash;
  end if;
  if p_integrity_verdict not in ('MEETS_DEVICE_INTEGRITY','MEETS_STRONG_INTEGRITY')
     or p_app_recognition_verdict <> 'PLAY_RECOGNIZED'
     or p_licensing_verdict <> 'LICENSED' then
    return jsonb_build_object('success',false,'status','integrity_rejected',
      'counted',false,'classification','integrity_failed');
  end if;
  select * into v_campaign from public.invite_win_campaigns
   where status='published' and now() >= starts_at and now() < ends_at
   order by starts_at desc limit 1;
  if not found then
    return jsonb_build_object('success',false,'status','no_active_campaign',
      'counted',false);
  end if;
  if p_install_begin_at is null or p_referrer_click_at is null
     or p_install_begin_at < v_campaign.starts_at
     or p_install_begin_at >= v_campaign.ends_at
     or p_referrer_click_at < v_campaign.starts_at
     or p_referrer_click_at > p_install_begin_at
     or p_install_begin_at > now() + interval '5 minutes' then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'install_outside_campaign_window',
      'Install or invite click was outside the campaign window');
    return jsonb_build_object('success',false,
      'status','install_outside_campaign_window','counted',false,
      'classification','outside_campaign_window');
  end if;
  if not exists (select 1 from public.profiles
                  where user_id = p_inviter_user_id) then
    return jsonb_build_object('success',false,'status','invalid_inviter',
      'counted',false);
  end if;

  perform public.bl_invite_migrate_legacy_device(p_device_hash,
    p_legacy_device_hash);

  -- Self-invite: this device is the inviter's own linked device.
  if exists (select 1 from public.profiles
              where user_id = p_inviter_user_id
                and device_hash = any(v_hashes))
     or exists (select 1 from public.invite_device_ledger
                 where device_hash = p_device_hash
                   and linked_user_id = p_inviter_user_id) then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'self_invite_same_device',
      'Invite link opened on the inviter''s own device');
    return jsonb_build_object('success',false,'status','self_referral',
      'counted',false,'classification','self_invite_same_device');
  end if;

  -- Device already counted once (incl. delete/reinstall + same link):
  -- it can never produce another qualifying invite.
  if exists (select 1 from public.invite_device_ledger
              where device_hash = p_device_hash and counted_as_valid)
     or exists (select 1 from public.invite_win_attributions
                 where device_hash = p_device_hash
                   and status in ('registered','under_review')) then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'reinstall_or_duplicate_device',
      'This device already produced a counted invite; reinstall/rejoin does not count again');
    return jsonb_build_object('success',false,
      'status','device_already_attributed','counted',false,
      'classification','reinstall_or_duplicate_device');
  end if;

  -- New account would be on a device already linked to an existing
  -- account: not a new person/device, does not count.
  if exists (select 1 from public.profiles
              where device_hash = any(v_hashes)
                and user_id <> p_inviter_user_id)
     or exists (select 1 from public.invite_device_ledger
                 where device_hash = p_device_hash
                   and linked_user_id is not null
                   and linked_user_id <> p_inviter_user_id) then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'existing_account_same_device',
      'Device is already linked to an existing BanterLore account');
    return jsonb_build_object('success',false,
      'status','device_already_linked_to_account','counted',false,
      'classification','existing_account_same_device');
  end if;

  -- An earlier attribution for this device (any inviter/campaign) means
  -- the device was already claimed by an invite link.
  if exists (select 1 from public.invite_win_attributions
              where device_hash = p_device_hash) then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'reinstall_or_duplicate_device',
      'Device was already attributed to an invite link');
    return jsonb_build_object('success',false,
      'status','device_already_attributed','counted',false,
      'classification','reinstall_or_duplicate_device');
  end if;

  if p_ip_hash is not null and length(p_ip_hash) = 64 then
    select count(*)::integer into v_ip_count
      from public.invite_win_attributions
     where campaign_id = v_campaign.id and ip_hash = p_ip_hash
       and status <> 'rejected';
    if v_ip_count >= 9 then
      v_risk_score := 40; v_risk_flags := array['shared_ip_cluster'];
    elsif v_ip_count >= 4 then
      v_risk_score := 20; v_risk_flags := array['shared_ip_cluster'];
    end if;
  end if;

  insert into public.invite_win_attributions(
    campaign_id, inviter_user_id, device_hash, install_begin_at,
    referrer_click_at, integrity_verdict, app_recognition_verdict,
    licensing_verdict, source, ip_hash, risk_score, risk_flags, status,
    device_classification)
  values (
    v_campaign.id, p_inviter_user_id, p_device_hash, p_install_begin_at,
    p_referrer_click_at, p_integrity_verdict, p_app_recognition_verdict,
    p_licensing_verdict,
    coalesce(nullif(p_source,''),'play_install_referrer'), p_ip_hash,
    v_risk_score, v_risk_flags, 'installed', 'new_device')
  on conflict (device_hash) do nothing
  returning id into v_id;

  if v_id is null then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'reinstall_or_duplicate_device',
      'Device was already attributed to an invite link');
    return jsonb_build_object('success',false,
      'status','device_already_attributed','counted',false,
      'classification','reinstall_or_duplicate_device');
  end if;

  insert into public.invite_device_ledger(
    device_hash, inviter_id, counted_as_valid, classification,
    last_seen_at, seen_count)
  values (p_device_hash, p_inviter_user_id, false, 'new_device', now(), 1)
  on conflict (device_hash) do update set
    inviter_id = coalesce(public.invite_device_ledger.inviter_id,
                          excluded.inviter_id),
    classification = 'new_device',
    last_seen_at = now(),
    seen_count = public.invite_device_ledger.seen_count + 1,
    updated_at = now();

  if v_risk_score >= 40 then
    perform public.bl_invite_log_fraud(v_campaign.id, p_inviter_user_id, null,
      p_device_hash, 'shared_ip_cluster',
      'Many invite installs share one network address; held for admin review',
      v_risk_flags);
  end if;

  return jsonb_build_object('success',true,'status','install_attributed',
    'attribution_id',v_id,'campaign_id',v_campaign.id,
    'classification','new_device','counted',false,
    'risk_score',v_risk_score,'risk_flags',to_jsonb(v_risk_flags));
end $$;
revoke all on function public.invite_win_capture_install(
  uuid,text,timestamptz,timestamptz,text,text,text,text,text,text)
  from public, anon, authenticated;
grant execute on function public.invite_win_capture_install(
  uuid,text,timestamptz,timestamptz,text,text,text,text,text,text)
  to service_role;

-- ------------------------------------------------------------------
-- 3. Complete registration: re-check every fraud rule at credit time.
-- ------------------------------------------------------------------
drop function if exists public.invite_win_complete_registration(
  uuid,text,text,text,text);

create or replace function public.invite_win_complete_registration(
  p_user_id uuid, p_device_hash text, p_integrity_verdict text,
  p_app_recognition_verdict text, p_licensing_verdict text,
  p_legacy_device_hash text default null)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare
  v_attr public.invite_win_attributions%rowtype;
  v_campaign public.invite_win_campaigns%rowtype;
  v_created timestamptz;
  v_hashes text[];
  v_flagged boolean;
begin
  if auth.role() <> 'service_role' then
    raise exception 'Service role required' using errcode='42501';
  end if;
  if p_user_id is null or p_device_hash is null
     or length(p_device_hash) <> 64 then
    return jsonb_build_object('success',false,'status','invalid_registration',
      'counted',false);
  end if;
  v_hashes := array[p_device_hash];
  if p_legacy_device_hash is not null and length(p_legacy_device_hash) = 64
     and p_legacy_device_hash <> p_device_hash then
    v_hashes := v_hashes || p_legacy_device_hash;
  end if;

  perform public.bl_invite_migrate_legacy_device(p_device_hash,
    p_legacy_device_hash);

  select * into v_attr from public.invite_win_attributions
   where device_hash = p_device_hash for update;
  if not found then
    return jsonb_build_object('success',false,'status','no_matching_install',
      'counted',false,'classification','no_matching_install');
  end if;

  -- Replay on the same device/account is idempotent; a different new
  -- account on the same device never counts again.
  if v_attr.status in ('registered','under_review')
     and v_attr.credited_at is not null then
    if v_attr.invitee_user_id = p_user_id then
      return jsonb_build_object('success',true,'status','already_credited',
        'credited',v_attr.status = 'registered',
        'counted',v_attr.status = 'registered',
        'classification','reinstall_or_duplicate_device');
    end if;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'new_account_same_device',
      'A different new account on a device that already counted does not count again');
    return jsonb_build_object('success',false,'status','device_already_used',
      'counted',false,'classification','new_account_same_device');
  end if;
  if v_attr.status not in ('installed','under_review')
     or v_attr.credited_at is not null then
    return jsonb_build_object('success',false,'status','ineligible_attribution',
      'counted',false);
  end if;

  -- Self-invite, including the inviter linking this device after capture.
  if v_attr.inviter_user_id = p_user_id
     or exists (select 1 from public.profiles
                 where user_id = v_attr.inviter_user_id
                   and device_hash = any(v_hashes))
     or exists (select 1 from public.invite_device_ledger
                 where device_hash = p_device_hash
                   and linked_user_id = v_attr.inviter_user_id) then
    update public.invite_win_attributions
       set status='rejected',
           rejection_reason='Self-invite: device belongs to the inviter',
           device_classification='self_invite_same_device', updated_at=now()
     where id = v_attr.id;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'self_invite_same_device',
      'Invitee device is the inviter''s own device');
    return jsonb_build_object('success',false,'status','self_referral',
      'counted',false,'classification','self_invite_same_device');
  end if;

  select * into v_campaign from public.invite_win_campaigns
   where id = v_attr.campaign_id for update;
  if not found then
    return jsonb_build_object('success',false,'status','campaign_not_found',
      'counted',false);
  end if;
  if v_campaign.finalized_at is not null then
    return jsonb_build_object('success',false,'status','campaign_finalized',
      'counted',false);
  end if;
  if p_integrity_verdict not in ('MEETS_DEVICE_INTEGRITY','MEETS_STRONG_INTEGRITY')
     or p_app_recognition_verdict <> 'PLAY_RECOGNIZED'
     or p_licensing_verdict <> 'LICENSED' then
    return jsonb_build_object('success',false,'status','integrity_rejected',
      'counted',false,'classification','integrity_failed');
  end if;

  select created_at into v_created from auth.users where id = p_user_id;
  if v_created is null or v_created < v_campaign.starts_at
     or v_created >= v_campaign.ends_at then
    update public.invite_win_attributions
       set status='rejected',
           rejection_reason='Account was not newly created during the campaign',
           device_classification='existing_account', updated_at=now()
     where id = v_attr.id;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'existing_account',
      'Account existed before the campaign or was created after it ended');
    return jsonb_build_object('success',false,
      'status','account_not_new_during_campaign','counted',false,
      'classification','existing_account');
  end if;

  if exists (select 1 from public.profiles
              where device_hash = any(v_hashes)
                and user_id not in (p_user_id, v_attr.inviter_user_id))
     or exists (select 1 from public.invite_device_ledger
                 where device_hash = p_device_hash
                   and linked_user_id is not null
                   and linked_user_id not in (p_user_id, v_attr.inviter_user_id)) then
    update public.invite_win_attributions
       set status='rejected',
           rejection_reason='Device is linked to another existing account',
           device_classification='existing_account_same_device',
           updated_at=now()
     where id = v_attr.id;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'existing_account_same_device',
      'Device is already linked to another existing account');
    return jsonb_build_object('success',false,
      'status','device_account_conflict','counted',false,
      'classification','existing_account_same_device');
  end if;

  -- One qualifying invite per account, ever (any campaign, any device).
  if exists (select 1 from public.invite_win_attributions
              where invitee_user_id = p_user_id and id <> v_attr.id
                and status in ('registered','under_review')
                and credited_at is not null) then
    update public.invite_win_attributions
       set status='rejected',
           rejection_reason='Account already counted as an invite',
           device_classification='account_already_counted', updated_at=now()
     where id = v_attr.id;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'account_already_counted',
      'This account already produced a counted invite');
    return jsonb_build_object('success',false,
      'status','account_already_counted','counted',false,
      'classification','account_already_counted');
  end if;

  if exists (select 1 from public.invite_device_ledger
              where device_hash = p_device_hash and counted_as_valid
                and linked_user_id is distinct from p_user_id) then
    update public.invite_win_attributions
       set status='rejected',
           rejection_reason='Device already produced a counted invite',
           device_classification='reinstall_or_duplicate_device',
           updated_at=now()
     where id = v_attr.id;
    perform public.bl_invite_log_fraud(v_attr.campaign_id,
      v_attr.inviter_user_id, p_user_id, p_device_hash,
      'reinstall_or_duplicate_device',
      'Device already produced a counted invite');
    return jsonb_build_object('success',false,'status','device_already_used',
      'counted',false,'classification','reinstall_or_duplicate_device');
  end if;

  v_flagged := v_attr.risk_score >= 40 or v_attr.status = 'under_review';
  update public.invite_win_attributions
     set invitee_user_id = p_user_id,
         status = case when v_flagged then 'under_review' else 'registered' end,
         registered_at = now(), credited_at = now(),
         integrity_verdict = p_integrity_verdict,
         app_recognition_verdict = p_app_recognition_verdict,
         licensing_verdict = p_licensing_verdict,
         device_classification = 'new_device', updated_at = now()
   where id = v_attr.id;

  insert into public.invite_device_ledger(
    device_hash, inviter_id, linked_user_id, counted_as_valid,
    classification, counted_campaign_id, last_seen_at, seen_count)
  values (p_device_hash, v_attr.inviter_user_id, p_user_id, true,
          'new_device', v_attr.campaign_id, now(), 1)
  on conflict (device_hash) do update set
    inviter_id = coalesce(public.invite_device_ledger.inviter_id,
                          excluded.inviter_id),
    linked_user_id = excluded.linked_user_id,
    counted_as_valid = true,
    classification = 'new_device',
    counted_campaign_id = excluded.counted_campaign_id,
    last_seen_at = now(),
    seen_count = public.invite_device_ledger.seen_count + 1,
    updated_at = now();

  -- Bind the invitee account to the salted device hash (migrating a
  -- legacy value), so later accounts on this device are recognised.
  perform set_config('app.bypass_profile_guard','on',true);
  update public.profiles set device_hash = p_device_hash
   where user_id = p_user_id
     and (device_hash is null or device_hash = ''
          or device_hash = any(v_hashes));

  return jsonb_build_object('success',true,
    'status', case when v_flagged then 'under_review'
                   else 'referral_credited' end,
    'credited', not v_flagged, 'counted', not v_flagged,
    'classification','new_device',
    'inviter_user_id', v_attr.inviter_user_id);
end $$;
revoke all on function public.invite_win_complete_registration(
  uuid,text,text,text,text,text) from public, anon, authenticated;
grant execute on function public.invite_win_complete_registration(
  uuid,text,text,text,text,text) to service_role;

-- ------------------------------------------------------------------
-- 4. Integrity-verified device linking (Edge action link_device).
--    The old bare RPC accepted any 64-hex value from any signed-in
--    user, letting an inviter plant a fake hash and self-invite from
--    the real device. It now refuses; linking must come through the
--    Play-Integrity-verified Edge function.
-- ------------------------------------------------------------------
create or replace function public.invite_win_link_device(
  p_user_id uuid, p_device_hash text,
  p_legacy_device_hash text default null)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare
  v_hashes text[];
  v_existing text;
  v_classification text := 'new_device';
begin
  if auth.role() <> 'service_role' then
    raise exception 'Service role required' using errcode='42501';
  end if;
  if p_user_id is null or p_device_hash is null
     or length(p_device_hash) <> 64 then
    return jsonb_build_object('success',false,'error','Invalid device hash');
  end if;
  v_hashes := array[p_device_hash];
  if p_legacy_device_hash is not null and length(p_legacy_device_hash) = 64
     and p_legacy_device_hash <> p_device_hash then
    v_hashes := v_hashes || p_legacy_device_hash;
  end if;

  perform public.bl_invite_migrate_legacy_device(p_device_hash,
    p_legacy_device_hash);

  select device_hash into v_existing from public.profiles
   where user_id = p_user_id for update;
  if not found then
    return jsonb_build_object('success',false,'error','Profile not found');
  end if;
  if v_existing is not null and v_existing <> ''
     and not (v_existing = any(v_hashes)) then
    -- Account already bound to a different device: never overwrite, so a
    -- hash cannot be rotated to hide a self-invite device.
    perform public.bl_invite_log_fraud(null, null, p_user_id, p_device_hash,
      'device_mismatch',
      'Account is already linked to a different device; link not changed');
    return jsonb_build_object('success',false,
      'error','This account is already linked to a different device',
      'classification','device_mismatch');
  end if;

  if exists (select 1 from public.profiles
              where device_hash = any(v_hashes) and user_id <> p_user_id)
     or exists (select 1 from public.invite_device_ledger
                 where device_hash = p_device_hash
                   and linked_user_id is not null
                   and linked_user_id <> p_user_id) then
    v_classification := 'existing_account_same_device';
  end if;

  perform set_config('app.bypass_profile_guard','on',true);
  update public.profiles set device_hash = p_device_hash
   where user_id = p_user_id;

  insert into public.invite_device_ledger(
    device_hash, linked_user_id, counted_as_valid, classification,
    last_seen_at, seen_count)
  values (p_device_hash, p_user_id, false, v_classification, now(), 1)
  on conflict (device_hash) do update set
    linked_user_id = coalesce(public.invite_device_ledger.linked_user_id,
                              excluded.linked_user_id),
    classification = case
      when public.invite_device_ledger.counted_as_valid
        then public.invite_device_ledger.classification
      else excluded.classification end,
    last_seen_at = now(),
    seen_count = public.invite_device_ledger.seen_count + 1,
    updated_at = now();

  return jsonb_build_object('success',true,
    'classification', v_classification);
end $$;
revoke all on function public.invite_win_link_device(uuid,text,text)
  from public, anon, authenticated;
grant execute on function public.invite_win_link_device(uuid,text,text)
  to service_role;

create or replace function public.link_user_device_hash(p_device_hash text)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
begin
  -- Superseded by the integrity-verified invite-win-attribution Edge
  -- action link_device. Kept as a fail-closed stub so old app versions
  -- get a clean refusal instead of planting an unverified hash.
  return jsonb_build_object('success',false,
    'error','Device linking requires the updated app');
end $$;
revoke all on function public.link_user_device_hash(text) from public, anon;
grant execute on function public.link_user_device_hash(text)
  to authenticated, service_role;

-- ------------------------------------------------------------------
-- 5. Admin: flagged list with reasons (super-admin only, matching the
--    rest of Invite & Win admin). Overview gains fraud_events +
--    flag_summary; review/restore tighten from platform-admin.
-- ------------------------------------------------------------------
create or replace function public.invite_win_admin_get_overview()
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare
  v_campaign public.invite_win_campaigns%rowtype;
  v_attributions jsonb;
  v_winners jsonb;
  v_fraud jsonb;
  v_summary jsonb;
begin
  perform public.bl_require_super_admin();
  select * into v_campaign from public.invite_win_campaigns
   order by created_at desc limit 1;
  select coalesce(jsonb_agg(jsonb_build_object(
    'id',a.id,'inviter_user_id',a.inviter_user_id,'inviter_handle',ip.username,
    'invitee_user_id',a.invitee_user_id,'invitee_handle',ep.username,
    'status',a.status,'risk_score',a.risk_score,'risk_flags',a.risk_flags,
    'rejection_reason',a.rejection_reason,
    'device_classification',a.device_classification,
    'installed_at',a.installed_at,'registered_at',a.registered_at,
    'credited_at',a.credited_at)
    order by a.created_at desc),'[]'::jsonb)
  into v_attributions
  from public.invite_win_attributions a
  left join public.profiles ip on ip.user_id = a.inviter_user_id
  left join public.profiles ep on ep.user_id = a.invitee_user_id
  where v_campaign.id is not null and a.campaign_id = v_campaign.id;
  select coalesce(jsonb_agg(jsonb_build_object(
    'id',w.id,'user_id',w.user_id,'username',p.username,
    'rank',w.competition_rank,'referrals',w.referrals_count,
    'tied_users',w.tied_users,'prize_kes',w.prize_amount_kes,
    'payout_status',w.payout_status,'payout_reference',w.payout_reference)
    order by w.competition_rank,w.user_id),'[]'::jsonb)
  into v_winners
  from public.invite_win_winners w
  left join public.profiles p on p.user_id = w.user_id
  where v_campaign.id is not null and w.campaign_id = v_campaign.id;
  select coalesce(jsonb_agg(jsonb_build_object(
    'id',f.id,'event_type',f.event_type,'reason',f.reason,
    'inviter_user_id',f.inviter_user_id,'inviter_handle',ip.username,
    'invitee_user_id',f.invitee_user_id,'invitee_handle',ep.username,
    'risk_flags',f.risk_flags,'created_at',f.created_at)
    order by f.created_at desc),'[]'::jsonb)
  into v_fraud
  from (select * from public.invite_win_fraud_events
         where v_campaign.id is null or campaign_id = v_campaign.id
            or campaign_id is null
         order by created_at desc limit 100) f
  left join public.profiles ip on ip.user_id = f.inviter_user_id
  left join public.profiles ep on ep.user_id = f.invitee_user_id;
  select coalesce(jsonb_agg(jsonb_build_object(
    'event_type',event_type,'count',n) order by n desc),'[]'::jsonb)
  into v_summary
  from (select event_type, count(*)::integer n
          from public.invite_win_fraud_events
         where v_campaign.id is null or campaign_id = v_campaign.id
            or campaign_id is null
         group by event_type) s;
  return jsonb_build_object(
    'campaign', case when v_campaign.id is null then null
                     else to_jsonb(v_campaign) end,
    'attributions', v_attributions, 'winners', v_winners,
    'fraud_events', v_fraud, 'flag_summary', v_summary);
end $$;
revoke all on function public.invite_win_admin_get_overview()
  from public, anon;
grant execute on function public.invite_win_admin_get_overview()
  to authenticated, service_role;

create or replace function public.invite_win_admin_review_attribution(
  p_attribution_id uuid, p_decision text, p_reason text default null)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare v_campaign_id uuid;
begin
  perform public.bl_require_super_admin();
  if p_decision not in ('under_review','rejected') then
    raise exception 'Invalid attribution decision';
  end if;
  select campaign_id into v_campaign_id from public.invite_win_attributions
   where id = p_attribution_id for update;
  if not found then raise exception 'Attribution not found'; end if;
  if exists (select 1 from public.invite_win_campaigns
              where id = v_campaign_id and finalized_at is not null) then
    raise exception 'Winner results are finalized; referral decisions are locked';
  end if;
  update public.invite_win_attributions
     set status = p_decision, rejection_reason = p_reason, updated_at = now()
   where id = p_attribution_id
     and status in ('installed','registered','under_review');
  if not found then
    raise exception 'Attribution not found or already finalized';
  end if;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_attribution_' || p_decision,
          'invite_win_attribution', p_attribution_id,
          jsonb_build_object('reason', p_reason));
  return jsonb_build_object('success',true,'status',p_decision);
end $$;
revoke all on function public.invite_win_admin_review_attribution(uuid,text,text)
  from public, anon;
grant execute on function public.invite_win_admin_review_attribution(uuid,text,text)
  to authenticated, service_role;

create or replace function public.invite_win_admin_restore_attribution(
  p_attribution_id uuid)
returns jsonb language plpgsql security definer
set search_path to 'public','pg_temp'
as $$
declare v_campaign_id uuid;
begin
  perform public.bl_require_super_admin();
  select campaign_id into v_campaign_id from public.invite_win_attributions
   where id = p_attribution_id for update;
  if not found then raise exception 'Attribution not found'; end if;
  if exists (select 1 from public.invite_win_campaigns
              where id = v_campaign_id and finalized_at is not null) then
    raise exception 'Winner results are finalized; referral decisions are locked';
  end if;
  update public.invite_win_attributions
     set status='registered', rejection_reason=null, updated_at=now()
   where id = p_attribution_id and status = 'under_review'
     and invitee_user_id is not null and credited_at is not null;
  if not found then
    raise exception 'Under-review registered attribution not found';
  end if;
  insert into public.badge_admin_audit
    (actor_user_id, action, entity_type, entity_id, details)
  values (auth.uid(), 'invite_attribution_restored',
          'invite_win_attribution', p_attribution_id, '{}'::jsonb);
  return jsonb_build_object('success',true,'status','registered');
end $$;
revoke all on function public.invite_win_admin_restore_attribution(uuid)
  from public, anon;
grant execute on function public.invite_win_admin_restore_attribution(uuid)
  to authenticated, service_role;
