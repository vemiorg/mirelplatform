package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import jp.vemi.mirel.security.LoginCookies;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class McpCookieTest {
    @Test void secureTransportAndCloudTerminationProtectBothCookies() {
        for (var name : java.util.List.of("accessToken", "refreshToken")) {
            var request = new MockHttpServletRequest();
            request.setSecure(true);
            var cookie = LoginCookies.create(request, name, "sample", 60);
            assertTrue(cookie.getSecure());
            assertTrue(cookie.isHttpOnly());
            assertEquals("Lax", cookie.getAttribute("SameSite"));
            assertEquals("/", cookie.getPath());
            request.setSecure(false);
            assertFalse(LoginCookies.create(request, name, "sample", 60).getSecure());
            request.getServletContext().getSessionCookieConfig().setSecure(true);
            var clear = LoginCookies.create(request, name, "", 0);
            assertTrue(clear.getSecure());
            assertEquals(0, clear.getMaxAge());
        }
    }
}
