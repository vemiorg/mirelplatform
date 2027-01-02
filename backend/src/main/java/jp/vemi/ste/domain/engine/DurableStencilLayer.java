package jp.vemi.ste.domain.engine;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Immutable user-layer revision authority. Reads never depend on an instance filesystem. */
public interface DurableStencilLayer {
    record Revision(String id, String serial, Instant createdAt, Map<String, String> files) {
        public Revision { files = Map.copyOf(files); }
    }
    record CatalogRevision(String id, String serial, String settings) {}
    List<String> versions(String id);
    Optional<Revision> find(String id, String serial);
    List<CatalogRevision> catalog();
    Optional<String> common(String categoryId);
}
