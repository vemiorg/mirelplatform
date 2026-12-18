package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import jp.vemi.mirel.security.LoginCookies;
import org.junit.jupiter.api.Test;

class McpCookieTest {
    @Test void alwaysSecureEvenBehindTlsTermination() {
        for (var name : java.util.List.of("accessToken", "refreshToken")) {
            var cookie = LoginCookies.create(name, "sample", 60);
            assertTrue(cookie.getSecure());
            assertTrue(cookie.isHttpOnly());
            assertEquals("Lax", cookie.getAttribute("SameSite"));
            assertEquals("/", cookie.getPath());
            var clear = LoginCookies.create(name, "", 0);
            assertTrue(clear.getSecure());
            assertEquals(0, clear.getMaxAge());
        }
    }
}
