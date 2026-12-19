-- ============================================================================
-- BanterLore Settings, Dashboard & Admin Center Support Fixes
-- Date: 2026-12-18
-- Safe & idempotent: uses role::text casts (never assumes app_role enum values)
-- and checks table existence before applying policies/columns.
-- ============================================================================

-- 1. Ensure Settings privacy/activity columns exist on public.profiles
DO $$
BEGIN
  IF to_regclass('public.profiles') IS NOT NULL THEN
    ALTER TABLE public.profiles
      ADD COLUMN IF NOT EXISTS show_reposts boolean NOT NULL DEFAULT true,
      ADD COLUMN IF NOT EXISTS show_favorites boolean NOT NULL DEFAULT true,
      ADD COLUMN IF NOT EXISTS show_liked boolean NOT NULL DEFAULT true,
      ADD COLUMN IF NOT EXISTS show_tagged boolean NOT NULL DEFAULT true,
      ADD COLUMN IF NOT EXISTS show_subscribers_list boolean NOT NULL DEFAULT false,
      ADD COLUMN IF NOT EXISTS subscription_price_ksh numeric DEFAULT 50,
      ADD COLUMN IF NOT EXISTS subscribers_free_all_content boolean NOT NULL DEFAULT false;

    -- Re-grant column-level SELECT on the non-PII discovery columns if locked down
    GRANT SELECT (
      show_reposts, show_favorites, show_liked, show_tagged,
      show_subscribers_list, subscription_price_ksh, subscribers_free_all_content
    ) ON TABLE public.profiles TO anon, authenticated;
  END IF;
END $$;

-- 2. Ensure admin RLS write policies exist for Admin Center direct fallbacks
--    (burned_users, burn_appeals, user_roles, ai_knowledge, ai_custom_rules, xenon_flags)
--    Uses role::text IN ('admin','super_admin') to avoid app_role enum errors.
DO $$
DECLARE
  v_admin_expr text := 'auth.uid() IS NOT NULL AND EXISTS (SELECT 1 FROM public.user_roles ur WHERE ur.user_id = auth.uid() AND ur.role::text IN (''admin'', ''super_admin''))';
BEGIN
  IF to_regclass('public.burned_users') IS NOT NULL THEN
    ALTER TABLE public.burned_users ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_burned_users" ON public.burned_users';
    EXECUTE format(
      'CREATE POLICY "admin_manage_burned_users" ON public.burned_users FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
  END IF;

  IF to_regclass('public.burn_appeals') IS NOT NULL THEN
    ALTER TABLE public.burn_appeals ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_burn_appeals" ON public.burn_appeals';
    EXECUTE format(
      'CREATE POLICY "admin_manage_burn_appeals" ON public.burn_appeals FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
  END IF;

  IF to_regclass('public.user_roles') IS NOT NULL THEN
    ALTER TABLE public.user_roles ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_user_roles" ON public.user_roles';
    EXECUTE format(
      'CREATE POLICY "admin_manage_user_roles" ON public.user_roles FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
  END IF;

  IF to_regclass('public.ai_knowledge') IS NOT NULL THEN
    ALTER TABLE public.ai_knowledge ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_ai_knowledge" ON public.ai_knowledge';
    EXECUTE format(
      'CREATE POLICY "admin_manage_ai_knowledge" ON public.ai_knowledge FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
  END IF;

  IF to_regclass('public.ai_custom_rules') IS NOT NULL THEN
    ALTER TABLE public.ai_custom_rules ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_ai_custom_rules" ON public.ai_custom_rules';
    EXECUTE format(
      'CREATE POLICY "admin_manage_ai_custom_rules" ON public.ai_custom_rules FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
  END IF;

  IF to_regclass('public.xenon_flags') IS NOT NULL THEN
    ALTER TABLE public.xenon_flags ENABLE ROW LEVEL SECURITY;
    EXECUTE 'DROP POLICY IF EXISTS "admin_manage_xenon_flags" ON public.xenon_flags';
    EXECUTE format(
      'CREATE POLICY "admin_manage_xenon_flags" ON public.xenon_flags FOR ALL TO authenticated USING (%s) WITH CHECK (%s)',
      v_admin_expr, v_admin_expr
    );
    -- Ensure both post_user_id and user_id columns exist so scanners & Admin UI stay compatible
    ALTER TABLE public.xenon_flags
      ADD COLUMN IF NOT EXISTS post_user_id uuid,
      ADD COLUMN IF NOT EXISTS user_id uuid,
      ADD COLUMN IF NOT EXISTS severity text,
      ADD COLUMN IF NOT EXISTS categories text[],
      ADD COLUMN IF NOT EXISTS scanned_caption text;
  END IF;
END $$;

-- 3. Reload PostgREST schema cache so the app sees new columns/policies immediately
NOTIFY pgrst, 'reload schema';
