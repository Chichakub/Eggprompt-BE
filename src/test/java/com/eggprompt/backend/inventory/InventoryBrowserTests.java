package com.eggprompt.backend.inventory;

import com.eggprompt.backend.auth.JwtService;
import com.eggprompt.backend.farm.*;
import com.eggprompt.backend.user.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT,properties={"server.port=8094","spring.jpa.hibernate.ddl-auto=none","spring.datasource.hikari.maximum-pool-size=2","spring.datasource.hikari.minimum-idle=0"})
@EnabledIfEnvironmentVariable(named="EGGPROMPT_BROWSER_TEST",matches="true")
class InventoryBrowserTests {
 @Autowired FarmRepository farms;@Autowired UserRepository users;@Autowired JwtService jwt;@Autowired JdbcTemplate jdbc;
 @Test void browserUsesRealApiAndPersistsAfterReload() throws Exception {
  String key="ib"+UUID.randomUUID().toString().substring(0,10);Integer userId=null;
  try{
   Farm f=new Farm();f.setFarmId(key);f.setFarmName(key);f.setOwnerName("Browser test");f.setAddress("Temporary verification");f.setTaxId("0105565012345");f.setContactPhone("0812345678");f.setOperationStartDate(LocalDate.of(2020,1,1));farms.saveAndFlush(f);
   User u=new User();u.setUsername(key);u.setUserRole("Farm Admin");u.setFarmId(key);u.setPasswordHash("test-only");u.setActive(true);u=users.saveAndFlush(u);userId=u.getUserId();
   var pb=new ProcessBuilder("node",System.getenv().getOrDefault("EGGPROMPT_BROWSER_SCRIPT","../Eggprompt-FE/scripts/verification/inventory.cjs"));pb.environment().put("INVENTORY_TEST_TOKEN",jwt.generateToken(u));pb.environment().put("INVENTORY_TEST_FARM",key);pb.redirectErrorStream(true);pb.redirectOutput(new java.io.File("/tmp/inventory-browser-result.log"));
   var process=pb.start();boolean finished=process.waitFor(100,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();assertTrue(finished,"Browser verification timed out");assertEquals(0,process.exitValue(),"See /tmp/inventory-browser-result.log");
  }finally{
   jdbc.update("DELETE FROM public.inventory_movements WHERE farm_id=?",key);jdbc.update("DELETE FROM public.inventory_lots WHERE farm_id=?",key);jdbc.update("DELETE FROM public.inventory_items WHERE farm_id=?",key);jdbc.update("DELETE FROM public.inventory_suppliers WHERE farm_id=?",key);
   if(userId!=null)jdbc.update("DELETE FROM public.users WHERE user_id=? AND username=?",userId,key);jdbc.update("DELETE FROM public.farms WHERE farm_id=?",key);
  }
 }
}
