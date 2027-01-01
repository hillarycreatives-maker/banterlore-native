-- BanterLore notifications: ONE canonical pipeline.
-- Fixes: individual+grouped doubles, timestamp dedupe keys, old rows resurfacing
-- to the top on replay, missing actor avatar / post thumbnail in push payload,
-- slow read-all, no stable newest-first pagination.
-- Additive + reversible (see README rollback). No rows deleted.
begin;

-- 1. Payload / grouping / ordering columns ---------------------------------
alter table public.notifications
  add column if not exists actor_avatar_url   text,
  add column if not exists post_thumbnail_url text,
  add column if not exists group_key          text,
  add column if not exists actor_count        integer not null default 1,
  add column if not exists actor_ids          uuid[]  not null default '{}',
  add column if not exists activity_at        timestamptz;

alter table public.user_notifications
  add column if not exists activity_at timestamptz,
  add column if not exists read_at     timestamptz,
  add column if not exists archived_at timestamptz;

alter table public.notification_push_queue
  add column if not exists collapse_key text;
-- live CHECK allows pending/processing/sent/failed/skipped_actor_cap only
alter table public.notification_push_queue
  drop constraint if exists notification_push_queue_status_check;
alter table public.notification_push_queue
  add constraint notification_push_queue_status_check check (status = any(
    array['pending','processing','sent','failed','skipped_actor_cap','cancelled']));

-- Backfill: activity time is the ORIGINAL creation time, never "now", so a
-- ~40-day-old verification notice sorts at its real age instead of the top.
-- Normalise legacy group keys to the canonical day-bucketed shape so the
-- first post-deploy emit UPDATES the existing grouped row instead of
-- creating a second one beside it:
--   group:follow:<recipient>:<recipient> -> follow:<recipient>:<day>
--   group:like:<recipient>:<post>        -> like:<recipient>:<post>:<day>
update public.notifications
   set activity_at = coalesce(activity_at, created_at, now()),
       group_key   = coalesce(group_key,
                       case when dedupe_key like 'group:%' then
                         case when split_part(dedupe_key,':',2) = 'follow'
                              then 'follow:' || split_part(dedupe_key,':',3)
                              else substring(dedupe_key from 7) end || ':' ||
                         to_char(coalesce(created_at,now()) at time zone 'UTC',
                                 'YYYY-MM-DD')
                       end),
       actor_ids   = case when actor_ids = '{}' and sender_id is not null
                          then array[sender_id] else actor_ids end
 where activity_at is null or group_key is null or actor_ids = '{}';

update public.user_notifications
   set activity_at = coalesce(activity_at, created_at, now())
 where activity_at is null;

alter table public.notifications      alter column activity_at set default now();
alter table public.user_notifications alter column activity_at set default now();

-- 2. Indexes: newest-first page, unread count / read-all, grouping ---------
create index if not exists idx_unotif_user_activity
  on public.user_notifications (user_id, activity_at desc, id desc)
  where archived_at is null;
create index if not exists idx_unotif_user_unread_fast
  on public.user_notifications (user_id)
  where is_read = false and archived_at is null;
create index if not exists idx_notifications_group_key
  on public.notifications (group_key) where group_key is not null;
create index if not exists idx_notifications_sender_event_activity
  on public.notifications (sender_id, event_type, activity_at desc);

-- 3. Enrichment for EVERY inserter (triggers, create_notification_atomic,
--    admin broadcast): snapshot actor avatar + post/song thumbnail once.
create or replace function public.fill_notification_payload()
returns trigger language plpgsql security definer
set search_path to 'public','pg_temp' as $$
declare v_event_uuid uuid;
begin
  new.activity_at := coalesce(new.activity_at, new.created_at, now());
  if new.actor_ids = '{}' and new.sender_id is not null then
    new.actor_ids := array[new.sender_id];
  end if;
  if new.actor_avatar_url is null and new.sender_id is not null then
    select p.avatar_url into new.actor_avatar_url
      from public.profiles p
     where p.user_id = new.sender_id or p.id = new.sender_id
     limit 1;
  end if;
  if new.post_thumbnail_url is null
     and new.event_id ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
    v_event_uuid := new.event_id::uuid;
    select coalesce(nullif(up.thumbnail_url,''), nullif(up.media_url,''))
      into new.post_thumbnail_url
      from public.user_posts up where up.id = v_event_uuid;
    if new.post_thumbnail_url is null then
      select coalesce(nullif(s.cover_art_url,''), nullif(s.image_url,''))
        into new.post_thumbnail_url
        from public.posted_songs s where s.id = v_event_uuid;
    end if;
  end if;
  return new;
end $$;

drop trigger if exists trg_fill_notification_payload on public.notifications;
create trigger trg_fill_notification_payload
  before insert on public.notifications
  for each row execute function public.fill_notification_payload();

create or replace function public.fill_user_notification_activity()
returns trigger language plpgsql set search_path to 'public','pg_temp' as $$
begin
  new.activity_at := coalesce(new.activity_at, new.created_at, now());
  return new;
end $$;

drop trigger if exists trg_fill_unotif_activity on public.user_notifications;
create trigger trg_fill_unotif_activity
  before insert on public.user_notifications
  for each row execute function public.fill_user_notification_activity();

-- 4. Canonical emit ---------------------------------------------------------
-- Both the DB triggers AND the send-notification Edge Function call this.
-- Same group_key/dedupe_key => same row, updated in place. A replay with the
-- same dedupe_key is a NO-OP: it must not bump activity_at or reset unread
-- (that is what pinned old notices to the top).
create or replace function public.emit_notification(
  p_recipient_id uuid,
  p_actor_id     uuid,
  p_event_type   text,
  p_event_id     text default null,
  p_title        text default null,
  p_message      text default null,
  p_action_url   text default '/notifications',
  p_dedupe_key   text default null,
  p_group_key    text default null
) returns uuid
language plpgsql security definer set search_path to 'public','pg_temp' as $$
declare
  v_recipient uuid; v_actor uuid; v_day text;
  v_group_key text := p_group_key; v_dedupe text := p_dedupe_key;
  v_id uuid; v_actor_ids uuid[]; v_count integer;
  v_title text := coalesce(nullif(p_title,''),'BanterLore');
  v_message text := coalesce(p_message,'');
  v_avatar text; v_thumb text; v_names text; v_phrase text;
  v_actor_profile_id uuid;  -- notifications.actor_id FK -> profiles(id)
  v_event_uuid uuid;
begin
  if p_recipient_id is null or coalesce(p_event_type,'') = '' then return null; end if;

  select coalesce(p.user_id,p.id) into v_recipient from public.profiles p
   where p.user_id = p_recipient_id or p.id = p_recipient_id limit 1;
  v_recipient := coalesce(v_recipient, p_recipient_id);
  if p_actor_id is not null then
    select coalesce(p.user_id,p.id), p.avatar_url, p.id
      into v_actor, v_avatar, v_actor_profile_id
      from public.profiles p
     where p.user_id = p_actor_id or p.id = p_actor_id limit 1;
    v_actor := coalesce(v_actor, p_actor_id);
  end if;
  if v_actor is not null and v_actor = v_recipient then return null; end if;

  v_day := to_char(now() at time zone 'UTC','YYYY-MM-DD');
  -- Groupable social events are ALWAYS one row per recipient/target/day,
  -- even for the first actor: the second actor updates that row instead of
  -- adding a grouped row beside the individual one.
  if v_group_key is null then
    v_group_key := case
      when p_event_type = 'follow'
        then 'follow:' || v_recipient::text || ':' || v_day
      when p_event_type in ('like','comment','comment_like','comment_reply','repost')
           and coalesce(p_event_id,'') <> ''
        then p_event_type || ':' || v_recipient::text || ':' || p_event_id || ':' || v_day
      else null end;
  end if;
  -- Deterministic idempotency key: NEVER a timestamp.
  v_dedupe := coalesce(v_dedupe,
    case when v_group_key is not null then 'group:' || v_group_key
         else p_event_type || ':' || coalesce(v_actor::text,'system') || ':' ||
              v_recipient::text || ':' || coalesce(p_event_id,'') end);

  perform pg_advisory_xact_lock(hashtextextended('notif:' || v_dedupe, 0));

  if p_event_id ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
    v_event_uuid := p_event_id::uuid;
    select coalesce(nullif(up.thumbnail_url,''), nullif(up.media_url,''))
      into v_thumb from public.user_posts up where up.id = v_event_uuid;
    if v_thumb is null then
      select coalesce(nullif(s.cover_art_url,''), nullif(s.image_url,''))
        into v_thumb from public.posted_songs s where s.id = v_event_uuid;
    end if;
  end if;

  -- Existing grouped row? Update it in place (replace, never duplicate).
  if v_group_key is not null then
    select n.id, n.actor_ids into v_id, v_actor_ids
      from public.notifications n
      join public.user_notifications un
        on un.notification_id = n.id and un.user_id = v_recipient
     where n.group_key = v_group_key and un.archived_at is null
     order by n.activity_at desc limit 1
       for update of n;
  end if;

  if v_id is not null then
    if v_actor is not null and not (v_actor = any(v_actor_ids)) then
      v_actor_ids := array[v_actor] || v_actor_ids;  -- newest actor first
    end if;
    v_count := greatest(coalesce(array_length(v_actor_ids,1),0), 1);
    if v_count > 1 then
      select string_agg(name, ', ' order by ord) into v_names from (
        select coalesce(nullif(trim(p.display_name),''),
                        case when nullif(trim(p.username),'') is not null
                             then '@'||trim(p.username) end, 'Someone') as name,
               a.ord
          from unnest(v_actor_ids[1:3]) with ordinality as a(uid, ord)
          left join public.profiles p on p.user_id = a.uid or p.id = a.uid
      ) s;
      v_phrase := case p_event_type
        when 'follow' then 'started following you'
        when 'like' then 'liked your post'
        when 'comment' then 'commented on your post'
        when 'comment_like' then 'liked your comment'
        when 'comment_reply' then 'replied to your comment'
        when 'repost' then 'reposted your post'
        else 'interacted with you' end;
      v_message := case
        when v_count = 2 then v_names || ' ' || v_phrase || '.'
        when v_count = 3 then v_names || ' ' || v_phrase || '.'
        else v_names || ' and ' || (v_count-3)::text || ' others ' || v_phrase || '.'
      end;
      v_title := case p_event_type
        when 'follow' then 'New Followers' when 'like' then 'Post Likes'
        when 'comment' then 'Post Comments' when 'repost' then 'Reposts'
        else v_title end;
    end if;

    update public.notifications set
      title = v_title, message = v_message, original_message = v_message,
      content = v_message, action_url = coalesce(p_action_url, action_url),
      sender_id = coalesce(v_actor, sender_id),
      actor_id = coalesce(v_actor_profile_id, actor_id),
      actor_avatar_url = coalesce(v_avatar, actor_avatar_url),
      post_thumbnail_url = coalesce(v_thumb, post_thumbnail_url),
      actor_ids = v_actor_ids, actor_count = v_count,
      activity_at = now(), created_at = created_at  -- created_at NEVER moves
     where id = v_id;

    update public.user_notifications set
      is_read = false, read_at = null,
      personalized_message = v_message, activity_at = now()
     where notification_id = v_id and user_id = v_recipient;

    -- Supersede any stray individual rows for the same event today
    -- (rollout race with the old Edge Function): archive, don't delete,
    -- and cancel their pending pushes so the user is not pinged twice.
    update public.notification_push_queue q set status = 'cancelled'
      from public.user_notifications un
      join public.notifications n on n.id = un.notification_id
     where q.notification_id = n.id and q.user_id = v_recipient
       and q.status = 'pending'
       and un.user_id = v_recipient and un.archived_at is null
       and n.id <> v_id and n.event_type = p_event_type
       and n.group_key is null
       and un.activity_at >= date_trunc('day', now() at time zone 'UTC');
    update public.user_notifications un set archived_at = now()
      from public.notifications n
     where n.id = un.notification_id
       and un.user_id = v_recipient and un.archived_at is null
       and n.id <> v_id and n.event_type = p_event_type
       and n.group_key is null
       and un.activity_at >= date_trunc('day', now() at time zone 'UTC');

    -- Re-queue ONE push for the updated group; collapse_key makes Android
    -- replace the previous tray entry instead of stacking a second one.
    insert into public.notification_push_queue (notification_id, user_id, collapse_key)
    values (v_id, v_recipient, v_group_key)
    on conflict (notification_id, user_id) do update set
      status = 'pending', attempts = 0, available_at = now(),
      locked_at = null, sent_at = null, last_error = null,
      collapse_key = excluded.collapse_key;
    return v_id;
  end if;

  -- Idempotent replay of a non-grouped event: return existing, touch nothing.
  select id into v_id from public.notifications where dedupe_key = v_dedupe limit 1;
  if v_id is not null then return v_id; end if;

  insert into public.notifications (
    actor_id, type, title, content, message, original_message,
    action_url, target_type, target_user_ids, event_type, event_id,
    sender_id, dedupe_key, group_key, actor_avatar_url, post_thumbnail_url,
    actor_ids, actor_count, activity_at)
  values (
    v_actor_profile_id, p_event_type, v_title, v_message, v_message, v_message,
    coalesce(p_action_url,'/notifications'), 'specific', array[v_recipient],
    p_event_type, p_event_id, v_actor, v_dedupe, v_group_key,
    v_avatar, v_thumb,
    case when v_actor is null then '{}'::uuid[] else array[v_actor] end,
    1, now())
  on conflict (dedupe_key) where dedupe_key is not null do nothing
  returning id into v_id;

  if v_id is null then  -- lost a concurrent race: the winner's row stands
    select id into v_id from public.notifications where dedupe_key = v_dedupe limit 1;
    return v_id;
  end if;

  insert into public.user_notifications
    (user_id, notification_id, is_read, personalized_message, activity_at)
  values (v_recipient, v_id, false, v_message, now())
  on conflict (notification_id, user_id) do nothing;
  -- trg_enqueue_notification_push queues the push; stamp its collapse key.
  update public.notification_push_queue
     set collapse_key = coalesce(v_group_key, v_dedupe)
   where notification_id = v_id and user_id = v_recipient;
  return v_id;
end $$;

revoke all on function public.emit_notification(uuid,uuid,text,text,text,text,text,text,text)
  from public, anon, authenticated;
grant execute on function public.emit_notification(uuid,uuid,text,text,text,text,text,text,text)
  to service_role;

-- 5. Trigger path now converges on emit (signature unchanged for callers) --
create or replace function public.insert_social_alert(
  p_recipient_uid uuid, p_actor_uid uuid, p_event_type text, p_event_id text,
  p_title text, p_message text, p_action_url text, p_dedupe_key text)
returns uuid language plpgsql security definer
set search_path to 'public','pg_temp' as $$
declare v_blocked boolean := false; v_muted boolean := false;
begin
  if p_recipient_uid is null or p_actor_uid is null
     or p_recipient_uid = p_actor_uid then return null; end if;
  if to_regclass('public.blocked_users') is not null then
    begin
      select exists (select 1 from public.blocked_users b
        where (b.blocker_id = p_recipient_uid and b.blocked_id = p_actor_uid)
           or (b.blocker_id = p_actor_uid and b.blocked_id = p_recipient_uid))
        into v_blocked;
    exception when others then v_blocked := false; end;
    if v_blocked then return null; end if;
  end if;
  if to_regprocedure('public.is_notification_muted(uuid,text,uuid,text,text)') is not null then
    begin
      v_muted := public.is_notification_muted(
        p_recipient_uid, p_event_type, p_actor_uid, p_event_id, null);
    exception when others then v_muted := false; end;
    if v_muted then return null; end if;
  end if;
  -- p_dedupe_key from legacy callers embeds a timestamp
  -- ('follow_trg:<actor>:<target>:<epoch>') and is deliberately IGNORED:
  -- emit_notification derives the deterministic key/group itself.
  return public.emit_notification(
    p_recipient_uid, p_actor_uid, p_event_type, p_event_id,
    p_title, p_message, p_action_url, null, null);
exception when others then
  return null;  -- a notification must never break the social action
end $$;

-- Follow trigger: same behaviour, no timestamp key.
create or replace function public.notify_on_new_follow()
returns trigger language plpgsql security definer
set search_path to 'public','pg_temp' as $$
declare v_actor_uid uuid; v_target_uid uuid; v_actor_name text;
begin
  select p.user_id,
         coalesce(nullif(trim(p.display_name),''),
           case when nullif(trim(p.username),'') is not null
                then '@'||trim(p.username) end, 'Someone')
    into v_actor_uid, v_actor_name
    from public.profiles p
   where p.user_id = NEW.follower_id or p.id = NEW.follower_id limit 1;
  v_actor_uid := coalesce(v_actor_uid, NEW.follower_id);
  v_actor_name := coalesce(v_actor_name, 'Someone');
  select p.user_id into v_target_uid from public.profiles p
   where p.user_id = NEW.following_id or p.id = NEW.following_id limit 1;
  v_target_uid := coalesce(v_target_uid, NEW.following_id);
  perform public.insert_social_alert(
    v_target_uid, v_actor_uid, 'follow', v_actor_uid::text,
    'New Follower', v_actor_name || ' started following you',
    '/user/' || v_actor_uid::text, null);
  return NEW;
exception when others then return NEW;
end $$;

-- Verification: a NEW grant (new event_id) is a new notice; a replay of the
-- same grant is a no-op. Previously every grant rewrote one eternal row.
create or replace function public.enforce_single_verification_notice_per_user()
returns trigger language plpgsql set search_path to 'public','pg_temp' as $$
begin
  if lower(coalesce(NEW.event_type,'')) = 'verification_granted'
     and lower(coalesce(NEW.target_type,'')) = 'specific'
     and coalesce(array_length(NEW.target_user_ids,1),0) = 1 then
    NEW.dedupe_key := 'verified_badge_user_' || NEW.target_user_ids[1]::text
      || ':' || coalesce(nullif(NEW.event_id,''), 'initial');
    NEW.group_key := null;
  end if;
  return NEW;
end $$;

-- 6. Fast read paths --------------------------------------------------------
create or replace function public.my_notification_recipient_ids()
returns uuid[] language sql stable security definer
set search_path to 'public','pg_temp' as $$
  select coalesce(array_agg(distinct x), '{}')
  from (
    select auth.uid() as x
    union select p.id from public.profiles p
           where p.user_id = auth.uid() or p.id = auth.uid()
    union select p.user_id from public.profiles p
           where p.user_id = auth.uid() or p.id = auth.uid()
  ) s where x is not null
$$;

-- Newest first by activity_at, stable cursor pagination (activity_at, id).
create or replace function public.get_notifications(
  p_limit integer default 30,
  p_cursor_activity_at timestamptz default null,
  p_cursor_id uuid default null)
returns table (
  user_notification_id uuid, notification_id uuid, event_type text,
  title text, message text, action_url text, is_read boolean,
  actor_id uuid, actor_avatar_url text, post_thumbnail_url text,
  group_key text, actor_count integer, actor_ids uuid[],
  created_at timestamptz, activity_at timestamptz)
language sql stable security definer set search_path to 'public','pg_temp' as $$
  select un.id, n.id, coalesce(n.event_type, n.type), n.title,
         coalesce(un.personalized_message, n.message, n.original_message, n.content),
         n.action_url, un.is_read,
         coalesce(n.sender_id, n.actor_id), n.actor_avatar_url,
         n.post_thumbnail_url, n.group_key, n.actor_count, n.actor_ids,
         n.created_at, un.activity_at
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where un.user_id = any(public.my_notification_recipient_ids())
     and un.archived_at is null
     and (p_cursor_activity_at is null
          or (un.activity_at, un.id) < (p_cursor_activity_at, p_cursor_id))
   order by un.activity_at desc, un.id desc
   limit greatest(1, least(coalesce(p_limit,30), 100))
$$;

-- One indexed UPDATE. Does NOT touch activity_at: read-all must not reorder.
create or replace function public.mark_all_notifications_read()
returns integer language plpgsql security definer
set search_path to 'public','pg_temp' as $$
declare v_count integer;
begin
  if auth.uid() is null then return 0; end if;
  update public.user_notifications
     set is_read = true, read_at = now()
   where user_id = any(public.my_notification_recipient_ids())
     and is_read = false and archived_at is null;
  get diagnostics v_count = row_count;
  return v_count;
end $$;

create or replace function public.mark_notification_read(p_id uuid)
returns boolean language plpgsql security definer
set search_path to 'public','pg_temp' as $$
declare v_count integer;
begin
  if auth.uid() is null or p_id is null then return false; end if;
  update public.user_notifications
     set is_read = true, read_at = now()
   where user_id = any(public.my_notification_recipient_ids())
     and (id = p_id or notification_id = p_id)
     and is_read = false;
  get diagnostics v_count = row_count;
  return v_count > 0;
end $$;

create or replace function public.get_unread_notification_count()
returns integer language sql stable security definer
set search_path to 'public','pg_temp' as $$
  select count(*)::integer from public.user_notifications
   where user_id = any(public.my_notification_recipient_ids())
     and is_read = false and archived_at is null
$$;

revoke all on function public.my_notification_recipient_ids() from public, anon;
revoke all on function public.get_notifications(integer,timestamptz,uuid) from public, anon;
revoke all on function public.mark_all_notifications_read() from public, anon;
revoke all on function public.mark_notification_read(uuid) from public, anon;
revoke all on function public.get_unread_notification_count() from public, anon;
grant execute on function public.get_notifications(integer,timestamptz,uuid) to authenticated;
grant execute on function public.mark_all_notifications_read() to authenticated;
grant execute on function public.mark_notification_read(uuid) to authenticated;
grant execute on function public.get_unread_notification_count() to authenticated;

-- 7. Push claim v2: avatar (right) + post thumbnail (left) + collapse ------
drop function if exists public.claim_notification_push_jobs(integer);
create function public.claim_notification_push_jobs(p_limit integer default 100)
returns table (
  id uuid, notification_id uuid, user_id uuid, attempts integer,
  title text, body text, route text, event_type text,
  actor_id uuid, actor_avatar_url text, post_thumbnail_url text,
  group_key text, actor_count integer, collapse_key text, dedupe_key text)
language plpgsql security definer set search_path to 'pg_catalog','public' as $$
begin
  if auth.role() <> 'service_role' then
    raise exception 'service role required' using errcode = '42501';
  end if;
  return query
  with picked as (
    select q.id from public.notification_push_queue q
     where (q.status = 'pending' and q.available_at <= now())
        or (q.status = 'processing' and q.locked_at < now() - interval '5 minutes')
     order by q.created_at
     for update skip locked
     limit greatest(1, least(coalesce(p_limit,100), 250))
  ), claimed as (
    update public.notification_push_queue q
       set status = 'processing', locked_at = now(), attempts = q.attempts + 1
      from picked where q.id = picked.id
    returning q.id, q.notification_id, q.user_id, q.attempts, q.collapse_key
  )
  select c.id, c.notification_id, c.user_id, c.attempts,
         coalesce(n.title,'BanterLore'),
         coalesce(un.personalized_message, n.message, n.original_message, ''),
         coalesce(n.action_url,'/notifications'),
         coalesce(n.event_type, n.type, 'activity'),
         coalesce(n.sender_id, n.actor_id), n.actor_avatar_url,
         n.post_thumbnail_url, n.group_key, n.actor_count,
         coalesce(c.collapse_key, n.group_key, n.dedupe_key), n.dedupe_key
    from claimed c
    join public.notifications n on n.id = c.notification_id
    join public.user_notifications un
      on un.notification_id = c.notification_id and un.user_id = c.user_id
   where un.archived_at is null;
end $$;

revoke all on function public.claim_notification_push_jobs(integer)
  from public, anon, authenticated;
grant execute on function public.claim_notification_push_jobs(integer) to service_role;

commit;
