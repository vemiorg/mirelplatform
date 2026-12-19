package jp.vemi.mirel.foundation.mcp;

import java.security.Principal;
import java.util.*;
import jp.vemi.mirel.apps.mste.mcp.DraftReviews;
import jp.vemi.mirel.apps.mste.mcp.DraftReviews.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import jp.vemi.mirel.foundation.service.EmailService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/apps/mste/authoring/reviews")
@ConditionalOnProperty(name={"mirel.mcp.enabled","promarker.review.enabled"},havingValue="true")
@PreAuthorize("hasRole('ADMIN')")
public class DraftReviewController {
    private final McpIdentity identity;
    private final ReviewConfirmation confirmation;
    private final String url;
    private final Map<String,Account> accounts = new HashMap<>();
    public record Account(String subject, String login, String password) {
        @Override public String toString() { return "ReviewAccount"; }
    }
    public record Confirmation(Decision decision, String code) {
        @Override public String toString() { return "ReviewConfirmation"; }
    }
    private record Reviewer(Owner owner, String email, Account account) {}
    private interface Action { Object execute(DraftReviews reviews, Reviewer actor) throws Exception; }

    public DraftReviewController(McpIdentity identity, Environment env, StringRedisTemplate redis, EmailService mail) {
        this.identity = identity;
        confirmation = new ReviewConfirmation(redis, mail);
        url = env.getRequiredProperty("mirel.mcp.db.url");
        var logins = new HashSet<String>();
        for (var account : Binder.get(env).bind("promarker.review.accounts", Bindable.listOf(Account.class)).get()) {
            if (account.subject() == null || account.subject().isBlank() || account.login() == null ||
                account.login().isBlank() || account.password() == null || account.password().isBlank() ||
                account.login().equals(env.getRequiredProperty("mirel.mcp.db.user")) ||
                !logins.add(account.login()) || accounts.putIfAbsent(account.subject(),account) != null)
                throw new IllegalArgumentException("A separate web login per reviewer is required");
        }
    }

    private Reviewer authenticate(String token, String tenant, Principal principal) {
        if (token == null || !token.startsWith("Bearer ")) throw denied();
        var owner = new Owner(identity.subject(token.substring(7)), tenant);
        var account = accounts.get(owner.subject());
        if (account == null || !principal.getName().equals(owner.subject()) || !identity.allowed(owner) ||
            identity.memberships().findByUserIdAndTenantId(owner.subject(),owner.tenant())
                .filter(McpTokenVerifier::member)
                .filter(row -> Set.of("OWNER","MANAGER").contains(row.getRoleInTenant())).isEmpty()) throw denied();
        var user = identity.users().findById(owner.subject()).orElseThrow(DraftReviewController::denied);
        if (user.getRoles() == null || !Arrays.asList(user.getRoles().split("[|,]")).contains("ADMIN")) throw denied();
        var email = identity.accounts().findById(user.getSystemUserId()).filter(a -> Boolean.TRUE.equals(a.getEmailVerified()))
            .map(a -> a.getEmail()).filter(e -> !e.isBlank()).orElseThrow(DraftReviewController::denied);
        return new Reviewer(owner, email, account);
    }

    private static AccessDeniedException denied() { return new AccessDeniedException("review denied"); }

    SingleConnectionDataSource connect(Account account) {
        var connection = new SingleConnectionDataSource(url, account.login(), account.password(), true);
        connection.setSchema("mirel_mcp");
        return connection;
    }

    private ResponseEntity<?> run(String token, String tenant, Principal principal, Action action) {
        try {
            var actor = authenticate(token, tenant, principal);
            var login = actor.account();
            try (var connection = connect(login)) {
                var db = new JdbcTemplate(connection);
                db.setQueryTimeout(8);
                if (!login.login().equals(db.queryForObject("select session_user",String.class))) throw denied();
                var result = action.execute(new DraftReviews(db, actor.owner()), actor);
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
            }
        } catch (AccessDeniedException e) { return error(403); }
        catch (IllegalArgumentException e) { return error(400); }
        catch (Conflict e) { return error(409); }
        catch (ReviewConfirmation.TooFrequent e) { return error(429); }
        catch (Exception e) { return error(503); }
    }

    private ResponseEntity<Void> error(int status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestParam(defaultValue="0") int page) {
        return run(token,tenant,principal,(reviews,actor) -> reviews.list(page));
    }

    @PostMapping("/detail")
    public ResponseEntity<?> detail(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Target key) {
        return run(token,tenant,principal,(reviews,actor) -> reviews.detail(key));
    }

    @PostMapping("/challenge")
    public ResponseEntity<?> challenge(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Decision d) {
        return run(token,tenant,principal,(reviews,actor) -> {
            reviews.check(d);
            confirmation.send(actor.owner(),actor.email(),d);
            return Map.of("sent",true);
        });
    }

    @PostMapping("/decide")
    public ResponseEntity<?> decide(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Confirmation request) {
        return run(token,tenant,principal,(reviews,actor) -> {
            confirmation.verify(actor.owner(),actor.email(),request.decision(),request.code());
            return Map.of("event",Long.toString(reviews.decide(request.decision())));
        });
    }
}
