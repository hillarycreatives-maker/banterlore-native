-- =========================================================================
-- BANTERLORE: INVITE DEVICE ELIGIBILITY CHECK + COIN GATEWAY SITE SETTING
-- =========================================================================

-- 1. Seed coin_purchase_explanation_text in site_settings if missing
INSERT INTO public.site_settings (key, value, updated_at)
VALUES (
  'coin_purchase_explanation_text',
  'To top up your BanterLore Coin balance, open your phone''s web browser and visit banterlore.app. Purchases are processed on the web and your balance updates here automatically.',
  NOW()
)
ON CONFLICT (key) DO NOTHING;

-- 2. Device eligibility pre-check RPC so new devices arriving via /join?ref=...
--    or Play Install Referrer know whether to show the Congratulations prompt.
CREATE OR REPLACE FUNCTION public.check_invite_device_eligibility(
  p_inviter_id UUID,
  p_device_token TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
DECLARE
  v_inviter_name TEXT;
  v_inviter_username TEXT;
  v_inviter_avatar TEXT;
  v_inviter_device TEXT;
  v_used_device BOOLEAN := FALSE;
BEGIN
  IF p_inviter_id IS NULL THEN
    RETURN jsonb_build_object('eligible', false, 'reason', 'Missing inviter');
  END IF;

  SELECT
    COALESCE(NULLIF(trim(display_name), ''), username, 'A BanterLore creator'),
    username,
    avatar_url,
    device_token
  INTO v_inviter_name, v_inviter_username, v_inviter_avatar, v_inviter_device
  FROM public.profiles
  WHERE user_id = p_inviter_id
  LIMIT 1;

  IF p_device_token IS NOT NULL AND trim(p_device_token) <> '' THEN
    IF v_inviter_device IS NOT NULL AND v_inviter_device = p_device_token THEN
      RETURN jsonb_build_object(
        'eligible', false,
        'reason', 'Same physical device as inviter',
        'inviter_name', COALESCE(v_inviter_name, 'A BanterLore creator'),
        'inviter_username', v_inviter_username,
        'inviter_avatar', v_inviter_avatar
      );
    END IF;

    SELECT EXISTS (
      SELECT 1 FROM public.invites
      WHERE device_token = p_device_token
        AND status IN ('valid', 'pending_post', 'claimed')
    ) INTO v_used_device;

    IF v_used_device THEN
      RETURN jsonb_build_object(
        'eligible', false,
        'reason', 'Device already used for an invite',
        'inviter_name', COALESCE(v_inviter_name, 'A BanterLore creator'),
        'inviter_username', v_inviter_username,
        'inviter_avatar', v_inviter_avatar
      );
    END IF;
  END IF;

  RETURN jsonb_build_object(
    'eligible', true,
    'inviter_name', COALESCE(v_inviter_name, 'A BanterLore creator'),
    'inviter_username', v_inviter_username,
    'inviter_avatar', v_inviter_avatar
  );
END;
$$;

GRANT EXECUTE ON FUNCTION public.check_invite_device_eligibility TO anon, authenticated, service_role;
