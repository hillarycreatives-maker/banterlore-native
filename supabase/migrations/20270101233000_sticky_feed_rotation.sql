-- BanterLore sticky-feed backend fix (2027-01-01) -- PREPARED, NOT DEPLOYED
-- Root cause verified live: get_ranked_feed already accepted
-- p_session_seed, but the jitter was additive <= 0.05 against base-score
-- gaps of ~0.07-0.44 at the head, so the same head returned every cold
-- start (live: seeds A/B/no-seed shared slots 1-8). Seen rotation also
-- depended solely on post_views (watch) rows; mere impressions of the
-- head were never recorded, so nothing demoted it.
--
-- This migration is additive and idempotent:
--   1. Admin-tunable rotation knobs on algorithm_settings.
--   2. feed_impressions table + record_feed_impressions RPC
--      (auth.uid() only, own rows only).
--   3. get_ranked_feed: same signature/return shape; bounded
--      multiplicative session jitter, freshness-scaled; seen-impression
--      demotion from earlier sessions only (pagination-stable);
--      server-derived rotating seed when the client passes none;
--      Following tab and kill-switch chronology untouched.
--   4. get/admin algorithm settings expose/accept the new knobs.
--   5. Revoke PUBLIC execute on record_feed_signal/record_watch_event
--      (live anon could execute; body already rejects auth.uid() null).
-- Rollback: see rollback.sql (restores previous get_ranked_feed and
-- settings RPCs; new columns/table may stay, they are inert).

-- ---------- 1. rotation knobs (admin-controlled, no hardcoding) ----------
alter table public.algorithm_settings
  add column if not exists seed_jitter_strength double precision
    not null default 0.35 check (seed_jitter_strength >= 0 and seed_jitter_strength <= 1),
  add column if not exists seen_demotion_strength double precision
    not null default 0.6 check (seen_demotion_strength >= 0 and seen_demotion_strength <= 0.95),
  add column if not exists seen_demotion_half_life_hours double precision
    not null default 12 check (seen_demotion_half_life_hours >= 1 and seen_demotion_half_life_hours <= 168),
  add column if not exists seed_rotation_hours integer
    not null default 1 check (seed_rotation_hours >= 1 and seed_rotation_hours <= 24);

-- ---------- 2. feed impressions (per-user, auth uid) ----------
create table if not exists public.feed_impressions (
  user_id uuid not null, -- auth uid, never client-supplied
  post_id uuid not null references public.user_posts(id) on delete cascade,
  impression_count integer not null default 1 check (impression_count >= 1),
  first_shown_at timestamptz not null default now(),
  last_shown_at timestamptz not null default now(),
  last_session_seed text,
  primary key (user_id, post_id)
);
create index if not exists idx_feed_impressions_user_shown
  on public.feed_impressions (user_id, last_shown_at desc);

alter table public.feed_impressions enable row level security;
drop policy if exists feed_impressions_own_read on public.feed_impressions;
create policy feed_impressions_own_read on public.feed_impressions
  for select using (user_id = auth.uid());
revoke all on public.feed_impressions from public, anon, authenticated;
grant select on public.feed_impressions to authenticated;

-- Clients call this for posts actually rendered (head included), with
-- the same session seed used for get_ranked_feed. Writes are keyed by
-- auth.uid() only; a client cannot record impressions for anyone else.
create or replace function public.record_feed_impressions(
  p_post_ids uuid[],
  p_session_seed text default null)
returns integer
language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid();
  v_seed text;
  v_n integer := 0;
  s public.algorithm_settings%rowtype;
begin
  if v_uid is null then
    raise exception 'authentication required' using errcode = '42501';
  end if;
  if p_post_ids is null or cardinality(p_post_ids) = 0 then
    return 0;
  end if;
  select * into s from public.algorithm_settings where id = 1;
  -- Store the effective seed (same derivation as get_ranked_feed) so
  -- impressions from this session never demote this session's pages.
  v_seed := coalesce(nullif(trim(p_session_seed), ''),
    'auto:' || v_uid::text || ':' ||
    floor(extract(epoch from now()) / 3600
          / greatest(coalesce(s.seed_rotation_hours, 1), 1))::bigint::text);
  insert into public.feed_impressions
    (user_id, post_id, impression_count, first_shown_at, last_shown_at,
     last_session_seed)
  select v_uid, up.id, 1, now(), now(), v_seed
    from (select distinct unnest(p_post_ids[1:100]) as id) d
    join public.user_posts up on up.id = d.id
  on conflict (user_id, post_id) do update
    set impression_count = public.feed_impressions.impression_count + 1,
        last_shown_at = now(),
        last_session_seed = excluded.last_session_seed;
  get diagnostics v_n = row_count;
  -- Retention: a user's own impressions older than 30 days no longer
  -- demote anything (factor ~1 long before then); prune opportunistically.
  delete from public.feed_impressions
   where user_id = v_uid and last_shown_at < now() - interval '30 days';
  return v_n;
end $$;

revoke all on function public.record_feed_impressions(uuid[], text)
  from public, anon;
grant execute on function public.record_feed_impressions(uuid[], text)
  to authenticated;

-- ---------- 3. settings RPCs (new knobs) ----------
create or replace function public.get_algorithm_settings()
returns jsonb language sql stable security definer set search_path = '' as $$
  select jsonb_build_object(
    'weights', jsonb_build_object(
      'share', s.weight_share, 'save', s.weight_save,
      'comment', s.weight_comment, 'like', s.weight_like,
      'view', s.weight_view, 'watch_completion', s.weight_watch_completion,
      'following', s.weight_following, 'same_country', s.weight_same_country,
      'language', s.weight_language, 'interest', s.weight_interest,
      'boost', s.weight_boost, 'cold_start_share', s.cold_start_share,
      'recency_half_life_hours', s.recency_half_life_hours,
      'seed_jitter_strength', s.seed_jitter_strength,
      'seen_demotion_strength', s.seen_demotion_strength,
      'seen_demotion_half_life_hours', s.seen_demotion_half_life_hours,
      'seed_rotation_hours', s.seed_rotation_hours),
    'boost_strength', s.boost_strength,
    'kill_switch', s.kill_switch,
    'updated_by', s.updated_by, 'updated_at', s.updated_at)
  from public.algorithm_settings s where s.id = 1
$$;

create or replace function public.admin_update_algorithm_settings(p_patch jsonb)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_w jsonb := coalesce(p_patch -> 'weights', '{}'::jsonb);
  v_key text; v_val double precision;
begin
  perform public.bl_require_super_admin();
  if p_patch is null or jsonb_typeof(p_patch) <> 'object' then
    raise exception 'settings patch must be a JSON object' using errcode = '22023';
  end if;
  -- accept flat weight keys too
  v_w := v_w || (select coalesce(jsonb_object_agg(k, p_patch -> k), '{}'::jsonb)
                 from unnest(array['share','save','comment','like','view',
                   'watch_completion','following','same_country','language',
                   'interest','boost','cold_start_share',
                   'recency_half_life_hours','seed_jitter_strength',
                   'seen_demotion_strength','seen_demotion_half_life_hours',
                   'seed_rotation_hours']) k
                 where p_patch ? k);
  for v_key, v_val in select key, value::double precision from jsonb_each_text(v_w) loop
    if v_key = 'cold_start_share' and (v_val < 0 or v_val > 0.5) then
      raise exception 'cold_start_share must be 0..0.5' using errcode = '22023';
    elsif v_key = 'recency_half_life_hours' and (v_val < 1 or v_val > 720) then
      raise exception 'recency_half_life_hours must be 1..720' using errcode = '22023';
    elsif v_key = 'seed_jitter_strength' and (v_val < 0 or v_val > 1) then
      raise exception 'seed_jitter_strength must be 0..1' using errcode = '22023';
    elsif v_key = 'seen_demotion_strength' and (v_val < 0 or v_val > 0.95) then
      raise exception 'seen_demotion_strength must be 0..0.95' using errcode = '22023';
    elsif v_key = 'seen_demotion_half_life_hours' and (v_val < 1 or v_val > 168) then
      raise exception 'seen_demotion_half_life_hours must be 1..168' using errcode = '22023';
    elsif v_key = 'seed_rotation_hours' and (v_val < 1 or v_val > 24) then
      raise exception 'seed_rotation_hours must be 1..24' using errcode = '22023';
    elsif v_val < 0 or v_val > 100 then
      raise exception 'weight % must be 0..100', v_key using errcode = '22023';
    end if;
  end loop;
  update public.algorithm_settings s set
    weight_share = coalesce((v_w ->> 'share')::double precision, s.weight_share),
    weight_save = coalesce((v_w ->> 'save')::double precision, s.weight_save),
    weight_comment = coalesce((v_w ->> 'comment')::double precision, s.weight_comment),
    weight_like = coalesce((v_w ->> 'like')::double precision, s.weight_like),
    weight_view = coalesce((v_w ->> 'view')::double precision, s.weight_view),
    weight_watch_completion = coalesce((v_w ->> 'watch_completion')::double precision, s.weight_watch_completion),
    weight_following = coalesce((v_w ->> 'following')::double precision, s.weight_following),
    weight_same_country = coalesce((v_w ->> 'same_country')::double precision, s.weight_same_country),
    weight_language = coalesce((v_w ->> 'language')::double precision, s.weight_language),
    weight_interest = coalesce((v_w ->> 'interest')::double precision, s.weight_interest),
    weight_boost = coalesce((v_w ->> 'boost')::double precision, s.weight_boost),
    cold_start_share = coalesce((v_w ->> 'cold_start_share')::double precision, s.cold_start_share),
    recency_half_life_hours = coalesce((v_w ->> 'recency_half_life_hours')::double precision, s.recency_half_life_hours),
    seed_jitter_strength = coalesce((v_w ->> 'seed_jitter_strength')::double precision, s.seed_jitter_strength),
    seen_demotion_strength = coalesce((v_w ->> 'seen_demotion_strength')::double precision, s.seen_demotion_strength),
    seen_demotion_half_life_hours = coalesce((v_w ->> 'seen_demotion_half_life_hours')::double precision, s.seen_demotion_half_life_hours),
    seed_rotation_hours = coalesce(round((v_w ->> 'seed_rotation_hours')::double precision)::integer, s.seed_rotation_hours),
    boost_strength = coalesce((p_patch ->> 'boost_strength')::double precision, s.boost_strength),
    kill_switch = coalesce((p_patch ->> 'kill_switch')::boolean, s.kill_switch),
    updated_by = auth.uid(), updated_at = now()
  where s.id = 1;
  perform public.bl_admin_audit('algorithm_settings_update', 'algorithm_settings',
    'Algorithm settings updated', p_patch);
  return public.get_algorithm_settings();
end $$;

-- ---------- 4. ranked feed (rotation) ----------
create or replace function public.get_ranked_feed(
  p_tab text default 'for_you',
  p_limit integer default 20,
  p_cursor_score double precision default null,
  p_cursor_id uuid default null,
  p_session_seed text default null)
returns table(post_id uuid, score double precision, rank_reasons jsonb,
              is_boosted boolean, is_pinned boolean)
language plpgsql stable security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid();
  v_pid uuid; v_country text; v_lang text;
  v_tab text := lower(trim(coalesce(p_tab, 'for_you')));
  v_limit integer := least(greatest(coalesce(p_limit, 20), 1), 100);
  s public.algorithm_settings%rowtype;
  v_items jsonb; v_cold jsonb; v_main jsonb;
  v_out jsonb := '[]'::jsonb;
  v_i integer := 0; v_j integer := 0; v_slot integer := 0;
  v_every integer; v_item jsonb; v_seen_ids uuid[] := '{}';
  v_seed text;
begin
  if v_tab not in ('for_you','following') then
    raise exception 'unknown tab: %', p_tab using errcode = '22023';
  end if;
  select * into s from public.algorithm_settings where id = 1;
  if v_uid is not null then
    select p.id, p.country_code, p.preferred_language
      into v_pid, v_country, v_lang
      from public.profiles p where p.user_id = v_uid limit 1;
  end if;

  -- Following: followed creators only, lightly chronological.
  if v_tab = 'following' then
    if v_uid is null then return; end if;
    return query
    with base as (
      select up.id,
        extract(epoch from up.created_at)::double precision
          + least(3600, ln(1 + coalesce(up.likes_count,0)
              + 2*coalesce(up.comments_count,0)
              + 3*coalesce(up.shares_count,0)
              + 2*coalesce(up.saves_count,0)) * 120) as sc,
        exists (select 1 from public.post_boosts b
                 where b.post_id = up.id and b.status = 'active'
                   and b.starts_at <= now()
                   and (b.ends_at is null or b.ends_at > now())) as boosted
      from public.user_posts up
      join public.profiles cp on cp.id = up.user_id
      where coalesce(up.is_published, false)
        and coalesce(up.moderation_status, 'approved') = 'approved'
        and not coalesce(up.is_muted, false)
        and coalesce(up.caption, '') <> '[deleted]'
        and exists (select 1 from public.follows f
                     where f.follower_id = v_uid and f.following_id = cp.user_id)
        and not exists (select 1 from public.user_hidden_posts h
                         where h.user_id = v_uid and h.post_id = up.id)
        and not exists (select 1 from public.blocked_users bl
                         where (bl.blocker_id = v_uid and bl.blocked_id = cp.user_id)
                            or (bl.blocker_id = cp.user_id and bl.blocked_id = v_uid))
    )
    select b.id, b.sc,
           jsonb_build_object('tab','following','chronological',true,
                              'is_boosted', b.boosted),
           b.boosted, false
      from base b
     where p_cursor_score is null
        or b.sc < p_cursor_score - 0.000001
        or (abs(b.sc - p_cursor_score) <= 0.000001 and b.id > p_cursor_id)
     order by b.sc desc, b.id asc
     limit v_limit;
    return;
  end if;

  -- Effective session seed: client seed wins (stable for the whole
  -- session/pagination, rotates on cold start because the client mints a
  -- new one). If the client passes none, derive a per-user seed that
  -- rotates every seed_rotation_hours so the head still varies between
  -- cold starts; clients should echo rank_reasons.session_seed back on
  -- later pages to stay stable across a rotation boundary.
  v_seed := coalesce(nullif(trim(p_session_seed), ''),
    'auto:' || coalesce(v_uid::text, 'anon') || ':' ||
    floor(extract(epoch from now()) / 3600
          / greatest(s.seed_rotation_hours, 1))::bigint::text);

  -- For You (also kill-switch chronological fallback, pins still first).
  with eligible as (
    select up.*, cp.user_id as creator_uid, cp.country_code as creator_country,
           cp.niche as creator_niche, cp.primary_domain as creator_domain
      from public.user_posts up
      join public.profiles cp on cp.id = up.user_id
     where coalesce(up.is_published, false)
       and coalesce(up.moderation_status, 'approved') = 'approved'
       and not coalesce(up.is_muted, false)
       and coalesce(up.caption, '') <> '[deleted]'
       and (v_pid is null or up.user_id <> v_pid)
       and public.can_view_post(up.id::text)
       and not exists (select 1 from public.user_hidden_posts h
                        where h.user_id = v_uid and h.post_id = up.id)
       and not exists (select 1 from public.blocked_users bl
                        where (bl.blocker_id = v_uid and bl.blocked_id = cp.user_id)
                           or (bl.blocker_id = cp.user_id and bl.blocked_id = v_uid))
       -- seen in last 7 days excluded (pins/boosts exempt)
       and (v_uid is null
            or exists (select 1 from public.algorithm_pins ap
                        where ap.post_id = up.id
                          and (ap.expires_at is null or ap.expires_at > now()))
            or exists (select 1 from public.post_boosts b
                        where b.post_id = up.id and b.status = 'active'
                          and b.starts_at <= now()
                          and (b.ends_at is null or b.ends_at > now()))
            or not exists (select 1 from public.post_views pv
                            where pv.post_id = up.id and pv.viewer_id = v_uid
                              and pv.created_at > now() - interval '7 days'))
  ),
  pools as (
    select id, 'recent' as pool from (select id from eligible order by created_at desc limit 200) t
    union all
    select e.id, 'following' from eligible e
     where v_uid is not null and exists (select 1 from public.follows f
            where f.follower_id = v_uid and f.following_id = e.creator_uid)
    union all
    select e.id, 'same_country' from (select * from eligible
            where v_country is not null and creator_country = v_country
            order by created_at desc limit 200) e
    union all
    select e.id, 'language' from (select * from eligible
            where v_lang is not null and language = v_lang
            order by created_at desc limit 200) e
    union all
    select e.id, 'cold_start' from (select * from eligible
            where created_at > now() - interval '7 days'
              and coalesce(views_count, 0) < 50
            order by created_at desc limit 100) e
    union all
    select e.id, 'pinned_boosted' from eligible e
     where exists (select 1 from public.algorithm_pins ap where ap.post_id = e.id
                     and (ap.expires_at is null or ap.expires_at > now()))
        or exists (select 1 from public.post_boosts b where b.post_id = e.id
                     and b.status = 'active' and b.starts_at <= now()
                     and (b.ends_at is null or b.ends_at > now()))
    union all
    select e.id, 'interest' from eligible e
     where v_uid is not null and exists (
       select 1 from public.user_feed_preference_scores ps
        where ps.user_id = v_uid and ps.score > 0
          and (ps.preference_key = 'creator:' || e.user_id::text
               or ps.preference_key = 'niche:' || lower(coalesce(e.creator_niche, ''))
               or ps.preference_key = 'niche:' || lower(coalesce(e.creator_domain, ''))
               or ps.preference_key like 'topic:tag:%'
                  and substring(ps.preference_key from 11) = any (
                    select lower(t) from unnest(coalesce(e.tags,'{}'::text[])
                      || coalesce(e.specialization_tags,'{}'::text[])) t
                    union
                    select lower(m[1]) from regexp_matches(
                      coalesce(e.caption,''), '#([A-Za-z0-9_]{2,30})', 'g') m)))
    union all
    select id, 'trending' from (
      select e.id,
        (select count(*) from public.reactions r where r.post_id = e.id
           and r.created_at > now() - interval '7 days')
        + 2*(select count(*) from public.comments c where c.post_id = e.id
           and c.created_at > now() - interval '7 days')
        + 3*(select count(*) from public.post_shares sh where sh.post_id = e.id
           and sh.created_at > now() - interval '7 days')
        + 2*(select count(*) from public.post_saves sv where sv.post_id = e.id
           and sv.created_at > now() - interval '7 days') as vel
      from eligible e order by vel desc, e.created_at desc limit 200) t
      where t.vel > 0
  ),
  cand as (
    select e.*, pa.pools
      from eligible e
      join (select id, array_agg(distinct pool) as pools from pools group by id) pa
        on pa.id = e.id
  ),
  metrics as (
    select c.*,
      (select count(*) from public.post_shares sh where sh.post_id = c.id
         and sh.created_at > now() - interval '24 hours') as shares24,
      (select count(*) from public.post_shares sh where sh.post_id = c.id
         and sh.created_at > now() - interval '7 days') as shares7,
      (select count(*) from public.post_saves sv where sv.post_id = c.id
         and sv.created_at > now() - interval '24 hours') as saves24,
      (select count(*) from public.post_saves sv where sv.post_id = c.id
         and sv.created_at > now() - interval '7 days') as saves7,
      (select count(*) from public.comments cm where cm.post_id = c.id
         and cm.created_at > now() - interval '24 hours') as comments24,
      (select count(*) from public.comments cm where cm.post_id = c.id
         and cm.created_at > now() - interval '7 days') as comments7,
      (select count(*) from public.reactions r where r.post_id = c.id
         and r.created_at > now() - interval '24 hours') as likes24,
      (select count(*) from public.reactions r where r.post_id = c.id
         and r.created_at > now() - interval '7 days') as likes7,
      (select count(*) from public.post_views pv where pv.post_id = c.id
         and pv.created_at > now() - interval '7 days') as views7,
      (select avg(coalesce(v.completion_ratio,
                case when c.duration_seconds > 0
                     then least(1, v.watch_seconds / c.duration_seconds) end))
         from public.video_view_events v
        where v.content_id = c.id::text
          and v.created_at > now() - interval '30 days') as avg_completion,
      (select count(*) from public.video_view_events v
        where v.content_id = c.id::text
          and v.created_at > now() - interval '7 days') as watch7,
      exists (select 1 from public.follows f
               where f.follower_id = v_uid and f.following_id = c.creator_uid)
        as is_following,
      (v_country is not null and c.creator_country = v_country) as same_country,
      (v_lang is not null and c.language = v_lang) as same_language,
      coalesce((select sum(ps.score) from public.user_feed_preference_scores ps
                 where ps.user_id = v_uid
                   and (ps.preference_key = 'creator:' || c.user_id::text
                        or ps.preference_key = 'niche:' || lower(coalesce(c.creator_niche,''))
                        or ps.preference_key = 'niche:' || lower(coalesce(c.creator_domain,''))
                        or (ps.preference_key like 'topic:tag:%'
                            and substring(ps.preference_key from 11) = any (
                              select lower(t) from unnest(coalesce(c.tags,'{}'::text[])
                                || coalesce(c.specialization_tags,'{}'::text[])) t
                              union
                              select lower(m[1]) from regexp_matches(
                                coalesce(c.caption,''), '#([A-Za-z0-9_]{2,30})', 'g') m)))),
               0) as interest_raw,
      (select max(b.boost_strength) from public.post_boosts b
        where b.post_id = c.id and b.status = 'active'
          and b.starts_at <= now() and (b.ends_at is null or b.ends_at > now()))
        as boost_row_strength,
      (select ap.position from public.algorithm_pins ap
        where ap.post_id = c.id
          and (ap.expires_at is null or ap.expires_at > now())) as pin_position,
      (c.created_at > now() - interval '7 days'
       and coalesce(c.views_count, 0) < 50) as is_cold,
      exp(-ln(2) * greatest(extract(epoch from (now() - c.created_at))/3600, 0)
          / s.recency_half_life_hours) as recency_decay,
      -- Last impression from a *different* session: demoting on the
      -- current session's own impressions would reshuffle pagination.
      (select fi.last_shown_at from public.feed_impressions fi
        where fi.user_id = v_uid and fi.post_id = c.id
          and fi.last_session_seed is distinct from v_seed)
        as seen_impression_at,
      (select fi.impression_count from public.feed_impressions fi
        where fi.user_id = v_uid and fi.post_id = c.id
          and fi.last_session_seed is distinct from v_seed)
        as seen_impression_count
    from cand c
  ),
  scored as (
    select m.*,
      -- Bounded session jitter in [0,1): deterministic per
      -- (seed, user, post), so pagination is stable within a session
      -- and the order rotates when the seed rotates.
      (((hashtextextended(v_seed || ':' || coalesce(v_uid::text, 'anon')
                          || ':' || m.id::text, 0) % 100000) + 100000)
        % 100000) / 100000.0 as jitter01,
      -- Seen-impression demotion: strongest right after the post was
      -- shown in an earlier session, decaying with the configured
      -- half-life. Pins/boosts are exempt (admin intent wins).
      case when m.seen_impression_at is null
                or m.pin_position is not null
                or m.boost_row_strength is not null
           then 1.0
           else 1 - s.seen_demotion_strength
                  * exp(-ln(2)
                        * greatest(extract(epoch from
                                     (now() - m.seen_impression_at))/3600, 0)
                        / s.seen_demotion_half_life_hours)
      end as seen_factor,
      case when s.kill_switch
           then extract(epoch from m.created_at)::double precision
           else
             (1
              + s.weight_share * ln(1 + 3*m.shares24 + m.shares7)
              + s.weight_save * ln(1 + 3*m.saves24 + m.saves7)
              + s.weight_comment * ln(1 + 3*m.comments24 + m.comments7)
              + s.weight_like * ln(1 + 3*m.likes24 + m.likes7)
              + s.weight_view * ln(1 + m.views7)
              + s.weight_watch_completion
                  * coalesce(m.avg_completion, 0) * ln(1 + m.watch7)
             ) * (0.25 + 0.75 * exp(-ln(2)
                    * greatest(extract(epoch from (now() - m.created_at))/3600, 0)
                    / s.recency_half_life_hours))
             + case when m.is_following then s.weight_following else 0 end
             + case when m.same_country then s.weight_same_country else 0 end
             + case when m.same_language then s.weight_language else 0 end
             + s.weight_interest * greatest(-2, least(2, m.interest_raw))
             + case when m.boost_row_strength is not null
                    then s.weight_boost * s.boost_strength * m.boost_row_strength
                    else 0 end
      end as quality_score
    from metrics m
  ),
  jittered as (
    select q.*,
      case when s.kill_switch then q.quality_score
           else q.quality_score
                -- Freshness-bounded jitter: multiplicative, at most
                -- +/- seed_jitter_strength/2 for a brand-new post and
                -- half that for an old one, so a clearly better post
                -- still wins while near-ties rotate per session.
                * (1 + s.seed_jitter_strength * (q.jitter01 - 0.5)
                       * (0.5 + 0.5 * q.recency_decay))
                * q.seen_factor
      end as base_score
    from scored q
  ),
  spaced as (
    select sc.*,
      row_number() over (partition by sc.user_id
                         order by sc.base_score desc, sc.id) as creator_rn
    from jittered sc
  ),
  final as (
    select sp.id,
      case when sp.pin_position is not null
           then 2000000 - sp.pin_position
           when s.kill_switch then sp.base_score
           else sp.base_score * power(0.65, least(sp.creator_rn - 1, 4))
      end as adj_score,
      sp.base_score, sp.is_cold, sp.pin_position,
      sp.boost_row_strength is not null as boosted,
      jsonb_build_object(
        'tab', 'for_you', 'kill_switch', s.kill_switch,
        'pools', sp.pools, 'base_score', round(sp.base_score::numeric, 4),
        'shares_24h', sp.shares24, 'shares_7d', sp.shares7,
        'saves_24h', sp.saves24, 'saves_7d', sp.saves7,
        'comments_24h', sp.comments24, 'comments_7d', sp.comments7,
        'likes_24h', sp.likes24, 'likes_7d', sp.likes7,
        'views_7d', sp.views7,
        'avg_watch_completion', sp.avg_completion,
        'following', sp.is_following, 'same_country', sp.same_country,
        'same_language', sp.same_language,
        'interest', round(sp.interest_raw::numeric, 4),
        'cold_start', sp.is_cold,
        'quality_score', round(sp.quality_score::numeric, 4),
        'session_seed', v_seed,
        'seed_jitter_factor', case when s.kill_switch then 1
          else round((1 + s.seed_jitter_strength * (sp.jitter01 - 0.5)
                        * (0.5 + 0.5 * sp.recency_decay))::numeric, 4) end,
        'seen_demotion_factor', round(sp.seen_factor::numeric, 4),
        'seen_impression_count', coalesce(sp.seen_impression_count, 0),
        'creator_spacing_rank', sp.creator_rn,
        'is_boosted', sp.boost_row_strength is not null,
        'is_pinned', sp.pin_position is not null) as reasons
    from spaced sp
  )
  select coalesce(jsonb_agg(jsonb_build_object(
           'post_id', f.id, 'adj', f.adj_score, 'cold', f.is_cold,
           'pinned', f.pin_position is not null, 'boosted', f.boosted,
           'reasons', f.reasons)
         order by f.adj_score desc, f.id), '[]'::jsonb)
    into v_items from final f;

  if s.kill_switch or s.cold_start_share <= 0 then
    v_main := v_items; v_cold := '[]'::jsonb; v_every := 0;
  else
    select coalesce(jsonb_agg(x order by (x->>'adj')::double precision desc, x->>'post_id'), '[]'::jsonb)
      into v_cold from jsonb_array_elements(v_items) x
     where (x->>'cold')::boolean and not (x->>'pinned')::boolean;
    select coalesce(jsonb_agg(x order by (x->>'adj')::double precision desc, x->>'post_id'), '[]'::jsonb)
      into v_main from jsonb_array_elements(v_items) x
     where not (x->>'cold')::boolean or (x->>'pinned')::boolean;
    v_every := greatest(2, round(1 / s.cold_start_share)::integer);
  end if;

  -- Slot merge: every v_every-th slot is reserved for cold-start posts.
  -- Returned score encodes slot order (1e6 - slot) so cursor pagination
  -- is stable and repeat-free; reasons.base_score carries the raw score.
  while v_i < jsonb_array_length(v_main) or v_j < jsonb_array_length(v_cold) loop
    v_slot := v_slot + 1;
    if v_every > 0 and v_slot % v_every = 0
       and v_j < jsonb_array_length(v_cold) then
      v_item := v_cold -> v_j; v_j := v_j + 1;
    elsif v_i < jsonb_array_length(v_main) then
      v_item := v_main -> v_i; v_i := v_i + 1;
    else
      v_item := v_cold -> v_j; v_j := v_j + 1;
    end if;
    if (v_item ->> 'post_id')::uuid = any (v_seen_ids) then
      v_slot := v_slot - 1; continue;
    end if;
    v_seen_ids := v_seen_ids || (v_item ->> 'post_id')::uuid;
    v_out := v_out || jsonb_build_object(
      'post_id', v_item -> 'post_id',
      'score', case when (v_item ->> 'pinned')::boolean
                    then (v_item ->> 'adj')::double precision
                    when s.kill_switch then (v_item ->> 'adj')::double precision
                    else 1000000 - v_slot
                         + least(0.999, greatest(0,
                             (v_item ->> 'adj')::double precision
                             / (1000 + abs((v_item ->> 'adj')::double precision))))
                    end,
      'slot', v_slot,
      'reasons', (v_item -> 'reasons') || jsonb_build_object('slot', v_slot),
      'boosted', v_item -> 'boosted', 'pinned', v_item -> 'pinned');
  end loop;

  return query
  select (x ->> 'post_id')::uuid, (x ->> 'score')::double precision,
         x -> 'reasons', (x ->> 'boosted')::boolean, (x ->> 'pinned')::boolean
    from jsonb_array_elements(v_out) x
   where p_cursor_score is null
      or (x ->> 'score')::double precision < p_cursor_score - 0.000001
      or (abs((x ->> 'score')::double precision - p_cursor_score) <= 0.000001
          and (x ->> 'post_id')::uuid > p_cursor_id)
   order by (x ->> 'score')::double precision desc, (x ->> 'post_id')::uuid
   limit v_limit;
end $$;

-- ---------- 5. grants / hardening ----------
revoke all on function public.get_ranked_feed(text,integer,double precision,uuid,text) from public;
grant execute on function public.get_ranked_feed(text,integer,double precision,uuid,text)
  to anon, authenticated;
revoke all on function public.record_feed_signal(uuid,text,numeric,numeric)
  from public, anon;
grant execute on function public.record_feed_signal(uuid,text,numeric,numeric)
  to authenticated;
revoke all on function public.record_watch_event(uuid,numeric,numeric)
  from public, anon;
grant execute on function public.record_watch_event(uuid,numeric,numeric)
  to authenticated;
