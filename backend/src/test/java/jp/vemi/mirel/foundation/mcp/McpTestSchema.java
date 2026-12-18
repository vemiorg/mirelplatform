package jp.vemi.mirel.foundation.mcp;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;

/** Install before constructing SAS services, which cache JDBC column types. Disposable database only. */
final class McpTestSchema {
    McpTestSchema(JdbcTemplate db) throws Exception {
        for (String file : List.of("client/oauth2-registered-client", "oauth2-authorization", "oauth2-authorization-consent")) {
            var resource = new ClassPathResource(file + "-schema.sql", OAuth2AuthorizationService.class);
            var sql = resource.getContentAsString(StandardCharsets.UTF_8);
            db.execute(sql.substring(sql.indexOf("CREATE TABLE")).replace(" blob ", " text ")
                .replace(" timestamp ", " timestamptz "));
        }
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
            new ClassPathResource("mcp/postgresql.sql")).execute(db.getDataSource());
    }
}
