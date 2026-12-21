package com.eggprompt.backend.audit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import org.springframework.web.context.request.*;
import org.springframework.jdbc.datasource.ConnectionHolder;
import javax.sql.DataSource;
import java.sql.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:audit_context;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class AuditContextTests {
    @Autowired PlatformTransactionManager manager;
    @Autowired AuditLogService service;
    @Autowired DataSource source;

    @Test void listenerUsesBoundConnectionAndAuthenticatedId() throws Exception {
        assertTrue(((ConfigurableTransactionManager)manager).getTransactionExecutionListeners().contains(service));
        var request = new MockHttpServletRequest("POST","/api/finance");
        request.addHeader("X-User-Id","999");
        var original = RequestContextHolder.getRequestAttributes();
        var context = SecurityContextHolder.createEmptyContext();
        var authentication = new UsernamePasswordAuthenticationToken("staff",null,List.of());
        authentication.setDetails(12);
        context.setAuthentication(authentication);
        var conn = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(conn.getMetaData()).thenReturn(metadata);
        var statement = mock(PreparedStatement.class);
        when(conn.prepareStatement(contains("set_config('egg.actor',?,true)"))).thenReturn(statement);
        try {
            SecurityContextHolder.setContext(context);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            new TransactionTemplate(manager).executeWithoutResult(tx ->
                assertTrue(TransactionSynchronizationManager.hasResource(source)));
            TransactionSynchronizationManager.bindResource(source,new ConnectionHolder(conn));
            var tx = mock(TransactionExecution.class);
            when(tx.isNewTransaction()).thenReturn(true);
            service.afterBegin(tx,null);
            verify(statement).setString(1,"12");
            verify(statement).setString(2,"no");
            verify(statement).execute();
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(source);
            RequestContextHolder.setRequestAttributes(original);
            SecurityContextHolder.clearContext();
        }
    }
}
