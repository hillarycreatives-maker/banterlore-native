-- Creator declarations and publishing preferences for authenticated upload submissions.
ALTER TABLE public.user_posts
  ADD COLUMN IF NOT EXISTS originality_category text,
  ADD COLUMN IF NOT EXISTS ai_involvement boolean,
  ADD COLUMN IF NOT EXISTS ownership_license_confirmed boolean,
  ADD COLUMN IF NOT EXISTS declaration_version text,
  ADD COLUMN IF NOT EXISTS declared_at timestamptz,
  ADD COLUMN IF NOT EXISTS visibility text NOT NULL DEFAULT 'public',
  ADD COLUMN IF NOT EXISTS accessibility_text text;

ALTER TABLE public.user_posts
  ADD CONSTRAINT user_posts_originality_category_check
    CHECK (originality_category IS NULL OR originality_category IN ('original', 'ai_assisted', 'ai_generated')),
  ADD CONSTRAINT user_posts_visibility_check
    CHECK (visibility IN ('public', 'followers', 'private'));

-- Visibility and moderation are enforced for every client, not just hidden in the editor.
DROP POLICY IF EXISTS "Public can view open posts and subscribers can view subscriber posts" ON public.user_posts;
CREATE POLICY "Creators and eligible viewers can read posts"
ON public.user_posts
FOR SELECT
USING (
  user_id = auth.uid()
  OR public.has_role(auth.uid(), 'admin'::app_role)
  OR (
    COALESCE(is_published, false) = true
    AND COALESCE(moderation_status, 'approved') = 'approved'
    AND (
      visibility = 'public'
      OR (
        visibility = 'followers'
        AND EXISTS (
          SELECT 1 FROM public.follows f
          WHERE f.follower_id = auth.uid()
            AND f.following_id = user_posts.user_id
        )
      )
    )
    AND (
      COALESCE(free_for_subscribers, false) = false
      OR EXISTS (
        SELECT 1 FROM public.subscriptions s
        WHERE s.subscriber_id = auth.uid()
          AND s.subscribed_to_id = user_posts.user_id
      )
    )
  )
);
