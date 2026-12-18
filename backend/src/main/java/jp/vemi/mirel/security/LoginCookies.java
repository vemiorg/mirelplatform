package jp.vemi.mirel.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/** Keep cookie attributes identical on issue, refresh and logout. */
public final class LoginCookies {
    private LoginCookies() {}

    public static Cookie create(HttpServletRequest request, String name, String value, int age) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(request.isSecure() || request.getServletContext().getSessionCookieConfig().isSecure());
        cookie.setAttribute("SameSite", "Lax");
        cookie.setPath("/");
        cookie.setMaxAge(age);
        return cookie;
    }
}
