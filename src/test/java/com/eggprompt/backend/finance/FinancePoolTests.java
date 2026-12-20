package com.eggprompt.backend.finance;

import com.eggprompt.backend.auth.JwtService;
import com.eggprompt.backend.user.User;
import com.eggprompt.backend.user.UserRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:finance_pool;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.connection-timeout=1500",
    "server.address=127.0.0.1"
})
class FinancePoolTests {
    @LocalServerPort int port;
    @Autowired HikariDataSource pool;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate db;
    @MockitoSpyBean FinanceChanges changes;

    @Test void sixWatchersLeaveAllThreeConnectionsFree() throws Exception {
        assertEquals(3,pool.getMaximumPoolSize());
        var user = new User();
        user.setUsername("finance_test");
        user.setFarmId("A");
        user.setUserRole("Finance Staff");
        user.setActive(true);
        user.setCreatedAt(Instant.now());
        user.setPasswordHash("unused");
        String token = jwt.generateToken(users.saveAndFlush(user));
        db.execute("create table finance_categories(farm_id varchar,kind varchar,name varchar)");
        var cursor = (FinanceChanges.Cursor) changes.listen("A",null).getResult();
        var waiting = new CountDownLatch(6);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            waiting.countDown();
            return result;
        }).when(changes).listen("A",cursor.version());
        String url = "http://127.0.0.1:"+port+"/api/finance/";
        try(var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(url+"notifications/watch?since="+cursor.version()))
                    .timeout(Duration.ofSeconds(12)).header("Authorization","Bearer "+token).build();
            var calls = new ArrayList<CompletableFuture<HttpResponse<String>>>();
            try {
                for(int i=0;i<6;i++) calls.add(client.sendAsync(request,HttpResponse.BodyHandlers.ofString()));
                assertTrue(waiting.await(7,TimeUnit.SECONDS));
                assertEquals(0,pool.getHikariPoolMXBean().getActiveConnections());
                var categories = HttpRequest.newBuilder(request,(k,v)->true).uri(URI.create(url+"categories")).build();
                assertEquals(200,client.send(categories,HttpResponse.BodyHandlers.ofString()).statusCode());
                assertTrue(calls.stream().noneMatch(CompletableFuture::isDone));
            } finally {
                changes.publish("A");
            }
            for(var call:calls) assertEquals(200,call.get(3,TimeUnit.SECONDS).statusCode());
        }
    }
}
