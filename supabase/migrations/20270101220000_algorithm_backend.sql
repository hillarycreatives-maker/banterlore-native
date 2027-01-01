-- BanterLore algorithm backend (2027-01-01)
-- Server-controlled ranking: settings/pins, ranked feed, saves/shares,
-- watch completion, preference learning, hidden/blocked, boosts,
-- trending-bundle schema-drift fix.
-- ID conventions verified live: user_posts.user_id = profiles.id;
-- follows/post_views/video_view_events/user_feed_preference_scores use
-- auth uid (= profiles.user_id); reactions/comments/post_favorites use
-- profiles.id. New tables store auth uid in user_id/blocker_id columns.

-- ---------- columns ----------
alter table public.user_posts
  add column if not exists duration_seconds numeric
    check (duration_seconds is null or duration_seconds >= 0),
  add column if not exists language text
    check (language is null or length(language) <= 16),
  add column if not exists saves_count bigint not null default 0;
alter table public.profiles
  add column if not exists preferred_language text
    check (preferred_language is null or length(preferred_language) <= 16);
alter table public.video_view_events
  add column if not exists duration_seconds numeric
    check (duration_seconds is null or duration_seconds >= 0),
  add column if not exists completion_ratio double precision
    check (completion_ratio is null or (completion_ratio >= 0 and completion_ratio <= 1));

-- ---------- algorithm settings (singleton) ----------
create table if not exists public.algorithm_settings (
  id integer primary key check (id = 1),
  weight_share double precision not null default 6,
  weight_save double precision not null default 5,
  weight_comment double precision not null default 4,
  weight_like double precision not null default 2,
  weight_view double precision not null default 0.5,
  weight_watch_completion double precision not null default 4,
  weight_following double precision not null default 3,
  weight_same_country double precision not null default 1.5,
  weight_language double precision not null default 1.5,
  weight_interest double precision not null default 2,
  weight_boost double precision not null default 1,
  boost_strength double precision not null default 5,
  cold_start_share double precision not null default 0.2
    check (cold_start_share >= 0 and cold_start_share <= 0.5),
  recency_half_life_hours double precision not null default 72
    check (recency_half_life_hours >= 1 and recency_half_life_hours <= 720),
  kill_switch boolean not null default false,
  updated_by uuid,
  updated_at timestamptz not null default now()
);
insert into public.algorithm_settings (id) values (1) on conflict (id) do nothing;

create table if not exists public.algorithm_pins (
  post_id uuid primary key references public.user_posts(id) on delete cascade,
  position integer not null default 1 check (position >= 1),
  expires_at timestamptz,
  created_by uuid,
  created_at timestamptz not null default now()
);

-- ---------- saves (canonical) + favorites mirror ----------
create table if not exists public.post_saves (
  post_id uuid not null references public.user_posts(id) on delete cascade,
  user_id uuid not null, -- auth uid
  created_at timestamptz not null default now(),
  primary key (post_id, user_id)
);
insert into public.post_saves (post_id, user_id, created_at)
select f.post_id, p.user_id, f.created_at
from public.post_favorites f join public.profiles p on p.id = f.user_id
on conflict do nothing;

-- ---------- share events (velocity + dedupe: 1 counted/user/post/day) ----------
create table if not exists public.post_shares (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.user_posts(id) on delete cascade,
  user_id uuid not null, -- auth uid
  share_date date not null default current_date,
  created_at timestamptz not null default now(),
  unique (post_id, user_id, share_date)
);

-- ---------- negative feedback / blocks ----------
create table if not exists public.user_hidden_posts (
  user_id uuid not null, -- auth uid
  post_id uuid not null references public.user_posts(id) on delete cascade,
  reason text not null default 'hidden'
    check (reason in ('hidden','not_interested','skip')),
  created_at timestamptz not null default now(),
  primary key (user_id, post_id)
);
create table if not exists public.blocked_users (
  blocker_id uuid not null, -- auth uid
  blocked_id uuid not null, -- auth uid
  blocked_profile_id uuid references public.profiles(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (blocker_id, blocked_id),
  check (blocker_id <> blocked_id)
);

-- ---------- boosts (table was missing; view triggers already expect it) ----------
create table if not exists public.post_boosts (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.user_posts(id) on delete cascade,
  user_id uuid, -- auth uid of purchaser/creator
  status text not null default 'active'
    check (status in ('active','completed','cancelled','paused')),
  boost_strength double precision not null default 1 check (boost_strength >= 0),
  coins_spent numeric,
  starts_at timestamptz not null default now(),
  ends_at timestamptz,
  completed_at timestamptz,
  created_at timestamptz not null default now()
);
create index if not exists idx_post_boosts_active
  on public.post_boosts (post_id, status, created_at desc);

-- ---------- indexes for velocity windows ----------
create index if not exists idx_reactions_post_created on public.reactions (post_id, created_at desc);
create index if not exists idx_comments_post_created on public.comments (post_id, created_at desc);
create index if not exists idx_post_saves_post_created on public.post_saves (post_id, created_at desc);
create index if not exists idx_post_shares_post_created on public.post_shares (post_id, created_at desc);
create index if not exists idx_user_posts_created on public.user_posts (created_at desc);
create index if not exists idx_user_posts_creator_created on public.user_posts (user_id, created_at desc);
create index if not exists idx_vve_content_created on public.video_view_events (content_id, created_at desc);
create index if not exists idx_blocked_blocked on public.blocked_users (blocked_id);
create index if not exists idx_hidden_user on public.user_hidden_posts (user_id);

-- ---------- saves_count + favorites mirror triggers ----------
create or replace function public.bl_sync_saves_count()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  update public.user_posts up
     set saves_count = (select count(*) from public.post_saves s where s.post_id = up.id)
   where up.id = coalesce(new.post_id, old.post_id);
  return coalesce(new, old);
end $$;
drop trigger if exists trg_sync_saves_count on public.post_saves;
create trigger trg_sync_saves_count after insert or delete on public.post_saves
  for each row execute function public.bl_sync_saves_count();

create or replace function public.bl_mirror_save_to_favorite()
returns trigger language plpgsql security definer set search_path = '' as $$
declare v_pid uuid;
begin
  select p.id into v_pid from public.profiles p where p.user_id = coalesce(new.user_id, old.user_id) limit 1;
  if v_pid is null then return coalesce(new, old); end if;
  if tg_op = 'INSERT' then
    insert into public.post_favorites (post_id, user_id) values (new.post_id, v_pid)
    on conflict do nothing;
  else
    delete from public.post_favorites where post_id = old.post_id and user_id = v_pid;
  end if;
  return coalesce(new, old);
end $$;
drop trigger if exists trg_mirror_save_to_favorite on public.post_saves;
create trigger trg_mirror_save_to_favorite after insert or delete on public.post_saves
  for each row execute function public.bl_mirror_save_to_favorite();

create or replace function public.bl_mirror_favorite_to_save()
returns trigger language plpgsql security definer set search_path = '' as $$
declare v_uid uuid;
begin
  select p.user_id into v_uid from public.profiles p where p.id = coalesce(new.user_id, old.user_id) limit 1;
  if v_uid is null then return coalesce(new, old); end if;
  if tg_op = 'INSERT' then
    insert into public.post_saves (post_id, user_id) values (new.post_id, v_uid)
    on conflict do nothing;
  else
    delete from public.post_saves where post_id = old.post_id and user_id = v_uid;
  end if;
  return coalesce(new, old);
end $$;
drop trigger if exists trg_mirror_favorite_to_save on public.post_favorites;
create trigger trg_mirror_favorite_to_save after insert or delete on public.post_favorites
  for each row execute function public.bl_mirror_favorite_to_save();

update public.user_posts up
   set saves_count = (select count(*) from public.post_saves s where s.post_id = up.id);

-- ---------- RLS ----------
alter table public.algorithm_settings enable row level security;
alter table public.algorithm_pins enable row level security;
alter table public.post_saves enable row level security;
alter table public.post_shares enable row level security;
alter table public.user_hidden_posts enable row level security;
alter table public.blocked_users enable row level security;
alter table public.post_boosts enable row level security;

drop policy if exists algorithm_settings_read on public.algorithm_settings;
create policy algorithm_settings_read on public.algorithm_settings for select using (true);
drop policy if exists algorithm_pins_read on public.algorithm_pins;
create policy algorithm_pins_read on public.algorithm_pins for select using (true);
drop policy if exists post_saves_own on public.post_saves;
create policy post_saves_own on public.post_saves for all
  using (user_id = auth.uid()) with check (user_id = auth.uid());
drop policy if exists post_shares_read on public.post_shares;
create policy post_shares_read on public.post_shares for select using (true);
drop policy if exists user_hidden_posts_own on public.user_hidden_posts;
create policy user_hidden_posts_own on public.user_hidden_posts for all
  using (user_id = auth.uid()) with check (user_id = auth.uid());
drop policy if exists blocked_users_own on public.blocked_users;
create policy blocked_users_own on public.blocked_users for all
  using (blocker_id = auth.uid()) with check (blocker_id = auth.uid());
drop policy if exists post_boosts_read on public.post_boosts;
create policy post_boosts_read on public.post_boosts for select using (true);
drop policy if exists post_boosts_own_insert on public.post_boosts;
create policy post_boosts_own_insert on public.post_boosts for insert
  with check (user_id = auth.uid());

grant select on public.algorithm_settings, public.algorithm_pins,
  public.post_shares, public.post_boosts to anon, authenticated;
grant select, insert, update, delete on public.post_saves,
  public.user_hidden_posts, public.blocked_users to authenticated;
grant insert on public.post_boosts to authenticated;

-- ---------- settings RPCs ----------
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
      'recency_half_life_hours', s.recency_half_life_hours),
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
                   'recency_half_life_hours']) k
                 where p_patch ? k);
  for v_key, v_val in select key, value::double precision from jsonb_each_text(v_w) loop
    if v_key = 'cold_start_share' and (v_val < 0 or v_val > 0.5) then
      raise exception 'cold_start_share must be 0..0.5' using errcode = '22023';
    elsif v_key = 'recency_half_life_hours' and (v_val < 1 or v_val > 720) then
      raise exception 'recency_half_life_hours must be 1..720' using errcode = '22023';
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
    boost_strength = coalesce((p_patch ->> 'boost_strength')::double precision, s.boost_strength),
    kill_switch = coalesce((p_patch ->> 'kill_switch')::boolean, s.kill_switch),
    updated_by = auth.uid(), updated_at = now()
  where s.id = 1;
  perform public.bl_admin_audit('algorithm_settings_update', 'algorithm_settings',
    'Algorithm settings updated', p_patch);
  return public.get_algorithm_settings();
end $$;

create or replace function public.admin_pin_post(
  p_post_id uuid, p_position integer default 1, p_expires_at timestamptz default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
  perform public.bl_require_super_admin();
  if not exists (select 1 from public.user_posts where id = p_post_id) then
    raise exception 'post not found' using errcode = 'P0002';
  end if;
  insert into public.algorithm_pins (post_id, position, expires_at, created_by)
  values (p_post_id, greatest(coalesce(p_position, 1), 1), p_expires_at, auth.uid())
  on conflict (post_id) do update
    set position = excluded.position, expires_at = excluded.expires_at,
        created_by = excluded.created_by, created_at = now();
  perform public.bl_admin_audit('algorithm_pin_post', 'user_posts',
    'Post pinned in feed', jsonb_build_object('post_id', p_post_id,
      'position', p_position, 'expires_at', p_expires_at));
  return jsonb_build_object('post_id', p_post_id, 'pinned', true,
    'position', greatest(coalesce(p_position, 1), 1), 'expires_at', p_expires_at);
end $$;

create or replace function public.admin_unpin_post(p_post_id uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_n integer;
begin
  perform public.bl_require_super_admin();
  delete from public.algorithm_pins where post_id = p_post_id;
  get diagnostics v_n = row_count;
  perform public.bl_admin_audit('algorithm_unpin_post', 'user_posts',
    'Post unpinned from feed', jsonb_build_object('post_id', p_post_id));
  return jsonb_build_object('post_id', p_post_id, 'pinned', false, 'removed', v_n > 0);
end $$;

create or replace function public.admin_boost_post(
  p_post_id uuid, p_strength double precision default 1,
  p_hours double precision default 24)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_id uuid;
begin
  perform public.bl_require_super_admin();
  if not exists (select 1 from public.user_posts where id = p_post_id) then
    raise exception 'post not found' using errcode = 'P0002';
  end if;
  insert into public.post_boosts (post_id, user_id, status, boost_strength, ends_at, completed_at)
  values (p_post_id, auth.uid(), 'active', greatest(coalesce(p_strength, 1), 0),
          now() + make_interval(secs => greatest(coalesce(p_hours, 24), 0) * 3600),
          now() + make_interval(secs => greatest(coalesce(p_hours, 24), 0) * 3600))
  returning id into v_id;
  perform public.bl_admin_audit('algorithm_boost_post', 'user_posts',
    'Post boosted in feed', jsonb_build_object('post_id', p_post_id,
      'boost_id', v_id, 'strength', p_strength, 'hours', p_hours));
  return jsonb_build_object('post_id', p_post_id, 'boost_id', v_id, 'is_boosted', true);
end $$;

create or replace function public.admin_end_boost(p_post_id uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_n integer;
begin
  perform public.bl_require_super_admin();
  update public.post_boosts set status = 'completed', completed_at = now()
   where post_id = p_post_id and status = 'active';
  get diagnostics v_n = row_count;
  perform public.bl_admin_audit('algorithm_end_boost', 'user_posts',
    'Post boost ended', jsonb_build_object('post_id', p_post_id));
  return jsonb_build_object('post_id', p_post_id, 'ended', v_n);
end $$;

-- ---------- share fix ----------
-- Bug: old body returned early when p_sharer_id = auth.uid() (the normal
-- client call), so shares never counted. Now the caller is the sharer;
-- p_sharer_id is accepted for compatibility and ignored. One counted
-- share per user/post/day; sharing your own post returns the count
-- without inflating it.
create or replace function public.increment_external_post_share(
  p_content_type text, p_content_id uuid, p_sharer_id uuid)
returns table(owner_id uuid, new_shares_count integer)
language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid();
  v_owner uuid; v_count integer; v_inserted boolean := false;
begin
  if v_uid is null or p_content_id is null then return; end if;
  if lower(trim(coalesce(p_content_type, ''))) in ('song','music','audio') then
    select ps.user_id, coalesce(ps.shares_count, 0)::integer into v_owner, v_count
      from public.posted_songs ps where ps.id = p_content_id;
    if v_owner is null then return; end if;
    if v_owner <> v_uid and not exists (
        select 1 from public.profiles p where p.id = v_owner and p.user_id = v_uid) then
      update public.posted_songs
         set shares_count = coalesce(shares_count, 0) + 1
       where id = p_content_id
       returning shares_count::integer into v_count;
    end if;
  else
    select up.user_id, coalesce(up.shares_count, 0)::integer into v_owner, v_count
      from public.user_posts up where up.id = p_content_id;
    if v_owner is null then return; end if;
    if not exists (select 1 from public.profiles p
                    where p.id = v_owner and p.user_id = v_uid) then
      insert into public.post_shares (post_id, user_id)
      values (p_content_id, v_uid) on conflict do nothing;
      v_inserted := found;
      if v_inserted then
        update public.user_posts
           set shares_count = coalesce(shares_count, 0) + 1
         where id = p_content_id
         returning shares_count::integer into v_count;
      end if;
    end if;
  end if;
  owner_id := v_owner; new_shares_count := v_count; return next;
end $$;

-- ---------- saves RPC ----------
create or replace function public.toggle_save(p_post_id uuid)
returns table(saved boolean, saves_count bigint)
language plpgsql security definer set search_path = '' as $$
declare v_uid uuid := auth.uid(); v_saved boolean;
begin
  if v_uid is null then raise exception 'authentication required' using errcode = '42501'; end if;
  if not exists (select 1 from public.user_posts where id = p_post_id) then
    raise exception 'post not found' using errcode = 'P0002';
  end if;
  delete from public.post_saves where post_id = p_post_id and user_id = v_uid;
  if found then
    v_saved := false;
  else
    insert into public.post_saves (post_id, user_id) values (p_post_id, v_uid)
    on conflict do nothing;
    v_saved := true;
  end if;
  return query select v_saved,
    (select coalesce(up.saves_count, 0) from public.user_posts up where up.id = p_post_id);
end $$;

-- ---------- block / unblock ----------
create or replace function public.block_user(p_user_id uuid)
returns boolean language plpgsql security definer set search_path = '' as $$
declare v_uid uuid := auth.uid(); v_blocked uuid; v_pid uuid;
begin
  if v_uid is null then raise exception 'authentication required' using errcode = '42501'; end if;
  select p.user_id, p.id into v_blocked, v_pid from public.profiles p
   where p.id = p_user_id or p.user_id = p_user_id limit 1;
  if v_blocked is null then raise exception 'user not found' using errcode = 'P0002'; end if;
  if v_blocked = v_uid then raise exception 'cannot block yourself' using errcode = '22023'; end if;
  insert into public.blocked_users (blocker_id, blocked_id, blocked_profile_id)
  values (v_uid, v_blocked, v_pid) on conflict do nothing;
  return true;
end $$;

create or replace function public.unblock_user(p_user_id uuid)
returns boolean language plpgsql security definer set search_path = '' as $$
declare v_uid uuid := auth.uid(); v_blocked uuid;
begin
  if v_uid is null then raise exception 'authentication required' using errcode = '42501'; end if;
  select p.user_id into v_blocked from public.profiles p
   where p.id = p_user_id or p.user_id = p_user_id limit 1;
  delete from public.blocked_users
   where blocker_id = v_uid and blocked_id = coalesce(v_blocked, p_user_id);
  return found;
end $$;

-- ---------- preference learning ----------
create or replace function public.bl_learn_preference(
  p_uid uuid, p_post_id uuid, p_delta double precision)
returns void language plpgsql security definer set search_path = '' as $$
declare v_keys text[];
begin
  if p_uid is null or p_delta = 0 then return; end if;
  select array_remove(array[
      'creator:' || up.user_id::text,
      case when nullif(trim(coalesce(pr.niche, '')), '') is not null
           then 'niche:' || lower(trim(pr.niche)) end,
      case when nullif(trim(coalesce(pr.primary_domain, '')), '') is not null
           then 'niche:' || lower(trim(pr.primary_domain)) end
    ] || coalesce((select array_agg('topic:tag:' || lower(t))
                     from unnest(coalesce(up.tags, '{}'::text[]) ||
                                 coalesce(up.specialization_tags, '{}'::text[])) t
                    where length(trim(t)) >= 2), '{}'::text[])
    || coalesce((select array_agg('topic:tag:' || lower(m[1]))
                   from regexp_matches(coalesce(up.caption, ''),
                        '#([A-Za-z0-9_]{2,30})', 'g') m), '{}'::text[]),
    null)
    into v_keys
    from public.user_posts up
    left join public.profiles pr on pr.id = up.user_id
   where up.id = p_post_id;
  if v_keys is null then return; end if;
  insert into public.user_feed_preference_scores
    (user_id, device_hash, preference_key, score, event_count, updated_at)
  select p_uid, 'server-algorithm-signal-v1-000000', k,
         greatest(-4, least(4, p_delta)), 1, now()
    from (select distinct unnest(v_keys) as k) d
  on conflict (user_id, device_hash, preference_key) do update
    set score = greatest(-4, least(4,
          public.user_feed_preference_scores.score + p_delta)),
        event_count = public.user_feed_preference_scores.event_count + 1,
        updated_at = now();
end $$;

create or replace function public.record_feed_signal(
  p_post_id uuid, p_signal text,
  p_watch_seconds numeric default null,
  p_duration_seconds numeric default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid(); v_pid uuid; v_owner_pid uuid; v_owner_uid uuid;
  v_signal text := lower(trim(coalesce(p_signal, '')));
  v_delta double precision := 0; v_completion double precision;
  v_dur numeric; v_inserted boolean;
begin
  if v_uid is null then raise exception 'authentication required' using errcode = '42501'; end if;
  select up.user_id, p.user_id, coalesce(p_duration_seconds, up.duration_seconds)
    into v_owner_pid, v_owner_uid, v_dur
    from public.user_posts up
    left join public.profiles p on p.id = up.user_id
   where up.id = p_post_id;
  if v_owner_pid is null then raise exception 'post not found' using errcode = 'P0002'; end if;
  select p.id into v_pid from public.profiles p where p.user_id = v_uid limit 1;

  if v_signal in ('like','liked') then
    if v_pid is not null then
      insert into public.reactions (post_id, user_id, reaction_type, content_id, content_type)
      values (p_post_id, v_pid, 'like', p_post_id, 'post') on conflict do nothing;
    end if;
    v_delta := 0.3;
  elsif v_signal in ('unlike','unliked') then
    if v_pid is not null then
      delete from public.reactions where post_id = p_post_id and user_id = v_pid;
    end if;
    v_delta := -0.3;
  elsif v_signal in ('save','saved','favorite') then
    insert into public.post_saves (post_id, user_id) values (p_post_id, v_uid)
    on conflict do nothing;
    v_delta := 0.5;
  elsif v_signal in ('unsave','unsaved','unfavorite') then
    delete from public.post_saves where post_id = p_post_id and user_id = v_uid;
    v_delta := -0.5;
  elsif v_signal in ('share','shared') then
    if v_owner_uid is distinct from v_uid then
      insert into public.post_shares (post_id, user_id) values (p_post_id, v_uid)
      on conflict do nothing;
      v_inserted := found;
      if v_inserted then
        update public.user_posts set shares_count = coalesce(shares_count, 0) + 1
         where id = p_post_id;
      end if;
    end if;
    v_delta := 0.6;
  elsif v_signal in ('comment','commented') then
    v_delta := 0.5; -- comment row itself is created by the client
  elsif v_signal in ('watch','watched','view','viewed') then
    if p_duration_seconds is not null and p_duration_seconds > 0 then
      update public.user_posts set duration_seconds = p_duration_seconds
       where id = p_post_id and duration_seconds is null;
    end if;
    v_completion := case when v_dur is not null and v_dur > 0
                          and p_watch_seconds is not null
                         then least(1, greatest(0, (p_watch_seconds / v_dur)::double precision)) end;
    insert into public.video_view_events
      (viewer_id, owner_id, content_type, content_id, watch_seconds,
       duration_seconds, completion_ratio)
    values (v_uid, v_owner_uid, 'post', p_post_id::text,
            coalesce(p_watch_seconds, 0), v_dur, v_completion);
    insert into public.post_views (post_id, viewer_id, owner_id, post_type)
    select p_post_id, v_uid, v_owner_uid, 'post'
     where not exists (select 1 from public.post_views pv
                        where pv.post_id = p_post_id and pv.viewer_id = v_uid
                          and pv.created_at > now() - interval '1 hour');
    v_delta := case when v_completion is not null then 0.4 * v_completion - 0.05
                    else 0.1 end;
  elsif v_signal in ('skip','skipped') then
    insert into public.post_views (post_id, viewer_id, owner_id, post_type)
    select p_post_id, v_uid, v_owner_uid, 'post'
     where not exists (select 1 from public.post_views pv
                        where pv.post_id = p_post_id and pv.viewer_id = v_uid
                          and pv.created_at > now() - interval '1 hour');
    v_delta := -0.15;
  elsif v_signal in ('not_interested','not-interested') then
    insert into public.user_hidden_posts (user_id, post_id, reason)
    values (v_uid, p_post_id, 'not_interested')
    on conflict (user_id, post_id) do update set reason = 'not_interested';
    v_delta := -0.6;
  elsif v_signal in ('hide','hidden') then
    insert into public.user_hidden_posts (user_id, post_id, reason)
    values (v_uid, p_post_id, 'hidden')
    on conflict (user_id, post_id) do update set reason = 'hidden';
    v_delta := -0.4;
  elsif v_signal in ('unhide','undo_hide','undo_not_interested') then
    delete from public.user_hidden_posts where user_id = v_uid and post_id = p_post_id;
    v_delta := 0.2;
  else
    raise exception 'unknown signal: %', p_signal using errcode = '22023';
  end if;

  perform public.bl_learn_preference(v_uid, p_post_id, v_delta);
  return jsonb_build_object('post_id', p_post_id, 'signal', v_signal,
    'completion_ratio', v_completion, 'preference_delta', v_delta,
    'saves_count', (select saves_count from public.user_posts where id = p_post_id),
    'shares_count', (select shares_count from public.user_posts where id = p_post_id),
    'likes_count', (select likes_count from public.user_posts where id = p_post_id),
    'comments_count', (select comments_count from public.user_posts where id = p_post_id));
end $$;

create or replace function public.record_watch_event(
  p_post_id uuid, p_watch_seconds numeric,
  p_duration_seconds numeric default null)
returns jsonb language sql security definer set search_path = '' as $$
  select public.record_feed_signal(p_post_id, 'watch', p_watch_seconds, p_duration_seconds)
$$;

-- ---------- ranked feed ----------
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
        or b.sc < p_cursor_score
        or (b.sc = p_cursor_score and b.id > p_cursor_id)
     order by b.sc desc, b.id asc
     limit v_limit;
    return;
  end if;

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
       and coalesce(c.views_count, 0) < 50) as is_cold
    from cand c
  ),
  scored as (
    select m.*,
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
             + case when p_session_seed is not null
                    then (abs(hashtext(p_session_seed || m.id::text)) % 1000)
                         / 1000.0 * 0.05
                    else 0 end
      end as base_score
    from metrics m
  ),
  spaced as (
    select sc.*,
      row_number() over (partition by sc.user_id
                         order by sc.base_score desc, sc.id) as creator_rn
    from scored sc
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
      or (x ->> 'score')::double precision < p_cursor_score
      or ((x ->> 'score')::double precision = p_cursor_score
          and (x ->> 'post_id')::uuid > p_cursor_id)
   order by (x ->> 'score')::double precision desc, (x ->> 'post_id')::uuid
   limit v_limit;
end $$;

-- ---------- trending bundle: schema-drift fix ----------
-- hashtags has tag/usage_count (not name/use_count); trending_searches
-- table does not exist; candidates were newest-120 only.
create or replace function public.get_dynamic_trending_bundle(
  p_viewer_id uuid default null,
  p_exclude_post_ids uuid[] default array[]::uuid[])
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_uid uuid := auth.uid(); v_pid uuid;
  v_total_users integer;
  v_trending_posts jsonb := '[]'::jsonb;
  v_unwatched_posts jsonb := '[]'::jsonb;
  v_trending_groups jsonb := '[]'::jsonb;
  v_trending_hashtags jsonb := '[]'::jsonb;
  v_trending_searches jsonb := '[]'::jsonb;
begin
  if v_uid is null then v_uid := p_viewer_id; end if;
  if v_uid is not null then
    select p.user_id, p.id into v_uid, v_pid from public.profiles p
     where p.user_id = v_uid or p.id = v_uid limit 1;
  end if;
  select greatest(count(*)::integer, 1) into v_total_users from public.profiles;

  with cand_ids as (
    select id from (select up.id from public.user_posts up
      where coalesce(up.is_published,false)
        and coalesce(up.moderation_status,'approved') = 'approved'
        and not coalesce(up.is_muted,false)
        and coalesce(up.caption,'') <> '[deleted]'
      order by up.created_at desc limit 120) a
    union
    select id from (select up.id,
        (select count(*) from public.reactions r where r.post_id = up.id
           and r.created_at > now() - interval '7 days')
        + 2*(select count(*) from public.comments c where c.post_id = up.id
           and c.created_at > now() - interval '7 days')
        + 3*(select count(*) from public.post_shares sh where sh.post_id = up.id
           and sh.created_at > now() - interval '7 days')
        + 2*(select count(*) from public.post_saves sv where sv.post_id = up.id
           and sv.created_at > now() - interval '7 days') as vel
      from public.user_posts up
      where coalesce(up.is_published,false)
        and coalesce(up.moderation_status,'approved') = 'approved'
        and not coalesce(up.is_muted,false)
        and coalesce(up.caption,'') <> '[deleted]'
      order by vel desc, up.created_at desc limit 120) b
  ),
  post_metrics as (
    select up.id,
      coalesce(pr.user_id, up.user_id) as user_id,
      coalesce(nullif(trim(pr.display_name),''), nullif(trim(pr.username),''),
               'BanterLore Creator') as display_name,
      pr.username, pr.avatar_url, coalesce(pr.is_verified,false) as is_verified,
      up.post_type, up.caption, up.media_url, up.media_urls, up.thumbnail_url,
      up.bg_color, up.created_at, up.duration_seconds, up.language,
      coalesce(up.likes_count,0)::integer as likes_cnt,
      coalesce(up.comments_count,0)::integer as comments_cnt,
      coalesce(up.shares_count,0)::integer as shares_cnt,
      coalesce(up.saves_count,0)::integer as saves_cnt,
      coalesce(up.views_count,0)::integer as views_cnt,
      case when v_uid is null then false
           when v_pid is not null and up.user_id = v_pid then true
           when p_exclude_post_ids is not null and up.id = any(p_exclude_post_ids) then true
           when exists (select 1 from public.post_views pv
                         where pv.post_id = up.id and pv.viewer_id = v_uid) then true
           when v_pid is not null and exists (select 1 from public.reactions rx
                         where rx.post_id = up.id and rx.user_id = v_pid) then true
           else false end as is_watched
    from public.user_posts up
    join cand_ids ci on ci.id = up.id
    left join public.profiles pr on pr.id = up.user_id
    where public.can_view_post(up.id::text)
  ),
  scored_posts as (
    select pm.*,
      round((((pm.likes_cnt*3.0 + pm.comments_cnt*4.0 + pm.shares_cnt*6.0
               + pm.saves_cnt*5.0 + pm.views_cnt*1.0 + 1.5)
              / v_total_users::numeric)
             * (1.0 + 36.0 / greatest(
                 extract(epoch from (now() - pm.created_at))/3600.0, 1.0)))::numeric,
            4) as trend_score
    from post_metrics pm
  )
  select
    coalesce((select jsonb_agg(row_to_json(t)) from (
      select *, is_watched as watched from scored_posts
       order by is_watched asc, trend_score desc, created_at desc limit 12) t),
      '[]'::jsonb),
    coalesce((select jsonb_agg(row_to_json(u)) from (
      select *, is_watched as watched from scored_posts
       where is_watched = false
       order by trend_score desc, created_at desc limit 8) u),
      '[]'::jsonb)
  into v_trending_posts, v_unwatched_posts;

  select coalesce(jsonb_agg(row_to_json(g_row)), '[]'::jsonb)
    into v_trending_groups
    from (select g.id, g.name, g.description, g.avatar_url,
            coalesce(g.is_private,false) as is_private,
            (select count(*)::int from public.group_members gm
              where gm.group_id = g.id) as member_count,
            (select count(*)::int from public.group_members gm
              where gm.group_id = g.id) as members_count,
            round(((select count(*)::numeric from public.group_members gm
                     where gm.group_id = g.id) + 1.0) / v_total_users::numeric,
                  4) as relative_popularity,
            case when v_uid is null then false
                 else exists (select 1 from public.group_members gm
                               where gm.group_id = g.id and gm.user_id = v_uid)
            end as is_member
          from public.groups g
          where coalesce(g.is_private,false) = false
            and coalesce(g.is_public,false) = true
          order by member_count desc, g.created_at desc limit 8) g_row;

  with extracted as (
    select lower(m[1]) as tag_name
      from public.user_posts up,
           regexp_matches(coalesce(up.caption,''), '#([A-Za-z0-9_]{2,30})', 'g') m
     where coalesce(up.is_published,false)
       and coalesce(up.moderation_status,'approved') = 'approved'
       and not coalesce(up.is_muted,false)
  ),
  tag_counts as (
    select tag_name as name, count(*)::int as use_count from extracted group by 1
  )
  select coalesce(jsonb_agg(row_to_json(ht)), '[]'::jsonb)
    into v_trending_hashtags
    from (select name, greatest(max(use_count),1) as use_count from (
            select tc.name, tc.use_count from tag_counts tc
            union all
            select lower(h.tag), coalesce(h.usage_count,1)::int
              from public.hashtags h
             where h.tag is not null and trim(h.tag) <> ''
          ) combined group by name order by use_count desc, name asc limit 10) ht;

  -- trending_searches table does not exist: derive from hashtags + creators.
  select coalesce(jsonb_agg(row_to_json(ts)), '[]'::jsonb)
    into v_trending_searches
    from (select term, greatest(max(cnt),1) as count from (
            select lower(trim(h.tag)) as term,
                   coalesce(h.usage_count,1)::int as cnt
              from public.hashtags h
             where h.tag is not null and length(trim(h.tag)) >= 2
            union all
            select coalesce(nullif(trim(p.display_name),''), p.username), 2
              from public.profiles p
             where coalesce(nullif(trim(p.display_name),''), p.username) is not null
               and coalesce(p.is_public,true) = true
             limit 6
          ) combined_s
          where term is not null and trim(term) <> ''
          group by term order by count desc, term asc limit 8) ts;

  return jsonb_build_object(
    'total_users', v_total_users,
    'posts', v_trending_posts, 'trending_posts', v_trending_posts,
    'unwatched_trending_posts', v_unwatched_posts,
    'groups', v_trending_groups, 'trending_groups', v_trending_groups,
    'hashtags', v_trending_hashtags, 'trending_hashtags', v_trending_hashtags,
    'searches', v_trending_searches, 'trending_searches', v_trending_searches);
end $$;

-- ---------- grants ----------
revoke all on function public.get_algorithm_settings() from public;
revoke all on function public.get_ranked_feed(text,integer,double precision,uuid,text) from public;
revoke all on function public.get_dynamic_trending_bundle(uuid,uuid[]) from public;
grant execute on function public.get_algorithm_settings() to anon, authenticated;
grant execute on function public.get_ranked_feed(text,integer,double precision,uuid,text)
  to anon, authenticated;
grant execute on function public.get_dynamic_trending_bundle(uuid,uuid[])
  to anon, authenticated;
grant execute on function public.admin_update_algorithm_settings(jsonb),
  public.admin_pin_post(uuid,integer,timestamptz),
  public.admin_unpin_post(uuid),
  public.admin_boost_post(uuid,double precision,double precision),
  public.admin_end_boost(uuid),
  public.toggle_save(uuid), public.block_user(uuid), public.unblock_user(uuid),
  public.record_feed_signal(uuid,text,numeric,numeric),
  public.record_watch_event(uuid,numeric,numeric),
  public.increment_external_post_share(text,uuid,uuid)
  to authenticated;
revoke all on function public.bl_learn_preference(uuid,uuid,double precision) from public;
