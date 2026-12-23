-- Stable public user IDs: fill missing codes and generate codes for future inserts.
-- Existing nonblank codes are preserved. Apply before deploying the updated backend.
BEGIN;
LOCK TABLE public.users IN SHARE ROW EXCLUSIVE MODE;
DO $check$
BEGIN
  IF EXISTS (
    SELECT 1 FROM public.users missing JOIN public.users existing
      ON existing.user_code = 'USR-' || lpad(missing.user_id::text, greatest(6,length(missing.user_id::text)), '0')
     AND existing.user_id <> missing.user_id
    WHERE missing.user_code IS NULL OR btrim(missing.user_code) = ''
  ) THEN
    RAISE EXCEPTION 'Generated user code conflicts with an existing code; review before migrating';
  END IF;
END $check$;

CREATE OR REPLACE FUNCTION public.eggprompt_assign_user_code()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, public
AS $function$
BEGIN
  IF NEW.user_code IS NULL OR btrim(NEW.user_code) = '' THEN
    IF NEW.user_id IS NULL THEN
      RAISE EXCEPTION 'A generated user_id is required before assigning user_code';
    END IF;
    NEW.user_code := 'USR-' || lpad(NEW.user_id::text, greatest(6,length(NEW.user_id::text)), '0');
  END IF;
  RETURN NEW;
END $function$;

DROP TRIGGER IF EXISTS eggprompt_users_assign_code ON public.users;
CREATE TRIGGER eggprompt_users_assign_code
BEFORE INSERT OR UPDATE OF user_code ON public.users
FOR EACH ROW EXECUTE FUNCTION public.eggprompt_assign_user_code();

UPDATE public.users SET user_code = NULL WHERE user_code IS NULL OR btrim(user_code) = '';
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_code_generated ON public.users(user_code);
ALTER TABLE public.users ALTER COLUMN user_code SET NOT NULL;
COMMIT;
