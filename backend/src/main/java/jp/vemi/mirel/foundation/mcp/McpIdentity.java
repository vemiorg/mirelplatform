package jp.vemi.mirel.foundation.mcp;

import java.time.Instant;
import java.util.List;
import jp.vemi.mirel.foundation.abst.dao.repository.*;
import jp.vemi.mirel.foundation.feature.tenant.dto.TenantStatus;
import jp.vemi.mirel.security.jwt.JwtService;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.JwtException;

/** Bridge only for the authorization UI. Web credentials never enter the stored OAuth principal. */
public record McpIdentity(JwtService login, SystemUserRepository accounts, UserRepository users, TenantRepository tenants,
                          UserTenantRepository memberships) {
    public Authentication authorize(String webToken, String selectedTenant) {
        if (webToken == null || webToken.isBlank()) throw denied();
        try {
            var jwt = login.getDecoder().decode(webToken);
            if (!"mirel".equals(jwt.getClaimAsString("iss")) || jwt.hasClaim("client_id")
                    || jwt.hasClaim("scope") || jwt.hasClaim("aud") || jwt.getExpiresAt() == null
                    || !jwt.getExpiresAt().isAfter(Instant.now()) || !(jwt.getClaims().get("roles") instanceof List<?>))
                throw denied();
            var owner = new Owner(jwt.getSubject(), selectedTenant);
            if (!allowed(owner)) throw denied();
            return UsernamePasswordAuthenticationToken.authenticated(owner.name(), null, List.of());
        } catch (JwtException | IllegalArgumentException e) {
            throw denied();
        }
    }

    private static AccessDeniedException denied() { return new AccessDeniedException("MCP access denied"); }

    public boolean allowed(Owner owner) {
        return users.findById(owner.subject()).filter(u -> Boolean.TRUE.equals(u.getIsActive())
                && Boolean.FALSE.equals(u.getDeleteFlag()) && u.getSystemUserId() != null)
            .flatMap(u -> accounts.findById(u.getSystemUserId()))
            .filter(a -> Boolean.TRUE.equals(a.getIsActive()) && Boolean.FALSE.equals(a.getAccountLocked())).isPresent()
            && tenants.findById(owner.tenant()).filter(t -> Boolean.TRUE.equals(t.getIsActive())
                && Boolean.FALSE.equals(t.getDeleteFlag()) && t.getStatus() == TenantStatus.ACTIVE).isPresent()
            && memberships.findByUserIdAndTenantId(owner.subject(), owner.tenant())
                .filter(McpTokenVerifier::member).isPresent();
    }

    /** Spring indexes consent by client and principal name. Keep the tenant in that key. */
    public record Owner(String subject, String tenant) {
        public Owner {
            if (!valid(subject) || !valid(tenant)) throw new IllegalArgumentException("Invalid MCP owner");
        }
        private static boolean valid(String id) { return id != null && id.matches("[A-Za-z0-9_.-]{1,36}"); }
        public String name() { return subject + "@" + tenant; }
        static Owner parse(String name) {
            int separator = name.indexOf('@');
            if (separator < 1) throw new IllegalArgumentException("Missing tenant");
            return new Owner(name.substring(0, separator), name.substring(separator + 1));
        }
    }
}
