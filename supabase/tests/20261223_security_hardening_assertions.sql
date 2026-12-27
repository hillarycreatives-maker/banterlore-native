-- Read-only post-migration assertions. Run on staging after applying the repair migration.
DO $$
DECLARE v text;
BEGIN
  IF EXISTS (
    SELECT 1 FROM pg_policies
    WHERE schemaname='public'
      AND tablename IN ('profiles','comments','groups','reactions','reposts','follows')
      AND cmd='SELECT'
      AND (qual IS NULL OR trim(qual)='true')
  ) THEN
    RAISE EXCEPTION 'Unrestricted SELECT policy remains on a protected table';
  END IF;

  IF has_table_privilege('anon','public.post_views','SELECT')
     OR has_table_privilege('authenticated','public.post_views','SELECT')
     OR has_table_privilege('anon','public.post_views','INSERT')
     OR has_table_privilege('authenticated','public.post_views','INSERT') THEN
    RAISE EXCEPTION 'Direct post_views table access remains granted';
  END IF;

  IF EXISTS (
    SELECT 1 FROM information_schema.column_privileges
    WHERE table_schema='public' AND table_name='profiles'
      AND column_name IN ('phone_number','date_of_birth','device_hash','fcm_token')
      AND grantee IN ('anon','authenticated','PUBLIC')
      AND privilege_type='SELECT'
  ) THEN
    RAISE EXCEPTION 'Sensitive profile column SELECT grant remains';
  END IF;

  SELECT pg_get_functiondef('public.get_public_profile(uuid)'::regprocedure) INTO v;
  IF position('COALESCE(p.is_public, false)' in v)=0 THEN
    RAISE EXCEPTION 'get_public_profile privacy guard missing';
  END IF;

  SELECT pg_get_functiondef('public.get_dynamic_trending_bundle(uuid,uuid[])'::regprocedure) INTO v;
  IF position('v_uid := auth.uid()' in v)=0
     OR position('public.can_view_post(up.id::text)' in v)=0
     OR position('COALESCE(up.is_published, false)' in v)=0
     OR position('COALESCE(p.is_public, false)' in v)=0
     OR position('COALESCE(g.is_public, true)' in v)=0 THEN
    RAISE EXCEPTION 'Trending viewer/publication/visibility guard missing';
  END IF;

  IF has_function_privilege('anon','public.approve_group_join_request(uuid)','EXECUTE') THEN
    RAISE EXCEPTION 'anon can execute approval RPC';
  END IF;

  SELECT qual INTO v FROM pg_policies
  WHERE schemaname='public' AND tablename='group_join_requests'
    AND policyname='group_join_requests_update_admin_only';
  IF v IS NULL OR position('user_id' in v)>0 THEN
    RAISE EXCEPTION 'Requester is still included in group request UPDATE policy';
  END IF;

  SELECT pg_get_functiondef('public.can_view_post(text)'::regprocedure) INTO v;
  IF position('v_is_published' in v)=0 THEN
    RAISE EXCEPTION 'can_view_post does not enforce publication state';
  END IF;

  SELECT pg_get_functiondef('public.get_posts_view_counts(uuid[])'::regprocedure) INTO v;
  IF position('public.can_view_post' in v)=0
     OR position('public.can_view_song' in v)=0 THEN
    RAISE EXCEPTION 'Batch view count RPC does not filter inaccessible targets';
  END IF;
END $$;

-- Manual role-based tests with distinct owner/member/requester/admin accounts
-- are required; these catalog assertions do not substitute for RLS integration tests.
