package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.*;

@RestController
@RequestMapping("/workflow")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class WorkflowController {
    private final WorkflowService service;
    private final WorkflowDirectory directory;

    private Actor actor(Principal principal, String tenant) {
        if (!(principal instanceof JwtAuthenticationToken auth))
            throw new AccessDeniedException("Web login required");
        var jwt = auth.getToken();
        allow(
                "mirel".equals(jwt.getClaimAsString("iss"))
                        && !jwt.hasClaim("client_id")
                        && !jwt.hasClaim("scope")
                        && !jwt.hasClaim("aud")
                        && jwt.getClaims().get("roles") instanceof List<?>
                        && jwt.getExpiresAt() != null
                        && jwt.getExpiresAt().isAfter(java.time.Instant.now()));
        return directory.actor(tenant, principal.getName());
    }

    @GetMapping
    public Object home(Principal user, @RequestHeader("X-Tenant-ID") String tenant) {
        return service.home(actor(user, tenant));
    }

    @GetMapping("/bindings/{operation}")
    public Map<String, Boolean> binding(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @PathVariable String operation) {
        return Map.of("connected", service.connected(actor(user, tenant), operation));
    }

    record Policy(String operation, String expected, String selected) {}

    @PostMapping("/policy")
    public Object policy(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @RequestBody Policy policy) {
        return Map.of(
                "mode",
                service.policy(
                        actor(user, tenant),
                        policy.operation(),
                        policy.expected(),
                        policy.selected()));
    }

    @GetMapping("/flows/{id}/versions")
    public Object versions(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @PathVariable String id) {
        return service.versions(actor(user, tenant), id);
    }

    @PostMapping("/flows")
    public Object save(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @RequestBody Change change) {
        return service.change(actor(user, tenant), change);
    }

    record Test(Flow flow, String applicant, String current, boolean high, ResourceRef resource) {}

    @PostMapping("/preview")
    public Object preview(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @RequestBody Test test) {
        return service.simulate(
                actor(user, tenant),
                test.flow(),
                test.applicant(),
                test.current(),
                test.high(),
                test.resource());
    }

    @PostMapping("/presets/{id}")
    public void preset(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @PathVariable String id,
            @RequestBody Preset preset) {
        service.preset(actor(user, tenant), id, preset);
    }

    @PostMapping("/groups/{id}")
    public void group(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @PathVariable String id,
            @RequestBody Group group) {
        service.group(actor(user, tenant), id, group);
    }

    @DeleteMapping("/presets/{id}")
    public void remove(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @PathVariable String id) {
        service.remove(actor(user, tenant), "PRESET", id, 0);
    }

    @DeleteMapping("/flows/{id}/draft")
    public void discard(
            Principal user,
            @RequestHeader("X-Tenant-ID") String tenant,
            @PathVariable String id,
            @RequestParam long revision) {
        service.remove(actor(user, tenant), "FLOW", id, revision);
    }

    @GetMapping("/cases/{id}")
    public Object detail(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @PathVariable String id) {
        return service.detail(actor(user, tenant), id);
    }

    @GetMapping("/cases/{id}/changes")
    public Object changes(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @PathVariable String id) {
        return service.diff(actor(user, tenant), id);
    }

    @PostMapping("/commands")
    public Object perform(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @RequestBody Command cmd) {
        return service.perform(actor(user, tenant), cmd, false);
    }

    @PostMapping("/confirmation")
    public void confirm(
            Principal user, @RequestHeader("X-Tenant-ID") String tenant, @RequestBody Command cmd) {
        service.perform(actor(user, tenant), cmd, true);
    }

    @ExceptionHandler(Invalid.class)
    public ResponseEntity<?> invalid(Invalid e) {
        return ResponseEntity.unprocessableEntity().body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<?> forbidden() {
        return ResponseEntity.status(403).body(Map.of("message", "この操作を実行する権限がありません"));
    }

    @ExceptionHandler({
        DataIntegrityViolationException.class,
        OptimisticLockingFailureException.class
    })
    public ResponseEntity<?> conflict() {
        return ResponseEntity.status(409).body(Map.of("message", "更新が競合しました。最新の状態を確認してください"));
    }
}
