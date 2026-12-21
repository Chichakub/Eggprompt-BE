package com.eggprompt.backend.finance;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.farm.FarmRepository;
import com.eggprompt.backend.user.User;
import com.eggprompt.backend.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping({"/api/finance","/finance"})
@RequiredArgsConstructor
public class FinanceController {
    private final JdbcTemplate db;
    private final UserRepository users;
    private final HttpServletRequest request;
    private final FarmRepository farms;
    private final FinanceChanges changes;

    @GetMapping("/notifications/watch")
    public org.springframework.web.context.request.async.DeferredResult<FinanceChanges.Cursor> watch(
            @RequestParam(name="since",required=false) UUID since,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return changes.listen(access().farm(), since);
    }

    record Scope(String farm, int user, boolean canReview) {}
    Scope access() {
        User u = users.findByUsernameAndDeletedAtIsNull(request.getUserPrincipal().getName())
                .filter(User::isActive).orElseThrow(() -> new ApiException(UNAUTHORIZED,"บัญชีไม่พร้อมใช้งาน"));
        boolean owner = "Farm Admin".equals(u.getUserRole());
        boolean inspect = "Super Admin".equals(u.getUserRole());
        String farm = inspect ? (String)request.getAttribute(JwtAuthenticationFilter.FARM_SCOPE) : u.getFarmId();
        if (farm == null || farm.isBlank() || !(inspect || owner || "Finance Staff".equals(u.getUserRole())))
            throw new ApiException(FORBIDDEN,"ไม่มีสิทธิ์เข้าถึงการเงินของฟาร์มนี้");
        if (inspect && farms.findById(farm).filter(f -> f.getDeletedAt() == null).isEmpty())
            throw new ApiException(FORBIDDEN,"กรุณาเลือกฟาร์มที่มีอยู่ในระบบ");
        return new Scope(farm,u.getUserId(),owner || inspect);
    }

    record Category(@NotNull @Pattern(regexp="INCOME|EXPENSE") String kind,
                    @NotBlank @Size(max=80) String name) {}
    record Entry(@Valid @NotNull Category category, @NotNull @Positive @Digits(integer=12,fraction=2) BigDecimal amount,
                 @NotNull LocalDate date, @NotNull @Pattern(regexp="CASH|TRANSFER") String payment,
                 @Size(max=120) String party, @Size(max=120) String reference, @Size(max=500) String details) {}
    record Decision(@NotNull @Pattern(regexp="PENDING|APPROVED|REJECTED|DIRECT|DIRECT_PENDING") String status,
                    @Size(max=500) String reason) {}

    @GetMapping("/categories")
    public List<Map<String,Object>> categories() {
        return db.queryForList("SELECT kind,name FROM finance_categories WHERE farm_id=? ORDER BY name",access().farm());
    }

    @Transactional
    @PostMapping("/categories")
    @ResponseStatus(CREATED)
    public Category category(@Valid @RequestBody Category body) {
        var actor = access();
        String name = body.name().strip().replaceAll("\\s+"," ");
        int count = db.update("""
            INSERT INTO finance_categories(farm_id,kind,name,created_by)
            VALUES(?,?,?,?) ON CONFLICT DO NOTHING
            """,actor.farm(),body.kind(),name,actor.user());
        if (count == 0) throw new ApiException(CONFLICT,"มีหมวดหมู่นี้แล้ว");
        return new Category(body.kind(),name);
    }

    @GetMapping
    public List<Map<String,Object>> list(@RequestParam("month") String month) {
        var actor = access();
        LocalDate start;
        try { start = YearMonth.parse(month).atDay(1); }
        catch (DateTimeException e) { throw new ApiException(BAD_REQUEST,"เดือนไม่ถูกต้อง"); }
        return db.queryForList("""
            SELECT r.id,c.kind,c.name,r.amount,r.record_date::text AS date,r.payment,r.party,r.reference,
                   r.details,u.username,r.created_at::text AS created_at,
                   x.status,x.reason,x.response,x.requester,x.reviewer,x.requested_at,x.reviewed_at
            FROM finance_records r JOIN finance_categories c ON c.id=r.category_id
            JOIN users u ON u.user_id=r.created_by
            LEFT JOIN LATERAL (
                SELECT a.status,a.reason,a.response,b.username AS requester,d.username AS reviewer,
                       a.requested_at::text AS requested_at,a.reviewed_at::text AS reviewed_at
                FROM finance_requests a JOIN users b ON b.user_id=a.requested_by
                LEFT JOIN users d ON d.user_id=a.reviewed_by
                WHERE a.record_id=r.id ORDER BY a.id DESC LIMIT 1
            ) x ON true
            WHERE r.farm_id=? AND r.record_date>=? AND r.record_date<?
            ORDER BY r.record_date DESC,r.id DESC
            """,actor.farm(),start,start.plusMonths(1));
    }

    @Transactional
    @PostMapping
    @ResponseStatus(CREATED)
    public void create(@Valid @RequestBody Entry e) {
        var actor = access();
        if (e.date().isAfter(LocalDate.now(ZoneId.of("Asia/Bangkok"))))
            throw new ApiException(BAD_REQUEST,"วันที่ต้องไม่เกินวันนี้");
        int count = db.update("""
            INSERT INTO finance_records(farm_id,category_id,amount,record_date,payment,party,reference,details,created_by)
            SELECT farm_id,id,?,?,?,?,?,?,? FROM finance_categories
            WHERE farm_id=? AND kind=? AND name=?
            """,e.amount(),e.date(),e.payment(),e.party(),e.reference(),e.details(),actor.user(),
                actor.farm(),e.category().kind(),e.category().name());
        if (count==0) throw new ApiException(BAD_REQUEST,"ไม่พบหมวดหมู่ในฟาร์มนี้");
    }

    @Transactional
    @PostMapping("/{id}/cancellation")
    public void cancel(@PathVariable("id") int id,@Valid @RequestBody Decision d) {
        var actor = access();
        if (!"APPROVED".equals(d.status()) && (d.reason()==null || d.reason().isBlank()))
            throw new ApiException(BAD_REQUEST,"กรุณาระบุเหตุผล");
        int count;
        if ("DIRECT".equals(d.status()) || "DIRECT_PENDING".equals(d.status())) {
            if (!actor.canReview()) throw new ApiException(FORBIDDEN,"ไม่มีสิทธิ์ยกเลิกโดยตรง");
            // Direct cancellations have no reviewer. Only finish a legacy request owned by this admin.
            count = "DIRECT_PENDING".equals(d.status()) ? db.update("""
                UPDATE finance_requests a SET status='APPROVED',response=?,reviewed_at=now()
                FROM finance_records r WHERE a.record_id=r.id AND r.farm_id=? AND r.id=?
                AND a.status='PENDING' AND a.requested_by=?
                """,d.reason(),actor.farm(),id,actor.user()) : db.update("""
                INSERT INTO finance_requests(record_id,reason,requested_by,status,reviewed_at)
                SELECT id,?,?,'APPROVED',now() FROM finance_records WHERE id=? AND farm_id=?
                ON CONFLICT DO NOTHING
                """,d.reason(),actor.user(),id,actor.farm());
        } else if ("PENDING".equals(d.status())) {
            if (actor.canReview()) throw new ApiException(BAD_REQUEST,"กรุณายืนยันยกเลิกรายการโดยตรง");
            count = db.update("""
                INSERT INTO finance_requests(record_id,reason,requested_by)
                SELECT id,?,? FROM finance_records WHERE id=? AND farm_id=? ON CONFLICT DO NOTHING
                """,d.reason(),actor.user(),id,actor.farm());
        } else {
            if (!actor.canReview()) throw new ApiException(FORBIDDEN,"เฉพาะ Farm Admin หรือ Super Admin ของฟาร์มที่เลือก");
            count = db.update("""
                UPDATE finance_requests a SET status=?,response=?,reviewed_by=?,reviewed_at=now()
                FROM finance_records r WHERE a.record_id=r.id AND r.farm_id=? AND r.id=?
                AND a.status='PENDING' AND a.requested_by<>?
                """,d.status(),d.reason(),actor.user(),actor.farm(),id,actor.user());
        }
        if (count!=1) throw new ApiException(CONFLICT,"สถานะรายการเปลี่ยนไป กรุณาเปิดรายการอีกครั้ง");
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { changes.publish(actor.farm()); }
            });
        } else {
            changes.publish(actor.farm());
        }
    }

    @GetMapping("/notifications")
    public List<Map<String,Object>> notifications() {
        var actor = access();
        return db.queryForList("""
            SELECT a.id, a.status, r.id AS record_id, r.record_date::text AS date,
                   c.name, c.kind, r.amount, u.username AS requester, a.reason, a.response,
                   coalesce(a.reviewed_at,a.requested_at) AS event_time
            FROM finance_requests a
            JOIN finance_records r ON r.id=a.record_id
            JOIN finance_categories c ON c.id=r.category_id
            JOIN users u ON u.user_id=a.requested_by
            WHERE r.farm_id=? AND (
                (? AND a.status='PENDING' AND a.requested_by<>?)
                OR (a.requested_by=? AND a.reviewed_by IS NOT NULL AND a.status IN ('APPROVED','REJECTED'))
            )
            ORDER BY event_time DESC, a.id DESC
            """, actor.farm(), actor.canReview(), actor.user(), actor.user());
    }
}
