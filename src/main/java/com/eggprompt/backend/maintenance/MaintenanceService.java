package com.eggprompt.backend.maintenance;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class MaintenanceService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;

    private record Access(String farm, Integer userId) {}
    public record Entry(long maintenanceId, int houseId, String houseName, LocalDate maintenanceDate,
                        String description, BigDecimal cost, String recorder) {}

    private Access access(String username, String requested, String scope) {
        var user = users.findByUsernameAndDeletedAtIsNull(username).filter(u -> u.isActive())
                .orElseThrow(() -> new ApiException(UNAUTHORIZED, "ไม่พบบัญชีผู้ใช้"));
        String farm = switch (user.getUserRole()) {
            case "Super Admin" -> scope;
            case "Farm Admin", "Farm Staff" -> user.getFarmId();
            default -> throw new ApiException(FORBIDDEN, "ไม่มีสิทธิ์ใช้บันทึกการบำรุงรักษา");
        };
        if (farm == null || farm.isBlank() || (requested != null && !farm.equals(requested))
                || (scope != null && !farm.equals(scope))) {
            throw new ApiException(FORBIDDEN, "กรุณาเลือกฟาร์มที่มีสิทธิ์เข้าถึง");
        }
        return new Access(farm, user.getUserId());
    }

    @Transactional(readOnly=true)
    public List<Entry> list(String username, String requested, String scope) {
        var actor = access(username, requested, scope);
        return jdbc.query("""
                SELECT m.*, h.house_name, u.username FROM public.maintenance_records m
                JOIN public.houses h ON h.house_id = m.house_id
                JOIN public.users u ON u.user_id = m.created_by
                WHERE h.farm_id = ?
                ORDER BY m.maintenance_date DESC, m.maintenance_id DESC
                """, (rs, i) -> new Entry(rs.getLong("maintenance_id"), rs.getInt("house_id"),
                rs.getString("house_name"), rs.getObject("maintenance_date", LocalDate.class),
                rs.getString("description"), rs.getBigDecimal("cost"), rs.getString("username")), actor.farm());
    }

    @Transactional
    public long create(String username, String requested, String scope, MaintenanceController.Request request) {
        var actor = access(username, requested, scope);
        var ids = jdbc.queryForList("""
                INSERT INTO public.maintenance_records (house_id, maintenance_date, description, cost, created_by)
                SELECT house_id, ?, ?, ?, ? FROM public.houses
                WHERE house_id = ? AND farm_id = ? AND deleted_at IS NULL
                RETURNING maintenance_id
                """, Long.class, request.maintenanceDate(), request.description().strip(), request.cost(),
                actor.userId(), request.houseId(), actor.farm());
        if (ids.isEmpty()) throw new ApiException(FORBIDDEN, "ไม่พบโรงเรือนในฟาร์มที่เลือก");
        return ids.getFirst();
    }
}
