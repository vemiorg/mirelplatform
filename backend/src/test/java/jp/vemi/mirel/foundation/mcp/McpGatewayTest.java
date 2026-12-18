package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;
import jp.vemi.mirel.foundation.feature.TenantContext;
import org.junit.jupiter.api.Test;
import static jp.vemi.mirel.foundation.mcp.McpGateway.*;

class McpGatewayTest {
    final Actor reader = new Actor("user", "tenant-a", "client", Set.of("promarker:read"));
    final List<Event> events = new ArrayList<>();
    final AtomicBoolean enabled = new AtomicBoolean(true);
    final McpGateway gateway = new McpGateway(ProMarkerReadTools.catalog(),
        (actor, tool) -> enabled.get() && "tenant-a".equals(actor.tenant()), events::add);

    @Test void failedAuditPreventsDispatch() {
        var invoked = new AtomicBoolean();
        var tool = new Tool("test_read", "promarker:read", "test", Map.of(), (a, args) -> {
            invoked.set(true);
            return Map.of();
        });
        var sink = new Audit() {
            public void begin(Event event) { throw new IllegalStateException("storage unavailable"); }
            public void accept(Event event) { fail("Unexpected completion"); }
        };
        var guarded = new McpGateway(List.of(tool), (actor, item) -> true, sink);
        assertThrows(IllegalStateException.class, () -> guarded.call(reader, "test_read", Map.of()));
        assertFalse(invoked.get());
    }

    @Test void catalogAndPinnedRevision() {
        assertEquals(2, gateway.list(reader).size());
        var rows = (List<?>) gateway.call(reader, "promarker_search", Map.of("query", "BOUNDARY")).get("stencils");
        assertEquals(1, rows.size());
        var params = Map.of("id", "/samples/python-boundary", "serial", "261218A");
        var result = gateway.call(reader, "promarker_describe", params);
        assertEquals("261218A", result.get("serial"));
        assertTrue(result.get("inputs").toString().contains("forbidden"));
        assertThrows(Rejected.class, () -> gateway.call(reader, "promarker_describe",
            Map.of("id", "/samples/python-boundary", "serial", "999999Z")));
        assertEquals(4, events.size());
    }

    @Test void revocationAndDirectCallAreCheckedAgain() {
        assertFalse(gateway.list(reader).isEmpty());
        enabled.set(false);
        assertTrue(gateway.list(reader).isEmpty());
        assertThrows(Rejected.class, () -> gateway.call(reader, "promarker_search", Map.of()));
        assertEquals("denied", events.getLast().outcome());
    }

    @Test void tenantAndScopesCannotBeReplacedByArguments() {
        for (Actor actor : List.of(new Actor("user","tenant-b","client", reader.scopes()),
                                   new Actor("user","tenant-a","client", Set.of()))) {
            assertTrue(gateway.list(actor).isEmpty());
            assertThrows(Rejected.class, () -> gateway.call(actor, "promarker_search", Map.of()));
        }
        assertThrows(Rejected.class, () -> gateway.call(reader, "promarker_search", Map.of("tenant", "tenant-b")));
        assertThrows(Rejected.class, () -> gateway.call(reader, "promarker_describe", Map.of()));
        assertThrows(Rejected.class, () -> gateway.call(reader, "promarker_search", Map.of("query", 42)));
    }

    @Test void auditHasNoRawInputsOrUnknownNames() {
        gateway.call(reader, "promarker_search", Map.of("query", "SECRET"));
        assertThrows(Rejected.class, () -> gateway.call(reader, "SECRET", Map.of()));
        assertFalse(events.toString().contains("SECRET"));
        assertNotEquals(events.getFirst().requestId(), events.getLast().requestId());
    }

    @Test void otherProviderAndThreadContextRestoration() {
        var tool = new Tool("demo_read", "demo:read", "Read demo", Map.of(), (actor, args) -> {
            assertEquals("tenant-b", TenantContext.getTenantId());
            throw new IllegalStateException("SECRET");
        });
        assertThrows(IllegalArgumentException.class, () ->
            new McpGateway(List.of(tool, tool), (a,t) -> true, events::add));
        var other = new McpGateway(List.of(tool), (a,t) -> true, events::add);
        var actor = new Actor("user", "tenant-b", "client", Set.of("demo:read"));
        TenantContext.setTenantId("outer");
        try {
            assertEquals(1, other.list(actor).size());
            assertThrows(Rejected.class, () -> other.call(actor, "demo_read", Map.of()));
            assertEquals("outer", TenantContext.getTenantId());
            assertEquals("failed", events.getLast().outcome());
            assertFalse(events.toString().contains("SECRET"));
        } finally {
            TenantContext.clear();
        }
    }
}
