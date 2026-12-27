-- Durable profile pin order. Supports both posts and creator songs.
create table if not exists public.profile_pinned_content (
  id uuid primary key default gen_random_uuid(),
  profile_id uuid not null references public.profiles(id) on delete cascade,
  content_id uuid not null,
  content_type text not null default 'post' check (content_type in ('post','song')),
  position smallint not null check (position between 1 and 3),
  created_at timestamptz not null default now(),
  unique (profile_id, content_id, content_type),
  unique (profile_id, position)
);

alter table public.profile_pinned_content enable row level security;
grant select, insert, update, delete on public.profile_pinned_content to authenticated;

drop policy if exists "Profile pins are publicly readable" on public.profile_pinned_content;
create policy "Profile pins are publicly readable"
on public.profile_pinned_content for select
using (true);

drop policy if exists "Owners manage their profile pins" on public.profile_pinned_content;
create policy "Owners manage their profile pins"
on public.profile_pinned_content for all to authenticated
using (exists (
  select 1 from public.profiles p
  where p.id = profile_id and p.user_id = (select auth.uid())
))
with check (exists (
  select 1 from public.profiles p
  where p.id = profile_id and p.user_id = (select auth.uid())
));

create or replace function public.validate_profile_pinned_content()
returns trigger
language plpgsql
set search_path = public
as $$
declare
  v_owner uuid;
  v_exists boolean;
  v_count integer;
begin
  select p.user_id into v_owner
  from public.profiles p where p.id = new.profile_id;

  if v_owner is null or v_owner <> auth.uid() then
    raise exception 'You can only pin content to your own profile';
  end if;

  if new.content_type = 'post' then
    select exists(select 1 from public.user_posts up
      where up.id = new.content_id and up.user_id = new.profile_id
        and coalesce(up.moderation_status, 'approved') <> 'deleted')
      into v_exists;
  else
    select exists(select 1 from public.posted_songs ps
      where ps.id = new.content_id and ps.user_id = new.profile_id
        and coalesce(ps.moderation_status, 'approved') <> 'deleted')
      into v_exists;
  end if;

  if not v_exists then raise exception 'Only your existing, non-deleted content can be pinned'; end if;

  select count(*) into v_count from public.profile_pinned_content x
  where x.profile_id = new.profile_id
    and not (x.content_id = new.content_id and x.content_type = new.content_type)
    and (tg_op = 'INSERT' or x.id <> new.id);

  if v_count >= 3 then raise exception 'A profile can have at most three pinned items'; end if;
  return new;
end;
$$;

drop trigger if exists validate_profile_pinned_content on public.profile_pinned_content;
create trigger validate_profile_pinned_content
before insert or update on public.profile_pinned_content
for each row execute function public.validate_profile_pinned_content();

-- Preserve the existing single primary pin as position one.
insert into public.profile_pinned_content (profile_id, content_id, content_type, position)
select p.id, p.pinned_content_id,
       case when p.pinned_content_type = 'song' then 'song' else 'post' end,
       1
from public.profiles p
where p.pinned_content_id is not null
on conflict (profile_id, content_id, content_type) do nothing;

-- A deleted item must never remain pinned.
create or replace function public.clear_deleted_content_pin()
returns trigger language plpgsql set search_path = public as $$
begin
  delete from public.profile_pinned_content
  where profile_id = old.user_id and content_id = old.id
    and content_type = case when tg_table_name = 'posted_songs' then 'song' else 'post' end;
  update public.profiles
    set pinned_content_id = null, pinned_content_type = null
    where id = old.user_id and pinned_content_id = old.id;
  return old;
end;
$$;

drop trigger if exists clear_user_post_pin_after_delete on public.user_posts;
create trigger clear_user_post_pin_after_delete
after delete on public.user_posts
for each row execute function public.clear_deleted_content_pin();

drop trigger if exists clear_song_pin_after_delete on public.posted_songs;
create trigger clear_song_pin_after_delete
after delete on public.posted_songs
for each row execute function public.clear_deleted_content_pin();

-- Atomic owner-scoped replacement used by the profile pin UI.
create or replace function public.set_profile_pinned_posts(p_post_ids uuid[])
returns void
language plpgsql
security invoker
set search_path = public
as $$
declare
  v_profile_id uuid;
  v_ids uuid[];
begin
  select id into v_profile_id from public.profiles where user_id = auth.uid();
  if v_profile_id is null then raise exception 'Profile not found'; end if;
  v_ids := coalesce(p_post_ids, '{}'::uuid[]);
  if cardinality(v_ids) > 3 then raise exception 'A profile can have at most three pinned posts'; end if;
  if (select count(distinct x) from unnest(v_ids) x) <> cardinality(v_ids) then
    raise exception 'Duplicate pinned posts are not allowed';
  end if;
  if exists (
    select 1 from unnest(v_ids) x
    where not exists (select 1 from public.user_posts p
      where p.id = x and p.user_id = v_profile_id
        and coalesce(p.moderation_status, 'approved') <> 'deleted')
  ) then raise exception 'Only your existing posts can be pinned'; end if;

  delete from public.profile_pinned_content
  where profile_id = v_profile_id and content_type = 'post';
  insert into public.profile_pinned_content(profile_id, content_id, content_type, position)
  select v_profile_id, x, 'post', ordinality::smallint
  from unnest(v_ids) with ordinality as t(x, ordinality);

  update public.profiles
  set pinned_content_id = v_ids[1],
      pinned_content_type = case when cardinality(v_ids) > 0 then 'post' else null end
  where id = v_profile_id;
end;
$$;
grant execute on function public.set_profile_pinned_posts(uuid[]) to authenticated;
