BEGIN;
DROP FUNCTION IF EXISTS public.get_invite_status(uuid);
DROP FUNCTION IF EXISTS public.record_device_invite_install(text,text);
DROP FUNCTION IF EXISTS public.record_invite(uuid,uuid,text,text);
COMMIT;