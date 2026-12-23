UPDATE public.badge_pricing_settings
SET monthly_price_kes=200,
    monthly_enabled=true,
    paystack_plan_code=NULL,
    updated_by=NULL,
    updated_at=now()
WHERE id=true;

INSERT INTO public.badge_admin_audit(actor_user_id,action,entity_type,details)
VALUES(
  NULL,
  'monthly_price_configured',
  'badge_pricing_settings',
  jsonb_build_object(
    'monthly_price_kes',200,
    'monthly_enabled',true,
    'source','owner-confirmed configuration',
    'paystack_plan_code_reset',true
  )
);
