-- Follow-up to the production-recorded 20261222222903 profile pin migration.
-- This is intentionally a NEW forward migration: never rename or replay an applied version.

-- update_user_identity reads and writes this cooldown timestamp. The deployed RPC
-- already references it, but the production profiles table did not contain it.
alter table public.profiles
  add column if not exists name_last_changed_at timestamptz;

-- Keep the profile identity RPC in migration source. The deployed function
-- referenced name_last_changed_at before that column existed.
create or replace function public.update_user_identity(
  p_user_id uuid,
  p_new_display_name text,
  p_new_handle text
)
returns jsonb
language plpgsql
security definer
set search_path = public, pg_temp
as $function$
declare
  v_current_display_name text;
  v_current_handle text;
  v_is_verified boolean;
  v_name_last_changed timestamptz;
  v_days_since_change integer;
  v_badge_revoked boolean := false;
  v_clean_name text;
  v_clean_handle text;
  v_existing_handle_user uuid;
begin
  if not public.is_trusted_db_bypass()
     and (auth.uid() is null or auth.uid() <> p_user_id) then
    return jsonb_build_object('success', false, 'error', 'Unauthorized');
  end if;

  select display_name, username, is_verified, name_last_changed_at
  into v_current_display_name, v_current_handle, v_is_verified, v_name_last_changed
  from public.profiles
  where user_id = p_user_id;

  if not found then
    return jsonb_build_object('success', false, 'error', 'Profile not found');
  end if;

  v_clean_name := trim(coalesce(p_new_display_name, ''));
  v_clean_handle := replace(lower(trim(coalesce(p_new_handle, ''))), '@', '');

  if v_clean_name = '' then
    return jsonb_build_object('success', false, 'error', 'Display name cannot be empty');
  end if;
  if v_clean_handle = '' then
    return jsonb_build_object('success', false, 'error', 'Handle cannot be empty');
  end if;

  if v_name_last_changed is not null then
    v_days_since_change := floor(extract(epoch from (now() - v_name_last_changed)) / 86400)::integer;
    if v_days_since_change < 30 then
      return jsonb_build_object(
        'success', false,
        'error', 'Name and handle edits are locked for ' || (30 - v_days_since_change) || ' more days',
        'remaining_days', (30 - v_days_since_change)
      );
    end if;
  end if;

  if v_clean_handle <> lower(coalesce(v_current_handle, '')) then
    select user_id into v_existing_handle_user
    from public.profiles
    where lower(username) = v_clean_handle and user_id <> p_user_id
    limit 1;

    if v_existing_handle_user is not null then
      return jsonb_build_object('success', false, 'error', 'Handle is already taken by another creator');
    end if;
  end if;

  if v_clean_name <> coalesce(v_current_display_name, '')
     or v_clean_handle <> lower(coalesce(v_current_handle, '')) then
    if coalesce(v_is_verified, false) then
      v_badge_revoked := true;
    end if;

    perform set_config('app.bypass_profile_guard', 'on', true);
    update public.profiles
    set display_name = v_clean_name,
        username = v_clean_handle,
        is_verified = case when v_badge_revoked then false else is_verified end,
        name_last_changed_at = now()
    where user_id = p_user_id;

    return jsonb_build_object(
      'success', true,
      'display_name', v_clean_name,
      'handle', v_clean_handle,
      'is_verified', case when v_badge_revoked then false else v_is_verified end,
      'badge_revoked', v_badge_revoked,
      'locked_for_days', 30
    );
  end if;

  return jsonb_build_object(
    'success', true,
    'display_name', v_clean_name,
    'handle', v_clean_handle,
    'is_verified', v_is_verified,
    'badge_revoked', false,
    'locked_for_days', 0
  );
end;
$function$;

revoke all on function public.update_user_identity(uuid, text, text) from public, anon;
grant execute on function public.update_user_identity(uuid, text, text) to authenticated, service_role;

-- Apply the same profile privacy rules to public song reads as to post reads.
create or replace function public.can_view_song(p_song_id text)
returns boolean
language plpgsql
stable
security definer
set search_path = public, pg_temp
as $$
declare
  v_rec jsonb;
  v_user_id text;
  v_active boolean;
  v_status text;
  v_audio_url text;
begin
  if p_song_id is null or nullif(trim(p_song_id), '') is null
     or to_regclass('public.posted_songs') is null then
    return false;
  end if;

  select to_jsonb(ps)
  into v_rec
  from public.posted_songs ps
  where ps.id::text = p_song_id
  limit 1;

  if v_rec is null then
    return false;
  end if;

  v_user_id := v_rec->>'user_id';
  if auth.uid() is not null
     and (public.is_banterlore_owner(v_user_id) or public.is_platform_admin()) then
    return true;
  end if;

  v_active := coalesce((v_rec->>'is_active')::boolean, false);
  v_status := coalesce(v_rec->>'moderation_status', 'approved');
  v_audio_url := v_rec->>'audio_url';
  if not v_active or v_status <> 'approved' or nullif(trim(coalesce(v_audio_url, '')), '') is null then
    return false;
  end if;

  return public.can_view_profile_content(v_user_id);
end;
$$;

-- The former permissive policy exposed every active song, even from private profiles.
drop policy if exists "posted_songs_public_read_distributed" on public.posted_songs;
create policy "posted_songs_public_read_distributed"
on public.posted_songs
for select
to anon, authenticated
using (public.can_view_song(id::text));

-- Pin rows are visible only when the profile is public, or to its owner/admin.
drop policy if exists "Profile pins are publicly readable" on public.profile_pinned_content;
drop policy if exists "Profile pins respect profile privacy" on public.profile_pinned_content;
create policy "Profile pins respect profile privacy"
on public.profile_pinned_content
for select
to anon, authenticated
using (
  exists (
    select 1
    from public.profiles p
    where p.id = profile_pinned_content.profile_id
      and (
        coalesce(p.is_public, false) = true
        or p.user_id = (select auth.uid())
        or public.is_platform_admin()
      )
  )
);

-- Keep the row-level owner policy explicit and scoped to authenticated owners.
drop policy if exists "Owners manage their profile pins" on public.profile_pinned_content;
create policy "Owners manage their profile pins"
on public.profile_pinned_content
for all
to authenticated
using (
  exists (
    select 1 from public.profiles p
    where p.id = profile_pinned_content.profile_id
      and p.user_id = (select auth.uid())
  )
)
with check (
  exists (
    select 1 from public.profiles p
    where p.id = profile_pinned_content.profile_id
      and p.user_id = (select auth.uid())
  )
);

-- Keep direct table writes subject to the same ownership, status, and song-active checks.
create or replace function public.validate_profile_pinned_content()
returns trigger
language plpgsql
security invoker
set search_path = public
as $$
declare
  v_owner uuid;
  v_exists boolean;
  v_count integer;
begin
  select p.user_id into v_owner
  from public.profiles p
  where p.id = new.profile_id;

  if v_owner is null or v_owner <> auth.uid() then
    raise exception 'You can only pin content to your own profile';
  end if;

  if new.content_type = 'post' then
    select exists(
      select 1 from public.user_posts up
      where up.id = new.content_id
        and up.user_id = new.profile_id
        and coalesce(up.moderation_status, 'approved') <> 'deleted'
    ) into v_exists;
  elsif new.content_type = 'song' then
    select exists(
      select 1 from public.posted_songs ps
      where ps.id = new.content_id
        and ps.user_id = new.profile_id
        and coalesce(ps.moderation_status, 'approved') <> 'deleted'
        and coalesce(ps.is_active, true) = true
    ) into v_exists;
  else
    v_exists := false;
  end if;

  if not v_exists then
    raise exception 'Only your existing, available content can be pinned';
  end if;

  select count(*) into v_count
  from public.profile_pinned_content x
  where x.profile_id = new.profile_id
    and not (x.content_id = new.content_id and x.content_type = new.content_type)
    and (tg_op = 'INSERT' or x.id <> new.id);

  if v_count >= 3 then
    raise exception 'A profile can have at most three pinned items';
  end if;
  return new;
end;
$$;

-- Preserve existing song pins when the legacy post-only UI updates its post list.
create or replace function public.set_profile_pinned_posts(p_post_ids uuid[])
returns void
language plpgsql
security invoker
set search_path = public
as $$
declare
  v_profile_id uuid;
  v_ids uuid[];
  v_song_ids uuid[];
begin
  select id into v_profile_id
  from public.profiles
  where user_id = auth.uid()
  for update;

  if v_profile_id is null then
    raise exception 'Profile not found';
  end if;

  v_ids := coalesce(p_post_ids, '{}'::uuid[]);
  if cardinality(v_ids) > 3 then
    raise exception 'A profile can have at most three pinned items';
  end if;
  if (select count(distinct x) from unnest(v_ids) x) <> cardinality(v_ids) then
    raise exception 'Duplicate pinned posts are not allowed';
  end if;
  if exists (
    select 1 from unnest(v_ids) x
    where not exists (
      select 1 from public.user_posts p
      where p.id = x
        and p.user_id = v_profile_id
        and coalesce(p.moderation_status, 'approved') <> 'deleted'
    )
  ) then
    raise exception 'Only your existing posts can be pinned';
  end if;

  select coalesce(array_agg(pin.content_id order by pin.position), '{}'::uuid[])
  into v_song_ids
  from public.profile_pinned_content pin
  join public.posted_songs song
    on song.id = pin.content_id
   and song.user_id = v_profile_id
  where pin.profile_id = v_profile_id
    and pin.content_type = 'song'
    and coalesce(song.is_active, true) = true
    and coalesce(song.moderation_status, 'approved') <> 'deleted';

  if cardinality(v_ids) + cardinality(v_song_ids) > 3 then
    raise exception 'Posts and songs combined cannot exceed three pinned items';
  end if;

  delete from public.profile_pinned_content
  where profile_id = v_profile_id;

  insert into public.profile_pinned_content(profile_id, content_id, content_type, position)
  select v_profile_id, post_id, 'post', ordinality::smallint
  from unnest(v_ids) with ordinality as posts(post_id, ordinality);

  insert into public.profile_pinned_content(profile_id, content_id, content_type, position)
  select v_profile_id, song_id, 'song', (cardinality(v_ids) + ordinality)::smallint
  from unnest(v_song_ids) with ordinality as songs(song_id, ordinality);

  update public.profiles
  set pinned_content_id = case
        when cardinality(v_ids) > 0 then v_ids[1]
        when cardinality(v_song_ids) > 0 then v_song_ids[1]
        else null
      end,
      pinned_content_type = case
        when cardinality(v_ids) > 0 then 'post'
        when cardinality(v_song_ids) > 0 then 'song'
        else null
      end
  where id = v_profile_id;
end;
$$;

-- Atomic, owner-scoped replacement for up to three ordered post/song pins.
-- Existing post-only callers remain compatible through set_profile_pinned_posts.
create or replace function public.set_profile_pinned_content(p_items jsonb)
returns void
language plpgsql
security invoker
set search_path = public
as $$
declare
  v_profile_id uuid;
  v_item jsonb;
  v_content_id uuid;
  v_content_type text;
  v_position smallint := 0;
begin
  select id into v_profile_id
  from public.profiles
  where user_id = auth.uid()
  for update;

  if v_profile_id is null then
    raise exception 'Profile not found';
  end if;
  if jsonb_typeof(coalesce(p_items, '[]'::jsonb)) <> 'array' then
    raise exception 'Pinned content must be an array';
  end if;
  if jsonb_array_length(coalesce(p_items, '[]'::jsonb)) > 3 then
    raise exception 'A profile can have at most three pinned items';
  end if;
  if (
    select count(*) from jsonb_array_elements(coalesce(p_items, '[]'::jsonb)) as item(value)
  ) <> (
    select count(distinct (
      item.value->>'content_id',
      lower(trim(coalesce(item.value->>'content_type', '')))
    ))
    from jsonb_array_elements(coalesce(p_items, '[]'::jsonb)) as item(value)
  ) then
    raise exception 'Duplicate pinned content is not allowed';
  end if;

  for v_item in
    select value from jsonb_array_elements(coalesce(p_items, '[]'::jsonb))
  loop
    v_content_id := nullif(v_item->>'content_id', '')::uuid;
    v_content_type := lower(trim(coalesce(v_item->>'content_type', '')));

    if v_content_id is null or v_content_type not in ('post', 'song') then
      raise exception 'Each pin must contain a valid content_id and post/song content_type';
    end if;

    if v_content_type = 'post' then
      if not exists (
        select 1 from public.user_posts p
        where p.id = v_content_id
          and p.user_id = v_profile_id
          and coalesce(p.moderation_status, 'approved') <> 'deleted'
      ) then
        raise exception 'Only your existing, non-deleted posts can be pinned';
      end if;
    else
      if not exists (
        select 1 from public.posted_songs s
        where s.id = v_content_id
          and s.user_id = v_profile_id
          and coalesce(s.moderation_status, 'approved') <> 'deleted'
          and coalesce(s.is_active, true) = true
      ) then
        raise exception 'Only your existing, non-deleted songs can be pinned';
      end if;
    end if;

    v_position := v_position + 1;
  end loop;

  delete from public.profile_pinned_content
  where profile_id = v_profile_id;

  v_position := 0;
  for v_item in
    select value from jsonb_array_elements(coalesce(p_items, '[]'::jsonb))
  loop
    v_position := v_position + 1;
    insert into public.profile_pinned_content(profile_id, content_id, content_type, position)
    values (
      v_profile_id,
      (v_item->>'content_id')::uuid,
      lower(trim(v_item->>'content_type')),
      v_position
    );
  end loop;

  update public.profiles
  set pinned_content_id = case when jsonb_array_length(coalesce(p_items, '[]'::jsonb)) > 0
                               then (p_items->0->>'content_id')::uuid else null end,
      pinned_content_type = case when jsonb_array_length(coalesce(p_items, '[]'::jsonb)) > 0
                                 then lower(trim(p_items->0->>'content_type')) else null end
  where id = v_profile_id;
end;
$$;

revoke all on function public.set_profile_pinned_content(jsonb) from public, anon;
grant execute on function public.set_profile_pinned_content(jsonb) to authenticated;

-- Keep the legacy primary-pin columns synchronized when a pinned item is deleted.
-- user_posts/posted_songs.user_id references profiles.id in this schema.
create or replace function public.clear_deleted_content_pin()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_content_type text;
begin
  v_content_type := case
    when tg_table_name = 'posted_songs' then 'song'
    else 'post'
  end;

  delete from public.profile_pinned_content
  where profile_id = old.user_id
    and content_id = old.id
    and content_type = v_content_type;

  update public.profiles
  set pinned_content_id = null,
      pinned_content_type = null
  where id = old.user_id
    and pinned_content_id = old.id
    and pinned_content_type = v_content_type;

  return old;
end;
$$;

-- Do not allow callers to execute the trigger function directly.
revoke all on function public.clear_deleted_content_pin() from public, anon, authenticated;
