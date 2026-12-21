package com.eggprompt.backend.history;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.health.HealthCaseController.Status;
import com.eggprompt.backend.health.HealthCaseService;
import com.eggprompt.backend.health.HealthLogService;
import com.eggprompt.backend.history.RecordHistoryService.Filters;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class HealthHistoryService {
    private static final ZoneId FARM_ZONE = ZoneId.of("Asia/Bangkok");
    private final RecordHistoryService records;
    private final JdbcTemplate jdbc;
    private final HealthCaseService cases;
    private final HealthLogService losses;

    record HealthRow(String kind, String id, Instant time, String flockCode, Object item, String reference) {}
    record HealthPage(List<HealthRow> items, int page, int size, int totalItems, int totalPages,
                      Long openCount, Long closedCount, boolean caseError, boolean lossError) {}
    private record Flock(int house, String code) {}

    // Both sources are already newest first. Merge only as far as the requested page.
    private static List<HealthRow> page(List<HealthRow> cases, List<HealthRow> losses, Filters q) {
        var result = new ArrayList<HealthRow>(q.size());
        int i = 0, j = 0;
        while ((i < cases.size() || j < losses.size()) && result.size() < q.size()) {
            boolean takeCase = j == losses.size() || i < cases.size()
                    && !cases.get(i).time().isBefore(losses.get(j).time());
            var row = takeCase ? cases.get(i++) : losses.get(j++);
            if (i + j > q.offset()) result.add(row);
        }
        return result;
    }

    public HealthPage history(Authentication auth, Filters q, String scope, String farmId) {
        String farm = records.checkedFarm(auth, q, scope, farmId);
        var codes = new HashMap<String, String>();
        var caseRows = new ArrayList<HealthRow>();
        var lossRows = new ArrayList<HealthRow>();
        long open = 0, closed = 0;
        boolean caseError = false, lossError = false;

        // Separate reads allow the other source to remain visible on a partial failure.
        try {
            var flocks = new HashMap<Integer, Flock>();
            jdbc.query("""
                    SELECT f.flock_id,f.house_id,f.flock_code FROM flocks f
                    JOIN houses h ON h.house_id=f.house_id WHERE h.farm_id=?
                    """, rs -> {
                flocks.put(rs.getInt(1), new Flock(rs.getInt(2), rs.getString(3)));
            }, farm);
            for (var c : cases.list(auth.getName(), farm)) {
                boolean isClosed = c.status() == Status.CLOSED;
                if (isClosed) closed++; else open++;
                if (!q.closed() && isClosed) continue;
                var time = Instant.parse(c.createdAt());
                var date = time.atZone(FARM_ZONE).toLocalDate();
                String code = "INC-" + date.getYear() + "-" + c.id().toString().substring(0, 8).toUpperCase(Locale.ROOT);
                if (q.closed()) codes.put("เคส " + c.id(), code);
                if (q.closed() != isClosed || q.status() != null && q.status() != c.status()) continue;
                var f = flocks.get(c.flockId());
                if (f != null && q.matches(f.house(), date, c.houseName(), f.code(), code, c.cause())) {
                    caseRows.add(new HealthRow("case", c.id().toString(), time, f.code(), c, null));
                }
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Cannot read health cases", ex);
            caseError = true;
            caseRows.clear();
            codes.clear();
        }

        try {
            var events = losses.readLosses(farm, false);
            closed += events.size();
            if (q.closed()) {
                for (var e : events) {
                    String label = e.deadCount() == 0 ? "ไก่คัดทิ้ง" : e.cullCount() == 0 ? "ไก่ตาย" : "ไก่ตายและคัดทิ้ง";
                    String ref = e.remark() == null ? null : codes.get(e.remark().strip().toLowerCase(Locale.ROOT));
                    if (q.matches(e.houseId(), e.recordDate(), e.houseName(), e.flockCode(), e.deathCause(),
                            e.cullCause(), ref == null ? e.remark() : "เคส " + ref, label)) {
                        var time = e.recordDate().atTime(23,59,59).atZone(FARM_ZONE).toInstant();
                        lossRows.add(new HealthRow("loss", e.id(), time, e.flockCode(), e, ref));
                    }
                }
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Cannot read health losses", ex);
            lossError = true;
            lossRows.clear();
        }
        int total = caseRows.size() + lossRows.size();
        return new HealthPage(page(caseRows, lossRows, q), q.page(), q.size(), total, Math.ceilDiv(total, q.size()),
                caseError ? null : open, caseError || lossError ? null : closed, caseError, lossError);
    }
}
