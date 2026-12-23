package com.eggprompt.backend.auth;

import com.eggprompt.backend.user.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.jpa.hibernate.ddl-auto=none","spring.datasource.hikari.maximum-pool-size=2","spring.datasource.hikari.minimum-idle=0"})
@AutoConfigureMockMvc @Transactional
@EnabledIfEnvironmentVariable(named="EGGPROMPT_DATABASE_TEST",matches="true")
class RevokedTokenDatabaseTests {
 @Autowired JdbcTemplate jdbc;@Autowired UserRepository users;@Autowired JwtService jwt;@Autowired MockMvc mvc;@Autowired RevokedTokenStore store;
 @Test void browserRolesHaveNoDirectPrivilegesAndRlsIsEnabled(){
  assertTrue(jdbc.queryForObject("SELECT relrowsecurity FROM pg_class WHERE oid='public.revoked_tokens'::regclass",Boolean.class));
  for(String role:new String[]{"anon","authenticated"})for(String privilege:new String[]{"SELECT","INSERT","UPDATE","DELETE","TRUNCATE"})
   assertFalse(jdbc.queryForObject("SELECT has_table_privilege(?,'public.revoked_tokens',?)",Boolean.class,role,privilege));
 }
 @Test void logoutPersistsRevocationAndRejectsTheOldSession() throws Exception {
  User u=new User();u.setUsername("rlstest"+UUID.randomUUID().toString().substring(0,10));u.setUserRole("Super Admin");u.setPasswordHash("rollback-only-test");u.setActive(true);u=users.saveAndFlush(u);
  String token=jwt.generateToken(u);
  assertFalse(store.isRevoked(token));
  mvc.perform(get("/v1/auth/me").header("Authorization","Bearer "+token)).andExpect(status().isOk());
  mvc.perform(post("/v1/auth/logout").header("Authorization","Bearer "+token)).andExpect(status().is2xxSuccessful());
  assertTrue(store.isRevoked(token));
  mvc.perform(get("/v1/auth/me").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
 }
}
