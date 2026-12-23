BEGIN;

-- Identity documents and legal identity fields must never be exposed through direct
-- PostgREST table reads. Owners retain only the status fields used by their UI;
-- administrators retrieve review material through the protected admin RPC.
REVOKE SELECT ON TABLE public.badge_identity_applications FROM anon, authenticated;
GRANT SELECT (
  id,user_id,status,payment_name_match,reviewer_notes,submitted_at,reviewed_at,updated_at
) ON TABLE public.badge_identity_applications TO authenticated;

-- Public profile badges expose only the marker and entitlement expiry, not admin notes,
-- purchase-order linkage or grantor identity.
REVOKE SELECT ON TABLE public.verification_badges FROM anon, authenticated;
GRANT SELECT (
  id,user_id,entitlement_type,expires_at
) ON TABLE public.verification_badges TO anon, authenticated;

-- Pricing is public; Paystack plan identifiers and editor metadata are not.
REVOKE SELECT ON TABLE public.badge_pricing_settings FROM anon, authenticated;
GRANT SELECT (
  id,permanent_price_kes,monthly_price_kes,monthly_enabled
) ON TABLE public.badge_pricing_settings TO anon, authenticated;

-- Handle-change requests are private to the owner and admin RPC.
REVOKE SELECT ON TABLE public.badge_handle_change_requests FROM anon, authenticated;
GRANT SELECT (
  id,user_id,current_handle,requested_handle,status,reviewer_notes,created_at
) ON TABLE public.badge_handle_change_requests TO authenticated;

-- Onboarding declarations and portfolio/reviewer internals remain private.
REVOKE SELECT ON TABLE public.creator_onboarding_reviews FROM anon, authenticated;
GRANT SELECT (
  id,user_id,status,starts_at,ends_at,original_content_declared,
  watermark_free_declared,ai_generated_content_declared,ai_content_details,
  reviewer_notes,submitted_at,completed_at,monetization_eligible_at,created_at
) ON TABLE public.creator_onboarding_reviews TO authenticated;

COMMIT;