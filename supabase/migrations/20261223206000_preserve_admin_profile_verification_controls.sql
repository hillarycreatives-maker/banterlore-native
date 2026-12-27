REVOKE UPDATE(date_of_birth,device_hash,verified_legal_name,verified_at)
ON public.profiles FROM PUBLIC,anon,authenticated;
GRANT UPDATE(is_verified) ON public.profiles TO authenticated;