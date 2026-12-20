package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import jp.vemi.mirel.foundation.service.EmailService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.*;
import java.util.*;

class WorkflowBoundaryTest {
    @Test
    void membershipRolesCoverTheAdministrationFormAndBootstrapWithoutGuests() {
        for (String role : List.of("ADMIN", "OWNER", "MANAGER")) {
            assertThat(memberRole(role)).isTrue();
            assertThat(new Person("id", "n", role, List.of()).approver()).isTrue();
        }
        for (String role : List.of("USER", "MEMBER")) {
            assertThat(memberRole(role)).isTrue();
            assertThat(managerRole(role)).isFalse();
            assertThat(new Person("id", "n", role, List.of()).approver()).isFalse();
        }
        assertThat(memberRole(null)).isFalse();
        assertThat(memberRole("GUEST")).isFalse();
        assertThat(memberRole("unknown")).isFalse();
    }

    @Test
    void apiUsesOnlyAuthenticatedWebSubjectAndSelectedTenant() {
        var service = mock(WorkflowService.class);
        var directory = mock(WorkflowDirectory.class);
        var actor = new Actor("t", "a", false);
        when(directory.actor("t", "a")).thenReturn(actor);
        var api = new WorkflowController(service, directory);
        var jwt =
                Jwt.withTokenValue("sample")
                        .header("alg", "test")
                        .subject("a")
                        .issuer("mirel")
                        .claim("roles", List.of("USER"))
                        .expiresAt(Instant.now().plusSeconds(60));
        assertThatThrownBy(() -> api.home(() -> "a", "t"))
                .isInstanceOf(AccessDeniedException.class);
        api.home(new JwtAuthenticationToken(jwt.build(), List.of()), "t");
        verify(service).home(actor);
        assertThatThrownBy(
                        () ->
                                api.home(
                                        new JwtAuthenticationToken(
                                                jwt.claim("client_id", "cli").build(), List.of()),
                                        "t"))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoMoreInteractions(service);
    }

    @Test
    @SuppressWarnings("unchecked")
    void otpIsSingleUseAndBoundToActionAndAnswers() {
        var dir = mock(WorkflowDirectory.class);
        var store = new WorkflowStore(mock(WorkflowRepository.class), new ObjectMapper());
        ObjectProvider<StringRedisTemplate> redis = mock(ObjectProvider.class);
        ObjectProvider<EmailService> mail = mock(ObjectProvider.class);
        var client = mock(StringRedisTemplate.class);
        var sender = mock(EmailService.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.getObject()).thenReturn(client);
        when(mail.getObject()).thenReturn(sender);
        when(client.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), eq(Duration.ofMinutes(1)))).thenReturn(true);
        var a = new Actor("t", "a", false);
        when(dir.email(a)).thenReturn("test@example.invalid");
        var confirmation = new WorkflowConfirmation(dir, store, redis, mail);
        var id = UUID.randomUUID();
        confirmation.check(
                a,
                new Command(id, Action.APPROVE, "ticket", 1, null, "comment", true, null, null),
                true);
        var body = ArgumentCaptor.forClass(String.class);
        verify(sender).sendPlainTextEmail(anyString(), anyString(), body.capture());
        var code = body.getValue().substring(body.getValue().length() - 8);
        var digest = ArgumentCaptor.forClass(String.class);
        verify(values).set(anyString(), digest.capture(), eq(Duration.ofMinutes(5)));
        when(values.getAndDelete(anyString())).thenReturn(digest.getValue(), (String) null);
        var cmd = new Command(id, Action.APPROVE, "ticket", 1, null, "comment", true, null, code);
        confirmation.check(a, cmd, false);
        assertThatThrownBy(() -> confirmation.check(a, cmd, false)).isInstanceOf(Invalid.class);
        when(values.getAndDelete(anyString())).thenReturn(digest.getValue());
        assertThatThrownBy(
                        () ->
                                confirmation.check(
                                        a,
                                        new Command(
                                                id,
                                                Action.APPROVE,
                                                "ticket",
                                                1,
                                                null,
                                                "changed",
                                                true,
                                                null,
                                                code),
                                        false))
                .isInstanceOf(Invalid.class);
    }
}
