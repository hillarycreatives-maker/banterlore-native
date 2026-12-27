ALTER TABLE public.profiles
  ADD COLUMN IF NOT EXISTS verified_legal_name text,
  ADD COLUMN IF NOT EXISTS verified_at timestamptz;
COMMENT ON COLUMN public.profiles.verified_legal_name IS 'Legal name verified by the BanterLore paid identity review process; readable only through the own-profile RPC or admin access.';
COMMENT ON COLUMN public.profiles.verified_at IS 'Timestamp when the current verification badge entitlement was activated.';