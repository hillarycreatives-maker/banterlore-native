BEGIN;
INSERT INTO public.creator_onboarding_reviews(user_id,purchase_order_id,status,starts_at,ends_at)
SELECT o.user_id,o.id,'not_started',o.paid_at,o.paid_at+interval '30 days'
FROM public.badge_purchase_orders o
WHERE o.plan='permanent' AND o.status IN ('paid_pending_identity','active')
  AND o.paid_at IS NOT NULL
  AND NOT EXISTS(SELECT 1 FROM public.creator_onboarding_reviews r WHERE r.purchase_order_id=o.id)
ON CONFLICT(purchase_order_id) DO NOTHING;

DROP FUNCTION IF EXISTS public.badge_apply_verified_payment(uuid,text,text,text,text,text);
COMMIT;