package com.eggprompt.backend.user;

import com.eggprompt.backend.exception.ApiException;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserProfileTests {
    private User account(String role) {
        User user=new User();user.setUserId(7);user.setUsername("profile.staff");
        user.setUserRole(role);user.setActive(true);user.setUserCode("USR-000007");return user;
    }
    private UserService service(User user,UserRepository repo) {
        when(repo.findByUsernameAndDeletedAtIsNull(user.getUsername())).thenReturn(Optional.of(user));
        when(repo.findByIdForUpdate(user.getUserId())).thenReturn(Optional.of(user));
        return new UserService(repo);
    }
    @Test void requestValidationAllowsMissingEmailButRejectsMalformedEmail() {
        try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator=factory.getValidator();
            assertTrue(validator.validate(new EditProfileRequest("Test Staff",null,"0812345678")).isEmpty());
            assertTrue(validator.validate(new EditProfileRequest("Test Staff","  ","0812345678")).isEmpty());
            assertTrue(validator.validate(new EditProfileRequest("Test Staff","invalid","0812345678")).stream().anyMatch(v->v.getPropertyPath().toString().equals("email")));
        }
    }
    @Test void staffProfilesAllowMissingEmailAndRetainTheirUserCode() {
        for(String role:java.util.List.of("Farm Staff","Finance Staff")) {
            User user=account(role);UserRepository repo=mock(UserRepository.class);
            var response=service(user,repo).updateMyProfile(user.getUsername(),new EditProfileRequest("Test Staff","  ","0812345678"));
            assertNull(response.email());assertEquals("Test Staff",response.fullName());
            assertEquals("USR-000007",response.userCode());
            verify(repo,never()).existsByEmailNormalizedAndUserIdNot(any(),any());
        }
    }
    @Test void adminsStillRequireEmail() {
        for(String role:java.util.List.of("Farm Admin","Super Admin")) {
            User user=account(role);UserRepository repo=mock(UserRepository.class);
            assertEquals("กรุณากรอกอีเมล",assertThrows(ApiException.class,()->service(user,repo).updateMyProfile(user.getUsername(),new EditProfileRequest("Test Admin",null,"0812345678"))).getMessage());
            verify(repo,never()).saveAndFlush(any());
        }
    }
    @Test void providedEmailIsNormalizedAndCheckedForDuplicates() {
        User user=account("Farm Staff");UserRepository repo=mock(UserRepository.class);
        when(repo.existsByEmailNormalizedAndUserIdNot("staff@example.com",7)).thenReturn(true);
        assertThrows(ApiException.class,()->service(user,repo).updateMyProfile(user.getUsername(),new EditProfileRequest("Test Staff"," Staff@Example.com ","0812345678")));
        verify(repo,never()).saveAndFlush(any());
    }
    @Test void fullNameRemainsRequired() {
        User user=account("Farm Staff");UserRepository repo=mock(UserRepository.class);
        assertThrows(ApiException.class,()->service(user,repo).updateMyProfile(user.getUsername(),new EditProfileRequest(" ",null,"0812345678")));
        verify(repo,never()).saveAndFlush(any());
    }
}
