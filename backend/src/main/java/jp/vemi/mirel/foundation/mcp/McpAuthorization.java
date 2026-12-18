package jp.vemi.mirel.foundation.mcp;

import static jp.vemi.mirel.foundation.mcp.McpResourceMetadata.READ;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.security.oauth2.server.authorization.settings.*;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Optional Spring Authorization Server profile for a dedicated, single-resource issuer.
 * No component scanning or automatic endpoint registration.
 */
public final class McpAuthorization {
    private final McpResourceMetadata metadata;
    private final OAuth2AuthorizationService grants;
    private final OAuth2AuthorizationConsentService consents;
    private final RegisteredClientRepository clients;

    public McpAuthorization(McpResourceMetadata metadata, OAuth2AuthorizationService grants,
                            OAuth2AuthorizationConsentService consents, RegisteredClientRepository clients) {
        this.metadata = Objects.requireNonNull(metadata);
        this.grants = Objects.requireNonNull(grants);
        this.consents = Objects.requireNonNull(consents);
        this.clients = Objects.requireNonNull(clients);
    }

    /** Called only by trusted provisioning code. No public registration endpoint. */
    public static RegisteredClient publicClient(String clientId, String callback) {
        if (!clientId.matches("[A-Za-z0-9._-]{1,100}")) throw new IllegalArgumentException("Invalid client ID");
        String redirect = McpResourceMetadata.checked(callback).toASCIIString();
        return RegisteredClient.withId(UUID.randomUUID().toString()).clientId(clientId)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri(redirect).scope(READ)
            .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
            .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(5)).build())
            .build();
    }

    /** Install before the authorization and token endpoint filters, on their dedicated chain. */
    public OncePerRequestFilter resourceGuard() {
        return new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                      FilterChain chain) throws ServletException, IOException {
                String path = request.getRequestURI().substring(request.getContextPath().length());
                boolean authorization = path.equals("/oauth2/authorize");
                boolean consent = authorization && request.getMethod().equals("POST")
                    && request.getParameter("response_type") == null && request.getParameter("state") != null;
                if ((authorization && !consent) || path.equals("/oauth2/token")) {
                    String[] resources = request.getParameterValues("resource");
                    if (resources == null || resources.length != 1 || !metadata.resource().equals(resources[0])) {
                        response.setStatus(400);
                        response.setContentType("application/json");
                        response.setHeader("Cache-Control", "no-store");
                        response.getWriter().write("{\"error\":\"invalid_target\"}");
                        return;
                    }
                }
                chain.doFilter(request, response);
            }
        };
    }

    /** The caller supplies the tenant bound to the approved grant, never a token-request parameter. */
    public void customize(JwtEncodingContext context, String tenant) {
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) return;
        OAuth2Authorization grant = context.getAuthorization();
        OAuth2AuthorizationRequest original = grant == null ? null :
            grant.getAttribute(OAuth2AuthorizationRequest.class.getName());
        if (original == null || !metadata.resource().equals(original.getAdditionalParameters().get("resource"))
                || !Set.of(READ).equals(context.getAuthorizedScopes()) || tenant == null || tenant.isBlank()) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
        }
        // One access token per authorization. No refresh or client credentials grant.
        context.getClaims().id(grant.getId()).audience(List.of(metadata.resource()))
            .claim("client_id", context.getRegisteredClient().getClientId())
            .claim("tenant_id", tenant).claim("scope", READ);
    }

    public boolean active(McpGateway.Actor actor, String grantId) {
        var grant = grants.findById(grantId);
        if (!ownedBy(grant, actor.subject(), actor.tenant()) || !grant.getAccessToken().isActive()) return false;
        var client = clients.findById(grant.getRegisteredClientId());
        return client != null && client.getClientId().equals(actor.client())
            && client.getScopes().containsAll(actor.scopes())
            && grant.getAuthorizedScopes().containsAll(actor.scopes());
    }

    private boolean ownedBy(OAuth2Authorization grant, String subject, String tenant) {
        if (grant == null || !grant.getPrincipalName().equals(subject) || grant.getAccessToken() == null) return false;
        var claims = grant.getAccessToken().getClaims();
        return claims != null && tenant != null && tenant.equals(claims.get("tenant_id"))
            && grant.getId().equals(claims.get("jti"));
    }

    /** Revoke the selected grant and clear remembered consent. Subject and tenant come from the owner session. */
    public boolean revoke(String subject, String tenant, String grantId) {
        var grant = grants.findById(grantId);
        if (!ownedBy(grant, subject, tenant)) return false;
        grants.remove(grant);
        var consent = consents.findById(grant.getRegisteredClientId(), subject);
        if (consent != null) consents.remove(consent);
        return true;
    }
}
