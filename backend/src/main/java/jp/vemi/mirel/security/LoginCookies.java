package jp.vemi.mirel.security;

import jakarta.servlet.http.Cookie;

/** Keep cookie attributes identical on issue, refresh and logout. */
public final class LoginCookies {
    private LoginCookies() {}

    public static Cookie create(String name, String value, int age) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(true);
        cookie.setAttribute("SameSite", "Lax");
        cookie.setPath("/");
        cookie.setMaxAge(age);
        return cookie;
    }
}
