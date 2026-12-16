package com.eggprompt.backend.health;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.user.UserRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

@RestController
@RequiredArgsConstructor
@EnableConfigurationProperties(TreatmentOptionsController.Catalog.class)
// Share one connection between the JPA farm check and JdbcTemplate for each concurrent read.
@Transactional(readOnly = true)
public class TreatmentOptionsController {
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final Catalog catalog;

    public enum ProductType { MEDICINE, VACCINE, VITAMIN }
    public record Product(@NotNull ProductType productType, @NotBlank @Size(max = 255) String productName,
                          @NotBlank @Size(max = 50) String unit) {
        public Product {
            if (productName != null) productName = productName.strip();
            if (unit != null) unit = unit.strip();
        }
    }
    @Validated
    @ConfigurationProperties("eggprompt.treatment")
    public record Catalog(@Valid List<Product> products) {
        public Catalog {
            products = products == null ? List.of() : List.copyOf(products);
        }
    }
    public record FlockOption(int flockId, String flockCode, int houseId, String houseName,
                              LocalDate receivedDate, int currentCount) {}

    private String farm(Authentication auth, String scope, String farmId) {
        var actor = users.findByUsernameAndDeletedAtIsNull(auth.getName()).filter(u -> u.isActive())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "ไม่พบบัญชีผู้ใช้"));
        String allowed = "Super Admin".equals(actor.getUserRole()) ? scope : actor.getFarmId();
        if ("Super Admin".equals(actor.getUserRole()) && allowed == null) allowed = farmId;
        if (allowed == null || allowed.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "กรุณาเลือกฟาร์ม");
        }
        if ((farmId != null && !allowed.equals(farmId)) || (scope != null && !allowed.equals(scope))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ไม่มีสิทธิ์เข้าถึงฟาร์มนี้");
        }
        return allowed;
    }

    @GetMapping({"/api/treatment-logs/flocks", "/treatment-logs/flocks"})
    public List<FlockOption> flocks(Authentication auth, @RequestParam(required = false) String farmId,
            @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String scope) {
        return jdbc.query("""
                SELECT f.flock_id, f.flock_code, h.house_id, h.house_name, f.received_date, f.current_count
                FROM flocks f JOIN houses h ON h.house_id = f.house_id
                WHERE h.farm_id = ? AND h.deleted_at IS NULL AND f.deleted_at IS NULL
                  AND f.status <> 'RETIRED' AND f.current_count > 0
                ORDER BY h.house_id, f.flock_id
                """, (r, i) -> new FlockOption(r.getInt("flock_id"), r.getString("flock_code"),
                r.getInt("house_id"), r.getString("house_name"), r.getObject("received_date", LocalDate.class),
                r.getInt("current_count")), farm(auth, scope, farmId));
    }

    public enum HistoryGroup { VACCINE, MEDICINE }
    public record HistoryRow(long treatmentLogId, LocalDate recordDate, String flockCode,
                             String productType, String productName, BigDecimal quantity,
                             String unit, String recordedBy, String remark, String createdAt) {}
    public record HistoryPage(List<HistoryRow> items, boolean hasNext) {}

    @GetMapping({"/api/treatment-logs", "/treatment-logs"})
    public HistoryPage history(Authentication auth, @RequestParam int houseId, @RequestParam HistoryGroup group,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String farmId,
            @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String scope) {
        String allowedFarm = farm(auth, scope, farmId);
        if (houseId <= 0 || page < 1 || (from != null && to != null && from.isAfter(to))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "กรุณาตรวจสอบโรงเรือน ช่วงวันที่ และเลขหน้า");
        }
        String sql = """
                SELECT t.treatment_log_id, t.record_date, f.flock_code, t.product_type, t.product_name,
                       t.quantity, t.unit, u.username, t.remark, t.created_at
                FROM daily_treatment_logs t
                JOIN flocks f ON f.flock_id = t.flock_id
                JOIN houses h ON h.house_id = f.house_id
                JOIN users u ON u.user_id = t.created_by_user_id
                WHERE h.farm_id = ? AND h.house_id = ?
                  AND t.deleted_at IS NULL AND f.deleted_at IS NULL AND h.deleted_at IS NULL
                """;
        sql += group == HistoryGroup.VACCINE ? " AND t.product_type = 'VACCINE'"
                : " AND t.product_type IN ('MEDICINE', 'VITAMIN')";
        var args = new ArrayList<Object>(List.of(allowedFarm, houseId));
        if (from != null) {
            sql += " AND t.record_date >= ?";
            args.add(from);
        }
        if (to != null) {
            sql += " AND t.record_date <= ?";
            args.add(to);
        }
        int size = 10;
        sql += " ORDER BY t.record_date DESC, t.treatment_log_id DESC LIMIT ? OFFSET ?";
        args.add(size + 1);
        args.add((page - 1L) * size);
        var rows = jdbc.query(sql, (r, i) -> new HistoryRow(r.getLong("treatment_log_id"),
                r.getObject("record_date", LocalDate.class), r.getString("flock_code"), r.getString("product_type"),
                r.getString("product_name"), r.getBigDecimal("quantity"), r.getString("unit"),
                r.getString("username"), r.getString("remark"),
                r.getObject("created_at", java.time.LocalDateTime.class).toInstant(java.time.ZoneOffset.UTC).toString()),
                args.toArray());
        return new HistoryPage(rows.stream().limit(size).toList(), rows.size() > size);
    }

    @GetMapping({"/api/products", "/products"})
    public List<Product> products(Authentication auth, @RequestParam(required = false) String farmId,
            @RequestParam(required = false) ProductType productType,
            @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String scope) {
        var previous = jdbc.query("""
                SELECT DISTINCT t.product_type, t.product_name, t.unit
                FROM daily_treatment_logs t
                JOIN flocks f ON f.flock_id = t.flock_id
                JOIN houses h ON h.house_id = f.house_id
                WHERE h.farm_id = ? AND h.deleted_at IS NULL AND f.deleted_at IS NULL AND t.deleted_at IS NULL
                ORDER BY t.product_type, t.product_name, t.unit
                """, (r, i) -> new Product(ProductType.valueOf(r.getString("product_type")),
                r.getString("product_name"), r.getString("unit")), farm(auth, scope, farmId));
        return Stream.concat(catalog.products().stream(), previous.stream())
                .filter(p -> productType == null || p.productType() == productType)
                .distinct().toList();
    }
}
