-- Account-scoped, per-device recommendation preference snapshots.
-- Raw captions/comments are never stored; keys contain only normalized topic identifiers.
create table if not exists public.user_feed_preference_scores (
    user_id uuid not null references auth.users(id) on delete cascade,
    device_hash text not null check (length(device_hash) between 32 and 128),
    preference_key text not null check (length(preference_key) between 1 and 160),
    score double precision not null default 0 check (score >= -4 and score <= 4),
    updated_at timestamptz not null default now(),
    event_count integer not null default 1 check (event_count >= 0),
    primary key (user_id, device_hash, preference_key)
);

create index if not exists user_feed_preference_scores_user_updated_idx
    on public.user_feed_preference_scores (user_id, updated_at desc);

alter table public.user_feed_preference_scores enable row level security;

drop policy if exists user_feed_preference_scores_select_own on public.user_feed_preference_scores;
create policy user_feed_preference_scores_select_own
    on public.user_feed_preference_scores for select to authenticated
    using (auth.uid() = user_id);

drop policy if exists user_feed_preference_scores_insert_own on public.user_feed_preference_scores;
create policy user_feed_preference_scores_insert_own
    on public.user_feed_preference_scores for insert to authenticated
    with check (auth.uid() = user_id);

drop policy if exists user_feed_preference_scores_update_own on public.user_feed_preference_scores;
create policy user_feed_preference_scores_update_own
    on public.user_feed_preference_scores for update to authenticated
    using (auth.uid() = user_id)
    with check (auth.uid() = user_id);

grant select, insert, update on public.user_feed_preference_scores to authenticated;
