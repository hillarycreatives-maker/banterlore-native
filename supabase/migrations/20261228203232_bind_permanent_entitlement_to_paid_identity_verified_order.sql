BEGIN;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_monetization_entitlement(p_user_id uuid)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_badge public.verification_badges%ROWTYPE;
  v_identity public.badge_identity_applications%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_start timestamptz;
BEGIN
  SELECT b.* INTO v_badge
  FROM public.verification_badges b
  JOIN public.badge_purchase_orders o ON o.id=b.purchase_order_id
  WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
    AND o.plan='permanent' AND o.status IN ('paid_pending_identity','active')
  ORDER BY b.granted_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders
  WHERE id=v_badge.purchase_order_id AND plan='permanent'
    AND status IN ('paid_pending_identity','active');
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_identity FROM public.badge_identity_applications a
  WHERE a.user_id=p_user_id AND a.requested_plan='permanent' AND a.status='approved'
    AND (a.payment_name_match IS TRUE OR a.payment_identity_verified_by_admin IS TRUE)
  ORDER BY a.reviewed_at DESC NULLS LAST LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  v_start:=GREATEST(
    COALESCE(v_badge.granted_at,now()),
    COALESCE(v_order.paid_at,v_badge.granted_at,now()),
    COALESCE(v_identity.reviewed_at,v_identity.submitted_at,now())
  );
  INSERT INTO public.creator_monetization_entitlements(user_id,pathway,starts_at,unlocks_at,status,source_badge_id,identity_application_id)
  VALUES(p_user_id,'permanent_verification',v_start,v_start+interval '30 days','waiting',v_badge.id,v_identity.id)
  ON CONFLICT(user_id) DO UPDATE SET
    pathway='permanent_verification',starts_at=EXCLUDED.starts_at,unlocks_at=EXCLUDED.unlocks_at,
    source_badge_id=EXCLUDED.source_badge_id,identity_application_id=EXCLUDED.identity_application_id,
    status=CASE WHEN public.creator_monetization_entitlements.status='revoked' THEN 'revoked'
                WHEN now()>=EXCLUDED.unlocks_at THEN 'unlocked' ELSE 'waiting' END,
    unlocked_at=CASE WHEN now()>=EXCLUDED.unlocks_at THEN EXCLUDED.unlocks_at ELSE NULL END,
    updated_at=now();
END;
$$;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_order()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.plan='permanent' AND NEW.status IN ('paid_pending_identity','active') THEN
    PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_order ON public.badge_purchase_orders;
CREATE TRIGGER bl_sync_permanent_entitlement_order
AFTER INSERT OR UPDATE OF status,paid_at ON public.badge_purchase_orders
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_order();

CREATE OR REPLACE FUNCTION public.creator_is_monetized(p_user_id uuid DEFAULT auth.uid())
RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_ent public.creator_monetization_entitlements%ROWTYPE;
BEGIN
  IF p_user_id IS NULL OR (
    COALESCE(auth.role(),'')<>'service_role'
    AND (auth.uid() IS NULL OR (p_user_id IS DISTINCT FROM auth.uid() AND NOT public.bl_is_finance_admin()))
  ) THEN
    RAISE EXCEPTION 'Not authorized to inspect this creator monetization status' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_ent FROM public.creator_monetization_entitlements e WHERE e.user_id=p_user_id;
  IF FOUND AND v_ent.status<>'revoked' AND now()>=v_ent.unlocks_at THEN
    IF v_ent.pathway='permanent_verification' THEN
      RETURN EXISTS(
        SELECT 1 FROM public.verification_badges b
        JOIN public.badge_purchase_orders o ON o.id=b.purchase_order_id
        JOIN public.badge_identity_applications a ON a.user_id=b.user_id
        WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
          AND o.plan='permanent' AND o.status='active'
          AND a.requested_plan='permanent' AND a.status='approved'
          AND (a.payment_name_match IS TRUE OR a.payment_identity_verified_by_admin IS TRUE)
      ) AND NOT EXISTS(
        SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned'
      );
    END IF;
  END IF;
  RETURN EXISTS(
    SELECT 1 FROM public.creator_monetization_applications m
    WHERE m.user_id=p_user_id AND m.pathway='standard_eligibility' AND m.status='approved'
  ) AND NOT EXISTS(
    SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned'
  );
END;
$$;
REVOKE ALL ON FUNCTION public.creator_is_monetized(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_is_monetized(uuid) TO authenticated,service_role;

DO $$
DECLARE r record;
BEGIN
  FOR r IN SELECT DISTINCT user_id FROM public.verification_badges WHERE entitlement_type='permanent'
  LOOP PERFORM public.bl_sync_permanent_monetization_entitlement(r.user_id); END LOOP;
END $$;

COMMIT;
