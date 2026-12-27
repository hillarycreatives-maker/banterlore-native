REVOKE UPDATE(date_of_birth,device_hash,is_verified,verified_legal_name,verified_at)
ON public.profiles FROM PUBLIC,anon,authenticated;