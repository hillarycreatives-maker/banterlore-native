-- Follow-up to the production-recorded 20261222222903 profile pin migration.
-- This is intentionally a NEW forward migration: never rename or replay an applied version.

-- update_user_identity reads and writes this cooldown timestamp. The deployed RPC
-- already references it, but the production profiles table did not contain it.
alter table public.profiles
  add column if not exists name_last_changed_at timestamptz;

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
        coalesce(p.is_public, true) = true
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
