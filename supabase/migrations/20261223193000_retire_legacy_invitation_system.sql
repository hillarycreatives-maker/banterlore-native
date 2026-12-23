BEGIN;
DROP TRIGGER IF EXISTS trg_invite_first_song_activation ON public.posted_songs;
DROP FUNCTION IF EXISTS public.check_invite_first_song_activation();

REVOKE ALL ON FUNCTION public.get_invite_status(uuid) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.record_device_invite_install(text,text) FROM PUBLIC,anon,authenticated;
REVOKE ALL ON FUNCTION public.record_invite(uuid,uuid,text,text) FROM PUBLIC,anon,authenticated;

ALTER TABLE public.invite_device_ledger ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.invite_device_ledger FROM PUBLIC,anon,authenticated;
COMMENT ON TABLE public.invite_device_ledger IS 'Retired legacy invitation ledger. No longer used by BanterLore Invite & Win; retained read-inaccessible for historical preservation.';

COMMIT;