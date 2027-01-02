package jp.vemi.mirel.apps.mste.domain.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reject a misconfigured authority instead of silently accepting ephemeral writes. */
@Component
public final class StencilRevisionBackendConfiguration {
    public StencilRevisionBackendConfiguration(
            @Value("${mirel.promarker.revision-backend:local}") String backend) {
        if (!"local".equals(backend) && !"database".equals(backend))
            throw new IllegalArgumentException("Invalid ProMarker revision backend; expected local or database");
    }
}
