-- GUARDED / LAND LAST. Do not apply until web + native clients list from
-- music_tracks_public and play via get-music-playback-url, because today
-- clients select posted_songs.audio_url directly and `select *` will break.
--
-- Why: RLS is row-level. The live public-read policy lets anon/authenticated
-- read EVERY column of an approved row, including audio_url (http, 3/3 live
-- rows), preview_url, full_audio_url and storage_path. That is the locked-
-- track leak this contract closes. Column privileges are the fix; the
-- Edge Function (service role) and SECURITY DEFINER RPCs are unaffected.
begin;
revoke select (audio_url, preview_url, full_audio_url, storage_path,
               preview_storage_path, full_storage_path, video_url)
  on public.posted_songs from anon, authenticated;
-- Owner/admin editing of these columns goes through RPC/Edge, not direct
-- table writes, so a client can never point a track at a public full URL
-- or widen its own preview.
revoke update (audio_url, preview_url, full_audio_url, storage_path,
               preview_storage_path, full_storage_path, video_url,
               preview_duration_seconds, moderation_status, is_active)
  on public.posted_songs from anon, authenticated;
commit;
-- Rollback: grant select/update on the same column lists back to
-- anon, authenticated (reopens the leak; only as an emergency).
