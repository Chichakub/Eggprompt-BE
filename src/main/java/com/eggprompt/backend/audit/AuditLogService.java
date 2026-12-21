package com.eggprompt.backend.audit;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.user.UserRepository;
import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.*;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AuditLogService implements TransactionExecutionListener {

    private final DataSource source;
    private final UserRepository users;
    private final JdbcTemplate jdbc;

    // Use the already-bound transaction connection. Never borrow a second pool slot.
    @Override public void afterBegin(TransactionExecution tx, Throwable failure) {
        if (failure != null || tx.isReadOnly() || !tx.isNewTransaction()) return;
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) return;
        var request = attrs.getRequest();
        if (!Set.of("POST","PUT","PATCH","DELETE").contains(request.getMethod())) return;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String actor = auth != null && auth.isAuthenticated() && auth.getDetails() instanceof Integer id
                ? id.toString() : "";
        boolean self = request.getRequestURI().startsWith(request.getContextPath()+"/v1/auth/");
        try {
            var holder = (ConnectionHolder)TransactionSynchronizationManager.getResource(source);
            if (holder == null) throw new IllegalStateException("Missing audit transaction connection");
            var connection = holder.getConnection();
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
            try (var stmt = connection.prepareStatement(
                    "select set_config('egg.actor',?,true),set_config('egg.self_service',?,true)")) {
                stmt.setString(1,actor);
                stmt.setString(2,self ? "yes" : "no");
                stmt.execute();
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to set audit context",ex);
        }
    }

    public List<Map<String,Object>> find(String username, String scope, String entity, String action,
                                         String search, LocalDate from, LocalDate to, Long before) {
        var user = users.findByUsernameAndDeletedAtIsNull(username).filter(u -> u.isActive())
            .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN,"ไม่มีสิทธิ์ดูประวัติ"));
        boolean global = "Super Admin".equals(user.getUserRole());
        boolean farmStaff = "Farm Staff".equals(user.getUserRole());
        boolean personal = (farmStaff || "Finance Staff".equals(user.getUserRole())) && user.getUserId() != null;
        String farm = global ? scope : user.getFarmId();
        if (!global && ((!personal && !"Farm Admin".equals(user.getUserRole())) || farm == null || farm.isBlank()
                || (scope != null && !farm.equals(scope))))
            throw new ApiException(HttpStatus.FORBIDDEN,"ไม่มีสิทธิ์ดูประวัติฟาร์มนี้");
        if (from != null && to != null && from.isAfter(to))
            throw new ApiException(HttpStatus.BAD_REQUEST,"วันที่เริ่มต้นต้องไม่เกินวันที่สิ้นสุด");
        boolean ownOverview = global && farm == null;
        if (ownOverview && user.getUserId() == null)
            throw new ApiException(HttpStatus.FORBIDDEN,"ไม่มีสิทธิ์ดูประวัติ");
        var sql = new StringBuilder("""
            WITH cleaned AS (
              SELECT id, occurred_at, actor_id, actor_name, actor_role, farm_id, entity, record_id, action,
                     (before_data || coalesce(to_jsonb(events)->'private_before','{}'::jsonb)) - derived.keys AS previous,
                     (after_data || coalesce(to_jsonb(events)->'private_after','{}'::jsonb)) - derived.keys AS next_data
              FROM egg_audit.events
              CROSS JOIN LATERAL (
                SELECT CASE WHEN action <> 'UPDATE' THEN ARRAY[]::text[]
                  WHEN entity='flocks' THEN ARRAY['current_count']
                  WHEN entity='daily_health_logs' THEN ARRAY['live_hen_count']
                  WHEN entity='daily_egg_logs' THEN ARRAY['total_egg_count','total_tray_count','saleable_egg_count']
                  WHEN entity='farms' THEN ARRAY['setup_completed_at']
                  WHEN entity='users' THEN ARRAY['onboarding_required']
                  ELSE ARRAY[]::text[] END AS keys
              ) derived
            ), changes AS (
              SELECT *, CASE WHEN entity='daily_health_logs' AND action='UPDATE'
                  AND previous - 'dead_count' - 'cull_count' = next_data - 'dead_count' - 'cull_count'
                THEN coalesce((next_data->>'dead_count')::bigint,0) - coalesce((previous->>'dead_count')::bigint,0)
                END AS deaths,
                CASE WHEN entity='daily_health_logs' AND action='UPDATE'
                THEN coalesce((next_data->>'cull_count')::bigint,0) - coalesce((previous->>'cull_count')::bigint,0)
                END AS culls
              FROM cleaned WHERE action <> 'UPDATE' OR previous <> next_data
            ), page AS (
              -- HealthLogService appends losses to one daily row. Show the actual entry.
              SELECT id, occurred_at, actor_id, actor_name, actor_role, farm_id, entity, record_id,
                     CASE WHEN added THEN 'CREATE' WHEN action='UPDATE_PRIVATE' THEN 'UPDATE' ELSE action END AS action,
                     CASE WHEN added THEN '{}'::jsonb ELSE previous END AS before_data,
                     CASE WHEN added THEN jsonb_build_object('dead_count',deaths,'cull_count',culls)
                          ELSE next_data END AS after_data
              FROM changes CROSS JOIN LATERAL (
                SELECT deaths>=0 AND culls>=0 AND deaths+culls>0 AS added
              ) loss
            ) , filtered AS (SELECT * FROM page events WHERE true
            """);
        List<Object> args = new ArrayList<>();
        if (farm != null) { sql.append(" AND farm_id=?"); args.add(farm); }
        if (ownOverview) { sql.append(" AND actor_id=?"); args.add(user.getUserId()); }
        if (personal) {
            sql.append(" AND actor_id=? AND actor_role=? AND (");
            sql.append(farmStaff
                ? "entity IN ('houses','flocks','breeds','daily_egg_logs','daily_feed_logs','daily_health_logs','daily_treatment_logs')"
                : "entity IN ('finance_categories','finance_records','finance_requests')");
            sql.append(" OR (entity='users' AND record_id=?))");
            args.add(user.getUserId());
            args.add(user.getUserRole());
            args.add(user.getUserId().toString());
        }
        if (entity != null && !entity.isBlank()) { sql.append(" AND entity=?"); args.add(entity); }
        if (action != null && !action.isBlank()) { sql.append(" AND action=?"); args.add(action); }
        boolean searching = search != null && !search.isBlank();
        var zone = ZoneId.of("Asia/Bangkok");
        if (from != null) { sql.append(" AND occurred_at>=?"); args.add(from.atStartOfDay(zone).toOffsetDateTime()); }
        if (to != null) { sql.append(" AND occurred_at<?"); args.add(to.plusDays(1).atStartOfDay(zone).toOffsetDateTime()); }
        if (before != null) { sql.append(" AND id<?"); args.add(before); }
        if (!searching) sql.append(" ORDER BY events.id DESC LIMIT 51");
        sql.append("""
            ), enriched AS (
            SELECT p.id AS sort_id, p.id::text AS id, p.occurred_at, p.actor_id, p.actor_name, p.actor_role, p.farm_id,
                   p.entity, p.record_id, p.action, p.before_data::text AS old_json, p.after_data::text AS new_json,
            """);
        if (!farmStaff) sql.append(" c.name AS category_name, c.kind AS finance_kind, r.amount AS related_amount, ");
        sql.append("""
                   CASE WHEN p.action='DELETE' THEN
                     (SELECT (e.after_data || coalesce(to_jsonb(e)->'private_after','{}'::jsonb)) - 'deleted_at' FROM egg_audit.events e
                      WHERE e.farm_id=p.farm_id AND e.entity=p.entity AND e.record_id=p.record_id
                      AND e.id<p.id AND e.action='CREATE' AND e.actor_id=p.actor_id AND e.actor_role=p.actor_role
                      ORDER BY e.id DESC LIMIT 1)::text END AS created_json,
                   h.house_name AS related_house
            FROM filtered p
            """);
        if (!farmStaff) sql.append("""
            LEFT JOIN finance_requests q ON p.entity='finance_requests' AND q.id::text=p.record_id
            LEFT JOIN finance_records r ON r.farm_id=p.farm_id AND
                (r.id=q.record_id OR (p.entity='finance_records' AND r.id::text=p.record_id))
            LEFT JOIN finance_categories c ON c.farm_id=p.farm_id AND c.id=r.category_id
            """);
        sql.append("""
            LEFT JOIN flocks f ON p.entity IN ('daily_feed_logs','daily_health_logs','daily_egg_logs','daily_treatment_logs')
                AND f.flock_id::text=coalesce(p.after_data->>'flock_id',p.before_data->>'flock_id')
            LEFT JOIN houses h ON h.house_id=f.house_id AND h.farm_id=p.farm_id
            )
            SELECT e.id,e.occurred_at,e.actor_id,e.actor_name,e.actor_role,e.farm_id,e.entity,e.record_id,
                   e.action,e.old_json,e.new_json,e.created_json,e.related_house
            """);
        if (!farmStaff) sql.append(",e.category_name,e.finance_kind,e.related_amount");
        if (global) sql.append(",farm.farm_name AS farm_name");
        sql.append("""
             FROM enriched e
            """);
        if (global) sql.append(" LEFT JOIN farms farm ON farm.farm_id=e.farm_id ");
        if (searching) {
            sql.append(" WHERE strpos(lower(concat_ws(' ', ");
            if (!personal && !ownOverview) sql.append("e.actor_name, ");
            if (ownOverview) sql.append("e.farm_id, farm.farm_name, ");
            if (!farmStaff) sql.append("""
                e.category_name, e.related_amount,
                CASE e.finance_kind WHEN 'INCOME' THEN 'รายรับ' WHEN 'EXPENSE' THEN 'รายจ่าย' END,
                """);
            sql.append("""
                e.related_house,
                (SELECT string_agg(concat_ws(' ',
                    CASE key WHEN 'capacity' THEN 'ความจุ' WHEN 'house_name' THEN 'ชื่อโรงเรือน'
                      WHEN 'feed_weight_kg' THEN 'อาหาร' WHEN 'amount' THEN 'จำนวนเงิน'
                      WHEN 'total_egg_count' THEN 'ไข่ทั้งหมด' WHEN 'status' THEN 'สถานะ'
                      WHEN 'flock_code' THEN 'รหัสฝูง' WHEN 'payment' THEN 'วิธีชำระ' END,
                    value, CASE value WHEN 'CASH' THEN 'เงินสด' WHEN 'TRANSFER' THEN 'โอนเงิน'
                      WHEN 'INCOME' THEN 'รายรับ' WHEN 'EXPENSE' THEN 'รายจ่าย' END), ' ')
                 FROM (SELECT * FROM jsonb_each_text(e.old_json::jsonb)
                       UNION ALL SELECT * FROM jsonb_each_text(e.new_json::jsonb)
                       UNION ALL SELECT * FROM jsonb_each_text(e.created_json::jsonb)) changes
                 WHERE right(key,3)<>'_id' AND value NOT LIKE '{%')
                )),lower(?))>0
                """);
            args.add(search.strip().replaceAll("(?<=\\d),(?=\\d{3}\\b)", ""));
        }
        sql.append(" ORDER BY e.sort_id DESC LIMIT 51");
        return jdbc.queryForList(sql.toString(),args.toArray());
    }
}
