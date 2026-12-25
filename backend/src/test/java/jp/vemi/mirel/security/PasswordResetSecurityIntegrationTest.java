package jp.vemi.mirel.security;

import jp.vemi.mirel.foundation.abst.dao.entity.SystemUser;
import jp.vemi.mirel.foundation.abst.dao.repository.SystemUserRepository;
import jp.vemi.mirel.foundation.service.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.main.allow-bean-definition-overriding=true",
        "auth.method=jwt",
        "auth.jwt.enabled=true",
        "mipla2.security.api.enabled=true",
        "mipla2.security.api.csrf-enabled=false",
        "mira.ai.provider=mock",
        "mira.ai.mock.enabled=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("e2e")
@Transactional
class PasswordResetSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SystemUserRepository systemUserRepository;

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private EmailService emailService;

    @Test
    void anonymousRequestSendsPasswordResetEmail() throws Exception {
        String email = "password-reset-security@example.com";
        SystemUser user = new SystemUser();
        user.setId(UUID.randomUUID());
        user.setUsername("password-reset-security");
        user.setEmail(email);
        user.setPasswordHash("dummy");
        user.setEmailVerified(true);
        user.setIsActive(true);
        systemUserRepository.save(user);

        mockMvc.perform(post("/auth/password-reset-request")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"password-reset-security@example.com"}
                        """))
                .andExpect(status().isOk());

        verify(emailService).sendTemplateEmail(eq(email), anyString(), eq("password-reset-link"), anyMap());
    }

    @ParameterizedTest
    @CsvSource({ "false,false,false", "true,false,false", "true,true,true" })
    void anonymousRequestForIneligibleAccountReturnsGenericSuccess(boolean exists, boolean active, boolean locked)
            throws Exception {
        String email = "ineligible-reset@example.com";
        if (exists) {
            SystemUser user = new SystemUser();
            user.setId(UUID.randomUUID());
            user.setUsername("ineligible-reset");
            user.setEmail(email);
            user.setPasswordHash("dummy");
            user.setEmailVerified(true);
            user.setIsActive(active);
            user.setAccountLocked(locked);
            systemUserRepository.save(user);
        }

        mockMvc.perform(post("/auth/password-reset-request")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"ineligible-reset@example.com"}
                        """))
                .andExpect(status().isOk())
                .andExpect(content().string("Password reset email sent"));

        verifyNoInteractions(emailService);
    }
}
