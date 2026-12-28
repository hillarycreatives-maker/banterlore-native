BEGIN;

ALTER TABLE public.creator_content_declarations
  DROP CONSTRAINT IF EXISTS creator_content_declarations_watermark_free_confirmed_check;

DROP TRIGGER IF EXISTS trg_enforce_creator_post_declaration ON public.user_posts;
CREATE TRIGGER trg_enforce_creator_post_declaration
AFTER INSERT ON public.user_posts
FOR EACH ROW EXECUTE FUNCTION public.enforce_creator_post_declaration();

COMMIT;
