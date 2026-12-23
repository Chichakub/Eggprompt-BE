package com.eggprompt.backend.inventory;

import com.eggprompt.backend.auth.JwtService;
import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.farm.*;
import com.eggprompt.backend.user.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.eggprompt.backend.inventory.InventoryController.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.jpa.hibernate.ddl-auto=none","spring.datasource.hikari.maximum-pool-size=4","spring.datasource.hikari.minimum-idle=0"})
@AutoConfigureMockMvc @Transactional
@EnabledIfEnvironmentVariable(named="EGGPROMPT_DATABASE_TEST",matches="true")
class InventoryDatabaseTests {
 @Autowired InventoryService service;@Autowired JdbcTemplate jdbc;@Autowired FarmRepository farms;
 @Autowired UserRepository users;@Autowired MockMvc mvc;@Autowired JwtService jwt;@Autowired JsonMapper json;
 String farm;User admin;
 String key(){return "iv"+UUID.randomUUID().toString().substring(0,10);}
 User user(String role,String farmId){User u=new User();u.setUsername(key());u.setUserRole(role);u.setFarmId(farmId);u.setPasswordHash("rollback-only-test");u.setActive(true);return users.saveAndFlush(u);}
 @BeforeEach void setup(){
  farm=key();Farm f=new Farm();f.setFarmId(farm);f.setFarmName(farm);f.setOwnerName("Test");f.setAddress("Rollback only");f.setTaxId("0105565012345");f.setContactPhone("0812345678");f.setOperationStartDate(LocalDate.of(2020,1,1));farms.saveAndFlush(f);admin=user("Farm Admin",farm);
 }
 ItemRequest item(String code,String unit){return new ItemRequest(code,"อาหารทดสอบ","อาหารสัตว์",unit,new BigDecimal("5"),null,"คลัง",true);}
 long newItem(){return ((Number)((Map<?,?>)service.saveItem(admin.getUsername(),null,null,item("FEED-1","กก."))).get("id")).longValue();}
 SupplierRequest supplier(){return new SupplierRequest("ผู้จำหน่ายทดสอบ","อาหารสัตว์","ผู้ติดต่อ","0812345678",null,null,null,null,null,null,true);}
 long newSupplier(){return ((Number)((Map<?,?>)service.saveSupplier(admin.getUsername(),null,null,supplier())).get("id")).longValue();}
 MovementRequest receipt(long id,String lot,String qty,Long supplier,UUID key){return new MovementRequest(id,null,"RECEIPT",new BigDecimal(qty),lot,LocalDate.now().plusDays(90),new BigDecimal("20"),supplier,"รับสินค้า",key);}
 long lot(long item){return jdbc.queryForObject("SELECT id FROM public.inventory_lots WHERE item_id=?",Long.class,item);}
 BigDecimal balance(long item){return jdbc.queryForObject("SELECT COALESCE(SUM(qty),0) FROM public.inventory_lots WHERE item_id=?",BigDecimal.class,item);}
 @Test void supplierAndItemPersistAndCanBeReadAfterUpdates(){
  long sid=newSupplier(),id=newItem();service.saveSupplier(admin.getUsername(),null,sid,new SupplierRequest("ชื่อแก้ไข","อาหารสัตว์",null,null,null,null,null,null,null,null,false));
  assertEquals("ชื่อแก้ไข",service.suppliers(admin.getUsername(),null).getFirst().get("name"));
  assertEquals(false,service.suppliers(admin.getUsername(),null).getFirst().get("active"));
  assertEquals("FEED-1",service.items(admin.getUsername(),null).getFirst().get("code"));
  service.saveItem(admin.getUsername(),null,id,item("FEED-EDIT","กก."));assertEquals("FEED-EDIT",service.items(admin.getUsername(),null).getFirst().get("code"));
 }
 @Test void receiptsPreserveSeparateLotsAndIssuesUpdateHistory(){
  long id=newItem(),sid=newSupplier();service.move(admin.getUsername(),null,receipt(id,"LOT-A","10",sid,UUID.randomUUID()));
  long first=lot(id);service.move(admin.getUsername(),null,receipt(id,"LOT-B","5",sid,UUID.randomUUID()));
  service.move(admin.getUsername(),null,new MovementRequest(id,first,"ISSUE",new BigDecimal("3"),null,null,null,null,"โรงเรือน 1",UUID.randomUUID()));
  assertEquals(0,balance(id).compareTo(new BigDecimal("12")));
  assertEquals(2,((List<?>)service.items(admin.getUsername(),null).getFirst().get("lots")).size());
  assertEquals(3,service.movements(admin.getUsername(),null).size());
  assertEquals("ISSUE",service.movements(admin.getUsername(),null).getFirst().get("kind"));
 }
 @Test void repeatedSubmissionDoesNotChangeStockTwice(){
  long id=newItem();var r=receipt(id,"L1","10",null,UUID.randomUUID());service.move(admin.getUsername(),null,r);service.move(admin.getUsername(),null,r);
  assertEquals(0,balance(id).compareTo(new BigDecimal("10")));assertEquals(1,service.movements(admin.getUsername(),null).size());
 }
 @Test void insufficientLotBalanceIsRejectedWithoutChangingStock(){
  long id=newItem();service.move(admin.getUsername(),null,receipt(id,"L1","2",null,UUID.randomUUID()));
  assertThrows(ApiException.class,()->service.move(admin.getUsername(),null,new MovementRequest(id,lot(id),"ISSUE",new BigDecimal("3"),null,null,null,null,"โรงเรือน",UUID.randomUUID())));
  assertEquals(0,balance(id).compareTo(new BigDecimal("2")));assertEquals(1,service.movements(admin.getUsername(),null).size());
 }
 @Test void expiredLotsCannotBeIssued(){
  long id=newItem();service.move(admin.getUsername(),null,receipt(id,"L1","2",null,UUID.randomUUID()));jdbc.update("UPDATE public.inventory_lots SET expiry=? WHERE item_id=?",LocalDate.now().minusDays(1),id);
  assertThrows(ApiException.class,()->service.move(admin.getUsername(),null,new MovementRequest(id,lot(id),"ISSUE",BigDecimal.ONE,null,null,null,null,"โรงเรือน",UUID.randomUUID())));
  assertEquals(0,balance(id).compareTo(new BigDecimal("2")));
 }
 @Test void unitsCannotChangeAfterStockTransactions(){long id=newItem();service.move(admin.getUsername(),null,receipt(id,"L1","2",null,UUID.randomUUID()));assertThrows(ApiException.class,()->service.saveItem(admin.getUsername(),null,id,item("FEED-1","ถุง")));}
 @Test void staffCanReadAndIssueButCannotManageOrReceive(){
  long id=newItem();service.move(admin.getUsername(),null,receipt(id,"L1","2",null,UUID.randomUUID()));User staff=user("Farm Staff",farm);
  assertEquals(1,service.items(staff.getUsername(),null).size());
  assertThrows(ApiException.class,()->service.saveItem(staff.getUsername(),null,null,item("NO","กก.")));
  assertThrows(ApiException.class,()->service.move(staff.getUsername(),null,receipt(id,"L2","2",null,UUID.randomUUID())));
  service.move(staff.getUsername(),null,new MovementRequest(id,lot(id),"ISSUE",BigDecimal.ONE,null,null,null,null,"โรงเรือน",UUID.randomUUID()));assertEquals(0,balance(id).compareTo(BigDecimal.ONE));
 }
 @Test void crossFarmResourceAndScopeAreRejected(){
  long id=newItem();User outsider=user("Super Admin",null);assertThrows(ApiException.class,()->service.items(outsider.getUsername(),null));
  assertThrows(ApiException.class,()->service.items(admin.getUsername(),"OTHER-FARM"));
  assertThrows(ApiException.class,()->service.saveItem(admin.getUsername(),null,id+999999,item("NO","กก.")));
 }
 @Test void differentFarmCannotReadOrModifyOwnedResources(){
  long id=newItem();String other=key();Farm f=new Farm();f.setFarmId(other);f.setFarmName(other);f.setOwnerName("Other farm");f.setAddress("Test");f.setTaxId("0105565012345");f.setContactPhone("0812345678");f.setOperationStartDate(LocalDate.of(2020,1,1));farms.saveAndFlush(f);
  User outsider=user("Farm Admin",other);assertTrue(service.items(outsider.getUsername(),null).isEmpty());
  assertThrows(ApiException.class,()->service.saveItem(outsider.getUsername(),null,id,item("NO","กก.")));
  assertThrows(ApiException.class,()->service.move(outsider.getUsername(),null,receipt(id,"L1","5",null,UUID.randomUUID())));
  assertEquals(0,balance(id).signum());
 }
 @Test void reusedIdempotencyKeyWithDifferentPriceIsRejected(){
  long id=newItem();UUID key=UUID.randomUUID();service.move(admin.getUsername(),null,receipt(id,"L1","10",null,key));
  var changed=new MovementRequest(id,null,"RECEIPT",new BigDecimal("10"),"L1",LocalDate.now().plusDays(90),new BigDecimal("50"),null,"รับสินค้า",key);
  assertThrows(ApiException.class,()->service.move(admin.getUsername(),null,changed));assertEquals(0,balance(id).compareTo(new BigDecimal("10")));
 }
 @Test void httpRequiresAuthenticationAndValidatesNegativeQuantities() throws Exception {
  mvc.perform(get("/v1/inventory/items")).andExpect(status().isUnauthorized());
  mvc.perform(get("/v1/inventory/items").header("Authorization","Bearer "+jwt.generateToken(admin))).andExpect(status().isOk()).andExpect(content().json("[]"));
  long id=newItem();var invalid=new MovementRequest(id,null,"RECEIPT",new BigDecimal("-1"),"L1",null,BigDecimal.ONE,null,"รับ",UUID.randomUUID());
  mvc.perform(post("/v1/inventory/movements").header("Authorization","Bearer "+jwt.generateToken(admin)).contentType("application/json").content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest());
 }
 @Test void httpReturnsExpiryAsAnIsoDateForTheBrowser() throws Exception {
  long id=newItem();service.move(admin.getUsername(),null,receipt(id,"ISO-DATE","2",null,UUID.randomUUID()));
  mvc.perform(get("/v1/inventory/items").header("Authorization","Bearer "+jwt.generateToken(admin)))
   .andExpect(status().isOk()).andExpect(jsonPath("$[0].lots[0].expiry").value(LocalDate.now().plusDays(90).toString()))
   .andExpect(jsonPath("$[0].expiry").value(LocalDate.now().plusDays(90).toString()));
 }
 @Test void supplierSearchMatchesPartialFieldsAndLiteralWildcards() {
  long id=((Number)((Map<?,?>)service.saveSupplier(admin.getUsername(),null,null,
   new SupplierRequest("Feed Alpha 100%_Store","อาหารสัตว์","คุณณัฐ","0812345678","@AlphaLine",null,"0105559012345",null,null,null,true))).get("id")).longValue();
  for(String term:List.of("  FEED alpha  ","คุณณั","081234","ALPHALINE","0105559","100%_")){
   var results=service.suppliers(admin.getUsername(),null,term);assertEquals(1,results.size(),term);assertEquals(id,((Number)results.getFirst().get("id")).longValue());
  }
  assertTrue(service.suppliers(admin.getUsername(),null,"missing supplier").isEmpty());
  assertTrue(service.suppliers(admin.getUsername(),null,"100X_").isEmpty());
  assertTrue(service.suppliers(admin.getUsername(),null,"' OR 1=1 --").isEmpty());
 }
 @Test void supplierSearchHttpValidatesLengthAndDoesNotLeakOtherFarms() throws Exception {
  newSupplier();String token="Bearer "+jwt.generateToken(admin);
  mvc.perform(get("/v1/inventory/suppliers").param("search","ผู้จำหน่าย").header("Authorization",token))
   .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
  mvc.perform(get("/v1/inventory/suppliers").param("search","x".repeat(101)).header("Authorization",token)).andExpect(status().isBadRequest());
  String other=key();Farm f=new Farm();f.setFarmId(other);f.setFarmName(other);f.setOwnerName("Other");f.setAddress("Test");f.setTaxId("0105565012345");f.setContactPhone("0812345678");f.setOperationStartDate(LocalDate.of(2020,1,1));farms.saveAndFlush(f);
  User outsider=user("Farm Admin",other);
  mvc.perform(get("/v1/inventory/suppliers").param("search","ผู้จำหน่าย").header("Authorization","Bearer "+jwt.generateToken(outsider)))
   .andExpect(status().isOk()).andExpect(content().json("[]"));
 }
}
