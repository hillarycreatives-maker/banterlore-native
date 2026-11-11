-- =========================================================================
-- BANTERLORE INVITE-TO-EARN & USER VERIFICATION SYSTEM
-- Database Schema & RPC Functions for Supabase
-- =========================================================================

-- 1. Extend profiles table with verification, cooldown, and device tracking
ALTER TABLE IF EXISTS public.profiles 
  ADD COLUMN IF NOT EXISTS is_verified BOOLEAN DEFAULT FALSE,
  ADD COLUMN IF NOT EXISTS name_last_changed_at TIMESTAMPTZ DEFAULT NULL,
  ADD COLUMN IF NOT EXISTS device_token TEXT DEFAULT NULL,
  ADD COLUMN IF NOT EXISTS verified_legal_name TEXT DEFAULT NULL,
  ADD COLUMN IF NOT EXISTS verified_at TIMESTAMPTZ DEFAULT NULL;

CREATE INDEX IF NOT EXISTS idx_profiles_device_token ON public.profiles(device_token);
CREATE INDEX IF NOT EXISTS idx_profiles_is_verified ON public.profiles(is_verified);

-- 2. Invites tracking table with Anti-Self-Referral & Device Fingerprint enforcement
CREATE TABLE IF NOT EXISTS public.invites (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  inviter_id UUID NOT NULL REFERENCES public.profiles(user_id) ON DELETE CASCADE,
  invitee_id UUID REFERENCES public.profiles(user_id) ON DELETE SET NULL,
  device_token TEXT NOT NULL,
  ip_address TEXT,
  status TEXT NOT NULL DEFAULT 'valid' CHECK (status IN ('valid', 'flagged', 'claimed')),
  flag_reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Ensure a physical device can only count as a valid receiver ONCE across the entire platform lifecycle
CREATE UNIQUE INDEX IF NOT EXISTS idx_invites_unique_valid_device 
  ON public.invites(device_token) 
  WHERE status = 'valid';

CREATE INDEX IF NOT EXISTS idx_invites_inviter_id ON public.invites(inviter_id);
CREATE INDEX IF NOT EXISTS idx_invites_invitee_id ON public.invites(invitee_id);

-- Enable RLS on invites
ALTER TABLE public.invites ENABLE ROW LEVEL SECURITY;

CREATE POLICY "Users can read own sent and received invites"
  ON public.invites FOR SELECT
  USING (auth.uid() = inviter_id OR auth.uid() = invitee_id);

-- 3. Verification Payment Logs Table
CREATE TABLE IF NOT EXISTS public.verification_payments (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES public.profiles(user_id) ON DELETE CASCADE,
  paystack_reference TEXT UNIQUE NOT NULL,
  amount NUMERIC(10, 2) NOT NULL DEFAULT 1.00,
  currency TEXT NOT NULL DEFAULT 'KES',
  status TEXT NOT NULL DEFAULT 'success',
  verified_legal_name TEXT NOT NULL,
  customer_code TEXT,
  raw_payload JSONB,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.verification_payments ENABLE ROW LEVEL SECURITY;

CREATE POLICY "Users can view own verification payments"
  ON public.verification_payments FOR SELECT
  USING (auth.uid() = user_id);

-- =========================================================================
-- 4. RPC: record_invite
-- Anti-self-referral validation using device_token
-- =========================================================================
CREATE OR REPLACE FUNCTION public.record_invite(
  p_inviter_id UUID,
  p_invitee_id UUID,
  p_device_token TEXT,
  p_ip_address TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_inviter_device TEXT;
  v_existing_invite UUID;
  v_valid_invites_count INT;
  v_can_claim BOOLEAN;
BEGIN
  -- Validate inputs
  IF p_inviter_id IS NULL OR p_invitee_id IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid user parameters');
  END IF;

  IF p_device_token IS NULL OR trim(p_device_token) = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Device token is required');
  END IF;

  -- Rule 1: No self-invites
  IF p_inviter_id = p_invitee_id THEN
    RETURN jsonb_build_object('success', false, 'error', 'Self-invitation is prohibited');
  END IF;

  -- Rule 2: Check if inviter shares the same device token
  SELECT device_token INTO v_inviter_device FROM public.profiles WHERE user_id = p_inviter_id;
  IF v_inviter_device IS NOT NULL AND v_inviter_device = p_device_token THEN
    -- Fraud attempt detected: Flag and block
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Same device as inviter');

    RETURN jsonb_build_object('success', false, 'error', 'Fraud detected: Inviter and invitee share the same physical device');
  END IF;

  -- Rule 3: Ensure device has never been used for any prior valid invite
  SELECT id INTO v_existing_invite FROM public.invites 
  WHERE device_token = p_device_token AND status = 'valid';

  IF v_existing_invite IS NOT NULL THEN
    -- Flag duplicate device
    INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status, flag_reason)
    VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'flagged', 'Device already invited previously');

    RETURN jsonb_build_object('success', false, 'error', 'This device has already been invited');
  END IF;

  -- Save valid invite
  INSERT INTO public.invites (inviter_id, invitee_id, device_token, ip_address, status)
  VALUES (p_inviter_id, p_invitee_id, p_device_token, p_ip_address, 'valid');

  -- Update invitee's device token if not yet set
  UPDATE public.profiles 
  SET device_token = p_device_token 
  WHERE user_id = p_invitee_id AND (device_token IS NULL OR device_token = '');

  -- Count total valid non-flagged invites for inviter
  SELECT COUNT(*) INTO v_valid_invites_count
  FROM public.invites
  WHERE inviter_id = p_inviter_id AND status = 'valid';

  v_can_claim := (v_valid_invites_count >= 10);

  RETURN jsonb_build_object(
    'success', true,
    'valid_count', v_valid_invites_count,
    'can_claim_badge', v_can_claim
  );
END;
$$;

-- =========================================================================
-- 5. RPC: get_invite_status
-- Returns current invite progress and eligibility for Paystack verification
-- =========================================================================
CREATE OR REPLACE FUNCTION public.get_invite_status(p_user_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_valid_count INT;
  v_is_verified BOOLEAN;
  v_name_last_changed TIMESTAMPTZ;
  v_can_claim BOOLEAN;
  v_cooldown_remaining_days INT := 0;
BEGIN
  SELECT is_verified, name_last_changed_at 
  INTO v_is_verified, v_name_last_changed
  FROM public.profiles 
  WHERE user_id = p_user_id;

  SELECT COUNT(*) INTO v_valid_count
  FROM public.invites
  WHERE inviter_id = p_user_id AND status = 'valid';

  v_can_claim := (v_valid_count >= 10) AND (COALESCE(v_is_verified, false) = false);

  IF v_name_last_changed IS NOT NULL THEN
    v_cooldown_remaining_days := GREATEST(0, 30 - EXTRACT(DAY FROM (NOW() - v_name_last_changed))::INT);
  END IF;

  RETURN jsonb_build_object(
    'valid_invites_count', COALESCE(v_valid_count, 0),
    'target_invites', 10,
    'can_claim_badge', v_can_claim,
    'is_verified', COALESCE(v_is_verified, false),
    'cooldown_remaining_days', v_cooldown_remaining_days,
    'is_name_locked', (v_cooldown_remaining_days > 0)
  );
END;
$$;

-- =========================================================================
-- 6. RPC: apply_verified_identity
-- Invoked on Paystack successful payment to:
--  - Overwrite display_name with official Paystack legal name
--  - Resolve duplicate legal names by appending a suffix or handle
--  - Grant is_verified = true
-- =========================================================================
CREATE OR REPLACE FUNCTION public.apply_verified_identity(
  p_user_id UUID,
  p_legal_name TEXT,
  p_paystack_reference TEXT,
  p_customer_code TEXT DEFAULT NULL,
  p_raw_payload JSONB DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_clean_legal_name TEXT;
  v_final_display_name TEXT;
  v_existing_count INT;
  v_current_handle TEXT;
BEGIN
  v_clean_legal_name := trim(COALESCE(p_legal_name, ''));
  IF v_clean_legal_name = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Legal name is empty');
  END IF;

  -- Get current user handle
  SELECT username INTO v_current_handle FROM public.profiles WHERE user_id = p_user_id;

  -- Check if this clean legal name is already used by another user in profiles
  SELECT COUNT(*) INTO v_existing_count
  FROM public.profiles
  WHERE lower(display_name) = lower(v_clean_legal_name) AND user_id <> p_user_id;

  IF v_existing_count > 0 THEN
    -- If duplicate, append handle or sequential index count
    IF v_current_handle IS NOT NULL AND trim(v_current_handle) <> '' THEN
      v_final_display_name := v_clean_legal_name || ' (@' || trim(v_current_handle) || ')';
    ELSE
      v_final_display_name := v_clean_legal_name || ' ' || (v_existing_count + 1);
    END IF;
  ELSE
    v_final_display_name := v_clean_legal_name;
  END IF;

  -- Update user profile with forced legal name, verified status, and timestamp
  UPDATE public.profiles
  SET display_name = v_final_display_name,
      verified_legal_name = v_clean_legal_name,
      is_verified = true,
      verified_at = NOW()
  WHERE user_id = p_user_id;

  -- Record payment transaction in audit table
  INSERT INTO public.verification_payments (
    user_id,
    paystack_reference,
    amount,
    currency,
    status,
    verified_legal_name,
    customer_code,
    raw_payload
  ) VALUES (
    p_user_id,
    p_paystack_reference,
    1.00,
    'KES',
    'success',
    v_clean_legal_name,
    p_customer_code,
    p_raw_payload
  )
  ON CONFLICT (paystack_reference) DO NOTHING;

  RETURN jsonb_build_object(
    'success', true,
    'display_name', v_final_display_name,
    'is_verified', true,
    'verified_legal_name', v_clean_legal_name
  );
END;
$$;

-- =========================================================================
-- 7. RPC: update_user_identity
-- Enforces:
--  - 30-day cooldown lock check (rejects update if locked)
--  - Revokes is_verified = false if user edits display_name or handle
--  - Sets name_last_changed_at = NOW()
--  - Unique suffixing/handle validation
-- =========================================================================
CREATE OR REPLACE FUNCTION public.update_user_identity(
  p_user_id UUID,
  p_new_display_name TEXT,
  p_new_handle TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_current_display_name TEXT;
  v_current_handle TEXT;
  v_is_verified BOOLEAN;
  v_name_last_changed TIMESTAMPTZ;
  v_days_since_change INT;
  v_badge_revoked BOOLEAN := false;
  v_clean_name TEXT;
  v_clean_handle TEXT;
  v_existing_handle_user UUID;
BEGIN
  -- Fetch current profile
  SELECT display_name, username, is_verified, name_last_changed_at
  INTO v_current_display_name, v_current_handle, v_is_verified, v_name_last_changed
  FROM public.profiles
  WHERE user_id = p_user_id;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', false, 'error', 'Profile not found');
  END IF;

  v_clean_name := trim(COALESCE(p_new_display_name, ''));
  v_clean_handle := lower(trim(COALESCE(p_new_handle, '')));
  v_clean_handle := replace(v_clean_handle, '@', '');

  IF v_clean_name = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Display name cannot be empty');
  END IF;

  IF v_clean_handle = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Handle cannot be empty');
  END IF;

  -- 1. Check 30-day cooldown lock
  IF v_name_last_changed IS NOT NULL THEN
    v_days_since_change := EXTRACT(DAY FROM (NOW() - v_name_last_changed))::INT;
    IF v_days_since_change < 30 THEN
      RETURN jsonb_build_object(
        'success', false,
        'error', 'Name and handle edits are locked for ' || (30 - v_days_since_change) || ' more days',
        'remaining_days', (30 - v_days_since_change)
      );
    END IF;
  END IF;

  -- 2. Check handle uniqueness if handle changed
  IF v_clean_handle <> lower(COALESCE(v_current_handle, '')) THEN
    SELECT user_id INTO v_existing_handle_user
    FROM public.profiles
    WHERE lower(username) = v_clean_handle AND user_id <> p_user_id;

    IF v_existing_handle_user IS NOT NULL THEN
      RETURN jsonb_build_object('success', false, 'error', 'Handle is already taken by another creator');
    END IF;
  END IF;

  -- 3. Check if name or handle actually changed
  IF v_clean_name <> COALESCE(v_current_display_name, '') OR v_clean_handle <> lower(COALESCE(v_current_handle, '')) THEN
    -- If user was verified, revoke badge permanently
    IF COALESCE(v_is_verified, false) = true THEN
      v_badge_revoked := true;
    END IF;

    UPDATE public.profiles
    SET display_name = v_clean_name,
        username = v_clean_handle,
        is_verified = CASE WHEN v_badge_revoked THEN false ELSE is_verified END,
        name_last_changed_at = NOW()
    WHERE user_id = p_user_id;

    RETURN jsonb_build_object(
      'success', true,
      'display_name', v_clean_name,
      'handle', v_clean_handle,
      'is_verified', CASE WHEN v_badge_revoked THEN false ELSE v_is_verified END,
      'badge_revoked', v_badge_revoked,
      'locked_for_days', 30
    );
  ELSE
    RETURN jsonb_build_object(
      'success', true,
      'display_name', v_clean_name,
      'handle', v_clean_handle,
      'is_verified', v_is_verified,
      'badge_revoked', false,
      'locked_for_days', 0
    );
  END IF;
END;
$$;
