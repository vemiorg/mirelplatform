package jp.vemi.mirel.foundation.mcp;

import java.security.Principal;
import jp.vemi.mirel.apps.mste.mcp.WorkingCopies;
import jp.vemi.mirel.apps.mste.mcp.Audience;
import org.springframework.beans.factory.annotation.Autowired;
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
    @Autowired(required=false)
    private WorkingCopies work;
    private final McpIdentity identity;
    private final ReviewConfirmation confirmation;
    private final boolean legacyApproval;
    private final String url;
    private final String audienceClient;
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
        legacyApproval = env.getProperty("promarker.review.legacy-approval",Boolean.class,false);
        audienceClient = env.getProperty("promarker.review.access-enabled", Boolean.class,false)
            ? env.getRequiredProperty("mirel.mcp.client.id") : null;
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
        catch (WorkingCopies.OutputChanged e) { return conflict("output_changed"); }
        catch (WorkingCopies.IdInUse e) { return conflict("id_in_use"); }
        catch (WorkingCopies.SerialInUse e) { return conflict("serial_in_use"); }
        catch (WorkingCopies.HeaderMismatch e) { return conflict("header_mismatch"); }
        catch (WorkingCopies.InvalidTrial e) { return error(422); }
        catch (Conflict e) { return error(409); }
        catch (ReviewConfirmation.TooFrequent e) { return error(429); }
        catch (Exception e) { return error(503); }
    }

    private ResponseEntity<?> conflict(String reason) {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore()).body(Map.of("reason",reason));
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

    @GetMapping("/versions")
    public ResponseEntity<?> versions(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestParam(defaultValue="0") int page) {
        return run(token,tenant,principal,(reviews,actor) -> {
            var scopes = reviews.destinations();
            if (scopes.isEmpty()) throw denied();
            return Map.of("entries",reviews.list(page),"live",reviews.live(),"destinations",scopes,"editable",work != null,
                "managed", audienceClient == null ? List.of() : new Audience(reviews.db(),actor.owner()).scopes(),
                "work",work == null ? List.of() : work.list(actor.owner()));
        });
    }

    private Audience audience(DraftReviews reviews, String scope) {
        if (audienceClient == null) throw denied();
        var permissions = new Audience(reviews.db(),reviews.owner());
        if (!permissions.scopes().contains(scope)) throw denied();
        return permissions;
    }

    public record Member(String id, String name) {}

    @GetMapping("/access")
    public ResponseEntity<?> access(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestParam String scope) {
        return run(token,tenant,principal,(reviews,actor) -> {
            var permissions = audience(reviews,scope);
            var ids = identity.memberships().findByTenantId(tenant).stream().filter(McpTokenVerifier::member)
                .map(row -> row.getUserId()).distinct().toList();
            var members = identity.users().findAllById(ids).stream()
                .filter(u -> Boolean.TRUE.equals(u.getIsActive()) && Boolean.FALSE.equals(u.getDeleteFlag()))
                .map(u -> new Member(u.getUserId(),u.getDisplayName()))
                .sorted(Comparator.comparing(Member::id)).toList();
            return Map.of("members",members,"client",audienceClient,"actor",actor.owner().subject(),
                "snapshot",permissions.read(scope));
        });
    }

    @PostMapping("/access")
    public ResponseEntity<?> access(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Audience.Change change) {
        return run(token,tenant,principal,(reviews,actor) -> {
            var permissions = audience(reviews,change.scope());
            if (change.requested()!=Audience.Access.NONE) {
                if (change.client()!=null && !audienceClient.equals(change.client())) throw denied();
                if (!identity.allowed(new Owner(change.recipient(),tenant))) throw denied();
            }
            return Map.of("event",Long.toString(permissions.change(change)));
        });
    }

    @PostMapping("/publish")
    public ResponseEntity<?> publish(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Publication request) {
        return run(token,tenant,principal,(reviews,actor) -> Map.of("event",Long.toString(reviews.publish(request))));
    }

    private WorkingCopies editor(DraftReviews reviews) {
        if (work == null || reviews.destinations().isEmpty()) throw denied();
        return work;
    }

    @PostMapping("/work")
    public ResponseEntity<?> read(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody WorkingCopies.Key key) {
        return run(token,tenant,principal,(reviews,actor) -> editor(reviews).read(actor.owner(),key));
    }

    @PostMapping("/save")
    public ResponseEntity<?> save(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody WorkingCopies.Work request) {
        return run(token,tenant,principal,(reviews,actor) -> editor(reviews).save(actor.owner(),request));
    }

    @PostMapping("/{operation:test|confirm}")
    public ResponseEntity<?> test(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @PathVariable String operation, @RequestBody WorkingCopies.Test request) {
        return run(token,tenant,principal,(reviews,actor) ->
            editor(reviews).test(actor.owner(),request,"confirm".equals(operation)));
    }

    @PostMapping("/challenge")
    public ResponseEntity<?> challenge(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Decision d) {
        return run(token,tenant,principal,(reviews,actor) -> {
            if (!legacyApproval || !"approve".equals(d.action())) throw denied();
            reviews.check(d);
            confirmation.send(actor.owner(),actor.email(),d);
            return Map.of("sent",true);
        });
    }

    @PostMapping("/decide")
    public ResponseEntity<?> decide(@RequestHeader("Authorization") String token, @RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @RequestBody Confirmation request) {
        return run(token,tenant,principal,(reviews,actor) -> {
            if (!legacyApproval || !"approve".equals(request.decision().action())) throw denied();
            confirmation.verify(actor.owner(),actor.email(),request.decision(),request.code());
            return Map.of("event",Long.toString(reviews.decide(request.decision())));
        });
    }
}
