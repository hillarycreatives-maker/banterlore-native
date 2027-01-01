-- BanterLore music distribution + 60s preview server contract.
-- Prepared locally 2027-01-01. NOT applied. Additive; safe to re-run.
-- Live facts this builds on (verified read-only 2027-01-01):
--   posted_songs(id,user_id->profiles.id,title,artist_name,audio_url,
--     preview_url,full_audio_url CHECK private://%,preview_start_seconds,
--     preview_end_seconds,moderation_status,is_active,track_price,
--     unlock_price,storage_path,isrc_code,duration,...) 3 rows, all
--     approved/active, preview window 0-30, audio_url/preview_url are http,
--     full_audio_url private://audio-uploads/... on 2/3.
--   song_unlocks(user_id=auth uid,song_id, UNIQUE(user_id,song_id))
--   unlocked_songs(user_id->profiles.id,song_id, UNIQUE) legacy
--   platform_economy_settings(song_unlock_cost_coins=1,
--     song_owner_share_coins=0.7, coin_to_ksh=0.5)
--   unlock_music_with_coins(uuid,text,numeric,numeric,numeric) exists but
--     hardcodes 1/0.7/0.3 and returns the private:// full path.
--   admin_set_song_status(text,text,text) super-admin approve/hold/reject.
--   Only storage bucket live: chat-attachments (private). No music bucket.
--
-- CORE RULE: a signed URL to the FULL object cannot cap playback at 60s.
-- Locked playback therefore requires a physically separate preview
-- rendition whose verified duration is <= 60s. If none exists the server
-- returns NO playable URL (fail closed) instead of the full track with a
-- client-side timer.

begin;

-- 1. Private buckets. No direct client SELECT policy is created for either:
--    playback goes through get-music-playback-url (service-role signing
--    after music_playback_authorization). Uploads are owner-prefixed.
insert into storage.buckets (id, name, public)
values ('music-full', 'music-full', false),
       ('music-previews', 'music-previews', false),
       ('audio-uploads', 'audio-uploads', false)
on conflict (id) do update set public = false;

-- 2. Track columns for the contract (all nullable/additive).
alter table public.posted_songs
  add column if not exists preview_storage_path text,
  add column if not exists preview_bucket text not null default 'music-previews',
  add column if not exists preview_duration_seconds numeric,
  add column if not exists full_storage_path text,
  add column if not exists full_bucket text not null default 'music-full',
  add column if not exists release_date date,
  add column if not exists rights_confirmed_at timestamptz;

-- Backfill full path from the existing private://bucket/path convention.
update public.posted_songs
   set full_bucket = split_part(replace(full_audio_url, 'private://', ''), '/', 1),
       full_storage_path = substring(replace(full_audio_url, 'private://', '')
                                     from position('/' in replace(full_audio_url, 'private://', '')) + 1)
 where full_audio_url like 'private://%/%'
   and full_storage_path is null;

-- Preview window can never exceed 60s, whatever a client writes.
alter table public.posted_songs
  drop constraint if exists posted_songs_preview_window_max60;
alter table public.posted_songs
  add constraint posted_songs_preview_window_max60 check (
    preview_start_seconds is null or preview_end_seconds is null or
    (preview_start_seconds >= 0 and preview_end_seconds > preview_start_seconds
     and preview_end_seconds - preview_start_seconds <= 60)
  ) not valid;
alter table public.posted_songs
  drop constraint if exists posted_songs_preview_duration_max60;
alter table public.posted_songs
  add constraint posted_songs_preview_duration_max60 check (
    preview_duration_seconds is null or
    (preview_duration_seconds > 0 and preview_duration_seconds <= 60)
  ) not valid;

-- 3. Distribution submissions (separate from publish moderation so an
--    external-distribution state can never silently publish a track).
create table if not exists public.music_distribution_submissions (
  id uuid primary key default gen_random_uuid(),
  song_id uuid not null references public.posted_songs(id) on delete cascade,
  artist_profile_id uuid not null references public.profiles(id) on delete cascade,
  status text not null default 'submitted' check (status in
    ('submitted','in_review','approved','rejected','withdrawn')),
  aggregator_name text,
  aggregator_status text not null default 'not_sent' check (aggregator_status in
    ('not_sent','queued','sent','live','failed')),
  aggregator_external_id text,
  isrc_code text,
  release_date date,
  rights_confirmed_at timestamptz not null,
  metadata jsonb not null default '{}'::jsonb,
  reviewed_by uuid,
  review_reason text,
  reviewed_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create unique index if not exists music_dist_one_open_per_song
  on public.music_distribution_submissions(song_id)
  where status in ('submitted','in_review');
create index if not exists music_dist_status_idx
  on public.music_distribution_submissions(status, created_at);

-- 4. External aggregator config: disabled by default, fail closed.
create table if not exists public.music_aggregator_config (
  id integer primary key default 1 check (id = 1),
  enabled boolean not null default false,
  provider text,
  updated_by uuid,
  updated_at timestamptz not null default now()
);
insert into public.music_aggregator_config (id, enabled)
values (1, false) on conflict (id) do nothing;

alter table public.music_distribution_submissions enable row level security;
alter table public.music_aggregator_config enable row level security;

drop policy if exists music_dist_owner_read on public.music_distribution_submissions;
create policy music_dist_owner_read on public.music_distribution_submissions
  for select to authenticated using (
    exists (select 1 from public.profiles p
             where p.id = artist_profile_id and p.user_id = auth.uid())
    or public.is_platform_admin());
drop policy if exists music_agg_admin_read on public.music_aggregator_config;
create policy music_agg_admin_read on public.music_aggregator_config
  for select to authenticated using (public.is_platform_admin());
-- No client INSERT/UPDATE/DELETE policies: writes only via RPCs below.
revoke insert, update, delete on public.music_distribution_submissions from anon, authenticated;
revoke insert, update, delete on public.music_aggregator_config from anon, authenticated;

-- 5. Safe public catalog view: never exposes audio/preview/full URLs or
--    storage paths. Clients list from here, then ask the Edge Function
--    for a playback URL per track.
create or replace view public.music_tracks_public as
select ps.id, ps.user_id as artist_profile_id, ps.title, ps.artist_name,
       ps.cover_art_url, ps.image_url, ps.genre, ps.duration,
       ps.plays_count, ps.likes_count, ps.shares_count, ps.created_at,
       ps.isrc_code, ps.release_date,
       coalesce(ps.track_price,
                (select song_unlock_cost_coins from public.platform_economy_settings limit 1))
         as unlock_cost_coins,
       (coalesce(ps.track_price,
                (select song_unlock_cost_coins from public.platform_economy_settings limit 1), 0) > 0)
         as requires_unlock,
       least(60, greatest(0, coalesce(ps.preview_end_seconds, 60)
                              - coalesce(ps.preview_start_seconds, 0)))
         as preview_seconds,
       (ps.preview_storage_path is not null
        and ps.preview_duration_seconds is not null
        and ps.preview_duration_seconds <= 60) as preview_ready
  from public.posted_songs ps
 where coalesce(ps.is_active, false) = true
   and coalesce(ps.moderation_status, 'pending') = 'approved';
grant select on public.music_tracks_public to anon, authenticated;

-- 6. Playback authorization. Returns access level + price ONLY, never a
--    URL/path. The Edge Function signs after this says preview/full.
create or replace function public.music_playback_authorization(p_song_id uuid)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_profile uuid;
  s record;
  v_cost numeric;
  v_unlocked boolean := false;
  v_owner boolean := false;
begin
  select ps.*, p.user_id as owner_auth_id into s
    from public.posted_songs ps
    left join public.profiles p on p.id = ps.user_id
   where ps.id = p_song_id;
  if not found then
    return jsonb_build_object('access','denied','reason','not_found');
  end if;
  select id into v_profile from public.profiles where user_id = v_uid limit 1;
  v_owner := v_uid is not null and (s.owner_auth_id = v_uid or s.user_id = v_uid);
  if not (coalesce(s.is_active,false) and coalesce(s.moderation_status,'pending')='approved')
     and not v_owner
     and not (v_uid is not null and public.is_platform_admin()) then
    return jsonb_build_object('access','denied','reason','not_published');
  end if;
  select coalesce(s.track_price, e.song_unlock_cost_coins)
    into v_cost from public.platform_economy_settings e limit 1;
  v_cost := coalesce(v_cost, s.track_price);
  if v_cost is null then  -- unknown price: fail closed, preview only
    return jsonb_build_object('access','preview','reason','price_unknown',
      'requires_unlock',true,'unlock_cost_coins',null,
      'preview_ready', s.preview_storage_path is not null
                       and coalesce(s.preview_duration_seconds,999) <= 60,
      'preview_seconds', least(60, coalesce(s.preview_duration_seconds,60)));
  end if;
  if v_uid is not null then
    v_unlocked := exists (select 1 from public.song_unlocks
                           where user_id = v_uid and song_id = p_song_id)
               or (v_profile is not null and exists
                     (select 1 from public.unlocked_songs
                       where user_id = v_profile and song_id = p_song_id));
  end if;
  if v_owner or v_unlocked or v_cost <= 0 then
    return jsonb_build_object('access','full','is_unlocked',true,
      'owner_access',v_owner,'requires_unlock',v_cost > 0,
      'unlock_cost_coins',v_cost);
  end if;
  return jsonb_build_object('access','preview','is_unlocked',false,
    'requires_unlock',true,'unlock_cost_coins',v_cost,
    'preview_ready', s.preview_storage_path is not null
                     and coalesce(s.preview_duration_seconds,999) <= 60,
    'preview_seconds', least(60, coalesce(s.preview_duration_seconds,60)));
end $$;
revoke all on function public.music_playback_authorization(uuid) from public;
grant execute on function public.music_playback_authorization(uuid) to anon, authenticated;

-- 7. Unlock: server-derived price/share from admin config (caller amounts
--    kept in the signature for compatibility and IGNORED). Idempotent.
--    Returns access only; client then calls get-music-playback-url.
create or replace function public.unlock_music_with_coins(
  p_media_id uuid, p_media_type text default 'audio',
  p_cost_coins numeric default null,
  p_artist_share_coins numeric default null,
  p_app_fee_coins numeric default null)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_profile uuid; v_owner_profile uuid; v_owner_auth uuid;
  v_cost numeric; v_share numeric; v_balance numeric; v_title text;
  v_is_video boolean := lower(coalesce(p_media_type,'audio')) = 'video';
begin
  if v_uid is null then
    return jsonb_build_object('success',false,'error','unauthenticated');
  end if;
  if lower(coalesce(p_media_type,'audio')) not in ('audio','video') then
    return jsonb_build_object('success',false,'error','invalid_media_type');
  end if;
  select id into v_profile from public.profiles where user_id = v_uid limit 1;
  if v_profile is null then
    return jsonb_build_object('success',false,'error','profile_not_found');
  end if;
  if v_is_video then
    -- Video pricing is not in platform_economy_settings live; keep the
    -- existing server values (4/3/1) until admin config covers video.
    v_cost := 4; v_share := 3;
    select ps.user_id, ps.title into v_owner_profile, v_title
      from public.posted_songs ps
     where ps.id = p_media_id and coalesce(ps.is_active,false)
       and coalesce(ps.moderation_status,'pending')='approved'
       and ps.video_url like 'private://%';
  else
    select ps.user_id, ps.title,
           coalesce(ps.track_price, e.song_unlock_cost_coins),
           case when coalesce(e.song_unlock_cost_coins,0) > 0
                then round(coalesce(ps.track_price, e.song_unlock_cost_coins)
                           * e.song_owner_share_coins / e.song_unlock_cost_coins, 2)
                else 0 end
      into v_owner_profile, v_title, v_cost, v_share
      from public.posted_songs ps
      cross join public.platform_economy_settings e
     where ps.id = p_media_id and coalesce(ps.is_active,false)
       and coalesce(ps.moderation_status,'pending')='approved'
       and (ps.full_storage_path is not null or ps.full_audio_url like 'private://%');
  end if;
  if v_owner_profile is null or v_cost is null then
    return jsonb_build_object('success',false,'error','media_not_ready');
  end if;
  v_share := least(coalesce(v_share,0), v_cost);
  select user_id into v_owner_auth from public.profiles where id = v_owner_profile;
  if v_owner_profile = v_profile or v_owner_auth = v_uid then
    return jsonb_build_object('success',true,'owner_access',true,'access','full');
  end if;
  if (v_is_video and exists (select 1 from public.music_video_unlocks
                              where user_id=v_uid and post_id=p_media_id))
     or (not v_is_video and (exists (select 1 from public.song_unlocks
                                      where user_id=v_uid and song_id=p_media_id)
          or exists (select 1 from public.unlocked_songs
                      where user_id=v_profile and song_id=p_media_id))) then
    return jsonb_build_object('success',true,'already_unlocked',true,'access','full');
  end if;
  if v_cost > 0 then
    select balance into v_balance from public.wallets
     where user_id = v_uid for update;
    if coalesce(v_balance,0) < v_cost then
      return jsonb_build_object('success',false,'error','insufficient_coins',
                                'required',v_cost,'balance',coalesce(v_balance,0));
    end if;
    update public.wallets set balance = balance - v_cost where user_id = v_uid;
    insert into public.coin_transactions (user_id, amount, transaction_type, description, status)
    values (v_profile, -v_cost,
            case when v_is_video then 'music_video_unlock' else 'song_unlock' end,
            'Unlocked: ' || coalesce(v_title,'track'), 'completed');
    if v_owner_auth is not null and v_share > 0 then
      insert into public.wallets (user_id, balance) values (v_owner_auth, v_share)
        on conflict (user_id) do update set balance = public.wallets.balance + excluded.balance;
      insert into public.coin_transactions (user_id, amount, transaction_type, description, status)
      values (v_owner_profile, v_share, 'song_unlock_earning',
              'Unlock earning: ' || coalesce(v_title,'track'), 'completed');
    end if;
  end if;
  if v_is_video then
    insert into public.music_video_unlocks (user_id, post_id, coins_paid, artist_share_coins, app_fee_coins)
    values (v_uid, p_media_id, v_cost, v_share, v_cost - v_share)
    on conflict (user_id, post_id) do nothing;
  else
    insert into public.song_unlocks (user_id, song_id) values (v_uid, p_media_id)
    on conflict (user_id, song_id) do nothing;
  end if;
  return jsonb_build_object('success',true,'access','full',
    'media_type', case when v_is_video then 'video' else 'audio' end,
    'cost_coins',v_cost,'artist_share_coins',v_share,
    'app_fee_coins',v_cost - v_share);
end $$;
revoke all on function public.unlock_music_with_coins(uuid,text,numeric,numeric,numeric) from public, anon;
grant execute on function public.unlock_music_with_coins(uuid,text,numeric,numeric,numeric) to authenticated;

-- 8. Artist submits for distribution. Enters review; does NOT publish.
create or replace function public.submit_music_distribution(
  p_song_id uuid, p_aggregator_name text default null,
  p_release_date date default null, p_isrc_code text default null,
  p_rights_confirmed boolean default false,
  p_metadata jsonb default '{}'::jsonb)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_profile uuid; v_owner uuid; v_id uuid;
  v_isrc text := nullif(upper(regexp_replace(coalesce(p_isrc_code,''),'[-\s]','','g')),'');
begin
  if v_uid is null then raise exception 'unauthenticated' using errcode='42501'; end if;
  if not coalesce(p_rights_confirmed,false) then
    raise exception 'rights_confirmation_required' using errcode='22023';
  end if;
  if v_isrc is not null and v_isrc !~ '^[A-Z]{2}[A-Z0-9]{3}[0-9]{7}$' then
    raise exception 'invalid_isrc' using errcode='22023';
  end if;
  select id into v_profile from public.profiles where user_id = v_uid limit 1;
  select user_id into v_owner from public.posted_songs where id = p_song_id;
  if v_owner is null then raise exception 'song_not_found' using errcode='P0002'; end if;
  if v_profile is null or (v_owner <> v_profile and v_owner <> v_uid) then
    raise exception 'not_track_owner' using errcode='42501';
  end if;
  insert into public.music_distribution_submissions
    (song_id, artist_profile_id, aggregator_name, release_date, isrc_code,
     rights_confirmed_at, metadata)
  values (p_song_id, v_profile, nullif(btrim(coalesce(p_aggregator_name,'')),''),
          p_release_date, v_isrc, now(), coalesce(p_metadata,'{}'::jsonb))
  on conflict (song_id) where status in ('submitted','in_review')
  do update set aggregator_name = excluded.aggregator_name,
                release_date = excluded.release_date,
                isrc_code = excluded.isrc_code,
                metadata = excluded.metadata, updated_at = now()
  returning id into v_id;
  update public.posted_songs
     set rights_confirmed_at = now(),
         release_date = coalesce(p_release_date, release_date),
         isrc_code = coalesce(v_isrc, isrc_code)
   where id = p_song_id;
  return jsonb_build_object('success',true,'submission_id',v_id,'status','submitted');
end $$;
revoke all on function public.submit_music_distribution(uuid,text,date,text,boolean,jsonb) from public, anon;
grant execute on function public.submit_music_distribution(uuid,text,date,text,boolean,jsonb) to authenticated;

-- 9. Admin review. Approval publishes ONLY if preview (<=60s rendition)
--    and full private asset both exist; otherwise it fails closed and
--    the track stays unpublished. External aggregator is NOT sent here.
create or replace function public.admin_review_music_distribution(
  p_submission_id uuid, p_decision text, p_reason text default null)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_status text; sub record; s record;
begin
  perform public.bl_require_super_admin();
  case lower(coalesce(p_decision,''))
    when 'approve' then v_status := 'approved';
    when 'reject'  then v_status := 'rejected';
    when 'hold'    then v_status := 'in_review';
    else raise exception 'decision must be approve, hold or reject' using errcode='22023';
  end case;
  select * into sub from public.music_distribution_submissions
   where id = p_submission_id for update;
  if not found then raise exception 'submission_not_found' using errcode='P0002'; end if;
  select * into s from public.posted_songs where id = sub.song_id;
  if v_status = 'approved' then
    if s.preview_storage_path is null
       or s.preview_duration_seconds is null
       or s.preview_duration_seconds > 60 then
      raise exception 'preview_not_ready: a verified <=60s preview rendition is required before publishing'
        using errcode='22023';
    end if;
    if s.full_storage_path is null and coalesce(s.full_audio_url,'') not like 'private://%' then
      raise exception 'full_asset_not_ready: private full track is required before publishing'
        using errcode='22023';
    end if;
    update public.posted_songs
       set is_active = true, moderation_status = 'approved'
     where id = sub.song_id;
  elsif v_status = 'rejected' then
    update public.posted_songs
       set is_active = false, moderation_status = 'rejected'
     where id = sub.song_id;
  end if;
  update public.music_distribution_submissions
     set status = v_status, reviewed_by = auth.uid(),
         review_reason = p_reason, reviewed_at = now(), updated_at = now()
   where id = p_submission_id;
  insert into public.music_distribution_audit
    (song_id, artist_profile_id, actor_user_id, action, new_moderation_status, metadata)
  values (sub.song_id, sub.artist_profile_id, auth.uid(),
          'distribution.' || v_status,
          case when v_status='approved' then 'approved'
               when v_status='rejected' then 'rejected' else 'pending' end,
          jsonb_build_object('submission_id', p_submission_id, 'reason', p_reason,
                             'aggregator_status', sub.aggregator_status));
  return jsonb_build_object('success',true,'submission_id',p_submission_id,
    'status',v_status,'aggregator_status',sub.aggregator_status,
    'aggregator_sent',false);
end $$;
revoke all on function public.admin_review_music_distribution(uuid,text,text) from public, anon;
grant execute on function public.admin_review_music_distribution(uuid,text,text) to authenticated;

create or replace function public.admin_list_music_distribution_queue()
returns setof public.music_distribution_submissions
language plpgsql stable security definer set search_path to ''
as $$
begin
  perform public.bl_require_super_admin();
  return query select * from public.music_distribution_submissions
                order by (status in ('submitted','in_review')) desc, created_at desc
                limit 200;
end $$;
revoke all on function public.admin_list_music_distribution_queue() from public, anon;
grant execute on function public.admin_list_music_distribution_queue() to authenticated;

create or replace function public.admin_set_music_aggregator(
  p_enabled boolean, p_provider text default null)
returns jsonb language plpgsql security definer set search_path to ''
as $$
begin
  perform public.bl_require_super_admin();
  if coalesce(p_enabled,false) and nullif(btrim(coalesce(p_provider,'')),'') is null then
    raise exception 'provider_required_to_enable_aggregator' using errcode='22023';
  end if;
  update public.music_aggregator_config
     set enabled = coalesce(p_enabled,false),
         provider = nullif(btrim(coalesce(p_provider,'')),''),
         updated_by = auth.uid(), updated_at = now()
   where id = 1;
  return jsonb_build_object('success',true,'enabled',coalesce(p_enabled,false),
                            'provider',nullif(btrim(coalesce(p_provider,'')),''));
end $$;
revoke all on function public.admin_set_music_aggregator(boolean,text) from public, anon;
grant execute on function public.admin_set_music_aggregator(boolean,text) to authenticated;

-- 10. Storage: owner-prefixed uploads only; NO client read policy, so a
--     guessed path still cannot be downloaded without a signed URL.
drop policy if exists music_owner_insert on storage.objects;
create policy music_owner_insert on storage.objects
  for insert to authenticated with check (
    bucket_id in ('music-full','music-previews','audio-uploads')
    and (storage.foldername(name))[1] = auth.uid()::text);
drop policy if exists music_owner_update on storage.objects;
create policy music_owner_update on storage.objects
  for update to authenticated using (
    bucket_id in ('music-full','music-previews','audio-uploads')
    and (storage.foldername(name))[1] = auth.uid()::text);
drop policy if exists music_owner_delete on storage.objects;
create policy music_owner_delete on storage.objects
  for delete to authenticated using (
    bucket_id in ('music-full','music-previews','audio-uploads')
    and (storage.foldername(name))[1] = auth.uid()::text);

commit;
