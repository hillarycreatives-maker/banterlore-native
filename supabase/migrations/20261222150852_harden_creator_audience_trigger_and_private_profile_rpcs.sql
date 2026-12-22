-- Keep trigger-only analytics function inaccessible through PostgREST.
-- Trigger execution is unaffected by revoking direct EXECUTE grants.
REVOKE EXECUTE ON FUNCTION public.capture_creator_audience_event() FROM PUBLIC, anon, authenticated;

-- These RPCs return only the signed-in user's private profile fields.
-- An empty search_path avoids object-shadowing while all relations are schema-qualified.
ALTER FUNCTION public.get_own_date_of_birth() SET search_path = '';
ALTER FUNCTION public.get_own_phone_number() SET search_path = '';
