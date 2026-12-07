package com.formagent.api;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class MedicalPolicyTest {
    @Test void liveMustHaveCurrentAuthorization(){
        JdbcTemplate db=mock(JdbcTemplate.class);
        UUID subject=UUID.randomUUID();
        var policy=new MedicalPolicyController(db,new MockEnvironment().withProperty("formagent.auth.model-mode","live"));
        when(db.queryForObject(anyString(),eq(Long.class),eq(subject))).thenReturn(0L);
        assertEquals(403,assertThrows(ResponseStatusException.class,()->policy.checkSubject(subject)).getStatusCode().value());
        when(db.queryForObject(anyString(),eq(Long.class),eq(subject))).thenReturn(1L);
        assertDoesNotThrow(()->policy.checkSubject(subject));
    }
    @Test void mockDoesNotRequireCloud(){
        JdbcTemplate db=mock(JdbcTemplate.class);
        var policy=new MedicalPolicyController(db,new MockEnvironment());
        policy.checkSubject(UUID.randomUUID());
        verifyNoInteractions(db);
    }
    @Test void inputScreen(){
        assertTrue(MedicalInputScreen.hasIdentifiers("Patient Name: Demo"));
        assertFalse(MedicalInputScreen.hasIdentifiers("Subject: DEMO01"));
    }
}
