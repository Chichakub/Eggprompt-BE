package com.eggprompt.backend.finance;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import com.eggprompt.backend.farm.Farm;
import com.eggprompt.backend.farm.FarmRepository;
import com.eggprompt.backend.user.User;
import com.eggprompt.backend.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FinanceTests {
    @Test void validatesMoneyAndPayment() {
        try(var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for(String amount : new String[]{"0","-1","0.001","30.55"}) {
                for(String payment : new String[]{"CASH","TRANSFER","CARD"}) {
                    var entry = new FinanceController.Entry(new FinanceController.Category("INCOME","ขายไข่"),
                        new BigDecimal(amount), LocalDate.now(),payment,null,null,null);
                    assertEquals(amount.equals("30.55") && !payment.equals("CARD"),validator.validate(entry).isEmpty());
                }
            }
        }
    }

    @Test void enforcesFarmAndReviewPermissions() {
        var users = mock(UserRepository.class);
        var request = mock(HttpServletRequest.class);
        var db = mock(JdbcTemplate.class);
        var farms = mock(FarmRepository.class);
        var changes = new FinanceChanges();
        var controller = new FinanceController(db,users,request,farms,changes);
        User u = new User();
        u.setUserId(1);
        u.setActive(true);
        u.setFarmId("A");
        when(request.getUserPrincipal()).thenReturn(()->"staff");
        when(users.findByUsernameAndDeletedAtIsNull("staff")).thenReturn(Optional.of(u));
        u.setUserRole("Farm Staff");
        assertThrows(ApiException.class,()->controller.access());
        u.setUserRole("Finance Staff");
        assertEquals("A",controller.access().farm());
        assertThrows(ApiException.class,()->controller.cancel(1,new FinanceController.Decision("APPROVED","")));
        for (String mode : new String[]{"DIRECT","DIRECT_PENDING"})
            assertThrows(ApiException.class,()->controller.cancel(1,new FinanceController.Decision(mode,"test")));
        u.setUserRole("Farm Admin");
        assertThrows(ApiException.class,()->controller.cancel(1,new FinanceController.Decision("PENDING","test")));
        assertTrue(controller.access().canReview());
        assertThrows(ApiException.class,()->controller.cancel(1,new FinanceController.Decision("REJECTED"," ")));
        u.setFarmId(null);
        assertThrows(ApiException.class,()->controller.access());
        u.setUserRole("Super Admin");
        u.setFarmId("A");
        assertThrows(ApiException.class,controller::access);
        when(request.getAttribute(JwtAuthenticationFilter.FARM_SCOPE)).thenReturn("B");
        assertThrows(ApiException.class,controller::access);
        when(farms.findById("B")).thenReturn(Optional.of(new Farm()));
        assertEquals("B", controller.access().farm());
        assertTrue(controller.access().canReview());
        verifyNoInteractions(db);
        when(db.update(contains("INSERT INTO finance_requests"),eq("test"),eq(1),eq(5),eq("B"))).thenReturn(1);
        controller.cancel(5,new FinanceController.Decision("DIRECT","test"));
        when(db.update(contains("a.requested_by=?"),eq("test"),eq("B"),eq(6),eq(1))).thenReturn(1);
        controller.cancel(6,new FinanceController.Decision("DIRECT_PENDING","test"));
        when(db.update(anyString(),eq("APPROVED"),eq("ok"),eq(1),eq("B"),eq(5),eq(1))).thenReturn(1);
        var pending = changes.listen("B", ((FinanceChanges.Cursor) changes.listen("B",null).getResult()).version());
        assertDoesNotThrow(() -> controller.cancel(5,new FinanceController.Decision("APPROVED","ok")));
        assertTrue(pending.hasResult());
        u.setUserRole("Farm Admin");
        when(db.update(anyString(),eq("REJECTED"),eq("check"),eq(1),eq("A"),eq(5),eq(1))).thenReturn(1);
        assertDoesNotThrow(() -> controller.cancel(5,new FinanceController.Decision("REJECTED","check")));
    }

    @Test void deliversImmediatelyOnlyToTheSelectedFarmAndCatchesMissedChanges() {
        var events = new FinanceChanges();
        var a = (FinanceChanges.Cursor) events.listen("A",null).getResult();
        var b = (FinanceChanges.Cursor) events.listen("B",null).getResult();
        var staff = events.listen("A", a.version());
        var owner = events.listen("A", a.version());
        var admin = events.listen("A", a.version());
        var other = events.listen("B", b.version());
        assertFalse(staff.hasResult());
        events.publish("A");
        assertTrue(staff.hasResult());
        assertEquals(staff.getResult(),owner.getResult());
        assertEquals(staff.getResult(),admin.getResult());
        assertFalse(other.hasResult());
        events.publish("A");
        assertNotEquals(staff.getResult(),events.listen("A", a.version()).getResult());
    }
}
