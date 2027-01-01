-- BanterLore groups backend, part 2: RLS tightening + client RPC contract.
-- Idempotent; apply after 20270101240000_groups_backend.sql.
-- Private groups: never in search/discover/private list for non-members;
-- findable only via an exact admin invite code/link; redeeming joins.

begin;

-- ------------------------------------------------------------ groups RLS
-- Metadata: public groups readable by anyone (existing behaviour);
-- private groups only member/creator (platform admin keeps moderation read,
-- but search/discover RPCs below still exclude private non-member groups).
drop policy if exists groups_select_public_or_member on public.groups;
create policy groups_select_public_or_member
  on public.groups for select to anon, authenticated
  using (
    not public.group_is_private(is_private)
    or (auth.uid() is not null and public.is_group_member_any(id, auth.uid()))
    or (auth.uid() is not null and public.is_platform_admin())
  );

-- Direct UPDATE stays creator/admin only; plain members use
-- update_group_settings(), which field-limits them server-side.
drop policy if exists groups_update_admin on public.groups;
create policy groups_update_admin
  on public.groups for update to authenticated
  using (public.is_group_admin_any(id, auth.uid()) or public.is_platform_admin())
  with check (public.is_group_admin_any(id, auth.uid()) or public.is_platform_admin());

-- Member list: public group, or member/creator of a private group.
-- A private non-member sees no member rows at all.
drop policy if exists group_members_select_member on public.group_members;
drop policy if exists group_members_select_public_or_self on public.group_members;
drop policy if exists group_members_select_public_or_member on public.group_members;
create policy group_members_select_public_or_member
  on public.group_members for select to anon, authenticated
  using (
    exists (select 1 from public.groups g
             where g.id = group_members.group_id
               and not public.group_is_private(g.is_private))
    or (auth.uid() is not null
        and public.is_group_member_any(group_id, auth.uid()))
  );

-- Joining/adding:
--  * self-join: public group without admin approval only (private groups
--    join exclusively by redeeming an admin invite; approval groups via
--    join request + approve_group_join_request).
--  * adding someone else: creator/admin always; a plain member only in a
--    public group whose who_can_add_members = 'all'.
drop policy if exists group_members_insert_public_or_admin on public.group_members;
drop policy if exists group_members_insert_rules on public.group_members;
create policy group_members_insert_rules
  on public.group_members for insert to authenticated
  with check (
    (
      user_id = auth.uid()
      and exists (select 1 from public.groups g
                   where g.id = group_members.group_id
                     and not public.group_is_private(g.is_private)
                     and coalesce(g.require_admin_approval, false) = false)
    )
    or public.is_group_admin_any(group_id, auth.uid())
    or (
      public.is_group_member_any(group_id, auth.uid())
      and exists (select 1 from public.groups g
                   where g.id = group_members.group_id
                     and not public.group_is_private(g.is_private)
                     and coalesce(g.who_can_add_members, 'all') = 'all')
    )
  );

-- Join requests only make sense for public approval groups now; a private
-- group cannot be requested into (invite only), which also stops probing.
drop policy if exists group_join_requests_insert_self on public.group_join_requests;
drop policy if exists group_join_requests_insert_self_public_approval on public.group_join_requests;
create policy group_join_requests_insert_self_public_approval
  on public.group_join_requests for insert to authenticated
  with check (
    user_id = auth.uid()
    and exists (select 1 from public.groups g
                 where g.id = group_join_requests.group_id
                   and not public.group_is_private(g.is_private))
  );

-- ------------------------------------------------------- group row -> jsonb
create or replace function public.group_row_json(p_group_id uuid, p_user_id uuid)
returns jsonb language sql stable security definer set search_path to ''
as $$
  select jsonb_build_object(
    'id', g.id, 'name', g.name, 'description', g.description,
    'avatar_url', g.avatar_url, 'created_by', g.created_by,
    'is_private', public.group_is_private(g.is_private),
    'is_public', not public.group_is_private(g.is_private),
    'require_admin_approval', coalesce(g.require_admin_approval, false),
    'who_can_send_messages', g.who_can_send_messages,
    'who_can_edit_group_info', g.who_can_edit_group_info,
    'who_can_add_members', g.who_can_add_members,
    'slow_mode_seconds', g.slow_mode_seconds,
    'member_count', (select count(*) from public.group_members gm
                      where gm.group_id = g.id),
    'is_member', public.is_group_member_any(g.id, p_user_id),
    'is_admin', public.is_group_admin_any(g.id, p_user_id),
    'created_at', g.created_at, 'updated_at', g.updated_at)
  from public.groups g where g.id = p_group_id
$$;
revoke all on function public.group_row_json(uuid, uuid) from public, anon, authenticated;

-- ------------------------------------------------------------ search/list
-- Search + discover: public groups for everyone signed in; private groups
-- ONLY where the caller is a member/creator. No exact-name/id exception.
create or replace function public.search_groups(
  p_query text default '', p_limit integer default 50)
returns setof jsonb language plpgsql stable security definer
set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_q text := btrim(coalesce(p_query, ''));
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  return query
  select public.group_row_json(g.id, v_uid)
    from public.groups g
   where (not public.group_is_private(g.is_private)
          or public.is_group_member_any(g.id, v_uid))
     and (v_q = '' or g.name ilike '%' || v_q || '%'
          or coalesce(g.description, '') ilike '%' || v_q || '%')
   order by g.updated_at desc, g.created_at desc
   limit greatest(1, least(coalesce(p_limit, 50), 100));
end $$;

-- Private-groups page: only private groups the caller belongs to.
create or replace function public.list_my_private_groups(
  p_limit integer default 100)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_groups jsonb;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select coalesce(jsonb_agg(public.group_row_json(g.id, v_uid)
                             order by g.updated_at desc), '[]'::jsonb)
    into v_groups
    from (select * from public.groups
           where public.group_is_private(is_private)
             and public.is_group_member_any(id, v_uid)
           order by updated_at desc
           limit greatest(1, least(coalesce(p_limit, 100), 200))) g;
  return jsonb_build_object(
    'groups', v_groups,
    'empty_message', case when jsonb_array_length(v_groups) = 0
      then 'You haven''t joined any private groups. Join one and they will show here.'
      else null end);
end $$;

-- One group, or null. Private + non-member returns null (no existence leak).
create or replace function public.get_group(p_group_id uuid)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if not public.can_read_group(p_group_id, auth.uid()) then
    return null;
  end if;
  return public.group_row_json(p_group_id, auth.uid());
end $$;

-- History with cursor. Public: non-members may read. Private: members only
-- (empty result, no existence leak). Newest first; clients reverse for UI.
create or replace function public.get_group_messages(
  p_group_id uuid, p_limit integer default 50,
  p_before_created_at timestamptz default null, p_before_id uuid default null)
returns setof jsonb language plpgsql stable security definer
set search_path to ''
as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if not public.can_read_group(p_group_id, auth.uid()) then
    return;
  end if;
  return query
  select jsonb_build_object(
      'id', m.id, 'group_id', m.group_id, 'sender_id', m.sender_id,
      'content', m.content, 'message', m.message,
      'media_url', m.media_url, 'media_type', m.media_type,
      'file_name', m.file_name, 'reply_to_id', m.reply_to_id,
      'edited_at', m.edited_at, 'deleted_at', m.deleted_at,
      'created_at', m.created_at, 'updated_at', m.updated_at)
    from public.group_messages m
   where m.group_id = p_group_id
     and (p_before_created_at is null
          or (m.created_at, m.id) < (p_before_created_at, p_before_id))
   order by m.created_at desc, m.id desc
   limit greatest(1, least(coalesce(p_limit, 50), 200));
end $$;

-- ------------------------------------------------------------- join / invite
create or replace function public.join_public_group(p_group_id uuid)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_g public.groups%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_g from public.groups where id = p_group_id;
  if not found or public.group_is_private(v_g.is_private) then
    -- Same answer for missing and private: no existence leak.
    return jsonb_build_object('success', false, 'status', 'invite_required',
      'error', 'This group can only be joined with an invite link from a group admin.');
  end if;
  if public.is_group_member_any(p_group_id, v_uid) then
    return jsonb_build_object('success', true, 'status', 'already_member',
                              'group_id', p_group_id);
  end if;
  if coalesce(v_g.require_admin_approval, false) then
    insert into public.group_join_requests (group_id, user_id, status)
    values (p_group_id, v_uid, 'pending')
    on conflict (group_id, user_id)
      do update set status = 'pending', updated_at = now()
      where public.group_join_requests.status <> 'approved';
    return jsonb_build_object('success', false, 'status', 'request_required',
      'requires_request', true, 'group_id', p_group_id,
      'error', 'This group requires admin approval. Please send a join request.');
  end if;
  insert into public.group_members (group_id, user_id, role)
  values (p_group_id, v_uid, 'member')
  on conflict (group_id, user_id) do nothing;
  return jsonb_build_object('success', true, 'status', 'joined',
                            'group_id', p_group_id);
end $$;

create or replace function public.request_private_group_join(p_group_id uuid)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_g public.groups%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_g from public.groups where id = p_group_id;
  if not found or public.group_is_private(v_g.is_private) then
    return jsonb_build_object('success', false, 'status', 'invite_required',
      'error', 'Private groups can only be joined with an invite link from a group admin.');
  end if;
  if public.is_group_member_any(p_group_id, v_uid) then
    return jsonb_build_object('success', false, 'status', 'already_member',
                              'group_id', p_group_id);
  end if;
  if not coalesce(v_g.require_admin_approval, false) then
    return jsonb_build_object('success', false, 'status', 'public_group',
                              'group_id', p_group_id);
  end if;
  insert into public.group_join_requests (group_id, user_id, status)
  values (p_group_id, v_uid, 'pending')
  on conflict (group_id, user_id)
    do update set status = 'pending', updated_at = now()
    where public.group_join_requests.status <> 'approved';
  return jsonb_build_object('success', true, 'status', 'requested',
                            'group_id', p_group_id);
end $$;

-- Only a group admin (creator or role=admin) may create/send an invite.
-- Plaintext code is returned once; only its sha256 hash is stored.
create or replace function public.create_group_invite(
  p_group_id uuid, p_expires_in_hours integer default 168,
  p_max_uses integer default null)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_code text;
  v_invite public.group_invites%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if not public.is_group_admin_any(p_group_id, v_uid) then
    raise exception 'Only a group admin can create an invite'
      using errcode = '42501';
  end if;
  if p_expires_in_hours is not null
     and (p_expires_in_hours < 1 or p_expires_in_hours > 720) then
    raise exception 'Invite expiry must be between 1 hour and 30 days'
      using errcode = '22023';
  end if;
  if p_max_uses is not null and (p_max_uses < 1 or p_max_uses > 10000) then
    raise exception 'Invite max uses must be between 1 and 10000'
      using errcode = '22023';
  end if;
  v_code := replace(gen_random_uuid()::text, '-', '')
         || replace(gen_random_uuid()::text, '-', '');
  insert into public.group_invites
    (group_id, token_hash, created_by, expires_at, max_uses)
  values (p_group_id, public.hash_group_invite_code(v_code), v_uid,
          now() + make_interval(hours => coalesce(p_expires_in_hours, 168)),
          p_max_uses)
  returning * into v_invite;
  return jsonb_build_object(
    'invite_id', v_invite.id, 'group_id', p_group_id,
    'invite_code', v_code,
    'invite_path', '/groups/invite/' || v_code,
    'expires_at', v_invite.expires_at, 'max_uses', v_invite.max_uses);
end $$;

create or replace function public.list_group_invites(p_group_id uuid)
returns setof jsonb language plpgsql stable security definer
set search_path to ''
as $$
begin
  if auth.uid() is null
     or not public.is_group_admin_any(p_group_id, auth.uid()) then
    raise exception 'Only a group admin can view invites' using errcode = '42501';
  end if;
  return query
  select jsonb_build_object(
      'invite_id', i.id, 'group_id', i.group_id,
      'created_by', i.created_by, 'expires_at', i.expires_at,
      'max_uses', i.max_uses, 'use_count', i.use_count,
      'revoked_at', i.revoked_at, 'last_used_at', i.last_used_at,
      'created_at', i.created_at,
      'is_active', i.revoked_at is null and i.expires_at > now()
                   and (i.max_uses is null or i.use_count < i.max_uses))
    from public.group_invites i
   where i.group_id = p_group_id
   order by i.created_at desc;
end $$;

create or replace function public.revoke_group_invite(p_invite_id uuid)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_group_id uuid;
begin
  select group_id into v_group_id from public.group_invites where id = p_invite_id;
  if v_group_id is null
     or not public.is_group_admin_any(v_group_id, auth.uid()) then
    raise exception 'Only a group admin can revoke an invite'
      using errcode = '42501';
  end if;
  update public.group_invites set revoked_at = coalesce(revoked_at, now())
   where id = p_invite_id;
  return jsonb_build_object('success', true, 'invite_id', p_invite_id,
                            'group_id', v_group_id);
end $$;

create or replace function public.revoke_all_group_invites(p_group_id uuid)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_count integer;
begin
  if not public.is_group_admin_any(p_group_id, auth.uid()) then
    raise exception 'Only a group admin can revoke invites'
      using errcode = '42501';
  end if;
  update public.group_invites set revoked_at = now()
   where group_id = p_group_id and revoked_at is null;
  get diagnostics v_count = row_count;
  return jsonb_build_object('success', true, 'group_id', p_group_id,
                            'revoked_count', v_count);
end $$;

-- Exact-code preview: the only way a non-member can see a private group,
-- and only the minimum needed to confirm joining.
create or replace function public.preview_group_invite(p_invite_code text)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare v_invite public.group_invites%rowtype; v_g public.groups%rowtype;
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_invite from public.group_invites
   where token_hash = public.hash_group_invite_code(p_invite_code)
     and revoked_at is null and expires_at > now()
     and (max_uses is null or use_count < max_uses);
  if not found then
    return jsonb_build_object('success', false, 'status', 'invalid_invite',
      'error', 'This invite link is invalid, expired, or revoked.');
  end if;
  select * into v_g from public.groups where id = v_invite.group_id;
  return jsonb_build_object(
    'success', true, 'status', 'valid',
    'group_id', v_g.id, 'name', v_g.name, 'description', v_g.description,
    'avatar_url', v_g.avatar_url,
    'is_private', public.group_is_private(v_g.is_private),
    'member_count', (select count(*) from public.group_members
                      where group_id = v_g.id),
    'is_member', public.is_group_member_any(v_g.id, auth.uid()),
    'expires_at', v_invite.expires_at);
end $$;

create or replace function public.redeem_group_invite(p_invite_code text)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_invite public.group_invites%rowtype;
  v_inserted integer;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_invite from public.group_invites
   where token_hash = public.hash_group_invite_code(p_invite_code)
     and revoked_at is null and expires_at > now()
     and (max_uses is null or use_count < max_uses)
   for update;
  if not found then
    return jsonb_build_object('success', false, 'status', 'invalid_invite',
      'error', 'This invite link is invalid, expired, or revoked.');
  end if;
  if public.is_group_member_any(v_invite.group_id, v_uid) then
    return jsonb_build_object('success', true, 'status', 'already_member',
                              'group_id', v_invite.group_id);
  end if;
  insert into public.group_members (group_id, user_id, role)
  values (v_invite.group_id, v_uid, 'member')
  on conflict (group_id, user_id) do nothing;
  get diagnostics v_inserted = row_count;
  if v_inserted > 0 then
    update public.group_invites
       set use_count = use_count + 1, last_used_at = now()
     where id = v_invite.id;
  end if;
  return jsonb_build_object('success', true, 'status', 'joined',
    'group_id', v_invite.group_id,
    'group', public.group_row_json(v_invite.group_id, v_uid));
end $$;

-- --------------------------------------------------------- settings RPCs
-- Governance + info. Creator/admin: every field. Plain member: name,
-- description, avatar_url only, and only if who_can_edit_group_info='all'.
create or replace function public.update_group_settings(
  p_group_id uuid, p_patch jsonb)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare
  v_uid uuid := auth.uid();
  v_g public.groups%rowtype;
  v_is_admin boolean;
  v_governance_keys text[] := array['is_private', 'is_public',
    'require_admin_approval', 'who_can_send_messages',
    'who_can_edit_group_info', 'who_can_add_members', 'slow_mode_seconds'];
  k text;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_patch is null or jsonb_typeof(p_patch) <> 'object' then
    raise exception 'Settings patch must be a JSON object' using errcode = '22023';
  end if;
  select * into v_g from public.groups where id = p_group_id for update;
  if not found or not public.can_read_group(p_group_id, v_uid) then
    raise exception 'Group not found' using errcode = 'P0002';
  end if;
  v_is_admin := public.is_group_admin_any(p_group_id, v_uid);
  if not v_is_admin then
    if not public.is_group_member_any(p_group_id, v_uid) then
      raise exception 'Only group members can edit group settings'
        using errcode = '42501';
    end if;
    foreach k in array v_governance_keys loop
      if p_patch ? k then
        raise exception 'Only a group admin can change %', k
          using errcode = '42501';
      end if;
    end loop;
    if coalesce(v_g.who_can_edit_group_info, 'all') <> 'all'
       and (p_patch ? 'name' or p_patch ? 'description'
            or p_patch ? 'avatar_url') then
      raise exception 'Only a group admin can edit group info'
        using errcode = '42501';
    end if;
  end if;
  if p_patch ? 'name'
     and char_length(btrim(coalesce(p_patch ->> 'name', ''))) not between 1 and 120 then
    raise exception 'Group name must be 1-120 characters' using errcode = '22023';
  end if;
  foreach k in array array['who_can_send_messages', 'who_can_edit_group_info',
                           'who_can_add_members'] loop
    if p_patch ? k and coalesce(p_patch ->> k, '') not in ('all', 'admins') then
      raise exception '% must be all or admins', k using errcode = '22023';
    end if;
  end loop;
  if p_patch ? 'slow_mode_seconds'
     and coalesce((p_patch ->> 'slow_mode_seconds')::integer, -1)
         not between 0 and 86400 then
    raise exception 'slow_mode_seconds must be 0-86400' using errcode = '22023';
  end if;

  update public.groups set
    name = case when p_patch ? 'name' then btrim(p_patch ->> 'name') else name end,
    description = case when p_patch ? 'description'
                       then nullif(btrim(coalesce(p_patch ->> 'description', '')), '')
                       else description end,
    avatar_url = case when p_patch ? 'avatar_url'
                      then nullif(btrim(coalesce(p_patch ->> 'avatar_url', '')), '')
                      else avatar_url end,
    is_private = case
      when p_patch ? 'is_private' then (p_patch ->> 'is_private')::boolean
      when p_patch ? 'is_public' then not (p_patch ->> 'is_public')::boolean
      else is_private end,
    require_admin_approval = case when p_patch ? 'require_admin_approval'
      then (p_patch ->> 'require_admin_approval')::boolean
      else require_admin_approval end,
    who_can_send_messages = coalesce(p_patch ->> 'who_can_send_messages',
                                     who_can_send_messages),
    who_can_edit_group_info = coalesce(p_patch ->> 'who_can_edit_group_info',
                                       who_can_edit_group_info),
    who_can_add_members = coalesce(p_patch ->> 'who_can_add_members',
                                   who_can_add_members),
    slow_mode_seconds = coalesce((p_patch ->> 'slow_mode_seconds')::integer,
                                 slow_mode_seconds)
  where id = p_group_id;
  return public.group_row_json(p_group_id, v_uid);
end $$;

create or replace function public.get_my_group_member_settings(p_group_id uuid)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid(); v_row public.group_member_settings%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_row from public.group_member_settings
   where group_id = p_group_id and user_id = v_uid;
  return jsonb_build_object(
    'group_id', p_group_id, 'user_id', v_uid,
    'push_enabled', v_row.push_enabled,
    'in_app_enabled', v_row.in_app_enabled,
    'alert_mode', coalesce(v_row.alert_mode, 'all'),
    'muted_until', v_row.muted_until,
    'custom_tone', v_row.custom_tone,
    'disappearing_duration', v_row.disappearing_duration,
    'extra', coalesce(v_row.extra, '{}'::jsonb),
    'effective', public.effective_group_notification_prefs(v_uid, p_group_id));
end $$;

-- Patch semantics: absent key = unchanged; explicit null for push_enabled /
-- in_app_enabled = back to inheriting the account setting.
create or replace function public.update_my_group_member_settings(
  p_group_id uuid, p_patch jsonb)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid();
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if not public.is_group_member_any(p_group_id, v_uid) then
    raise exception 'Only group members can save settings for this group'
      using errcode = '42501';
  end if;
  if p_patch ? 'alert_mode'
     and coalesce(p_patch ->> 'alert_mode', '') not in ('all', 'mentions_only', 'mute') then
    raise exception 'alert_mode must be all, mentions_only or mute'
      using errcode = '22023';
  end if;
  insert into public.group_member_settings as s
    (group_id, user_id, push_enabled, in_app_enabled, alert_mode,
     muted_until, custom_tone, disappearing_duration, extra)
  values (
    p_group_id, v_uid,
    case when p_patch ? 'push_enabled'
         then (p_patch ->> 'push_enabled')::boolean end,
    case when p_patch ? 'in_app_enabled'
         then (p_patch ->> 'in_app_enabled')::boolean end,
    coalesce(p_patch ->> 'alert_mode', 'all'),
    case when p_patch ? 'muted_until'
         then (p_patch ->> 'muted_until')::timestamptz end,
    p_patch ->> 'custom_tone',
    p_patch ->> 'disappearing_duration',
    coalesce(p_patch -> 'extra', '{}'::jsonb))
  on conflict (group_id, user_id) do update set
    push_enabled = case when p_patch ? 'push_enabled'
                        then (p_patch ->> 'push_enabled')::boolean
                        else s.push_enabled end,
    in_app_enabled = case when p_patch ? 'in_app_enabled'
                          then (p_patch ->> 'in_app_enabled')::boolean
                          else s.in_app_enabled end,
    alert_mode = coalesce(p_patch ->> 'alert_mode', s.alert_mode),
    muted_until = case when p_patch ? 'muted_until'
                       then (p_patch ->> 'muted_until')::timestamptz
                       else s.muted_until end,
    custom_tone = case when p_patch ? 'custom_tone'
                       then p_patch ->> 'custom_tone' else s.custom_tone end,
    disappearing_duration = case when p_patch ? 'disappearing_duration'
      then p_patch ->> 'disappearing_duration' else s.disappearing_duration end,
    extra = s.extra || coalesce(p_patch -> 'extra', '{}'::jsonb),
    updated_at = now();
  return public.get_my_group_member_settings(p_group_id);
end $$;

create or replace function public.get_my_group_notification_settings()
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid();
        v_row public.user_group_notification_settings%rowtype;
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  select * into v_row from public.user_group_notification_settings
   where user_id = v_uid;
  -- Defaults when no row exists yet: group push OFF, in-app ON.
  return jsonb_build_object(
    'user_id', v_uid,
    'group_push_enabled', coalesce(v_row.group_push_enabled, false),
    'group_in_app_enabled', coalesce(v_row.group_in_app_enabled, true),
    'alert_frequency', coalesce(v_row.alert_frequency, 'all'),
    'high_priority_alerts', coalesce(v_row.high_priority_alerts, false),
    'who_can_add_to_groups', coalesce(v_row.who_can_add_to_groups, 'friends'),
    'who_can_tag', coalesce(v_row.who_can_tag, 'everyone'),
    'read_receipts_in_groups', coalesce(v_row.read_receipts_in_groups, true),
    'typing_indicators', coalesce(v_row.typing_indicators, true),
    'disappearing_default', coalesce(v_row.disappearing_default, 'off'),
    'auto_clean_media', coalesce(v_row.auto_clean_media, true),
    'low_data_usage', coalesce(v_row.low_data_usage, false),
    'extra', coalesce(v_row.extra, '{}'::jsonb));
end $$;

create or replace function public.update_my_group_notification_settings(
  p_patch jsonb)
returns jsonb language plpgsql security definer set search_path to ''
as $$
declare v_uid uuid := auth.uid();
begin
  if v_uid is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if p_patch ? 'alert_frequency'
     and coalesce(p_patch ->> 'alert_frequency', '')
         not in ('all', 'mentions_only', 'mute') then
    raise exception 'alert_frequency must be all, mentions_only or mute'
      using errcode = '22023';
  end if;
  insert into public.user_group_notification_settings as s (
    user_id, group_push_enabled, group_in_app_enabled, alert_frequency,
    high_priority_alerts, who_can_add_to_groups, who_can_tag,
    read_receipts_in_groups, typing_indicators, disappearing_default,
    auto_clean_media, low_data_usage, extra)
  values (
    v_uid,
    coalesce((p_patch ->> 'group_push_enabled')::boolean, false),
    coalesce((p_patch ->> 'group_in_app_enabled')::boolean, true),
    coalesce(p_patch ->> 'alert_frequency', 'all'),
    coalesce((p_patch ->> 'high_priority_alerts')::boolean, false),
    coalesce(p_patch ->> 'who_can_add_to_groups', 'friends'),
    coalesce(p_patch ->> 'who_can_tag', 'everyone'),
    coalesce((p_patch ->> 'read_receipts_in_groups')::boolean, true),
    coalesce((p_patch ->> 'typing_indicators')::boolean, true),
    coalesce(p_patch ->> 'disappearing_default', 'off'),
    coalesce((p_patch ->> 'auto_clean_media')::boolean, true),
    coalesce((p_patch ->> 'low_data_usage')::boolean, false),
    coalesce(p_patch -> 'extra', '{}'::jsonb))
  on conflict (user_id) do update set
    group_push_enabled = coalesce((p_patch ->> 'group_push_enabled')::boolean,
                                  s.group_push_enabled),
    group_in_app_enabled = coalesce((p_patch ->> 'group_in_app_enabled')::boolean,
                                    s.group_in_app_enabled),
    alert_frequency = coalesce(p_patch ->> 'alert_frequency', s.alert_frequency),
    high_priority_alerts = coalesce((p_patch ->> 'high_priority_alerts')::boolean,
                                    s.high_priority_alerts),
    who_can_add_to_groups = coalesce(p_patch ->> 'who_can_add_to_groups',
                                     s.who_can_add_to_groups),
    who_can_tag = coalesce(p_patch ->> 'who_can_tag', s.who_can_tag),
    read_receipts_in_groups = coalesce(
      (p_patch ->> 'read_receipts_in_groups')::boolean, s.read_receipts_in_groups),
    typing_indicators = coalesce((p_patch ->> 'typing_indicators')::boolean,
                                 s.typing_indicators),
    disappearing_default = coalesce(p_patch ->> 'disappearing_default',
                                    s.disappearing_default),
    auto_clean_media = coalesce((p_patch ->> 'auto_clean_media')::boolean,
                                s.auto_clean_media),
    low_data_usage = coalesce((p_patch ->> 'low_data_usage')::boolean,
                              s.low_data_usage),
    extra = s.extra || coalesce(p_patch -> 'extra', '{}'::jsonb),
    updated_at = now();
  return public.get_my_group_notification_settings();
end $$;

-- Combined settings screen payload (null for private non-member).
create or replace function public.get_group_settings(p_group_id uuid)
returns jsonb language plpgsql stable security definer set search_path to ''
as $$
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '42501';
  end if;
  if not public.can_read_group(p_group_id, auth.uid()) then
    return null;
  end if;
  return jsonb_build_object(
    'group', public.group_row_json(p_group_id, auth.uid()),
    'my_member_settings',
      case when public.is_group_member_any(p_group_id, auth.uid())
           then public.get_my_group_member_settings(p_group_id) end,
    'account_settings', public.get_my_group_notification_settings());
end $$;

-- ------------------------------------------------------------------- grants
revoke all on function public.search_groups(text, integer) from public, anon;
revoke all on function public.list_my_private_groups(integer) from public, anon;
revoke all on function public.get_group(uuid) from public, anon;
revoke all on function public.get_group_messages(uuid, integer, timestamptz, uuid)
  from public, anon;
revoke all on function public.join_public_group(uuid) from public, anon;
revoke all on function public.request_private_group_join(uuid) from public, anon;
revoke all on function public.create_group_invite(uuid, integer, integer)
  from public, anon;
revoke all on function public.list_group_invites(uuid) from public, anon;
revoke all on function public.revoke_group_invite(uuid) from public, anon;
revoke all on function public.revoke_all_group_invites(uuid) from public, anon;
revoke all on function public.preview_group_invite(text) from public, anon;
revoke all on function public.redeem_group_invite(text) from public, anon;
revoke all on function public.update_group_settings(uuid, jsonb) from public, anon;
revoke all on function public.get_my_group_member_settings(uuid) from public, anon;
revoke all on function public.update_my_group_member_settings(uuid, jsonb)
  from public, anon;
revoke all on function public.get_my_group_notification_settings() from public, anon;
revoke all on function public.update_my_group_notification_settings(jsonb)
  from public, anon;
revoke all on function public.get_group_settings(uuid) from public, anon;

grant execute on function public.search_groups(text, integer)
  to authenticated, service_role;
grant execute on function public.list_my_private_groups(integer)
  to authenticated, service_role;
grant execute on function public.get_group(uuid) to authenticated, service_role;
grant execute on function public.get_group_messages(uuid, integer, timestamptz, uuid)
  to authenticated, service_role;
grant execute on function public.join_public_group(uuid)
  to authenticated, service_role;
grant execute on function public.request_private_group_join(uuid)
  to authenticated, service_role;
grant execute on function public.create_group_invite(uuid, integer, integer)
  to authenticated, service_role;
grant execute on function public.list_group_invites(uuid)
  to authenticated, service_role;
grant execute on function public.revoke_group_invite(uuid)
  to authenticated, service_role;
grant execute on function public.revoke_all_group_invites(uuid)
  to authenticated, service_role;
grant execute on function public.preview_group_invite(text)
  to authenticated, service_role;
grant execute on function public.redeem_group_invite(text)
  to authenticated, service_role;
grant execute on function public.update_group_settings(uuid, jsonb)
  to authenticated, service_role;
grant execute on function public.get_my_group_member_settings(uuid)
  to authenticated, service_role;
grant execute on function public.update_my_group_member_settings(uuid, jsonb)
  to authenticated, service_role;
grant execute on function public.get_my_group_notification_settings()
  to authenticated, service_role;
grant execute on function public.update_my_group_notification_settings(jsonb)
  to authenticated, service_role;
grant execute on function public.get_group_settings(uuid)
  to authenticated, service_role;

-- --------------------------------------------------------------- realtime
-- RLS applies to postgres_changes, so private rows only reach members.
do $$
declare t text;
begin
  if exists (select 1 from pg_publication where pubname = 'supabase_realtime') then
    foreach t in array array['groups', 'group_members', 'group_messages'] loop
      if not exists (select 1 from pg_publication_tables
                      where pubname = 'supabase_realtime'
                        and schemaname = 'public' and tablename = t) then
        execute format('alter publication supabase_realtime add table public.%I', t);
      end if;
    end loop;
  end if;
end $$;
alter table public.group_messages replica identity full;

commit;
