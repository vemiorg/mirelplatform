package jp.vemi.mirel.apps.mste.domain.service;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import static org.junit.jupiter.api.Assertions.*;

class StencilRevisionBackendConfigurationTest {
    private void start(String mode) {
        try (var context=new AnnotationConfigApplicationContext()) {
            if (mode!=null) context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("fixture",Map.of("mirel.promarker.revision-backend",mode)));
            context.register(StencilRevisionBackendConfiguration.class);
            context.refresh();
            assertNotNull(context.getBean(StencilRevisionBackendConfiguration.class));
        }
    }
    @Test void onlyExplicitSupportedModesOrMissingDefaultMayStart() {
        assertDoesNotThrow(()->start(null));
        assertDoesNotThrow(()->start("local"));
        assertDoesNotThrow(()->start("database"));
        for (String invalid : new String[]{"", "DATABASE", "database ", "db", "filesystem"})
            assertThrows(org.springframework.beans.factory.BeanCreationException.class,()->start(invalid));
    }
}
