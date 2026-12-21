-- EggPrompt: update the existing audit function. Existing rows remain unchanged.
BEGIN;
SET LOCAL lock_timeout='5s';
DO $$ BEGIN
 IF (SELECT count(*) FROM pg_trigger WHERE tgname='audit_changes' AND tgfoid='egg_audit.capture()'::regprocedure AND tgenabled IN ('O','A')) <> 13
 THEN RAISE EXCEPTION 'Expected 13 active EggPrompt audit triggers'; END IF;
END $$;
ALTER TABLE egg_audit.events
 ADD COLUMN IF NOT EXISTS private_before jsonb NOT NULL DEFAULT '{}',
 ADD COLUMN IF NOT EXISTS private_after jsonb NOT NULL DEFAULT '{}';
CREATE OR REPLACE FUNCTION egg_audit.capture() RETURNS trigger LANGUAGE plpgsql SET search_path='' AS $$
DECLARE
 actor integer := nullif(current_setting('egg.actor',true),'')::integer;
 actor_label text;
 role_label text;
 scope_id text;
 pk text;
 event_name text := CASE TG_OP WHEN 'INSERT' THEN 'CREATE' ELSE TG_OP END;
 previous jsonb := '{}'::jsonb;
 current_row jsonb := '{}'::jsonb;
 row_data jsonb;
 b jsonb := '{}'::jsonb;
 a jsonb := '{}'::jsonb;
 field text;
 extra text[];
 names_only text[];
 private_fields text[];
 private_old jsonb := '{}';
 private_new jsonb := '{}';
BEGIN
 IF TG_TABLE_NAME='revoked_tokens' THEN
   IF actor IS NULL THEN RETURN NULL; END IF;
   event_name := 'LOGOUT';
   pk := actor::text;
   SELECT farm_id INTO scope_id FROM public.users WHERE user_id=actor;
 ELSE
   IF TG_OP <> 'INSERT' THEN previous := to_jsonb(OLD); END IF;
   IF TG_OP <> 'DELETE' THEN current_row := to_jsonb(NEW); END IF;
   row_data := CASE WHEN TG_OP='DELETE' THEN previous ELSE current_row END;
   pk := row_data->>TG_ARGV[0];
   scope_id := row_data->>'farm_id';
   IF TG_TABLE_NAME='flocks' THEN
     SELECT farm_id INTO scope_id FROM public.houses WHERE house_id=(row_data->>'house_id')::int;
   ELSIF TG_TABLE_NAME LIKE 'daily_%' THEN
     SELECT h.farm_id INTO scope_id FROM public.houses h JOIN public.flocks f USING(house_id)
       WHERE f.flock_id=(row_data->>'flock_id')::int;
   ELSIF TG_TABLE_NAME='finance_requests' THEN
     SELECT farm_id INTO scope_id FROM public.finance_records WHERE id=(row_data->>'record_id')::int;
     event_name := CASE row_data->>'status' WHEN 'PENDING' THEN 'CANCEL_REQUEST'
       WHEN 'APPROVED' THEN 'CANCEL_APPROVED' ELSE 'CANCEL_REJECTED' END;
   END IF;
   IF TG_OP='UPDATE' AND previous->>'deleted_at' IS NULL AND current_row->>'deleted_at' IS NOT NULL THEN
     event_name := 'DELETE';
   ELSIF TG_TABLE_NAME='users' AND TG_OP='UPDATE' THEN
     IF OLD.last_login_at IS DISTINCT FROM NEW.last_login_at THEN
       event_name := 'LOGIN'; actor := NEW.user_id;
     ELSIF OLD.password_hash IS DISTINCT FROM NEW.password_hash THEN
       event_name := 'PASSWORD_CHANGED';
     ELSIF OLD.email_verification_hash IS DISTINCT FROM NEW.email_verification_hash THEN
       event_name := CASE WHEN NEW.email_verification_hash IS NULL THEN 'EMAIL_VERIFIED' ELSE 'VERIFICATION_SENT' END;
     END IF;
   END IF;
   IF TG_TABLE_NAME='users' AND actor IS NULL AND
       (TG_OP='INSERT' OR event_name IN ('EMAIL_VERIFIED','PASSWORD_CHANGED')) AND
       current_setting('egg.self_service',true)='yes' THEN actor:=pk::int; END IF;
   -- Snapshot the last allowed values on soft delete, even for a different creator.
   IF event_name='DELETE' THEN current_row:='{}'::jsonb; END IF;
   IF TG_OP='UPDATE' AND previous - 'updated_at' - 'auth_version' = current_row - 'updated_at' - 'auth_version' THEN
     RETURN NULL;
   END IF;
   FOR i IN 1..TG_NARGS-1 LOOP
     field := TG_ARGV[i];
     IF previous->field IS DISTINCT FROM current_row->field THEN
       IF previous ? field THEN b:=b||jsonb_build_object(field,previous->field); END IF;
       IF current_row ? field THEN a:=a||jsonb_build_object(field,current_row->field); END IF;
     END IF;
   END LOOP;
   -- Never copy credentials, token material, attachments or unstructured notes.
   IF event_name='UPDATE' THEN
     extra := CASE TG_TABLE_NAME
       WHEN 'daily_egg_logs' THEN ARRAY['egg_lot_number']
       WHEN 'users' THEN ARRAY['user_code']
       ELSE ARRAY[]::text[] END;
     private_fields := CASE TG_TABLE_NAME
       WHEN 'users' THEN ARRAY['full_name','email','phone_number']
       WHEN 'farms' THEN ARRAY['owner_name','address','phone_number','email','tax_id','livestock_reg_number']
       WHEN 'finance_records' THEN ARRAY['party']
       WHEN 'flocks' THEN ARRAY['supplier']
       ELSE ARRAY[]::text[] END;
     names_only := CASE TG_TABLE_NAME
       WHEN 'breeds' THEN ARRAY['description']
       WHEN 'flocks' THEN ARRAY['health_certificate']
       -- The health service appends internal notes for every recorded loss.
       WHEN 'daily_health_logs' THEN CASE WHEN a ? 'dead_count' OR a ? 'cull_count'
         THEN ARRAY[]::text[] ELSE ARRAY['symptom_note','remark'] END
       WHEN 'daily_treatment_logs' THEN ARRAY['remark']
       WHEN 'finance_records' THEN ARRAY['details']
       ELSE ARRAY[]::text[] END;
     FOREACH field IN ARRAY (extra || private_fields || names_only) LOOP
       CONTINUE WHEN (previous->field) IS NOT DISTINCT FROM (current_row->field);
       IF field=ANY(extra) THEN
         b:=b||jsonb_build_object(field,previous->field);
         a:=a||jsonb_build_object(field,current_row->field);
       ELSE
         b:=b||jsonb_build_object(field,jsonb_build_object('hidden',true,'before',true));
         a:=a||jsonb_build_object(field,jsonb_build_object('hidden',true));
         IF field=ANY(private_fields) THEN
           private_old:=private_old||jsonb_build_object(field,previous->field);
           private_new:=private_new||jsonb_build_object(field,current_row->field);
         END IF;
       END IF;
     END LOOP;
   END IF;
   IF event_name='UPDATE' AND a='{}' AND b='{}' THEN
     IF TG_TABLE_NAME='daily_egg_logs' AND
        previous - ARRAY['updated_at','saleable_egg_count','total_tray_count'] =
        current_row - ARRAY['updated_at','saleable_egg_count','total_tray_count'] THEN RETURN NULL; END IF;
     event_name:='UPDATE_PRIVATE';
   END IF;
 END IF;
 SELECT username,user_role INTO actor_label,role_label FROM public.users WHERE user_id=actor;
 INSERT INTO egg_audit.events(actor_id,actor_name,actor_role,farm_id,entity,record_id,action,before_data,after_data,private_before,private_after)
 VALUES(actor,actor_label,role_label,scope_id,CASE WHEN TG_TABLE_NAME='revoked_tokens' THEN 'users' ELSE TG_TABLE_NAME END,pk,event_name,b,a,private_old,private_new);
 RETURN NULL;
END $$;
REVOKE EXECUTE ON FUNCTION egg_audit.capture() FROM PUBLIC,anon,authenticated;
COMMIT;
SELECT count(*) AS active_triggers FROM pg_trigger WHERE tgname='audit_changes'
 AND tgfoid='egg_audit.capture()'::regprocedure AND tgenabled IN ('O','A');
