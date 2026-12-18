package jp.vemi.mirel.foundation.mcp;

import com.nimbusds.jose.*;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.SignedJWT;
import java.util.*;
import org.springframework.security.oauth2.jwt.*;

/** Dedicated issuer key set supplied by trusted deployment code. No key URLs from JWT headers. */
public final class McpSigningKeys implements JWKSource<SecurityContext> {
    private record Snapshot(String active, JWKSet keys, Map<String, JwtDecoder> verifiers) {}
    private volatile Snapshot current;

    public McpSigningKeys(JWKSet keys) { replace(keys); }

    /** Exactly one private key. Keep prior public keys for the remaining token lifetime. */
    public synchronized void replace(JWKSet keys) {
        String active = null;
        var decoders = new HashMap<String, JwtDecoder>();
        var trusted = new ArrayList<JWK>();
        for (JWK entry : keys.getKeys()) {
            String kid = entry.getKeyID();
            if (!(entry instanceof RSAKey rsa) || kid == null || !kid.matches("[A-Za-z0-9_-]{1,80}")
                    || rsa.size() < 2048 || decoders.containsKey(kid)
                    || (rsa.getKeyUse() != null && !KeyUse.SIGNATURE.equals(rsa.getKeyUse()))
                    || (rsa.getAlgorithm() != null && !JWSAlgorithm.RS256.equals(rsa.getAlgorithm())))
                throw new IllegalArgumentException("Invalid MCP signing key");
            if (current != null && current.keys().getKeyByKeyId(kid) instanceof RSAKey previous
                    && (!previous.getModulus().equals(rsa.getModulus())
                        || !previous.getPublicExponent().equals(rsa.getPublicExponent())))
                throw new IllegalArgumentException("Changed key requires a new key ID");
            try {
                if (rsa.isPrivate()) {
                    if (active != null) throw new IllegalArgumentException("Multiple signing keys");
                    active = kid;
                    var probe = new JWSObject(new JWSHeader(JWSAlgorithm.RS256), new Payload("mcp-key-check"));
                    probe.sign(new com.nimbusds.jose.crypto.RSASSASigner(rsa));
                    if (!probe.verify(new com.nimbusds.jose.crypto.RSASSAVerifier(rsa.toPublicJWK())))
                        throw new IllegalArgumentException("Mismatched key pair");
                }
                decoders.put(kid, NimbusJwtDecoder.withPublicKey(rsa.toRSAPublicKey()).build());
                trusted.add(rsa);
            } catch (JOSEException e) {
                throw new IllegalArgumentException("Invalid RSA key");
            }
        }
        if (active == null) throw new IllegalArgumentException("Missing signing key");
        current = new Snapshot(active, new JWKSet(trusted), Map.copyOf(decoders));
    }

    public String signingId() { return current.active(); }

    @Override public List<JWK> get(JWKSelector selector, SecurityContext context) {
        return selector.select(current.keys());
    }

    public JwtDecoder decoder() {
        return value -> {
            try {
                var header = SignedJWT.parse(value).getHeader();
                if (!JWSAlgorithm.RS256.equals(header.getAlgorithm()) || header.getKeyID() == null)
                    throw new BadJwtException("Invalid signing header");
                var decoder = current.verifiers().get(header.getKeyID());
                if (decoder == null) throw new BadJwtException("Unknown signing key");
                return decoder.decode(value);
            } catch (java.text.ParseException malformed) {
                throw new BadJwtException("Malformed token");
            }
        };
    }
}
