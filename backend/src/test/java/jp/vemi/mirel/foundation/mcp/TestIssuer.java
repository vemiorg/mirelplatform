package jp.vemi.mirel.foundation.mcp;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import jp.vemi.mirel.foundation.abst.dao.entity.UserTenant;
import jp.vemi.mirel.foundation.abst.dao.repository.UserTenantRepository;
import static org.mockito.Mockito.*;

final class TestIssuer {
    static final String ISSUER = "https://issuer.example";
    static final String AUDIENCE = "https://mirel.example/mcp";
    private final KeyPair keys;
    final UserTenant row = new UserTenant();
    boolean active = true;
    final McpTokenVerifier verifier;

    TestIssuer() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        var repository = mock(UserTenantRepository.class);
        row.setRoleInTenant("MEMBER");
        when(repository.findByUserIdAndTenantId("subject", "tenant")).thenReturn(Optional.of(row));
        verifier = verifierFor(repository);
    }

    McpTokenVerifier verifierFor(UserTenantRepository repository) {
        return new McpTokenVerifier(NimbusJwtDecoder.withPublicKey((RSAPublicKey) keys.getPublic()).build(),
            ISSUER, AUDIENCE, repository, (actor, id) -> active && id.equals("grant") && actor.client().equals("cli"));
    }

    String issue(Consumer<JWTClaimsSet.Builder> change) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject("subject")
            .jwtID("grant").expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .claim("tenant_id", "tenant").claim("client_id", "cli").claim("scope", "promarker:read");
        change.accept(claims);
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        jwt.sign(new RSASSASigner(keys.getPrivate()));
        return jwt.serialize();
    }
}
