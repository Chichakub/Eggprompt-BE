BEGIN;
SET LOCAL lock_timeout='5s';
CREATE SCHEMA IF NOT EXISTS egg_audit;
REVOKE ALL ON SCHEMA egg_audit FROM PUBLIC, anon, authenticated;
CREATE TABLE egg_audit.events (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 actor_id integer, actor_name text, actor_role text, farm_id text,
 entity text NOT NULL, record_id text, action text NOT NULL,
 before_data jsonb NOT NULL, after_data jsonb NOT NULL
);
ALTER TABLE egg_audit.events ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON egg_audit.events FROM PUBLIC, anon, authenticated;
CREATE INDEX events_by_farm ON egg_audit.events(farm_id,id DESC);
CREATE INDEX events_by_time ON egg_audit.events(occurred_at DESC);

CREATE FUNCTION egg_audit.immutable() RETURNS trigger LANGUAGE plpgsql SET search_path='' AS $$
BEGIN RAISE EXCEPTION 'Audit events are append only'; END $$;
CREATE TRIGGER prevent_edit BEFORE UPDATE OR DELETE OR TRUNCATE ON egg_audit.events
FOR EACH STATEMENT EXECUTE FUNCTION egg_audit.immutable();

CREATE FUNCTION egg_audit.capture() RETURNS trigger LANGUAGE plpgsql SET search_path='' AS $$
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
   FOR i IN 1..TG_NARGS-1 LOOP
     field := TG_ARGV[i];
     IF previous->field IS DISTINCT FROM current_row->field THEN
       IF previous ? field THEN b:=b||jsonb_build_object(field,previous->field); END IF;
       IF current_row ? field THEN a:=a||jsonb_build_object(field,current_row->field); END IF;
     END IF;
   END LOOP;
   IF event_name='UPDATE' AND a='{}' AND b='{}' THEN
     IF (previous - 'updated_at' - 'auth_version') = (current_row - 'updated_at' - 'auth_version') THEN RETURN NULL; END IF;
     event_name:='UPDATE_PRIVATE';
   END IF;
 END IF;
 SELECT username,user_role INTO actor_label,role_label FROM public.users WHERE user_id=actor;
 INSERT INTO egg_audit.events(actor_id,actor_name,actor_role,farm_id,entity,record_id,action,before_data,after_data)
 VALUES(actor,actor_label,role_label,scope_id,CASE WHEN TG_TABLE_NAME='revoked_tokens' THEN 'users' ELSE TG_TABLE_NAME END,pk,event_name,b,a);
 RETURN NULL;
END $$;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA egg_audit FROM PUBLIC,anon,authenticated;
-- Only explicitly listed fields are persisted. Never include secrets, attachments or free-form notes.
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.users FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('user_id','username','user_role','is_active','onboarding_required','position','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT ON public.revoked_tokens FOR EACH ROW EXECUTE FUNCTION egg_audit.capture();
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.farms FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('farm_id','farm_name','is_active','subscription_status','start_date','setup_completed_at','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.houses FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('house_id','house_name','width_m','length_m','capacity','status','last_built_or_renovated_date','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.breeds FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('breed_id','breed_code','breed_name','is_active','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.flocks FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('flock_id','flock_code','house_id','breed_id','initial_age_weeks','initial_count','current_count','received_date','status','price_per_bird','vaccinated','initial_average_weight_g','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.daily_egg_logs FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('egg_log_id','flock_id','record_date','collection_round','grade_jumbo_qty','grade_0_qty','grade_1_qty','grade_2_qty','grade_3_qty','grade_4_qty','grade_5_qty','defective_qty','total_egg_count','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.daily_feed_logs FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('feed_log_id','flock_id','record_date','feed_weight_kg','lot_number','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.daily_health_logs FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('health_log_id','flock_id','record_date','live_hen_count','dead_count','cull_count','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.daily_treatment_logs FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('treatment_log_id','flock_id','record_date','product_type','product_name','quantity','unit','deleted_at');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.finance_categories FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('id','kind','name');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.finance_records FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('id','category_id','amount','payment','record_date','reference');
CREATE TRIGGER audit_changes AFTER INSERT OR UPDATE OR DELETE ON public.finance_requests FOR EACH ROW EXECUTE FUNCTION egg_audit.capture('id','record_id','status');
COMMIT;
SELECT count(*) AS audit_triggers FROM pg_trigger WHERE tgname='audit_changes' AND tgfoid='egg_audit.capture()'::regprocedure;
