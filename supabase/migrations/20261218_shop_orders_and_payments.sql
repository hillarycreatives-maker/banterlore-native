-- ============================================================================
-- BanterLore Shop Orders & Atomic Paystack Coin Verification
-- Safe & idempotent: uses role::text casts (no app_role enum errors)
-- ============================================================================

-- 1. Create public.shop_orders table to persist paid Shop Cart & Product orders
CREATE TABLE IF NOT EXISTS public.shop_orders (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL,
  paystack_reference text UNIQUE NOT NULL,
  amount_ksh numeric NOT NULL,
  currency text NOT NULL DEFAULT 'KES',
  status text NOT NULL DEFAULT 'paid',
  items jsonb NOT NULL DEFAULT '[]'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_shop_orders_user_id_created_at
  ON public.shop_orders (user_id, created_at DESC);

ALTER TABLE public.shop_orders ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "shop_orders_select_own_or_admin" ON public.shop_orders;
CREATE POLICY "shop_orders_select_own_or_admin"
  ON public.shop_orders
  FOR SELECT
  TO authenticated
  USING (
    user_id = auth.uid()
    OR EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role::text IN ('admin', 'super_admin')
    )
  );

DROP POLICY IF EXISTS "shop_orders_insert_own" ON public.shop_orders;
CREATE POLICY "shop_orders_insert_own"
  ON public.shop_orders
  FOR INSERT
  TO authenticated
  WITH CHECK (user_id = auth.uid());

DROP POLICY IF EXISTS "shop_orders_admin_manage" ON public.shop_orders;
CREATE POLICY "shop_orders_admin_manage"
  ON public.shop_orders
  FOR UPDATE
  TO authenticated
  USING (
    EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role::text IN ('admin', 'super_admin')
    )
  )
  WITH CHECK (
    EXISTS (
      SELECT 1 FROM public.user_roles ur
      WHERE ur.user_id = auth.uid() AND ur.role::text IN ('admin', 'super_admin')
    )
  );

-- 2. Prevent duplicate Paystack coin credits at the database level
DO $$
BEGIN
  IF to_regclass('public.coin_transactions') IS NOT NULL THEN
    ALTER TABLE public.coin_transactions
      ADD COLUMN IF NOT EXISTS paystack_reference text;

    CREATE UNIQUE INDEX IF NOT EXISTS idx_coin_transactions_unique_paystack_ref
      ON public.coin_transactions (paystack_reference)
      WHERE paystack_reference IS NOT NULL AND trim(paystack_reference) <> '';
  END IF;
END $$;

-- 3. Atomic, idempotent server-side coin crediting RPC (service_role only)
CREATE OR REPLACE FUNCTION public.credit_verified_coins(
  p_user_id uuid,
  p_coins numeric,
  p_amount_ksh numeric,
  p_paystack_reference text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_ref text := NULLIF(trim(COALESCE(p_paystack_reference, '')), '');
  v_existing_id uuid;
  v_new_balance numeric := 0;
BEGIN
  IF COALESCE(current_setting('request.jwt.claim.role', true), '') <> 'service_role'
     AND current_user NOT IN ('postgres', 'supabase_admin') THEN
    RAISE EXCEPTION 'Server-side verification required' USING ERRCODE = '42501';
  END IF;

  IF p_user_id IS NULL OR v_ref IS NULL OR p_coins IS NULL OR p_coins <= 0 THEN
    RAISE EXCEPTION 'Invalid coin credit parameters' USING ERRCODE = '22023';
  END IF;

  -- Idempotency check: never double-credit the same Paystack reference
  SELECT id INTO v_existing_id
  FROM public.coin_transactions
  WHERE paystack_reference = v_ref
  LIMIT 1;

  IF v_existing_id IS NOT NULL THEN
    SELECT COALESCE(balance, 0) INTO v_new_balance
    FROM public.wallets
    WHERE user_id = p_user_id
    LIMIT 1;

    RETURN jsonb_build_object(
      'success', true,
      'deduplicated', true,
      'coins', p_coins,
      'balance', COALESCE(v_new_balance, 0)
    );
  END IF;

  INSERT INTO public.wallets (user_id, balance)
  VALUES (p_user_id, round(p_coins::numeric, 2))
  ON CONFLICT (user_id)
  DO UPDATE SET balance = round((COALESCE(public.wallets.balance, 0) + p_coins)::numeric, 2)
  RETURNING balance INTO v_new_balance;

  INSERT INTO public.coin_transactions (
    user_id,
    amount,
    transaction_type,
    paystack_reference,
    description,
    status
  ) VALUES (
    p_user_id,
    round(p_coins::numeric, 2),
    'coin_purchase',
    v_ref,
    'Coin top-up · KES ' || COALESCE(p_amount_ksh, 0)::text,
    'completed'
  );

  RETURN jsonb_build_object(
    'success', true,
    'deduplicated', false,
    'coins', round(p_coins::numeric, 2),
    'balance', COALESCE(v_new_balance, 0)
  );
END;
$$;

REVOKE ALL ON FUNCTION public.credit_verified_coins(uuid, numeric, numeric, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.credit_verified_coins(uuid, numeric, numeric, text) TO service_role;

NOTIFY pgrst, 'reload schema';
