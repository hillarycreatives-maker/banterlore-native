-- Schema-level regression assertions for profile pinned content.
-- Run against a disposable Supabase test database after applying migrations.
do $$
declare
  v_select_qual text;
  v_count integer;
begin
  if not exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'profiles'
      and column_name = 'name_last_changed_at'
      and data_type = 'timestamp with time zone'
  ) then
    raise exception 'Profile identity cooldown column must exist for update_user_identity';
  end if;

  if not exists (
    select 1
    from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public'
      and p.proname = 'update_user_identity'
      and p.prosecdef = true
      and pg_get_functiondef(p.oid) ilike '%auth.uid()%'
      and pg_get_functiondef(p.oid) ilike '%name_last_changed_at%'
  ) then
    raise exception 'Profile identity RPC must be owner-authorized and use the cooldown column';
  end if;

  if not exists (
    select 1
    from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public'
      and p.proname = 'can_view_song'
      and pg_get_functiondef(p.oid) ilike '%can_view_profile_content%'
  ) then
    raise exception 'Public song visibility must respect profile privacy';
  end if;

  if not exists (
    select 1 from pg_policies
    where schemaname = 'public'
      and tablename = 'posted_songs'
      and policyname = 'posted_songs_public_read_distributed'
      and qual ilike '%can_view_song%'
  ) then
    raise exception 'Public song SELECT policy must delegate to can_view_song';
  end if;

  select qual into v_select_qual
  from pg_policies
  where schemaname = 'public'
    and tablename = 'profile_pinned_content'
    and policyname = 'Profile pins respect profile privacy'
    and cmd = 'SELECT';

  if v_select_qual is null
     or position('is_public' in v_select_qual) = 0
     or position('auth.uid' in v_select_qual) = 0 then
    raise exception 'Profile pin SELECT policy must enforce profile privacy and owner access';
  end if;

  select count(*) into v_count
  from pg_constraint
  where conrelid = 'public.profile_pinned_content'::regclass
    and contype = 'u';

  if v_count < 2 then
    raise exception 'Profile pins must enforce unique content and unique ordered positions';
  end if;

  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.profile_pinned_content'::regclass
      and contype = 'c'
      and pg_get_constraintdef(oid) ilike '%content_type%'
      and pg_get_constraintdef(oid) ilike '%song%'
      and pg_get_constraintdef(oid) ilike '%post%'
  ) then
    raise exception 'Profile pins must accept only post and song content types';
  end if;

  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.profile_pinned_content'::regclass
      and contype = 'c'
      and pg_get_constraintdef(oid) ilike '%position%'
      and pg_get_constraintdef(oid) ilike '%3%'
  ) then
    raise exception 'Profile pin ordering must be limited to positions one through three';
  end if;

  if not exists (
    select 1 from pg_trigger
    where tgrelid = 'public.user_posts'::regclass
      and tgname = 'clear_user_post_pin_after_delete'
      and not tgisinternal
  ) or not exists (
    select 1 from pg_trigger
    where tgrelid = 'public.posted_songs'::regclass
      and tgname = 'clear_song_pin_after_delete'
      and not tgisinternal
  ) then
    raise exception 'Post and song deletion cleanup triggers must both exist';
  end if;

  if not exists (
    select 1 from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public'
      and p.proname = 'validate_profile_pinned_content'
      and pg_get_functiondef(p.oid) ilike '%is_active%'
      and pg_get_functiondef(p.oid) ilike '%posted_songs%'
  ) then
    raise exception 'Song pin validation must reject inactive songs';
  end if;

  if not exists (
    select 1 from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public'
      and p.proname = 'set_profile_pinned_content'
      and p.prosecdef = false
      and pg_get_functiondef(p.oid) ilike '%posted_songs%'
      and pg_get_functiondef(p.oid) ilike '%user_posts%'
      and pg_get_functiondef(p.oid) ilike '%for update%'
  ) then
    raise exception 'Atomic owner-scoped pin RPC must support posts and songs';
  end if;

  if not exists (
    select 1 from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
    where n.nspname = 'public'
      and p.proname = 'set_profile_pinned_posts'
      and pg_get_function_arguments(p.oid) like '%p_post_ids uuid[]%'
      and pg_get_functiondef(p.oid) ilike '%posted_songs%'
      and pg_get_functiondef(p.oid) ilike '%v_song_ids%'
  ) then
    raise exception 'Owner-scoped atomic post pin RPC must exist';
  end if;
end;
$$;
