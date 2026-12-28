-- Creator upload submission is a single trusted server-side operation.
-- The client may upload media, but it cannot mark posts public or self-approve music rights.
begin;

create table if not exists public.creator_sound_usage_ledger (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.user_posts(id) on delete cascade,
  sound_id uuid not null references public.sounds(id) on delete restrict,
  creator_user_id uuid not null,
  artist_user_id uuid,
  clip_start numeric not null default 0,
  clip_end numeric not null,
  clip_duration numeric generated always as (clip_end - clip_start) stored,
  recorded_at timestamptz not null default now(),
  constraint creator_sound_usage_clip_bounds check (clip_start >= 0 and clip_end > clip_start and clip_duration <= 30)
);

create index if not exists creator_sound_usage_sound_idx on public.creator_sound_usage_ledger(sound_id, recorded_at desc);
create index if not exists creator_sound_usage_artist_idx on public.creator_sound_usage_ledger(artist_user_id, recorded_at desc);

alter table public.creator_sound_usage_ledger enable row level security;
revoke all on public.creator_sound_usage_ledger from anon, authenticated;
grant select on public.creator_sound_usage_ledger to authenticated;

commit;
