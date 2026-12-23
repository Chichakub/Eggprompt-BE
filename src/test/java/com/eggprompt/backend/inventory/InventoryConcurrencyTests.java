package com.eggprompt.backend.inventory;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.farm.*;
import com.eggprompt.backend.user.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import static com.eggprompt.backend.inventory.InventoryController.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.jpa.hibernate.ddl-auto=none","spring.datasource.hikari.maximum-pool-size=4","spring.datasource.hikari.minimum-idle=0"})
@EnabledIfEnvironmentVariable(named="EGGPROMPT_DATABASE_TEST",matches="true")
class InventoryConcurrencyTests {
 @Autowired InventoryService service;@Autowired JdbcTemplate jdbc;@Autowired FarmRepository farms;@Autowired UserRepository users;@Autowired PlatformTransactionManager manager;
 String farm,username;long item,lot;int userId;
 @BeforeEach void setup(){new TransactionTemplate(manager).execute(s->{
  farm="ic"+UUID.randomUUID().toString().substring(0,10);username=farm;
  Farm f=new Farm();f.setFarmId(farm);f.setFarmName(farm);f.setOwnerName("Concurrent test");f.setAddress("Temporary test");f.setTaxId("0105565012345");f.setContactPhone("0812345678");f.setOperationStartDate(LocalDate.of(2020,1,1));farms.saveAndFlush(f);
  User u=new User();u.setUsername(username);u.setUserRole("Farm Admin");u.setFarmId(farm);u.setPasswordHash("test-only");u.setActive(true);userId=users.saveAndFlush(u).getUserId();
  item=((Number)((Map<?,?>)service.saveItem(username,null,null,new ItemRequest("CONCURRENT","Concurrency test","อาหารสัตว์","กก.",BigDecimal.ZERO,null,null,true))).get("id")).longValue();
  service.move(username,null,new MovementRequest(item,null,"RECEIPT",new BigDecimal("10"),"L1",null,BigDecimal.ONE,null,"initial stock",UUID.randomUUID()));
  lot=jdbc.queryForObject("SELECT id FROM public.inventory_lots WHERE item_id=?",Long.class,item);return null;
 });}
 @AfterEach void cleanup(){if(farm==null)return;new TransactionTemplate(manager).execute(s->{jdbc.update("DELETE FROM public.inventory_movements WHERE farm_id=?",farm);jdbc.update("DELETE FROM public.inventory_lots WHERE farm_id=?",farm);jdbc.update("DELETE FROM public.inventory_items WHERE farm_id=?",farm);jdbc.update("DELETE FROM public.users WHERE user_id=? AND username=?",userId,username);jdbc.update("DELETE FROM public.farms WHERE farm_id=?",farm);return null;});}
 void race(Callable<Boolean> first,Callable<Boolean> second,int expected) throws Exception {
  var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
  try{var a=pool.submit(()->{start.await();return first.call();});var b=pool.submit(()->{start.await();return second.call();});start.countDown();int successes=(a.get(30,TimeUnit.SECONDS)?1:0)+(b.get(30,TimeUnit.SECONDS)?1:0);assertEquals(expected,successes);}finally{pool.shutdownNow();}
 }
 boolean issue(UUID key){try{service.move(username,null,new MovementRequest(item,lot,"ISSUE",new BigDecimal("7"),null,null,null,null,"concurrent issue",key));return true;}catch(ApiException e){assertEquals(409,e.getStatus().value());return false;}}
 @Test void concurrentIssuesCannotOverdrawTheSameLot() throws Exception {race(()->issue(UUID.randomUUID()),()->issue(UUID.randomUUID()),1);assertEquals(0,jdbc.queryForObject("SELECT qty FROM public.inventory_lots WHERE id=?",BigDecimal.class,lot).compareTo(new BigDecimal("3")));}
 @Test void concurrentDuplicateRetriesCreateOnlyOneMovement() throws Exception {UUID key=UUID.randomUUID();race(()->issue(key),()->issue(key),2);assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM public.inventory_movements WHERE request_key=?",Integer.class,key));assertEquals(0,jdbc.queryForObject("SELECT qty FROM public.inventory_lots WHERE id=?",BigDecimal.class,lot).compareTo(new BigDecimal("3")));}
}
