-- BanterLore screenshot fix B: song deletion that truly removes a song
-- everywhere, notifies the owner, and can never resurrect.
--
-- Root cause fixed here + in delete-post v13: isCallerAdmin() filtered
-- user_roles.role (enum app_role: admin|moderator|user|super_admin) with
-- IN ('admin','super_admin','content_admin','moderation_admin'). The two
-- non-enum values make Postgres raise 22P02, PostgREST returns an error,
-- the function swallowed it and treated EVERY caller as non-admin. Owners
-- deleting their own song still passed the ownership check; an admin
-- deleting a song owned by another profile (e.g. Hillary's songs under the
-- old hhillarycreatives profile while signed in as hillarycreatives) got
-- 403 "You do not have permission to delete this content" -> the
-- "Edge Function returned a non-2xx status code" toast in Artist Hub.
--
-- This migration adds:
--   1. public.deleted_content_tombstones - permanent record of a deletion.
--      No FK to profiles/posted_songs on purpose: deleting the profile must
--      not cascade the tombstone away (that is how songs came back).
--   2. public.delete_content_everywhere(...) - ONE transaction: verify
--      owner-or-admin (enum-safe), write tombstone, delete every copy /
--      reference (linked feed posts, reactions, comments, views, reposts,
--      favorites, hashtags, pins, unlocks, notifications about it), delete
--      the song/post row, notify the owner, write the admin audit row.
--      Returns the media URLs so the Edge Function can purge R2 / Storage
--      AFTER the row is already gone everywhere; storage_cleanup_pending
--      stays true until the Edge Function confirms the purge, and the
--      reconcile action retries it. The song can never reappear while
--      storage cleanup is pending because the row + tombstone are committed.
--   3. BEFORE INSERT guards so a deleted song cannot be resurrected by
--      catalog auto-sync (ArtistProfileHub.syncCatalogTracks / ClaimArtist
--      re-insert iTunes tracks by title when missing), by re-inserting the
--      same id, by re-importing the same YouTube/ISRC reference, or by
--      re-creating a feed post copy with the same media URL / release id.
--      A deliberate fresh manual upload (real audio, not a catalog-sync
--      import) with the same title is still allowed - "try again" works.
--
-- Idempotent: safe to apply twice. No live data is deleted by this file.

begin;

-- ---------------------------------------------------------------------------
-- 1. Tombstone table
-- ---------------------------------------------------------------------------
create table if not exists public.deleted_content_tombstones (
  content_id uuid primary key,
  content_type text not null check (content_type in ('song', 'post')),
  owner_profile_id uuid,
  owner_auth_id uuid,
  title text,
  normalized_title text,
  artist_name text,
  media_urls text[] not null default '{}',
  external_refs jsonb not null default '{}'::jsonb,
  linked_post_ids uuid[] not null default '{}',
  deleted_by uuid,
  deleted_by_is_admin boolean not null default false,
  notified_owner boolean not null default false,
  storage_cleanup_pending boolean not null default true,
  storage_cleaned_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create index if not exists idx_tombstones_owner_title
  on public.deleted_content_tombstones (owner_profile_id, normalized_title)
  where content_type = 'song';
create index if not exists idx_tombstones_storage_pending
  on public.deleted_content_tombstones (storage_cleanup_pending)
  where storage_cleanup_pending;

alter table public.deleted_content_tombstones enable row level security;
-- No client policies: only the service role (Edge Function) and the
-- SECURITY DEFINER functions below touch this table. Clients cannot read,
-- forge, or delete tombstones.

-- ---------------------------------------------------------------------------
-- 2. Atomic delete-everywhere RPC (service_role only)
-- ---------------------------------------------------------------------------
create or replace function public.delete_content_everywhere(
  p_content_id uuid,
  p_content_type text,
  p_actor_auth_id uuid
)
returns jsonb
language plpgsql
security definer
set search_path to 'public', 'pg_temp'
as $function$
declare
  v_is_admin boolean := false;
  v_is_owner boolean := false;
  v_owner_profile_id uuid;
  v_owner_auth_id uuid;
  v_title text;
  v_artist_name text;
  v_media_urls text[] := '{}';
  v_external_refs jsonb := '{}'::jsonb;
  v_linked_post_ids uuid[] := '{}';
  v_cleanup_ids uuid[];
  v_notified boolean := false;
  v_notification_id uuid;
  v_notice text;
  v_already boolean := false;
  r record;
begin
  if p_content_id is null or p_content_type not in ('song', 'post') or p_actor_auth_id is null then
    raise exception 'delete_content_everywhere: invalid arguments' using errcode = '22023';
  end if;

  -- Enum-safe admin check: compare role as text, never filter the enum
  -- column with values that may not exist in app_role.
  select exists (
    select 1 from public.user_roles ur
    where ur.user_id = p_actor_auth_id
      and ur.role::text in ('admin', 'super_admin')
  ) into v_is_admin;

  if p_content_type = 'song' then
    select s.user_id, s.title, s.artist_name,
           array_remove(array[
             s.audio_url, s.full_audio_url, s.preview_url, s.video_url,
             s.image_url, s.cover_art_url, s.storage_path
           ], null),
           jsonb_strip_nulls(jsonb_build_object(
             'youtube_video_id', s.youtube_video_id,
             'isrc_code', s.isrc_code,
             'storage_path', s.storage_path
           ))
      into v_owner_profile_id, v_title, v_artist_name, v_media_urls, v_external_refs
      from public.posted_songs s
     where s.id = p_content_id
     for update;
  else
    select up.user_id, up.caption, null::text,
           array_remove(array[
             up.video_url, up.media_url, up.thumbnail_url,
             up.audio_url, up.audio_snippet_url
           ] || coalesce(up.media_urls, '{}'), null),
           '{}'::jsonb
      into v_owner_profile_id, v_title, v_artist_name, v_media_urls, v_external_refs
      from public.user_posts up
     where up.id = p_content_id
     for update;
  end if;

  if v_owner_profile_id is null then
    -- Row already gone. Idempotent success; report whether a tombstone
    -- proves it was deleted through this path.
    select exists (
      select 1 from public.deleted_content_tombstones t
      where t.content_id = p_content_id
    ) into v_already;
    return jsonb_build_object(
      'deleted_id', p_content_id,
      'content_type', p_content_type,
      'already_deleted', true,
      'tombstone_exists', v_already,
      'media_urls', '[]'::jsonb,
      'linked_post_ids', '[]'::jsonb,
      'notified_owner', false
    );
  end if;

  select p.user_id into v_owner_auth_id
    from public.profiles p where p.id = v_owner_profile_id;

  v_is_owner := (v_owner_profile_id = p_actor_auth_id)
             or (v_owner_auth_id is not null and v_owner_auth_id = p_actor_auth_id);

  if not v_is_owner and not v_is_admin then
    raise exception 'You do not have permission to delete this content'
      using errcode = '42501';
  end if;

  -- Linked feed copies of a song (music-video posts). Their media joins the
  -- storage purge list and their ids join every dependent cleanup below.
  if p_content_type = 'song' then
    for r in
      select up.id, up.video_url, up.media_url, up.thumbnail_url,
             up.audio_url, up.audio_snippet_url, up.media_urls
        from public.user_posts up
       where up.music_release_id = p_content_id
    loop
      v_linked_post_ids := v_linked_post_ids || r.id;
      v_media_urls := v_media_urls || array_remove(array[
        r.video_url, r.media_url, r.thumbnail_url,
        r.audio_url, r.audio_snippet_url
      ] || coalesce(r.media_urls, '{}'), null);
    end loop;
  end if;

  v_cleanup_ids := array[p_content_id] || v_linked_post_ids;

  -- Tombstone FIRST, inside the same transaction: from commit onwards the
  -- song is gone and the insert guards below block every resurrection path,
  -- even if storage purge is still pending.
  insert into public.deleted_content_tombstones (
    content_id, content_type, owner_profile_id, owner_auth_id,
    title, normalized_title, artist_name, media_urls, external_refs,
    linked_post_ids, deleted_by, deleted_by_is_admin,
    storage_cleanup_pending, updated_at
  ) values (
    p_content_id, p_content_type, v_owner_profile_id, v_owner_auth_id,
    v_title, lower(btrim(coalesce(v_title, ''))), v_artist_name,
    v_media_urls, v_external_refs, v_linked_post_ids,
    p_actor_auth_id, v_is_admin, true, now()
  )
  on conflict (content_id) do update set
    media_urls = excluded.media_urls,
    external_refs = excluded.external_refs,
    linked_post_ids = excluded.linked_post_ids,
    storage_cleanup_pending = true,
    updated_at = now();

  -- Every copy / reference. (gift_transactions.content_id is deliberately
  -- NOT deleted: it is money history, and it holds no playable copy.)
  delete from public.reactions        where content_id = any (v_cleanup_ids) or post_id = any (v_cleanup_ids);
  delete from public.comments         where media_id = any (v_cleanup_ids) or post_id = any (v_cleanup_ids) or song_id = any (v_cleanup_ids);
  delete from public.post_views       where post_id = any (v_cleanup_ids);
  delete from public.reposts          where post_id = any (v_cleanup_ids) or song_id = any (v_cleanup_ids);
  delete from public.post_favorites   where post_id = any (v_cleanup_ids);
  delete from public.post_hashtags    where post_id = any (v_cleanup_ids);
  delete from public.video_view_events where content_id = any (v_cleanup_ids);
  delete from public.music_video_unlocks where post_id = any (v_cleanup_ids);
  delete from public.profile_pinned_content where content_id = any (v_cleanup_ids);
  delete from public.notifications    where event_id = any (select x::text from unnest(v_cleanup_ids) as x);
  update public.profiles
     set pinned_content_id = null, pinned_content_type = null
   where pinned_content_id = any (v_cleanup_ids);

  if p_content_type = 'song' then
    delete from public.song_unlocks   where song_id = p_content_id;
    delete from public.unlocked_songs where song_id = p_content_id;
    -- Linked feed posts first (FK cascade would also do this), then song.
    delete from public.user_posts   where music_release_id = p_content_id;
    delete from public.posted_songs where id = p_content_id;
  else
    delete from public.user_posts where id = p_content_id;
  end if;

  -- Notify the owner when someone else (an admin) deleted their song.
  -- notifications.type is NOT NULL with no default - the existing
  -- AdminArtistHub approval notice omits it and silently never lands;
  -- always set it. dedupe_key makes retries send exactly one notice.
  if p_content_type = 'song' and not v_is_owner and v_owner_profile_id is not null
     and exists (select 1 from public.profiles p where p.id = v_owner_profile_id) then
    v_notice := 'Your song "' || coalesce(nullif(btrim(v_title), ''), 'Untitled')
             || '" has been deleted on BanterLore. Please try again.';
    insert into public.notifications (
      type, title, message, original_message, target_type,
      target_user_ids, action_url, event_type, dedupe_key
    ) values (
      'song_deleted', 'Song deleted', v_notice, v_notice, 'individual',
      array[v_owner_profile_id], '/artist-profile?tab=tracks',
      'song_deleted', 'song_deleted:' || p_content_id::text
    )
    on conflict (dedupe_key) where dedupe_key is not null do nothing
    returning id into v_notification_id;

    if v_notification_id is not null then
      insert into public.user_notifications (
        user_id, notification_id, personalized_message
      ) values (v_owner_profile_id, v_notification_id, v_notice);
      v_notified := true;
      update public.deleted_content_tombstones
         set notified_owner = true, updated_at = now()
       where content_id = p_content_id;
    end if;
  end if;

  -- Admin audit, same shape the Edge Function wrote before.
  if v_is_admin then
    insert into public.admin_audit_logs (
      actor_id, actor_roles, action, target_type, target_count,
      title, action_url, metadata
    ) values (
      p_actor_auth_id,
      coalesce((select array_agg(ur.role::text) from public.user_roles ur
                 where ur.user_id = p_actor_auth_id), '{}'),
      case when p_content_type = 'song' then 'DELETE_RELEASE' else 'DELETE_POST' end,
      case when p_content_type = 'song' then 'release' else 'post' end,
      1,
      case when p_content_type = 'song'
           then 'Music release permanently deleted'
           else 'Post permanently deleted' end,
      null,
      jsonb_build_object(
        'target_id', p_content_id,
        'owner_profile_id', v_owner_profile_id,
        'title', v_title,
        'notified_owner', v_notified,
        'linked_post_ids', to_jsonb(v_linked_post_ids)
      )
    );
  end if;

  return jsonb_build_object(
    'deleted_id', p_content_id,
    'content_type', p_content_type,
    'already_deleted', false,
    'tombstone_exists', true,
    'title', v_title,
    'owner_profile_id', v_owner_profile_id,
    'owner_auth_id', v_owner_auth_id,
    'deleted_by_is_admin', v_is_admin,
    'notified_owner', v_notified,
    'media_urls', to_jsonb(v_media_urls),
    'linked_post_ids', to_jsonb(v_linked_post_ids)
  );
end;
$function$;

revoke all on function public.delete_content_everywhere(uuid, text, uuid)
  from public, anon, authenticated;
grant execute on function public.delete_content_everywhere(uuid, text, uuid)
  to service_role;

-- ---------------------------------------------------------------------------
-- 3. Resurrection guards
--    Trigger names start trg_zz_ so they run AFTER the existing
--    trg_normalize_*_profile_id BEFORE INSERT triggers (alphabetical order),
--    i.e. NEW.user_id is already the profile id when we compare owners.
-- ---------------------------------------------------------------------------
create or replace function public.block_tombstoned_song_insert()
returns trigger
language plpgsql
security definer
set search_path to 'public', 'pg_temp'
as $function$
declare
  v_is_catalog_sync boolean;
begin
  -- Same id can never come back, whoever inserts it.
  if exists (select 1 from public.deleted_content_tombstones t
              where t.content_id = new.id) then
    raise exception 'song_deleted_tombstone: this song was deleted on BanterLore and cannot be restored'
      using errcode = '23514';
  end if;

  -- Catalog auto-sync re-imports (iTunes/YouTube ingest) of a deleted song
  -- for the same owner + title are blocked. A deliberate manual re-upload
  -- (not flagged as an import, no ref_preview storage path) is allowed.
  v_is_catalog_sync := coalesce(new.imported_from_youtube, false)
                    or coalesce(new.storage_path, '') like 'ref_preview:%';
  if v_is_catalog_sync and exists (
    select 1 from public.deleted_content_tombstones t
     where t.content_type = 'song'
       and t.owner_profile_id = new.user_id
       and t.normalized_title = lower(btrim(coalesce(new.title, '')))
       and t.normalized_title <> ''
  ) then
    raise exception 'song_deleted_tombstone: catalog sync cannot resurrect a deleted song'
      using errcode = '23514';
  end if;

  -- Re-import of the exact same external track for the same owner.
  if (nullif(btrim(coalesce(new.youtube_video_id, '')), '') is not null
      or nullif(btrim(coalesce(new.isrc_code, '')), '') is not null)
     and exists (
    select 1 from public.deleted_content_tombstones t
     where t.content_type = 'song'
       and t.owner_profile_id = new.user_id
       and ((new.youtube_video_id is not null
             and t.external_refs ->> 'youtube_video_id' = new.youtube_video_id)
         or (new.isrc_code is not null
             and t.external_refs ->> 'isrc_code' = new.isrc_code))
  ) then
    raise exception 'song_deleted_tombstone: this track was deleted on BanterLore and cannot be re-imported'
      using errcode = '23514';
  end if;

  return new;
end;
$function$;

drop trigger if exists trg_zz_block_tombstoned_song on public.posted_songs;
create trigger trg_zz_block_tombstoned_song
  before insert on public.posted_songs
  for each row execute function public.block_tombstoned_song_insert();

create or replace function public.block_tombstoned_post_insert()
returns trigger
language plpgsql
security definer
set search_path to 'public', 'pg_temp'
as $function$
begin
  if exists (select 1 from public.deleted_content_tombstones t
              where t.content_id = new.id) then
    raise exception 'post_deleted_tombstone: this post was deleted on BanterLore and cannot be restored'
      using errcode = '23514';
  end if;

  -- Feed copy of a deleted song (linked release or same media file, same owner).
  if new.music_release_id is not null and exists (
    select 1 from public.deleted_content_tombstones t
     where t.content_id = new.music_release_id
  ) then
    raise exception 'song_deleted_tombstone: feed copy of a deleted song cannot be recreated'
      using errcode = '23514';
  end if;

  if exists (
    select 1 from public.deleted_content_tombstones t
     where t.owner_profile_id = new.user_id
       and (new.media_url = any (t.media_urls)
         or new.video_url = any (t.media_urls)
         or new.audio_url = any (t.media_urls))
       and coalesce(new.media_url, new.video_url, new.audio_url) is not null
  ) then
    raise exception 'post_deleted_tombstone: media copy of deleted content cannot be recreated'
      using errcode = '23514';
  end if;

  return new;
end;
$function$;

drop trigger if exists trg_zz_block_tombstoned_post on public.user_posts;
create trigger trg_zz_block_tombstoned_post
  before insert on public.user_posts
  for each row execute function public.block_tombstoned_post_insert();

commit;
