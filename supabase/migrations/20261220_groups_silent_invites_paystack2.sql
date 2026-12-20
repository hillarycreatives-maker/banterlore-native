-- ============================================================================
-- BanterLore: Direct Public Group History, Silent Device-Unique Invites,
-- Permanent Verified Hide Support, Handle Lock, Badge Revocation on Legal
-- Name Removal, and KSh 2 Paystack Identity Verification (+10 Coins)
-- ============================================================================

-- 1. Profile device_hash column (Play-policy-compliant SHA-256 hashed ANDROID_ID)
ALTER TABLE IF EXISTS public.profiles
  ADD COLUMN IF NOT EXISTS device_hash TEXT DEFAULT NULL;

CREATE INDEX IF NOT EXISTS idx_profiles_device_hash
  ON public.profiles(device_hash)
  WHERE device_hash IS NOT NULL;

-- 2. Unique device ledger (tracks every physical device once across reinstalls)
CREATE TABLE IF NOT EXISTS public.invite_device_ledger (
  device_hash TEXT PRIMARY KEY,
  inviter_id UUID REFERENCES public.profiles(user_id) ON DELETE SET NULL,
  linked_user_id UUID REFERENCES public.profiles(user_id) ON DELETE SET NULL,
  counted_as_valid BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_invite_device_ledger_inviter
  ON public.invite_device_ledger(inviter_id);

CREATE INDEX IF NOT EXISTS idx_invite_device_ledger_user
  ON public.invite_device_ledger(linked_user_id);

ALTER TABLE public.invite_device_ledger ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "invite_device_ledger_admin_read" ON public.invite_device_ledger;
CREATE POLICY "invite_device_ledger_admin_read"
  ON public.invite_device_ledger FOR SELECT
  TO authenticated
  USING (
    EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role = 'admin'
    )
  );

-- 3. Public group history visibility (non-members & search visitors can read past messages)
DO $$
BEGIN
  IF to_regclass('public.group_messages') IS NOT NULL
     AND to_regclass('public.groups') IS NOT NULL THEN
    ALTER TABLE public.group_messages ENABLE ROW LEVEL SECURITY;

    DROP POLICY IF EXISTS "group_messages_select_public_history" ON public.group_messages;
    CREATE POLICY "group_messages_select_public_history"
      ON public.group_messages FOR SELECT
      TO anon, authenticated
      USING (
        EXISTS (
          SELECT 1 FROM public.groups g
          WHERE g.id = group_messages.group_id
            AND (COALESCE(g.is_private, false) = false OR COALESCE(g.is_public, true) = true)
        )
        OR EXISTS (
          SELECT 1 FROM public.group_members gm
          WHERE gm.group_id = group_messages.group_id
            AND gm.user_id = auth.uid()
        )
      );
  END IF;
END $$;

-- 4. RPC: link_user_device_hash (called silently on sign-in to prevent returning-device self-referrals)
CREATE OR REPLACE FUNCTION public.link_user_device_hash(p_device_hash TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid UUID := auth.uid();
  v_hash TEXT := trim(COALESCE(p_device_hash, ''));
BEGIN
  IF v_uid IS NULL THEN
    RETURN jsonb_build_object('success', false, 'error', 'Authentication required');
  END IF;
  IF v_hash = '' OR length(v_hash) < 12 THEN
    RETURN jsonb_build_object('success', false, 'error', 'Invalid device hash');
  END IF;

  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET device_hash = v_hash
  WHERE user_id = v_uid AND (device_hash IS NULL OR device_hash = '');

  INSERT INTO public.invite_device_ledger (device_hash, linked_user_id, counted_as_valid)
  VALUES (v_hash, v_uid, FALSE)
  ON CONFLICT (device_hash) DO UPDATE
    SET linked_user_id = COALESCE(public.invite_device_ledger.linked_user_id, EXCLUDED.linked_user_id),
        updated_at = NOW();

  RETURN jsonb_build_object('success', true);
END;
$$;

REVOKE ALL ON FUNCTION public.link_user_device_hash(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.link_user_device_hash(TEXT) TO authenticated, service_role;

-- 5. RPC: record_device_invite_install (counts +1 silently BEFORE sign-up for unique new devices only)
CREATE OR REPLACE FUNCTION public.record_device_invite_install(
  p_inviter_id TEXT,
  p_device_hash TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_inviter_uuid UUID;
  v_hash TEXT := trim(COALESCE(p_device_hash, ''));
  v_inviter_verified BOOLEAN := FALSE;
  v_inviter_device_hash TEXT;
  v_existing_ledger RECORD;
  v_valid_count INT := 0;
  v_notif_id UUID;
  v_dedupe TEXT;
  v_msg TEXT;
BEGIN
  IF v_hash = '' OR length(v_hash) < 12 THEN
    RETURN jsonb_build_object('success', false, 'status', 'invalid_device');
  END IF;

  -- Safely parse inviter UUID
  BEGIN
    v_inviter_uuid := trim(COALESCE(p_inviter_id, ''))::UUID;
  EXCEPTION WHEN OTHERS THEN
    RETURN jsonb_build_object('success', false, 'status', 'invalid_inviter');
  END;

  SELECT is_verified, device_hash
  INTO v_inviter_verified, v_inviter_device_hash
  FROM public.profiles
  WHERE user_id = v_inviter_uuid
  LIMIT 1;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', false, 'status', 'invalid_inviter');
  END IF;

  -- Block self-referral using inviter's known device_hash
  IF v_inviter_device_hash IS NOT NULL AND v_inviter_device_hash = v_hash THEN
    RETURN jsonb_build_object('success', false, 'status', 'self_invite');
  END IF;

  -- Also check if this device already exists in ledger (returning device / already counted)
  SELECT * INTO v_existing_ledger
  FROM public.invite_device_ledger
  WHERE device_hash = v_hash;

  IF FOUND THEN
    RETURN jsonb_build_object('success', true, 'status', 'already_recorded');
  END IF;

  -- Also check existing invites table for device_token reuse
  IF EXISTS (SELECT 1 FROM public.invites WHERE device_token = v_hash AND status = 'valid') THEN
    INSERT INTO public.invite_device_ledger (device_hash, inviter_id, counted_as_valid)
    VALUES (v_hash, v_inviter_uuid, FALSE)
    ON CONFLICT (device_hash) DO NOTHING;
    RETURN jsonb_build_object('success', true, 'status', 'already_recorded');
  END IF;

  -- Verified users have completed the invite task; record device as seen without adding progress
  IF COALESCE(v_inviter_verified, false) = true
     OR EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id = v_inviter_uuid) THEN
    INSERT INTO public.invite_device_ledger (device_hash, inviter_id, counted_as_valid)
    VALUES (v_hash, v_inviter_uuid, FALSE)
    ON CONFLICT (device_hash) DO NOTHING;
    RETURN jsonb_build_object('success', true, 'status', 'inviter_already_verified');
  END IF;

  -- Cap valid invites at 10
  SELECT COUNT(*) INTO v_valid_count
  FROM public.invites
  WHERE inviter_id = v_inviter_uuid AND status = 'valid';

  IF v_valid_count >= 10 THEN
    INSERT INTO public.invite_device_ledger (device_hash, inviter_id, counted_as_valid)
    VALUES (v_hash, v_inviter_uuid, FALSE)
    ON CONFLICT (device_hash) DO NOTHING;
    RETURN jsonb_build_object('success', true, 'status', 'target_reached', 'valid_count', v_valid_count);
  END IF;

  -- Atomic insert into unique device ledger
  INSERT INTO public.invite_device_ledger (device_hash, inviter_id, counted_as_valid)
  VALUES (v_hash, v_inviter_uuid, TRUE)
  ON CONFLICT (device_hash) DO NOTHING;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', true, 'status', 'already_recorded');
  END IF;

  -- Record valid invite immediately (invitee_id stays NULL until/unless they create an account)
  INSERT INTO public.invites (inviter_id, invitee_id, device_token, status)
  VALUES (v_inviter_uuid, NULL, v_hash, 'valid')
  ON CONFLICT DO NOTHING;

  SELECT COUNT(*) INTO v_valid_count
  FROM public.invites
  WHERE inviter_id = v_inviter_uuid AND status = 'valid';

  -- Notify the link owner (silent on the new user's device)
  BEGIN
    v_dedupe := 'invite_install_' || v_inviter_uuid::text || '_' || left(v_hash, 16);
    IF v_valid_count >= 10 THEN
      v_msg := '10/10 reached! Someone new installed BanterLore using your invite link. Complete your KSh 2 identity check via Paystack to unlock your free verification badge + 10 BanterLore coins.';
    ELSE
      v_msg := '1 new person joined BanterLore using your invite link! Progress: ' || v_valid_count || '/10.';
    END IF;

    INSERT INTO public.notifications (
      title, message, original_message, action_url, target_type, target_user_ids,
      event_type, event_id, dedupe_key
    )
    VALUES (
      CASE WHEN v_valid_count >= 10 THEN '🎉 10/10 Invites Reached!' ELSE '🎁 New Invite Joined' END,
      v_msg,
      v_msg,
      '/menu?invite=open',
      'specific',
      ARRAY[v_inviter_uuid],
      'invite_progress',
      v_inviter_uuid::text,
      v_dedupe
    )
    ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
    RETURNING id INTO v_notif_id;

    IF v_notif_id IS NOT NULL THEN
      INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
      VALUES (v_inviter_uuid, v_notif_id, false, v_msg)
      ON CONFLICT (notification_id, user_id) DO NOTHING;
    END IF;
  EXCEPTION WHEN OTHERS THEN
    NULL;
  END;

  RETURN jsonb_build_object(
    'success', true,
    'status', 'recorded',
    'valid_count', LEAST(v_valid_count, 10)
  );
END;
$$;

REVOKE ALL ON FUNCTION public.record_device_invite_install(TEXT, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.record_device_invite_install(TEXT, TEXT) TO anon, authenticated, service_role;

-- 6. Update get_invite_status to reflect verification_badges too (so verified users stay hidden forever)
CREATE OR REPLACE FUNCTION public.get_invite_status(p_user_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_valid_count INT := 0;
  v_pending_count INT := 0;
  v_is_verified BOOLEAN := FALSE;
  v_has_badge BOOLEAN := FALSE;
  v_name_last_changed TIMESTAMPTZ;
  v_can_claim BOOLEAN := FALSE;
  v_cooldown_remaining_days INT := 0;
BEGIN
  IF NOT public.is_trusted_db_bypass() AND (auth.uid() IS NULL OR auth.uid() <> p_user_id) THEN
    RETURN jsonb_build_object('error', 'Unauthorized');
  END IF;

  SELECT COALESCE(is_verified, false), name_last_changed_at
  INTO v_is_verified, v_name_last_changed
  FROM public.profiles
  WHERE user_id = p_user_id;

  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    SELECT EXISTS(SELECT 1 FROM public.verification_badges WHERE user_id = p_user_id)
    INTO v_has_badge;
  END IF;

  v_is_verified := COALESCE(v_is_verified, false) OR COALESCE(v_has_badge, false);

  SELECT COUNT(*) INTO v_valid_count
  FROM public.invites
  WHERE inviter_id = p_user_id AND status = 'valid';

  SELECT COUNT(*) INTO v_pending_count
  FROM public.invites
  WHERE inviter_id = p_user_id AND status = 'pending_post';

  v_can_claim := (v_valid_count >= 10) AND NOT v_is_verified;

  IF v_name_last_changed IS NOT NULL THEN
    v_cooldown_remaining_days := GREATEST(0, 30 - EXTRACT(DAY FROM (NOW() - v_name_last_changed))::INT);
  END IF;

  RETURN jsonb_build_object(
    'valid_invites_count', LEAST(COALESCE(v_valid_count, 0), 10),
    'pending_invites_count', COALESCE(v_pending_count, 0),
    'target_invites', 10,
    'can_claim_badge', v_can_claim,
    'is_verified', v_is_verified,
    'cooldown_remaining_days', v_cooldown_remaining_days
  );
END;
$$;

-- 7. Update apply_verified_identity: require KSh 2 (2.00 KES), override display_name if unchanged,
--    upsert verification_badges, credit +10 BanterLore coins idempotently, and notify user.
DROP FUNCTION IF EXISTS public.apply_verified_identity(UUID, TEXT, TEXT, TEXT, JSONB);

CREATE OR REPLACE FUNCTION public.apply_verified_identity(
  p_user_id UUID,
  p_legal_name TEXT,
  p_paystack_reference TEXT,
  p_customer_code TEXT DEFAULT NULL,
  p_raw_payload JSONB DEFAULT NULL,
  p_amount NUMERIC DEFAULT 2.00,
  p_currency TEXT DEFAULT 'KES'
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_clean_legal_name TEXT;
  v_current_display_name TEXT;
  v_current_handle TEXT;
  v_final_display_name TEXT;
  v_currency TEXT := upper(trim(COALESCE(p_currency, 'KES')));
  v_amount NUMERIC := COALESCE(p_amount, 0);
  v_already_logged BOOLEAN := FALSE;
  v_coins_awarded NUMERIC := 0;
  v_new_balance NUMERIC := NULL;
  v_notif_id UUID;
BEGIN
  IF NOT public.is_trusted_db_bypass() THEN
    RETURN jsonb_build_object('success', false, 'error', 'Verification must be processed by payment webhook');
  END IF;

  v_clean_legal_name := trim(COALESCE(p_legal_name, ''));
  IF v_clean_legal_name = '' THEN
    RETURN jsonb_build_object('success', false, 'error', 'Legal name is empty');
  END IF;

  IF v_currency = 'KES' AND v_amount < 2.00 THEN
    RETURN jsonb_build_object('success', false, 'error', 'Minimum KSh 2 payment required for identity verification');
  END IF;

  SELECT display_name, username
  INTO v_current_display_name, v_current_handle
  FROM public.profiles
  WHERE user_id = p_user_id;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('success', false, 'error', 'Profile not found');
  END IF;

  -- Override display_name with verified legal name if not already matching
  IF lower(trim(COALESCE(v_current_display_name, ''))) = lower(v_clean_legal_name) THEN
    v_final_display_name := v_current_display_name;
  ELSE
    v_final_display_name := v_clean_legal_name;
  END IF;

  -- Check if payment reference was already processed (idempotency)
  SELECT EXISTS(
    SELECT 1 FROM public.verification_payments WHERE paystack_reference = p_paystack_reference
  ) INTO v_already_logged;

  PERFORM set_config('app.bypass_profile_guard', 'on', true);

  UPDATE public.profiles
  SET display_name = v_final_display_name,
      verified_legal_name = v_clean_legal_name,
      is_verified = true,
      verified_at = COALESCE(verified_at, NOW())
  WHERE user_id = p_user_id;

  IF to_regclass('public.verification_badges') IS NOT NULL THEN
    IF EXISTS (SELECT 1 FROM public.verification_badges WHERE user_id = p_user_id) THEN
      UPDATE public.verification_badges
      SET meets_criteria = true,
          notes = 'Identity verified via Paystack KSh 2 (10/10 invites)'
      WHERE user_id = p_user_id;
    ELSE
      INSERT INTO public.verification_badges (user_id, badge_type, granted_by, granted_at, meets_criteria, notes)
      VALUES (p_user_id, 'verified', p_user_id, NOW(), true, 'Identity verified via Paystack KSh 2 (10/10 invites)');
    END IF;
  END IF;

  INSERT INTO public.verification_payments (
    user_id, paystack_reference, amount, currency, status, verified_legal_name, customer_code, raw_payload
  ) VALUES (
    p_user_id, p_paystack_reference, v_amount, v_currency, 'success', v_clean_legal_name, p_customer_code, p_raw_payload
  )
  ON CONFLICT (paystack_reference) DO NOTHING;

  -- Credit +10 BanterLore coins ONCE for this reference
  IF NOT v_already_logged AND to_regclass('public.wallets') IS NOT NULL THEN
    INSERT INTO public.wallets (user_id, balance)
    VALUES (p_user_id, 10.00)
    ON CONFLICT (user_id)
    DO UPDATE SET balance = round((COALESCE(public.wallets.balance, 0) + 10.00)::numeric, 2)
    RETURNING balance INTO v_new_balance;

    v_coins_awarded := 10.00;

    IF to_regclass('public.coin_transactions') IS NOT NULL THEN
      INSERT INTO public.coin_transactions (
        user_id, amount, transaction_type, paystack_reference, description, status
      ) VALUES (
        p_user_id, 10.00, 'invite_reward', p_paystack_reference || '_coins',
        '10/10 Invite reward · Free badge + 10 BanterLore coins', 'completed'
      )
      ON CONFLICT DO NOTHING;
    END IF;

    BEGIN
      INSERT INTO public.notifications (
        title, message, original_message, action_url, target_type, target_user_ids,
        event_type, event_id, dedupe_key
      )
      VALUES (
        'Congratulations! You Are Verified',
        'Your identity was confirmed via Paystack. Your verification badge is active and 10 BanterLore coins have been added to your wallet.',
        'Your identity was confirmed via Paystack. Your verification badge is active and 10 BanterLore coins have been added to your wallet.',
        '/profile',
        'specific',
        ARRAY[p_user_id],
        'verification_granted',
        p_user_id::text,
        'verified_badge_' || p_paystack_reference
      )
      ON CONFLICT (dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
      RETURNING id INTO v_notif_id;

      IF v_notif_id IS NOT NULL THEN
        INSERT INTO public.user_notifications (user_id, notification_id, is_read, personalized_message)
        VALUES (p_user_id, v_notif_id, false, 'Your verification badge is active and 10 BanterLore coins have been added to your wallet.')
        ON CONFLICT (notification_id, user_id) DO NOTHING;
      END IF;
    EXCEPTION WHEN OTHERS THEN
      NULL;
    END;
  END IF;

  RETURN jsonb_build_object(
    'success', true,
    'display_name', v_final_display_name,
    'verified_legal_name', v_clean_legal_name,
    'is_verified', true,
    'coins_awarded', v_coins_awarded,
    'balance', v_new_balance
  );
END;
$$;

REVOKE ALL ON FUNCTION public.apply_verified_identity(UUID, TEXT, TEXT, TEXT, JSONB, NUMERIC, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.apply_verified_identity(UUID, TEXT, TEXT, TEXT, JSONB, NUMERIC, TEXT) TO service_role;

-- 8. Update enforce_profile_update_rules trigger:
--    * Lock @username handle once verified.
--    * Allow verified users to change display_name freely, BUT if they change/remove
--      their verified legal name away from verified_legal_name, automatically revoke
--      is_verified = false and remove their verification_badges row.
CREATE OR REPLACE FUNCTION public.enforce_profile_update_rules()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_old jsonb := to_jsonb(OLD);
  v_new jsonb := to_jsonb(NEW);
BEGIN
  IF public.is_trusted_db_bypass()
     OR current_setting('app.bypass_profile_guard', true) = 'on' THEN
    RETURN NEW;
  END IF;

  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'Authentication required' USING ERRCODE = '42501';
  END IF;

  IF public.is_platform_admin() THEN
    RETURN NEW;
  END IF;

  -- Prevent tampering with protected identity or verification columns directly
  IF (v_new->>'id') IS DISTINCT FROM (v_old->>'id')
     OR (v_new->>'user_id') IS DISTINCT FROM (v_old->>'user_id')
     OR (v_new->>'created_at') IS DISTINCT FROM (v_old->>'created_at')
     OR (v_new->>'is_verified') IS DISTINCT FROM (v_old->>'is_verified')
     OR (v_new->>'verified_legal_name') IS DISTINCT FROM (v_old->>'verified_legal_name')
     OR (v_new->>'verified_at') IS DISTINCT FROM (v_old->>'verified_at')
     OR (v_new->>'name_last_changed_at') IS DISTINCT FROM (v_old->>'name_last_changed_at')
     OR (v_new->>'device_token') IS DISTINCT FROM (v_old->>'device_token')
     OR (v_new->>'device_hash') IS DISTINCT FROM (v_old->>'device_hash') THEN
    RAISE EXCEPTION 'Protected profile identity or verification fields cannot be modified directly' USING ERRCODE = '42501';
  END IF;

  -- Lock @handle (username) once account is verified
  IF COALESCE(OLD.is_verified, false) = true
     AND lower(trim(COALESCE(NEW.username, ''))) IS DISTINCT FROM lower(trim(COALESCE(OLD.username, ''))) THEN
    RAISE EXCEPTION 'Verified accounts cannot change their @handle.' USING ERRCODE = '42501';
  END IF;

  -- Allow changing display_name freely, but revoke verification badge if legal name is removed/changed
  IF COALESCE(OLD.is_verified, false) = true
     AND OLD.verified_legal_name IS NOT NULL
     AND trim(OLD.verified_legal_name) <> ''
     AND lower(trim(COALESCE(NEW.display_name, ''))) IS DISTINCT FROM lower(trim(OLD.verified_legal_name)) THEN
    NEW.is_verified := false;
    NEW.verified_at := NULL;
    IF to_regclass('public.verification_badges') IS NOT NULL THEN
      DELETE FROM public.verification_badges WHERE user_id = OLD.user_id;
    END IF;
  END IF;

  RETURN NEW;
END;
$$;
