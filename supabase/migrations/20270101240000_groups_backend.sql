-- BanterLore groups backend (idempotent; safe to apply twice).
-- Prepared 2027-01-01 from live inspection of project yjninmwqalgwkqbqythw.
-- NOT deployed by this package; see ../README.md for deploy order.
--
-- Fixes, in one transaction:
--  1. public.group_messages did not exist live, although native reads/writes
--     it and send-notification verifies against it (web used localStorage +
--     broadcast). Create it with the exact columns native already selects.
--     Public group: any authenticated non-member may read history.
--     Private group: members + creator only (metadata, member list, history).
--  2. Private groups are never returned by search/discover to non-members,
--     and list_my_private_groups returns only the caller's private groups.
--     A private group is findable only with an exact admin-created invite
--     code/link (hashed at rest, expiry, max uses, revoke; redeem joins).
--  3. Group governance/settings persist server-side: creator/admins edit
--     everything; a plain member edits name/description/avatar only when
--     who_can_edit_group_info = 'all'. Per-member settings and account-level
--     group notification settings persist in their own tables/RPCs.
--  4. Group push is OFF by default. Effective push = per-group opt-in if set,
--     else account opt-in, else false; mute / mentions-only still apply.
--     In-app notifications are created regardless of push opt-in (unless the
--     user explicitly turned in-app group alerts off). Push payloads carry
--     group_id + message_id and a /messages/groups/<id>?message=<id> route.
--  5. Missing RPCs native already calls: join_public_group,
--     request_private_group_join (now invite_required for private groups).
--
-- Canonical privacy: a group is private iff is_private = true. Legacy rows
-- with both flags false stay public (native treats them that way); the sync
-- trigger keeps is_public = not is_private from now on.

begin;

-- ---------------------------------------------------------------- helpers
create or replace function public.group_is_private(p_is_private boolean)
returns boolean language sql immutable set search_path to ''
as $$ select coalesce(p_is_private, false) $$;

create or replace function public.is_group_member_any(p_group_id uuid, p_user_id uuid)
returns boolean language sql stable security definer set search_path to ''
as $$
  select p_group_id is not null and p_user_id is not null and (
    exists (select 1 from public.group_members gm
             where gm.group_id = p_group_id and gm.user_id = p_user_id)
    or exists (select 1 from public.groups g
                where g.id = p_group_id and g.created_by = p_user_id)
  )
$$;

create or replace function public.is_group_admin_any(p_group_id uuid, p_user_id uuid)
returns boolean language sql stable security definer set search_path to ''
as $$
  select p_group_id is not null and p_user_id is not null and (
    exists (select 1 from public.groups g
             where g.id = p_group_id and g.created_by = p_user_id)
    or exists (select 1 from public.group_members gm
                where gm.group_id = p_group_id and gm.user_id = p_user_id
                  and (gm.role = 'admin' or gm.is_admin = true))
  )
$$;

create or replace function public.can_read_group(p_group_id uuid, p_user_id uuid)
returns boolean language sql stable security definer set search_path to ''
as $$
  select exists (
    select 1 from public.groups g
     where g.id = p_group_id
       and (not public.group_is_private(g.is_private)
            or public.is_group_member_any(g.id, p_user_id))
  )
$$;

-- RLS policies evaluate as the querying role, so these boolean helpers must
-- be executable by anon/authenticated (same as live is_group_member).
revoke all on function public.is_group_member_any(uuid, uuid) from public;
revoke all on function public.is_group_admin_any(uuid, uuid) from public;
revoke all on function public.can_read_group(uuid, uuid) from public;
grant execute on function public.is_group_member_any(uuid, uuid)
  to anon, authenticated, service_role;
grant execute on function public.is_group_admin_any(uuid, uuid)
  to anon, authenticated, service_role;
grant execute on function public.can_read_group(uuid, uuid)
  to anon, authenticated, service_role;
grant execute on function public.group_is_private(boolean) to anon, authenticated, service_role;

-- ------------------------------------------------- normalize existing rows
update public.groups
   set is_public = not coalesce(is_private, false),
       invite_code = null
 where is_public is distinct from (not coalesce(is_private, false))
    or invite_code is not null;

-- Creator is always a member (admin), so member+creator paths are uniform.
insert into public.group_members (group_id, user_id, role, is_admin)
select g.id, g.created_by, 'admin', true
  from public.groups g
 where g.created_by is not null
on conflict (group_id, user_id) do nothing;

-- Governance value guards (live rows are all 'all' / 0, verified 2027-01-01).
update public.groups set who_can_send_messages = 'all'
 where who_can_send_messages not in ('all', 'admins');
update public.groups set who_can_edit_group_info = 'all'
 where who_can_edit_group_info not in ('all', 'admins');
update public.groups set who_can_add_members = 'all'
 where who_can_add_members not in ('all', 'admins');
update public.groups set slow_mode_seconds = 0
 where slow_mode_seconds is null or slow_mode_seconds < 0 or slow_mode_seconds > 86400;

do $$
begin
  if not exists (select 1 from pg_constraint where conname = 'groups_privacy_flags_consistent') then
    alter table public.groups add constraint groups_privacy_flags_consistent
      check (is_public = (not coalesce(is_private, false)));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'groups_who_can_send_check') then
    alter table public.groups add constraint groups_who_can_send_check
      check (who_can_send_messages in ('all', 'admins'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'groups_who_can_edit_check') then
    alter table public.groups add constraint groups_who_can_edit_check
      check (who_can_edit_group_info in ('all', 'admins'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'groups_who_can_add_check') then
    alter table public.groups add constraint groups_who_can_add_check
      check (who_can_add_members in ('all', 'admins'));
  end if;
  if not exists (select 1 from pg_constraint where conname = 'groups_slow_mode_check') then
    alter table public.groups add constraint groups_slow_mode_check
      check (slow_mode_seconds between 0 and 86400);
  end if;
end $$;

-- Guard: identity/creator immutable, plaintext invite_code never written
-- again (invites live hashed in group_invites), flags stay in sync.
create or replace function public.guard_groups_update()
returns trigger language plpgsql set search_path to 'public', 'pg_temp'
as $$
begin
  if tg_op = 'UPDATE' then
    if new.id is distinct from old.id or new.created_by is distinct from old.created_by then
      raise exception 'group id and creator are immutable' using errcode = '42501';
    end if;
  end if;
  new.is_private := coalesce(new.is_private, false);
  new.is_public := not new.is_private;
  new.invite_code := null;
  new.updated_at := now();
  return new;
end $$;

drop trigger if exists trg_guard_groups on public.groups;
create trigger trg_guard_groups
  before insert or update on public.groups
  for each row execute function public.guard_groups_update();

-- ------------------------------------------------------------ group_messages
create table if not exists public.group_messages (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups(id) on delete cascade,
  sender_id uuid not null,
  content text,
  message text,
  media_url text,
  media_type text,
  file_name text,
  reply_to_id uuid references public.group_messages(id) on delete set null,
  edited_at timestamptz,
  deleted_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint group_messages_body_check check (
    coalesce(nullif(btrim(content), ''), nullif(btrim(message), '')) is not null
    or nullif(btrim(media_url), '') is not null
  ),
  constraint group_messages_length_check check (
    char_length(coalesce(content, '')) <= 8000
    and char_length(coalesce(message, '')) <= 8000
  )
);
-- Columns native/web may add later; harmless if table pre-existed elsewhere.
alter table public.group_messages add column if not exists file_name text;
alter table public.group_messages add column if not exists edited_at timestamptz;
alter table public.group_messages add column if not exists deleted_at timestamptz;
alter table public.group_messages add column if not exists updated_at timestamptz not null default now();

create index if not exists idx_group_messages_group_created
  on public.group_messages (group_id, created_at desc, id desc);
create index if not exists idx_group_messages_sender_created
  on public.group_messages (sender_id, created_at desc);

alter table public.group_messages enable row level security;
revoke all on public.group_messages from anon;
grant select, insert, update, delete on public.group_messages to authenticated;
grant all on public.group_messages to service_role;

-- content/message are aliases (native tries content, then message).
create or replace function public.sync_group_message_body()
returns trigger language plpgsql set search_path to 'public', 'pg_temp'
as $$
begin
  new.content := coalesce(nullif(btrim(new.content), ''), nullif(btrim(new.message), ''));
  new.message := new.content;
  if tg_op = 'UPDATE' then
    if new.group_id is distinct from old.group_id
       or new.sender_id is distinct from old.sender_id
       or new.created_at is distinct from old.created_at then
      raise exception 'group message identity is immutable' using errcode = '42501';
    end if;
    new.updated_at := now();
    if new.content is distinct from old.content then
      new.edited_at := now();
    end if;
  end if;
  return new;
end $$;

drop trigger if exists trg_sync_group_message_body on public.group_messages;
create trigger trg_sync_group_message_body
  before insert or update on public.group_messages
  for each row execute function public.sync_group_message_body();

-- Slow mode: non-admin members wait slow_mode_seconds between messages.
create or replace function public.enforce_group_slow_mode()
returns trigger language plpgsql security definer set search_path to ''
as $$
declare v_slow integer;
begin
  select g.slow_mode_seconds into v_slow from public.groups g where g.id = new.group_id;
  if coalesce(v_slow, 0) > 0
     and not public.is_group_admin_any(new.group_id, new.sender_id)
     and exists (
       select 1 from public.group_messages m
        where m.group_id = new.group_id and m.sender_id = new.sender_id
          and m.created_at > now() - make_interval(secs => v_slow)
     ) then
    raise exception 'slow mode: wait % seconds between messages', v_slow
      using errcode = '54000';
  end if;
  return new;
end $$;

drop trigger if exists trg_group_slow_mode on public.group_messages;
create trigger trg_group_slow_mode
  before insert on public.group_messages
  for each row execute function public.enforce_group_slow_mode();

drop policy if exists group_messages_select_public_or_member on public.group_messages;
create policy group_messages_select_public_or_member
  on public.group_messages for select to authenticated
  using (public.can_read_group(group_id, auth.uid()));

drop policy if exists group_messages_insert_member on public.group_messages;
create policy group_messages_insert_member
  on public.group_messages for insert to authenticated
  with check (
    sender_id = auth.uid()
    and public.is_group_member_any(group_id, auth.uid())
    and (
      public.is_group_admin_any(group_id, auth.uid())
      or coalesce((select g.who_can_send_messages from public.groups g
                    where g.id = group_id), 'all') = 'all'
    )
    and (reply_to_id is null or exists (
      select 1 from public.group_messages r
       where r.id = reply_to_id and r.group_id = group_messages.group_id))
  );

drop policy if exists group_messages_update_sender_or_admin on public.group_messages;
create policy group_messages_update_sender_or_admin
  on public.group_messages for update to authenticated
  using (sender_id = auth.uid() or public.is_group_admin_any(group_id, auth.uid()))
  with check (sender_id = auth.uid() or public.is_group_admin_any(group_id, auth.uid()));

drop policy if exists group_messages_delete_sender_or_admin on public.group_messages;
create policy group_messages_delete_sender_or_admin
  on public.group_messages for delete to authenticated
  using (sender_id = auth.uid() or public.is_group_admin_any(group_id, auth.uid()));

-- ------------------------------------------- per-member + account settings
-- push_enabled / in_app_enabled are tri-state on the per-group row:
-- true/false = explicit per-group choice, null = inherit account setting.
create table if not exists public.group_member_settings (
  group_id uuid not null references public.groups(id) on delete cascade,
  user_id uuid not null,
  push_enabled boolean,
  in_app_enabled boolean,
  alert_mode text not null default 'all'
    check (alert_mode in ('all', 'mentions_only', 'mute')),
  muted_until timestamptz,
  custom_tone text,
  disappearing_duration text,
  extra jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (group_id, user_id)
);

create table if not exists public.user_group_notification_settings (
  user_id uuid primary key,
  group_push_enabled boolean not null default false,
  group_in_app_enabled boolean not null default true,
  alert_frequency text not null default 'all'
    check (alert_frequency in ('all', 'mentions_only', 'mute')),
  high_priority_alerts boolean not null default false,
  who_can_add_to_groups text not null default 'friends',
  who_can_tag text not null default 'everyone',
  read_receipts_in_groups boolean not null default true,
  typing_indicators boolean not null default true,
  disappearing_default text not null default 'off',
  auto_clean_media boolean not null default true,
  low_data_usage boolean not null default false,
  extra jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

alter table public.group_member_settings enable row level security;
alter table public.user_group_notification_settings enable row level security;
revoke all on public.group_member_settings from anon;
revoke all on public.user_group_notification_settings from anon;
grant select, insert, update, delete on public.group_member_settings to authenticated;
grant select, insert, update, delete on public.user_group_notification_settings to authenticated;
grant all on public.group_member_settings to service_role;
grant all on public.user_group_notification_settings to service_role;

drop policy if exists group_member_settings_own on public.group_member_settings;
create policy group_member_settings_own
  on public.group_member_settings for all to authenticated
  using (user_id = auth.uid())
  with check (user_id = auth.uid()
              and public.is_group_member_any(group_id, auth.uid()));

drop policy if exists user_group_notification_settings_own
  on public.user_group_notification_settings;
drop policy if exists user_group_notification_settings_own on public.user_group_notification_settings;
create policy user_group_notification_settings_own
  on public.user_group_notification_settings for all to authenticated
  using (user_id = auth.uid())
  with check (user_id = auth.uid());

-- Effective prefs for one recipient. Internal only (arbitrary user id).
create or replace function public.effective_group_notification_prefs(
  p_user_id uuid, p_group_id uuid)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare
  v_uid uuid := p_user_id;
  v_acct public.user_group_notification_settings%rowtype;
  v_grp public.group_member_settings%rowtype;
  v_muted boolean;
  v_mentions_only boolean;
begin
  -- user_notifications rows sometimes carry profiles.id; normalize to auth uid.
  select coalesce(p.user_id, p.id) into v_uid
    from public.profiles p where p.user_id = p_user_id or p.id = p_user_id limit 1;
  v_uid := coalesce(v_uid, p_user_id);

  select * into v_acct from public.user_group_notification_settings
   where user_id = v_uid;
  select * into v_grp from public.group_member_settings
   where group_id = p_group_id and user_id = v_uid;

  v_muted := coalesce(v_grp.alert_mode, 'all') = 'mute'
          or coalesce(v_acct.alert_frequency, 'all') = 'mute'
          or (v_grp.muted_until is not null and v_grp.muted_until > now());
  v_mentions_only := coalesce(v_grp.alert_mode, 'all') = 'mentions_only'
                  or coalesce(v_acct.alert_frequency, 'all') = 'mentions_only';

  return jsonb_build_object(
    'user_id', v_uid,
    -- Push: OFF unless explicitly opted in per group or per account.
    'push_enabled', (not v_muted)
      and coalesce(v_grp.push_enabled, v_acct.group_push_enabled, false),
    -- In-app: ON unless explicitly turned off; mute silences push only.
    'in_app_enabled', coalesce(v_grp.in_app_enabled,
                               v_acct.group_in_app_enabled, true),
    'muted', v_muted,
    'mentions_only', v_mentions_only,
    'high_priority_alerts', coalesce(v_acct.high_priority_alerts, false)
  );
end $$;
revoke all on function public.effective_group_notification_prefs(uuid, uuid)
  from public, anon, authenticated;

-- ------------------------------------------------------------- group invites
create table if not exists public.group_invites (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups(id) on delete cascade,
  token_hash text not null unique,
  created_by uuid not null,
  expires_at timestamptz not null default (now() + interval '7 days'),
  max_uses integer check (max_uses is null or max_uses > 0),
  use_count integer not null default 0 check (use_count >= 0),
  revoked_at timestamptz,
  last_used_at timestamptz,
  created_at timestamptz not null default now()
);
create index if not exists idx_group_invites_group
  on public.group_invites (group_id, created_at desc);

alter table public.group_invites enable row level security;
-- No direct client access at all: hashes must never be readable, and the
-- only way in is the exact code through the RPCs below.
revoke all on public.group_invites from public, anon, authenticated;
grant all on public.group_invites to service_role;

create or replace function public.hash_group_invite_code(p_code text)
returns text language sql immutable set search_path to ''
as $$
  select encode(sha256(convert_to(
    lower(btrim(regexp_replace(coalesce(p_code, ''), '^.*/groups/invite/', ''))),
    'UTF8')), 'hex')
$$;
revoke all on function public.hash_group_invite_code(text) from public, anon, authenticated;

-- ------------------------------------------------- notifications: group link
alter table public.notifications
  add column if not exists group_id uuid references public.groups(id) on delete set null;
alter table public.notifications
  add column if not exists group_message_id uuid
    references public.group_messages(id) on delete set null;
create index if not exists idx_notifications_group_id
  on public.notifications (group_id) where group_id is not null;

-- In-app row for every other member on each group message. Push queueing is
-- decided separately in enqueue_notification_push (opt-in only).
create or replace function public.notify_on_group_message()
returns trigger language plpgsql security definer set search_path to ''
as $$
declare
  v_group public.groups%rowtype;
  v_sender_name text;
  v_sender_profile uuid;
  v_preview text;
  v_notif_id uuid;
  v_recipients uuid[];
begin
  if new.deleted_at is not null then return new; end if;
  select * into v_group from public.groups where id = new.group_id;
  if not found then return new; end if;

  select p.id, coalesce(nullif(p.display_name, ''), nullif(p.username, ''), 'Member')
    into v_sender_profile, v_sender_name
    from public.profiles p where p.user_id = new.sender_id limit 1;
  v_sender_name := coalesce(v_sender_name, 'Member');
  v_preview := coalesce(nullif(btrim(new.content), ''),
    case when new.media_type like 'audio%' then 'Sent a voice note'
         when new.media_type like 'video%' then 'Sent a video'
         when new.media_url is not null then 'Sent a photo'
         else 'New message' end);

  select array_agg(distinct uid) into v_recipients
    from (
      select gm.user_id as uid from public.group_members gm
       where gm.group_id = new.group_id
      union select v_group.created_by
    ) s
   where uid is not null and uid <> new.sender_id
     and (public.effective_group_notification_prefs(uid, new.group_id)
            ->> 'in_app_enabled')::boolean;

  if v_recipients is null or array_length(v_recipients, 1) is null then
    return new;
  end if;

  insert into public.notifications (
    user_id, actor_id, type, title, message, original_message, content,
    action_url, target_type, target_user_ids, event_type, event_id,
    sender_id, dedupe_key, group_id, group_message_id)
  values (
    null, v_sender_profile, 'group_message',
    v_group.name,
    v_sender_name || ': ' || left(v_preview, 180),
    v_sender_name || ': ' || left(v_preview, 180),
    v_sender_name || ': ' || left(v_preview, 180),
    '/messages/groups/' || new.group_id::text || '?message=' || new.id::text,
    'specific', v_recipients, 'group_message', new.id::text,
    new.sender_id, 'group_message:' || new.id::text,
    new.group_id, new.id)
  on conflict (dedupe_key) where dedupe_key is not null do nothing
  returning id into v_notif_id;

  if v_notif_id is not null then
    insert into public.user_notifications
      (notification_id, user_id, is_read, personalized_message)
    select v_notif_id, uid, false,
           v_sender_name || ': ' || left(v_preview, 180)
      from unnest(v_recipients) as uid
    on conflict (notification_id, user_id) do nothing;
  end if;
  return new;
end $$;

drop trigger if exists trg_notify_on_group_message on public.group_messages;
create trigger trg_notify_on_group_message
  after insert on public.group_messages
  for each row execute function public.notify_on_group_message();

-- Push queue: group messages queue ONLY for opted-in recipients.
-- Every other event keeps the previous unconditional behaviour.
create or replace function public.enqueue_notification_push()
returns trigger language plpgsql security definer
set search_path to 'pg_catalog', 'public'
as $$
declare
  v_notif public.notifications%rowtype;
  v_prefs jsonb;
  v_mentioned boolean := false;
begin
  select * into v_notif from public.notifications n where n.id = new.notification_id;
  if not found then return new; end if;

  if v_notif.group_id is not null or v_notif.event_type = 'group_message' then
    if v_notif.group_id is null then return new; end if;
    v_prefs := public.effective_group_notification_prefs(new.user_id, v_notif.group_id);
    if not coalesce((v_prefs ->> 'push_enabled')::boolean, false) then
      return new;  -- in-app row stands; no push (default OFF)
    end if;
    if coalesce((v_prefs ->> 'mentions_only')::boolean, false) then
      select exists (
        select 1
          from public.group_messages m
          join public.profiles p
            on p.user_id = (v_prefs ->> 'user_id')::uuid
         where m.id = v_notif.group_message_id
           and p.username is not null and p.username <> ''
           and m.content ilike '%@' || p.username || '%'
      ) into v_mentioned;
      if not v_mentioned then return new; end if;
    end if;
    insert into public.notification_push_queue
      (notification_id, user_id, collapse_key)
    values (new.notification_id, new.user_id, 'group:' || v_notif.group_id::text)
    on conflict (notification_id, user_id) do nothing;
    return new;
  end if;

  insert into public.notification_push_queue (notification_id, user_id)
  values (new.notification_id, new.user_id)
  on conflict (notification_id, user_id) do nothing;
  return new;
end $$;

-- claim_notification_push_jobs v3: + group_id / message_id deep-link fields.
drop function if exists public.claim_notification_push_jobs(integer);
create function public.claim_notification_push_jobs(p_limit integer default 100)
returns table(id uuid, notification_id uuid, user_id uuid, attempts integer,
  title text, body text, route text, event_type text, actor_id uuid,
  actor_avatar_url text, post_thumbnail_url text, group_key text,
  actor_count integer, collapse_key text, dedupe_key text,
  group_id uuid, message_id uuid, group_message_id uuid)
language plpgsql security definer set search_path to 'pg_catalog', 'public'
as $$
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
     limit greatest(1, least(coalesce(p_limit, 100), 250))
  ), claimed as (
    update public.notification_push_queue q
       set status = 'processing', locked_at = now(), attempts = q.attempts + 1
      from picked where q.id = picked.id
    returning q.id, q.notification_id, q.user_id, q.attempts, q.collapse_key
  )
  select c.id, c.notification_id, c.user_id, c.attempts,
         coalesce(n.title, 'BanterLore'),
         coalesce(un.personalized_message, n.message, n.original_message, ''),
         case when n.group_id is not null then
           '/messages/groups/' || n.group_id::text ||
             coalesce('?message=' || n.group_message_id::text, '')
         else coalesce(n.action_url, '/notifications') end,
         coalesce(n.event_type, n.type, 'activity'),
         coalesce(n.sender_id, n.actor_id), n.actor_avatar_url,
         n.post_thumbnail_url, n.group_key, n.actor_count,
         coalesce(c.collapse_key, n.group_key, n.dedupe_key), n.dedupe_key,
         n.group_id, n.group_message_id, n.group_message_id
    from claimed c
    join public.notifications n on n.id = c.notification_id
    join public.user_notifications un
      on un.notification_id = c.notification_id and un.user_id = c.user_id
   where un.archived_at is null;
end $$;
revoke all on function public.claim_notification_push_jobs(integer)
  from public, anon, authenticated;
grant execute on function public.claim_notification_push_jobs(integer) to service_role;

-- get_notifications: same contract + group_id / group_message_id.
drop function if exists public.get_notifications(integer, timestamptz, uuid);
create function public.get_notifications(
  p_limit integer default 30,
  p_cursor_activity_at timestamptz default null,
  p_cursor_id uuid default null)
returns table(user_notification_id uuid, notification_id uuid, event_type text,
  title text, message text, action_url text, is_read boolean, actor_id uuid,
  actor_avatar_url text, post_thumbnail_url text, group_key text,
  actor_count integer, actor_ids uuid[], created_at timestamptz,
  activity_at timestamptz, group_id uuid, group_message_id uuid)
language sql stable security definer set search_path to 'public', 'pg_temp'
as $$
  select un.id, n.id, coalesce(n.event_type, n.type), n.title,
         coalesce(un.personalized_message, n.message, n.original_message, n.content),
         n.action_url, un.is_read,
         coalesce(n.sender_id, n.actor_id), n.actor_avatar_url,
         n.post_thumbnail_url, n.group_key, n.actor_count, n.actor_ids,
         n.created_at, un.activity_at, n.group_id, n.group_message_id
    from public.user_notifications un
    join public.notifications n on n.id = un.notification_id
   where un.user_id = any(public.my_notification_recipient_ids())
     and un.archived_at is null
     and (p_cursor_activity_at is null
          or (un.activity_at, un.id) < (p_cursor_activity_at, p_cursor_id))
   order by un.activity_at desc, un.id desc
   limit greatest(1, least(coalesce(p_limit, 30), 100))
$$;
revoke all on function public.get_notifications(integer, timestamptz, uuid)
  from public, anon;
grant execute on function public.get_notifications(integer, timestamptz, uuid)
  to authenticated, service_role;

commit;
