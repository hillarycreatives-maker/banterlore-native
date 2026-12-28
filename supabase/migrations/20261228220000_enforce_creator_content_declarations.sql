BEGIN;

CREATE TABLE IF NOT EXISTS public.creator_content_declarations (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  upload_id text NOT NULL UNIQUE,
  post_id uuid UNIQUE REFERENCES public.user_posts(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  profile_id uuid NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  content_origin text NOT NULL CHECK (content_origin IN ('original','ai_assisted','ai_generated')),
  ai_assisted boolean NOT NULL DEFAULT false,
  ai_generated boolean NOT NULL DEFAULT false,
  ai_details text,
  rights_basis text NOT NULL CHECK (rights_basis IN ('owned','licensed','permission','public_domain')),
  rights_details text,
  ownership_confirmed boolean NOT NULL CHECK (ownership_confirmed=true),
  watermark_free_confirmed boolean NOT NULL CHECK (watermark_free_confirmed=true),
  declaration_version text NOT NULL,
  declared_at timestamptz NOT NULL,
  attached_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK (ai_assisted=(content_origin='ai_assisted')),
  CHECK (ai_generated=(content_origin='ai_generated')),
  CHECK (
    (content_origin='original' AND COALESCE(trim(ai_details),'')='') OR
    (content_origin IN ('ai_assisted','ai_generated') AND length(trim(COALESCE(ai_details,'')))>=3)
  ),
  CHECK (
    (rights_basis='owned' AND COALESCE(trim(rights_details),'')='') OR
    (rights_basis<>'owned' AND length(trim(COALESCE(rights_details,'')))>=3)
  )
);

CREATE INDEX IF NOT EXISTS creator_content_declarations_user_idx
  ON public.creator_content_declarations(user_id,created_at DESC);
CREATE INDEX IF NOT EXISTS creator_content_declarations_post_idx
  ON public.creator_content_declarations(post_id);

ALTER TABLE public.creator_content_declarations ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS creator_content_declarations_owner_read ON public.creator_content_declarations;
CREATE POLICY creator_content_declarations_owner_read
  ON public.creator_content_declarations FOR SELECT TO authenticated
  USING (user_id=auth.uid() OR public.is_platform_admin());

REVOKE ALL ON public.creator_content_declarations FROM PUBLIC,anon,authenticated;
GRANT SELECT (
  id,upload_id,post_id,user_id,content_origin,ai_assisted,ai_generated,
  ai_details,rights_basis,rights_details,ownership_confirmed,
  watermark_free_confirmed,declaration_version,declared_at,attached_at,created_at
) ON public.creator_content_declarations TO authenticated;

CREATE OR REPLACE FUNCTION public.enforce_creator_post_declaration()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path=public,pg_temp
AS $$
DECLARE v_declaration_id uuid;
BEGIN
  IF NULLIF(trim(COALESCE(NEW.creator_upload_id,'')),'') IS NULL THEN
    RAISE EXCEPTION 'A creator content declaration is required before publishing' USING ERRCODE='42501';
  END IF;
  SELECT id INTO v_declaration_id
  FROM public.creator_content_declarations
  WHERE upload_id=NEW.creator_upload_id
    AND profile_id=NEW.user_id
    AND post_id IS NULL
  FOR UPDATE;
  IF v_declaration_id IS NULL THEN
    RAISE EXCEPTION 'Content declaration missing or does not belong to this creator upload' USING ERRCODE='42501';
  END IF;
  UPDATE public.creator_content_declarations
  SET post_id=NEW.id,attached_at=now()
  WHERE id=v_declaration_id;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_enforce_creator_post_declaration ON public.user_posts;
CREATE TRIGGER trg_enforce_creator_post_declaration
BEFORE INSERT ON public.user_posts
FOR EACH ROW EXECUTE FUNCTION public.enforce_creator_post_declaration();

COMMENT ON TABLE public.creator_content_declarations IS
  'Per-post creator declarations for original, AI-assisted or AI-generated content, rights ownership/licensing and watermark status. A matching declaration is required for every new user_posts insert.';

COMMIT;
