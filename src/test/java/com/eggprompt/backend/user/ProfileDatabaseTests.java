package com.eggprompt.backend.user;

import com.eggprompt.backend.farm.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.jpa.hibernate.ddl-auto=none","spring.datasource.hikari.maximum-pool-size=2","spring.datasource.hikari.minimum-idle=0"})
@Transactional
@EnabledIfEnvironmentVariable(named="EGGPROMPT_DATABASE_TEST",matches="true")
class ProfileDatabaseTests {
    @Autowired UserRepository users;
    @Autowired UserService profiles;
    @Autowired FarmRepository farms;
    @Autowired AdminFarmService listing;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    String key(){return "profile"+UUID.randomUUID().toString().substring(0,8);}
    User user(String key,String role,String farmId){
        User u=new User();u.setUsername(key);u.setUserRole(role);u.setFarmId(farmId);
        u.setActive(true);u.setPasswordHash("rollback-only-test");return users.saveAndFlush(u);
    }
    Farm farm(String id){
        Farm f=new Farm();f.setFarmId(id);f.setFarmName(id);f.setAddress("Rollback-only test address");
        f.setOwnerName("Rollback test");f.setContactPhone("0812345678");f.setTaxId("0105565012345");
        f.setFarmRegistrationNumber(id);f.setOperationStartDate(LocalDate.of(2024,1,1));return farms.saveAndFlush(f);
    }
    @Test void databaseGeneratesUserCodeAndHibernateReturnsItImmediately(){
        User u=user(key(),"Super Admin",null);
        assertEquals("USR-"+String.format("%06d",u.getUserId()),u.getUserCode());
        int id=u.getUserId();entityManager.clear();
        assertEquals("USR-"+String.format("%06d",id),users.findById(id).orElseThrow().getUserCode());
    }
    @Test void staffProfilePersistsWithoutEmail(){
        Farm f=farm(key());User u=user(key(),"Farm Staff",f.getFarmId());
        String code=u.getUserCode();
        profiles.updateMyProfile(u.getUsername(),new EditProfileRequest("Profile Staff",null,"0812345678"));
        entityManager.flush();entityManager.clear();User saved=users.findById(u.getUserId()).orElseThrow();
        assertNull(saved.getEmail());assertEquals("Profile Staff",saved.getFullName());assertEquals(code,saved.getUserCode());
    }
    @Test void realFarmPagesUseCreationTimeInsteadOfTheFarmId(){
        String k=key();User actor=user(key(),"Super Admin",null);
        Farm older=farm(k+"z"),newer=farm(k+"a");
        jdbc.update("update public.farms set created_at=timestamp '2020-01-01 00:00:00' where farm_id=?",older.getFarmId());
        jdbc.update("update public.farms set created_at=timestamp '2026-01-01 00:00:00' where farm_id=?",newer.getFarmId());
        var page=listing.list(actor.getUsername(),k,"all",0,10);
        assertEquals(2,page.totalElements());assertEquals(newer.getFarmId(),page.content().getFirst().farmId());
        assertEquals(older.getFarmId(),page.content().get(1).farmId());
    }
}
