package jp.vemi.mirel.foundation.mcp;

import java.time.Instant;
import java.util.*;
import java.util.function.*;
import org.springframework.security.oauth2.jwt.*;
import jp.vemi.mirel.foundation.abst.dao.repository.UserTenantRepository;

/** Pilot access-token profile. Supply a trusted signature decoder independent of request parameters. */
public final class McpTokenVerifier implements Function<String, Optional<McpGateway.Actor>> {
    private static final Set<String> ROLES = Set.of("MEMBER", "MANAGER", "OWNER");
    private final JwtDecoder decoder;
    private final String issuer;
    private final String resource;
    private final UserTenantRepository memberships;
    private final BiPredicate<McpGateway.Actor, String> activeGrant;

    public McpTokenVerifier(JwtDecoder decoder, String issuer, String resource,
                            UserTenantRepository memberships,
                            BiPredicate<McpGateway.Actor, String> activeGrant) {
        if (issuer.isBlank() || resource.isBlank()) throw new IllegalArgumentException();
        this.decoder = Objects.requireNonNull(decoder);
        this.issuer = issuer;
        this.resource = resource;
        this.memberships = Objects.requireNonNull(memberships);
        this.activeGrant = Objects.requireNonNull(activeGrant);
    }

    static boolean member(jp.vemi.mirel.foundation.abst.dao.entity.UserTenant row) {
        return Boolean.FALSE.equals(row.getDeleteFlag()) && row.getLeftAt() == null
            && row.getRoleInTenant() != null && ROLES.contains(row.getRoleInTenant());
    }

    @Override public Optional<McpGateway.Actor> apply(String token) {
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (JwtException invalid) {
            return Optional.empty();
        }
        if (!issuer.equals(jwt.getClaimAsString("iss")) || !List.of(resource).equals(jwt.getAudience())
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(Instant.now())) {
            return Optional.empty();
        }
        for (var field : List.of("sub", "tenant_id", "client_id", "jti", "scope")) {
            if (!(jwt.getClaims().get(field) instanceof String value) || value.isBlank()) return Optional.empty();
        }
        var actor = new McpGateway.Actor(jwt.getSubject(), jwt.getClaimAsString("tenant_id"),
            jwt.getClaimAsString("client_id"), Set.copyOf(Arrays.asList(jwt.getClaimAsString("scope").split(" +"))));
        if (!activeGrant.test(actor, jwt.getId())) return Optional.empty();
        return memberships.findByUserIdAndTenantId(actor.subject(), actor.tenant())
            .filter(McpTokenVerifier::member)
            // Generation consent explicitly includes search, describe and validation.
            .map(row -> actor.scopes().equals(Set.of(McpResourceMetadata.GENERATE))
                ? new McpGateway.Actor(actor.subject(), actor.tenant(), actor.client(),
                    Set.of(McpResourceMetadata.READ, McpResourceMetadata.GENERATE)) : actor);
    }
}
