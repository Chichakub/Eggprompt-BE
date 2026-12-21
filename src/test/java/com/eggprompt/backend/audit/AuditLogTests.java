package com.eggprompt.backend.audit;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.user.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class AuditLogTests {
    @Test void restrictsHistoryByFarmRoleAndActor() {
        var users = mock(UserRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        var audit = new AuditLogService(mock(DataSource.class),users,jdbc);
        var u = new User();
        u.setActive(true);
        u.setFarmId("A");
        when(users.findByUsernameAndDeletedAtIsNull("actor")).thenReturn(Optional.of(u));
        for (String role : new String[]{"Finance Staff","Farm Staff"}) {
            u.setUserRole(role);
            assertThrows(ApiException.class,()->audit.find("actor",null,null,null,null,null,null,null));
        }
        u.setUserId(42);
        var day = java.time.LocalDate.of(2026,12,21);
        for (String role : new String[]{"Super Admin","Farm Admin","Farm Staff","Finance Staff"}) {
            u.setUserRole(role);
            assertThrows(ApiException.class,()->audit.find("actor",null,null,null,null,day.plusDays(1),day,null));
            u.setActive(false);
            assertThrows(ApiException.class,()->audit.find("actor",null,null,null,null,null,null,null));
            u.setActive(true);
        }
        verifyNoInteractions(jdbc);
        u.setUserRole("Finance Staff");
        assertThrows(ApiException.class,()->audit.find("actor","B",null,null,null,null,null,null));
        audit.find("actor",null,"houses",null,null,null,null,null);
        verify(jdbc).queryForList(argThat((String sql) -> sql.contains("farm_id=?") &&
            sql.contains("private_before") && sql.contains("actor_id=?") && sql.contains("actor_role=?") &&
            sql.contains("entity IN ('finance_categories','finance_records','finance_requests')") &&
            sql.contains("record_id=?")),eq("A"),eq(42),eq("Finance Staff"),eq("42"),eq("houses"));
        clearInvocations(jdbc);
        u.setUserRole("Farm Staff");
        assertThrows(ApiException.class,()->audit.find("actor","B",null,null,null,null,null,null));
        audit.find("actor",null,"finance_records",null,null,null,null,null);
        verify(jdbc).queryForList(argThat((String sql) -> sql.contains("farm_id=?") &&
            sql.contains("actor_id=? AND actor_role=?") && sql.contains("entity IN ('houses','flocks'") &&
            sql.contains("private_after") && !sql.contains("finance_records") && sql.contains("entity='users' AND record_id=?")),
            eq("A"),eq(42),eq("Farm Staff"),eq("42"),eq("finance_records"));
        clearInvocations(jdbc);
        u.setUserRole("Farm Admin");
        assertThrows(ApiException.class,()->audit.find("actor","B",null,null,null,null,null,null));
        verifyNoInteractions(jdbc);
        audit.find("actor",null,null,null,null,null,null,null);
        verify(jdbc).queryForList(argThat((String q)->q.contains("AND farm_id=?") && q.contains("private_before")),eq("A"));
        u.setUserRole("Super Admin");
        audit.find("actor","B",null,null,null,null,null,null);
        verify(jdbc).queryForList(argThat((String q)->q.contains("AND farm_id=?") && !q.contains("AND actor_id=?") && q.contains("private_after")),eq("B"));
        audit.find("actor",null,null,null,null,null,null,null);
        verify(jdbc).queryForList(argThat((String q)->q.contains("AND actor_id=?") && q.contains("private_before") && q.contains("private_after")),eq(42));
    }
}
