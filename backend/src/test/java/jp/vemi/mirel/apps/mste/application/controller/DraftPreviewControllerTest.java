package jp.vemi.mirel.apps.mste.application.controller;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.beans.factory.annotation.Autowired;

@SpringJUnitConfig
class DraftPreviewControllerTest {
    private static final AtomicInteger calls = new AtomicInteger();
    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean DraftPreviewController controller() {
            return new DraftPreviewController(new ObjectMapper()) {
                @Override byte[] execute(byte[] raw) throws TimeoutException {
                    calls.incrementAndGet();
                    if (raw.length == 0) throw new TimeoutException();
                    if (raw.length == 1) return "{\"error\":\"invalid_inputs\"}".getBytes();
                    return "{\"mode\":\"draft\",\"outputs\":{}}".getBytes();
                }
            };
        }
    }
    @Autowired DraftPreviewController controller;

    @Test @WithMockUser(roles="USER")
    void cannotPreviewAsConsumer() {
        int before = calls.get();
        assertThrows(AccessDeniedException.class,
            () -> controller.preview(new MockHttpServletRequest(), () -> "consumer"));
        assertThrows(AccessDeniedException.class,
            () -> controller.submit(new MockHttpServletRequest(), () -> "consumer","t","s","v","r","o"));
        assertEquals(before, calls.get());
    }

    @Test @WithMockUser(roles="ADMIN")
    void limitsErrorsAndNoStore() throws Exception {
        var request = new MockHttpServletRequest();
        assertEquals(404, controller.submit(request, () -> "admin","t","s","v","r","o").getStatusCode().value());
        request.setContent(new byte[jp.vemi.mirel.apps.mste.mcp.DraftWorker.REQUEST_LIMIT + 1]);
        assertEquals(413, controller.preview(request, () -> "admin").getStatusCode().value());
        for (int i=0; i<3; i++) {
            request = new MockHttpServletRequest();
            request.setContent(new byte[i]);
            var response = controller.preview(request, () -> "admin");
            assertEquals(new int[]{504,422,200}[i], response.getStatusCode().value());
            assertEquals("no-store", response.getHeaders().getCacheControl());
        }
    }
}
