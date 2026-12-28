BEGIN;

CREATE OR REPLACE FUNCTION public.enforce_badge_identity_plan_availability()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_settings public.badge_pricing_settings%ROWTYPE;v_count integer;
BEGIN
  IF NEW.status NOT IN ('pending','under_review','approved') THEN RETURN NEW; END IF;
  SELECT * INTO v_settings FROM public.badge_pricing_settings WHERE id=true;
  IF NEW.requested_plan='permanent' THEN
    IF NOT COALESCE(v_settings.permanent_enabled,false) THEN
      RAISE EXCEPTION 'Permanent verification is currently unavailable';
    END IF;
    SELECT count(*) INTO v_count FROM public.badge_purchase_orders
    WHERE plan='permanent' AND (
      status IN ('paid_pending_identity','active') OR
      (status IN ('pending','initialized') AND reserved_until>now())
    );
    IF v_count>=COALESCE(v_settings.permanent_inventory_limit,1000) THEN
      RAISE EXCEPTION 'Permanent verification inventory is sold out or fully reserved';
    END IF;
  ELSIF NEW.requested_plan='monthly' THEN
    IF NOT COALESCE(v_settings.monthly_enabled,false) OR v_settings.monthly_price_kes IS NULL THEN
      RAISE EXCEPTION 'Monthly verification is currently unavailable';
    END IF;
  ELSE
    RAISE EXCEPTION 'Choose a valid verification plan';
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_badge_identity_plan_availability ON public.badge_identity_applications;
CREATE TRIGGER trg_badge_identity_plan_availability
BEFORE INSERT OR UPDATE OF requested_plan,status ON public.badge_identity_applications
FOR EACH ROW EXECUTE FUNCTION public.enforce_badge_identity_plan_availability();

CREATE OR REPLACE FUNCTION public.prevent_disabling_badge_plan_with_open_identity_applications()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF OLD.permanent_enabled AND NOT NEW.permanent_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='permanent' AND a.status IN ('pending','under_review','approved')
      AND NOT EXISTS(
        SELECT 1 FROM public.badge_purchase_orders o
        WHERE o.user_id=a.user_id AND o.plan='permanent'
          AND o.status IN ('paid_pending_identity','active')
      )
  ) THEN
    RAISE EXCEPTION 'Resolve pending or approved permanent identity applications before disabling the plan';
  END IF;
  IF OLD.monthly_enabled AND NOT NEW.monthly_enabled AND EXISTS(
    SELECT 1 FROM public.badge_identity_applications a
    WHERE a.requested_plan='monthly' AND a.status IN ('pending','under_review','approved')
      AND NOT EXISTS(
        SELECT 1 FROM public.badge_purchase_orders o
        WHERE o.user_id=a.user_id AND o.plan='monthly'
          AND o.status IN ('paid_pending_identity','active')
      )
  ) THEN
    RAISE EXCEPTION 'Resolve pending or approved monthly identity applications before disabling the plan';
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_prevent_disabling_badge_plan_with_open_applications ON public.badge_pricing_settings;
CREATE TRIGGER trg_prevent_disabling_badge_plan_with_open_applications
BEFORE UPDATE OF permanent_enabled,monthly_enabled ON public.badge_pricing_settings
FOR EACH ROW EXECUTE FUNCTION public.prevent_disabling_badge_plan_with_open_identity_applications();

CREATE OR REPLACE FUNCTION public.prevent_duplicate_pending_monthly_badge_order()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
BEGIN
  IF NEW.plan='monthly' AND EXISTS(
    SELECT 1 FROM public.badge_purchase_orders o
    WHERE o.user_id=NEW.user_id AND o.plan='monthly'
      AND o.status IN ('pending','initialized') AND o.reserved_until>now()
  ) THEN
    RAISE EXCEPTION 'A monthly badge checkout is already in progress';
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS trg_prevent_duplicate_pending_monthly_badge_order ON public.badge_purchase_orders;
CREATE TRIGGER trg_prevent_duplicate_pending_monthly_badge_order
BEFORE INSERT ON public.badge_purchase_orders
FOR EACH ROW EXECUTE FUNCTION public.prevent_duplicate_pending_monthly_badge_order();

COMMIT;
