package jp.vemi.mirel.foundation.mcp;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.HtmlUtils;

/** Opt-in browser flow on the dedicated issuer. No automatic registration. */
public final class McpWeb extends OncePerRequestFilter {
    private static final String AUTHORIZE = "/oauth2/authorize";
    private static final String CONSENT = "/mcp/consent";
    private static final String CONNECTIONS = "/mcp/connections";
    private static final String RESUME = "/mcp/resume";
    private static final String PENDING = McpWeb.class.getName() + ".pending";
    private static final Set<String> PAGES = Set.of(AUTHORIZE, CONSENT, CONNECTIONS, RESUME);
    private static final RequestMatcher POST_AUTH = PathPatternRequestMatcher.withDefaults()
        .matcher(org.springframework.http.HttpMethod.POST, AUTHORIZE);
    private static final RequestMatcher POST_DISCONNECT = PathPatternRequestMatcher.withDefaults()
        .matcher(org.springframework.http.HttpMethod.POST, CONNECTIONS);
    private static final List<String> FIELDS = List.of("client_id", "redirect_uri", "response_type",
        "code_challenge", "code_challenge_method", "scope", "state", "resource");
    private final McpIdentity identity;
    private final McpConnections connections;
    private final OAuth2AuthorizationService grants;
    private final RegisteredClientRepository clients;
    private final McpResourceMetadata metadata;
    // The authorization-server configurer exempts protocol endpoints from the default CSRF filter.
    private final CsrfFilter browserCsrf = new CsrfFilter(new HttpSessionCsrfTokenRepository());

    public McpWeb(McpIdentity identity, McpConnections connections, OAuth2AuthorizationService grants,
                  RegisteredClientRepository clients, McpResourceMetadata metadata) {
        this.identity = identity;
        this.connections = connections;
        this.grants = grants;
        this.clients = clients;
        this.metadata = metadata;
    }

    public SecurityFilterChain chain(HttpSecurity http, McpAuthorization profile) throws Exception {
        // A denied consent must terminate here, never retry through the application login manager.
        http.getSharedObject(AuthenticationManagerBuilder.class).parentAuthenticationManager(null);
        var as = OAuth2AuthorizationServerConfigurer.authorizationServer();
        var endpoints = as.getEndpointsMatcher();
        return http.securityMatcher(req -> endpoints.matches(req) || PAGES.contains(path(req)))
            .with(as, c -> c.authorizationEndpoint(a -> a.consentPage(metadata.issuer() + CONSENT)))
            .addFilterBefore(profile.resourceGuard(), CsrfFilter.class)
            .addFilterBefore(this, CsrfFilter.class)
            .authorizeHttpRequests(r -> r.anyRequest().authenticated()).build();
    }

    private static String path(HttpServletRequest req) {
        return req.getRequestURI().substring(req.getContextPath().length());
    }

    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!PAGES.contains(path(req))) {
            if (AUTHORIZE.equals(req.getServletPath() + Objects.toString(req.getPathInfo(), ""))) {
                res.setStatus(400);
                return;
            }
            chain.doFilter(req, res);
            return;
        }
        res.setHeader("Cache-Control", "no-store");
        // Chromium sends Origin: null on form POST with no-referrer. Keep the origin for same-site forms.
        res.setHeader("Referrer-Policy", "same-origin");
        if ("POST".equals(req.getMethod()) && req.getHeader("Origin") != null) {
            var issuer = java.net.URI.create(metadata.issuer());
            String origin = issuer.getScheme() + "://" + issuer.getRawAuthority();
            if (!Collections.list(req.getHeaders("Origin")).equals(List.of(origin))) {
                res.setStatus(403);
                return;
            }
        }
        res.setHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");
        browserCsrf.doFilter(req, res, (request, response) -> {
            try {
                handle(req, res, chain);
            } catch (AccessDeniedException denied) {
                res.setStatus(403);
            } catch (IllegalArgumentException invalid) {
                res.setStatus(400);
            }
        });
    }

    private void handle(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        var cookies = Arrays.stream(req.getCookies() == null ? new Cookie[0] : req.getCookies())
            .filter(c -> "accessToken".equals(c.getName())).toList();
        if (cookies.size() > 1) throw new AccessDeniedException("Ambiguous login");
        String token = cookies.isEmpty() ? null : cookies.getFirst().getValue();
        if ("GET".equals(req.getMethod()) && RESUME.equals(path(req))) {
            resume(req, res, token);
            return;
        }
        try {
            identity.subject(token);
        } catch (AccessDeniedException missing) {
            if ("GET".equals(req.getMethod()) && AUTHORIZE.equals(path(req))) {
                validate(req);
                var target = org.springframework.web.util.UriComponentsBuilder.fromPath(req.getContextPath() + AUTHORIZE);
                for (var field : FIELDS) target.queryParam(field, "{" + field + "}");
                var values = new LinkedHashMap<String, String>();
                for (var field : FIELDS) values.put(field, one(req, field));
                String nonce = UUID.randomUUID().toString();
                req.getSession().setAttribute(PENDING, List.of(nonce, Long.toString(System.currentTimeMillis()),
                    target.encode().buildAndExpand(values).toUriString()));
                res.setStatus(303);
                res.setHeader("Location", "/login?mcp=" + nonce);
                return;
            }
            res.setStatus(401);
            page(res, "ログインが必要です", "mirel にログインしてから、もう一度接続してください。");
            return;
        }

        if ("GET".equals(req.getMethod())) {
            switch (path(req)) {
                case AUTHORIZE -> select(req, res, token);
                case CONSENT -> consent(req, res, token);
                case CONNECTIONS -> list(req, res, token);
                default -> throw new IllegalArgumentException();
            }
            return;
        }
        if (!POST_AUTH.matches(req) && !POST_DISCONNECT.matches(req)) {
            res.setStatus(405);
            return;
        }
        if (req.getQueryString() != null) throw new IllegalArgumentException();
        var principal = identity.authorize(token, one(req, "tenant"));
        if (POST_DISCONNECT.matches(req)) {
            if (!connections.disconnect(Owner.parse(principal.getName()), one(req, "client_id"))) {
                res.setStatus(404);
                return;
            }
            res.setStatus(303);
            res.setHeader("Location", req.getContextPath() + CONNECTIONS);
            return;
        }

        boolean initial = req.getParameter("response_type") != null;
        if (initial) {
            validate(req);
        } else {
            var pending = pending(one(req, "state"));
            if (!pending.getPrincipalName().equals(principal.getName())
                    || (req.getParameter("scope") != null && !requestedScope(pending).equals(one(req, "scope")))
                    || !clientId(pending).equals(one(req, "client_id")))
                throw new AccessDeniedException("Consent mismatch");
        }
        var allowed = initial ? FIELDS : List.of("client_id", "state", "scope");
        var params = new LinkedHashMap<String, String[]>();
        for (String field : allowed) {
            if (req.getParameter(field) != null) params.put(field, new String[]{one(req, field)});
        }
        var previous = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(principal);
        SecurityContextHolder.setContext(context);
        try {
            // Avoid persisting the form's CSRF token or tenant selector as OAuth parameters.
            chain.doFilter(new HttpServletRequestWrapper(req) {
                @Override public Map<String, String[]> getParameterMap() { return params; }
                @Override public String getParameter(String name) { return params.containsKey(name) ? params.get(name)[0] : null; }
                @Override public String[] getParameterValues(String name) { return params.get(name); }
                @Override public Enumeration<String> getParameterNames() { return Collections.enumeration(params.keySet()); }
            }, res);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private void resume(HttpServletRequest req, HttpServletResponse res, String token) {
        var session = req.getSession(false);
        if (session == null || !(session.getAttribute(PENDING) instanceof List<?> saved)
                || !one(req, "id").equals(saved.get(0))
                || System.currentTimeMillis() - Long.parseLong((String) saved.get(1)) > 300_000) {
            res.setStatus(410);
            return;
        }
        identity.subject(token);
        session.removeAttribute(PENDING);
        res.setStatus(303);
        res.setHeader("Location", (String) saved.get(2));
    }

    private void validate(HttpServletRequest req) {
        var client = clients.findByClientId(one(req, "client_id"));
        if (client == null || !client.getRedirectUris().contains(one(req, "redirect_uri"))
                || !metadata.resource().equals(one(req, "resource")) || !"code".equals(one(req, "response_type"))
                || !"S256".equals(one(req, "code_challenge_method"))
                || !one(req, "code_challenge").matches("[A-Za-z0-9_-]{43}")
                || !client.getScopes().contains(one(req, "scope"))) throw new IllegalArgumentException();
    }

    private void select(HttpServletRequest req, HttpServletResponse res, String token) throws IOException {
        validate(req);
        var owners = identity.choices(token);
        if (owners.isEmpty()) throw new AccessDeniedException("No tenant");
        var body = new StringBuilder(description(one(req, "client_id"), one(req, "scope"))).append(form(req, AUTHORIZE));
        for (var field : FIELDS) body.append(hidden(field, one(req, field)));
        body.append("<label>接続するテナント<select name=tenant required><option value=''>選択してください</option>");
        for (var owner : owners) body.append("<option value=\"").append(owner.tenant()).append("\">")
            .append(label(owner)).append("</option>");
        page(res, "MCP 接続の確認", body + "</select></label><p>同意済みの場合はそのまま接続します。</p>"
            + "<button>このテナントで続ける</button></form>");
    }

    private OAuth2Authorization pending(String state) {
        var grant = grants.findByToken(state, new OAuth2TokenType("state"));
        if (grant == null) throw new IllegalArgumentException();
        return grant;
    }

    private String clientId(OAuth2Authorization pending) {
        var client = clients.findById(pending.getRegisteredClientId());
        if (client == null) throw new AccessDeniedException("Unknown client");
        return client.getClientId();
    }

    private String requestedScope(OAuth2Authorization grant) {
        org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest request =
            grant.getAttribute(org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest.class.getName());
        if (request == null || request.getScopes().size() != 1 || !metadata.scopes().containsAll(request.getScopes()))
            throw new AccessDeniedException("Invalid scope");
        return request.getScopes().iterator().next();
    }

    private void consent(HttpServletRequest req, HttpServletResponse res, String token) throws IOException {
        String state = one(req, "state");
        var pending = pending(state);
        var owner = Owner.parse(pending.getPrincipalName());
        var principal = identity.authorize(token, owner.tenant());
        if (!owner.name().equals(principal.getName())) throw new AccessDeniedException("Wrong user");
        var client = clientId(pending);
        page(res, "アクセスを許可しますか？", description(client, requestedScope(pending)) + "<p>テナント　" + label(owner) + "</p>"
            + form(req, AUTHORIZE) + hidden("client_id", client) + hidden("state", state)
            + hidden("tenant", owner.tenant()) + "<button name=scope value=\"" + requestedScope(pending) + "\">許可する</button>"
            + "<button class=secondary>拒否する</button></form>");
    }

    private void list(HttpServletRequest req, HttpServletResponse res, String token) throws IOException {
        var body = new StringBuilder();
        for (var owner : identity.choices(token)) {
            for (String client : connections.clients(owner)) {
                body.append(form(req, CONNECTIONS)).append(hidden("tenant", owner.tenant()))
                    .append(hidden("client_id", client)).append("<h2>").append(escape(client))
                    .append("</h2><p>").append(label(owner)).append(" · ProMarker 読み取り</p>")
                    .append("<button class=secondary>接続を解除</button></form>");
            }
        }
        page(res, "MCP 接続の管理", body.isEmpty() ? "接続はありません。" :
            "<p>解除すると、このテナントで対象アプリに与えた同意とすべての接続が無効になります。</p>" + body);
    }

    private String label(Owner owner) {
        var tenant = identity.tenants().findById(owner.tenant()).orElseThrow();
        String name = tenant.getTenantName();
        return name == null ? owner.tenant() : escape(name) + "（" + owner.tenant() + "）";
    }

    private static String description(String client, String scope) {
        if (McpResourceMetadata.GENERATE.equals(scope))
            return "<h2>" + escape(client) + "</h2><p>許可されたステンシルの検索・入力検証・コード生成と、生成した ZIP の取得を許可します。端末への適用は含みません。</p>";
        return "<h2>" + escape(client) + "</h2><p>ProMarker で公開を許可されたステンシルの検索と入力項目の参照を許可します。"
            + "入力検証も可能です。コード生成や変更はできません。</p>";
    }

    private static String one(HttpServletRequest req, String key) {
        String[] values = req.getParameterValues(key);
        if (values == null || values.length != 1 || values[0].isBlank()) throw new IllegalArgumentException();
        return values[0];
    }

    private static String escape(String value) { return HtmlUtils.htmlEscape(value); }

    private static String hidden(String name, String value) {
        return "<input type=hidden name=\"" + name + "\" value=\"" + escape(value) + "\">";
    }

    private static String form(HttpServletRequest req, String path) {
        var csrf = (CsrfToken) req.getAttribute(CsrfToken.class.getName());
        return "<form method=post action=\"" + escape(req.getContextPath() + path) + "\">"
            + hidden(csrf.getParameterName(), csrf.getToken());
    }

    private static void page(HttpServletResponse res, String title, String body) throws IOException {
        res.setContentType("text/html;charset=UTF-8");
        res.getWriter().write("""
            <!doctype html><html lang=ja><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
            <title>mirel · %s</title><style>
            body{background:#f3f6fa;color:#17293f;font:1rem/1.7 system-ui;margin:0;padding:5vh 1rem}
            main{max-width:30rem;margin:auto;background:white;border:1px solid #dce3ea;border-radius:16px;padding:2rem;overflow-wrap:anywhere}
            strong{color:#075b67}h1{font-size:1.45rem}h2{font-size:1.1rem}form{border-top:1px solid #dde4ed;padding-top:1rem;margin-top:1rem}
            select,button{font:inherit;box-sizing:border-box;width:100%%;margin-top:.6rem;border-radius:8px;padding:.6rem;border:1px solid #617588}
            button{background:#075b67;color:white;cursor:pointer}.secondary{background:white;color:#314258}
            </style><main><strong>mirel / MCP</strong><h1>%s</h1>%s</main></html>
            """.formatted(title, title, body));
    }
}
