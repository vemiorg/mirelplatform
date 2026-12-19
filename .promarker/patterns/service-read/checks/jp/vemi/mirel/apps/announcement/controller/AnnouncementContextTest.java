package jp.vemi.mirel.apps.announcement.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jp.vemi.mirel.apps.announcement.domain.service.AnnouncementService;
import jp.vemi.mirel.foundation.abst.dao.entity.ApplicationLicense;
import jp.vemi.mirel.foundation.abst.dao.entity.Tenant;
import jp.vemi.mirel.foundation.abst.dao.entity.User;
import jp.vemi.mirel.foundation.abst.dao.repository.ApplicationLicenseRepository;
import jp.vemi.mirel.foundation.abst.dao.repository.TenantRepository;
import jp.vemi.mirel.foundation.abst.dao.repository.UserRepository;
import jp.vemi.mirel.foundation.context.ExecutionContext;
import jp.vemi.mirel.foundation.context.ExecutionContextFilter;
import jp.vemi.mirel.foundation.web.exception.GlobalExceptionHandler;

class AnnouncementContextTest {
    private static final List<String> ROLES = List.of("reader", "editor");
    private final ExecutionContext context = new ExecutionContext();
    private final ExecutionContextFilter filter = new ExecutionContextFilter();
    private final UserRepository users = mock(UserRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final ApplicationLicenseRepository licenses = mock(ApplicationLicenseRepository.class);
    private final AnnouncementService service = mock(AnnouncementService.class);

    @BeforeEach
    void setup() {
        SecurityContextHolder.clearContext();
        ReflectionTestUtils.setField(filter, "executionContext", context);
        ReflectionTestUtils.setField(filter, "userRepository", users);
        ReflectionTestUtils.setField(filter, "tenantRepository", tenants);
        ReflectionTestUtils.setField(filter, "licenseRepository", licenses);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void authenticatedUser() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("u1", "none", "READER"));
        var user = mock(User.class);
        when(user.getUserId()).thenReturn("u1");
        when(user.getRoles()).thenReturn("reader,editor");
        when(user.getTenantId()).thenReturn("t1");
        when(users.findById("u1")).thenReturn(Optional.of(user));
        var tenant = mock(Tenant.class);
        when(tenant.getTenantId()).thenReturn("t1");
        when(tenants.findById("t1")).thenReturn(Optional.of(tenant));
        when(licenses.findEffectiveLicenses(eq("u1"), eq("t1"), any()))
                .thenReturn(List.of(mock(ApplicationLicense.class)));
    }

    private ResultActions unread() throws Exception {
        return MockMvcBuilders.standaloneSetup(new AnnouncementController(service, context))
                .addFilters(filter).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/announcements/unread-count").accept("application/json"));
    }

    @Test
    void passesResolvedIdentityToService() throws Exception {
        authenticatedUser();
        when(service.getUnreadCount("u1", "t1", ROLES)).thenReturn(2L);
        unread().andExpect(status().isOk()).andExpect(jsonPath("$.count").value(2));
        assertEquals(1, context.getEffectiveLicenses().size());
        verify(service).getUnreadCount("u1", "t1", ROLES);
    }

    @Test
    void unauthenticatedRequestSkipsBusinessAndDataAccess() throws Exception {
        unread().andExpect(status().isUnauthorized());
        verifyNoInteractions(service, users, tenants, licenses);
    }

    @Test
    void commonAdviceConvertsAnInvalidArgument() throws Exception {
        authenticatedUser();
        when(service.getUnreadCount("u1", "t1", ROLES)).thenThrow(new IllegalArgumentException("sample"));
        unread().andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0]").value("sample"));
    }
}
