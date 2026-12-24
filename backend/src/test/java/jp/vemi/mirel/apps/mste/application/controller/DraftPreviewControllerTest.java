package jp.vemi.mirel.apps.mste.application.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import jp.vemi.mirel.apps.mste.mcp.DraftRegistry;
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

    @Test void previewAuditCannotInjectLogLines() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DraftPreviewController.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var request = new MockHttpServletRequest();
            request.setContent(new byte[2]);
            var response = new Config().controller().preview(request, () -> "alice\r\nforged");
            assertEquals(200, response.getStatusCode().value());
            assertEquals(1, appender.list.size());
            String message = appender.list.getFirst().getFormattedMessage();
            assertFalse(message.contains("\r"));
            assertFalse(message.contains("\n"));
            assertTrue(message.contains("actor=alice  forged"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test void submissionHttpChecksMembershipBeforeWorkerAndReturnsOnlyReceipt() throws Exception {
        var registry = mock(DraftRegistry.class);
        var httpController = new Config().controller();
        ReflectionTestUtils.setField(httpController,"registry",registry);
        var mvc = MockMvcBuilders.standaloneSetup(httpController).build();
        var request = post("/apps/mste/authoring/drafts").principal(() -> "alice")
            .contentType("application/json").content("{}")
            .header("X-Tenant-ID","tenant").header("X-ProMarker-Source","org/app@"+"a".repeat(40))
            .header("X-ProMarker-Serial","261219A").header("X-ProMarker-Request","b".repeat(64))
            .header("X-ProMarker-Output","c".repeat(64));
        int before = calls.get();
        mvc.perform(request).andExpect(status().isForbidden());
        assertEquals(before,calls.get());
        when(registry.allowed(any())).thenReturn(true);
        when(registry.submit(any(),any(),any())).thenThrow(new DraftRegistry.Conflict())
            .thenReturn(new ObjectMapper().createObjectNode().put("mode","submitted"));
        mvc.perform(request).andExpect(status().isConflict());
        mvc.perform(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(jsonPath("$.data.mode").value("submitted")).andExpect(jsonPath("$.data.outputs").doesNotExist());
        assertEquals(before+2,calls.get());
    }
}
