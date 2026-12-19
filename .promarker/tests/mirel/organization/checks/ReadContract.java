package jp.vemi.mirel.foundation.web.api.organization;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// The oracle is independent of template parameters, controller annotations and ledger rows.
final class ReadContract {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ROOT = "/api/admin/organizations/org-01/settings";

    record Example(String path, String id, String field, Object first, Object second) {}

    static Example example(String operation) {
        return switch (operation) {
            case "company.list" -> new Example(ROOT + "/company", "org-01", "currencyCode", "JPY", "USD");
            case "organization.list" -> new Example(ROOT, "org-01", "maxMemberCount", 10, 42);
            case "membership.list" -> new Example("/api/users/user-02/organizations", "user-02", "jobTitle", "Lead", "QA");
            default -> throw new IllegalArgumentException(operation);
        };
    }

    static <S,D> void list(MockMvc mvc, String operation, S service, Class<D> dto,
            BiFunction<S,String,List<D>> read, boolean empty) throws Exception {
        Example e = example(operation);
        List<D> response = empty ? List.of() : List.of(
            JSON.convertValue(java.util.Map.of(e.field(), e.first()), dto),
            JSON.convertValue(java.util.Map.of(e.field(), e.second()), dto));
        when(read.apply(service, e.id())).thenReturn(response);
        var result = mvc.perform(get(e.path()).accept("application/json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(response.size()))
                .andExpect(jsonPath("$").isArray());
        if (!empty) {
            result.andExpect(jsonPath("$[0]." + e.field()).value(e.first()))
                  .andExpect(jsonPath("$[1]." + e.field()).value(e.second()));
        }
        read.apply(verify(service), e.id());
        verifyNoMoreInteractions(service);
    }

    @FunctionalInterface
    interface Lookup<S,D> {
        Optional<D> read(S service, String id, String code);
    }

    static <S,D> void period(MockMvc mvc, String operation, S service, Class<D> dto,
            Lookup<S,D> find, int expected) throws Exception {
        boolean company = switch (operation) {
            case "company.period" -> true;
            case "organization.period" -> false;
            default -> throw new IllegalArgumentException(operation);
        };
        String url = ROOT + (company ? "/company/period" : "/period");
        if (expected == 400) {
            mvc.perform(get(url).accept("application/json")).andExpect(status().isBadRequest());
            verifyNoInteractions(service);
            return;
        }
        D row = JSON.convertValue(java.util.Map.of("organizationId", "org-01", "periodCode", "2026Q4"), dto);
        when(find.read(service, "org-01", "2026Q4")).thenReturn(expected == 200 ? Optional.of(row) : Optional.empty());
        var result = mvc.perform(get(url).accept("application/json").param("periodCode", "2026Q4")).andExpect(status().is(expected));
        if (expected == 200) {
            result.andExpect(jsonPath("$.organizationId").value("org-01"))
                  .andExpect(jsonPath("$.periodCode").value("2026Q4"));
        } else {
            result.andExpect(content().string(""));
        }
        find.read(verify(service), "org-01", "2026Q4");
        verifyNoMoreInteractions(service);
    }
}
