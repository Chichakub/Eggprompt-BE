package com.eggprompt.backend.history;

import com.eggprompt.backend.egg.EggProductionService;
import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.health.HealthCaseController;
import com.eggprompt.backend.house.HouseRepository;
import com.eggprompt.backend.user.User;
import com.eggprompt.backend.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class RecordHistoryService {
    private final UserRepository users;
    private final HouseRepository houses;
    private final JdbcTemplate jdbc;

    public record Filters(Integer houseId, LocalDate from, LocalDate to, String search,
                          Integer page, Integer size, String tab, HealthCaseController.Status status) {
        public Filters {
            page = page == null ? 1 : page;
            size = size == null ? 10 : size;
            search = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
            tab = tab == null ? "open" : tab;
        }
        long offset() { return (long)(page - 1) * size; }
        boolean closed() { return "closed".equals(tab); }
        void validate() {
            if (page < 1 || size < 1 || size > 100 || search.length() > 100 ||
                    houseId != null && houseId < 1 || from != null && to != null && from.isAfter(to) ||
                    !closed() && !"open".equals(tab) ||
                    status != null && (closed() || status == HealthCaseController.Status.CLOSED))
                throw new ApiException(BAD_REQUEST, "ตรวจสอบตัวกรอง ช่วงวันที่ และเลขหน้า");
        }
        boolean matches(int house, LocalDate date, String... fields) {
            return (houseId == null || houseId == house) && (from == null || !date.isBefore(from))
                    && (to == null || !date.isAfter(to)) && (search.isEmpty() || Arrays.stream(fields)
                    .filter(Objects::nonNull).anyMatch(v -> v.toLowerCase(Locale.ROOT).contains(search)));
        }
    }

    record Feed(long feedLogId, LocalDate recordDate, int houseId, String houseName, String flockCode,
                String lotNumber, BigDecimal weightKg, String recorder) {}
    record Page(List<?> items, long page, int size, long totalItems, long totalPages,
                EggProductionService.Summary totals) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page history(Authentication auth, String type, Filters filters, String scope, String farmId) {
        String farm = checkedFarm(auth, filters, scope, farmId);
        return production(type.equals("eggs"), farm, filters);
    }

    String checkedFarm(Authentication auth, Filters filters, String scope, String farmId) {
        filters.validate();
        if (farmId != null) throw new ApiException(BAD_REQUEST, "เลือกฟาร์มผ่านบริบทการใช้งาน");
        User user = users.findByUsernameAndDeletedAtIsNull(auth.getName()).filter(User::isActive)
                .orElseThrow(() -> new ApiException(UNAUTHORIZED, "กรุณาเข้าสู่ระบบ"));
        String farm = resolveFarm(user, scope);
        if (filters.houseId() != null) {
            houses.findByHouseIdAndDeletedAtIsNull(filters.houseId()).filter(h -> farm.equals(h.getFarmId()))
                    .orElseThrow(() -> new ApiException(NOT_FOUND, "ไม่พบโรงเรือน"));
        }
        return farm;
    }

    static String resolveFarm(User user, String scope) {
        if ("Super Admin".equals(user.getUserRole())) {
            if (scope == null || scope.isBlank()) throw new ApiException(BAD_REQUEST, "กรุณาเลือกฟาร์ม");
            return scope;
        }
        String farm = user.getFarmId();
        if (!("Farm Admin".equals(user.getUserRole()) || "Farm Staff".equals(user.getUserRole()))
                || farm == null || farm.isBlank() || scope != null && !scope.equals(farm))
            throw new ApiException(FORBIDDEN, "ไม่มีสิทธิ์ดูประวัติของฟาร์มนี้");
        return farm;
    }

    private Page production(boolean egg, String farm, Filters q) {
        var args = new ArrayList<Object>();
        args.add(farm);
        String sql = " FROM " + (egg ? "daily_egg_logs" : "daily_feed_logs") + """
                 d JOIN flocks f ON f.flock_id=d.flock_id
                 JOIN houses h ON h.house_id=f.house_id
                 LEFT JOIN users u ON u.user_id=d.created_by_user_id
                 WHERE h.farm_id=? AND h.deleted_at IS NULL AND d.deleted_at IS NULL
                """;
        // Feed logs remain available after the flock is archived, as in findByHouse.
        if (egg) sql += " AND f.deleted_at IS NULL";
        if (q.houseId() != null) { sql += " AND h.house_id=?"; args.add(q.houseId()); }
        if (q.from() != null) { sql += " AND d.record_date>=?"; args.add(q.from()); }
        if (q.to() != null) { sql += " AND d.record_date<=?"; args.add(q.to()); }
        if (!q.search().isEmpty()) {
            sql += " AND position(? in lower(concat_ws(' ',h.house_name,f.flock_code,u.username,d."
                    + (egg ? "egg_lot_number" : "lot_number") + ")))>0";
            args.add(q.search());
        }
        String sums = egg ? ",sum(d.saleable_egg_count),sum(d.defective_qty)" : "";
        var stats = jdbc.queryForObject("SELECT count(*)" + sums + sql, (r, i) ->
                new Stats(r.getLong(1), egg ? EggProductionService.totals(r.getLong(2), r.getLong(3)) : null),
                args.toArray());
        String orderKey = egg ? "egg_log_id" : "feed_log_id";
        String list = "SELECT d.*,h.house_id,h.house_name,f.flock_code,u.username" + sql
                + " ORDER BY d.record_date DESC,d." + orderKey + " DESC LIMIT ? OFFSET ?";
        args.add(q.size());
        args.add(q.offset());
        List<?> rows = egg ? jdbc.query(list, EggProductionService::readLog, args.toArray())
                : jdbc.query(list, (r, i) -> new Feed(r.getLong("feed_log_id"), r.getObject("record_date", LocalDate.class),
                        r.getInt("house_id"), r.getString("house_name"), r.getString("flock_code"), r.getString("lot_number"),
                        r.getBigDecimal("feed_weight_kg"), r.getString("username")), args.toArray());
        return new Page(rows, q.page(), q.size(), stats.count(), Math.ceilDiv(stats.count(), q.size()), stats.totals());
    }

    private record Stats(long count, EggProductionService.Summary totals) {}
}
