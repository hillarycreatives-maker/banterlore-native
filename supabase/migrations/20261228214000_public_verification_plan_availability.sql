BEGIN;

CREATE OR REPLACE FUNCTION public.badge_get_public_plan_settings()
RETURNS jsonb
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
  SELECT jsonb_build_object(
    'permanent_price_kes',s.permanent_price_kes,
    'permanent_enabled',s.permanent_enabled,
    'permanent_inventory_limit',s.permanent_inventory_limit,
    'permanent_remaining',GREATEST(0,s.permanent_inventory_limit-COALESCE(i.sold,0)-COALESCE(i.reserved,0)),
    'monthly_price_kes',s.monthly_price_kes,
    'monthly_enabled',s.monthly_enabled
  )
  FROM public.badge_pricing_settings s
  CROSS JOIN LATERAL (
    SELECT
      count(*) FILTER (WHERE o.status IN ('paid_pending_identity','active'))::integer AS sold,
      count(*) FILTER (WHERE o.status IN ('pending','initialized') AND o.reserved_until>now())::integer AS reserved
    FROM public.badge_purchase_orders o WHERE o.plan='permanent'
  ) i
  WHERE s.id=true;
$$;
REVOKE ALL ON FUNCTION public.badge_get_public_plan_settings() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.badge_get_public_plan_settings() TO anon,authenticated;

CREATE OR REPLACE FUNCTION public.enforce_badge_order_identity_precondition()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE
  v_app public.badge_identity_applications%ROWTYPE;
  v_username text;
BEGIN
  SELECT * INTO v_app FROM public.badge_identity_applications
  WHERE user_id=NEW.user_id AND status='approved' AND requested_plan=NEW.plan
  ORDER BY reviewed_at DESC NULLS LAST,submitted_at DESC LIMIT 1;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Identity documents must be approved for the selected plan before payment';
  END IF;
  SELECT username INTO v_username FROM public.profiles WHERE user_id=NEW.user_id;
  IF lower(COALESCE(v_username,'')) IS DISTINCT FROM public.badge_normalize_legal_username(v_app.legal_name) THEN
    RAISE EXCEPTION 'Username must still match the approved legal identity before payment';
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_badge_order_identity_precondition ON public.badge_purchase_orders;
CREATE TRIGGER trg_badge_order_identity_precondition
BEFORE INSERT ON public.badge_purchase_orders
FOR EACH ROW EXECUTE FUNCTION public.enforce_badge_order_identity_precondition();

CREATE OR REPLACE FUNCTION public.prevent_duplicate_approved_badge_identity()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.user_id=NEW.user_id AND a.status='approved'
  ) THEN
    RAISE EXCEPTION 'Your identity has already been approved for a verification plan';
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_prevent_duplicate_approved_badge_identity ON public.badge_identity_applications;
CREATE TRIGGER trg_prevent_duplicate_approved_badge_identity
BEFORE INSERT ON public.badge_identity_applications
FOR EACH ROW EXECUTE FUNCTION public.prevent_duplicate_approved_badge_identity();

COMMIT;
