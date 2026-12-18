package jp.vemi.mirel.foundation.mcp;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** Fixed windows anchored at the first request. A positive result is Retry-After in seconds. */
public record McpRateLimit(StringRedisTemplate redis, String namespace, int peer, int tenant,
                           int subject, int client, int seconds) implements McpServlet.Limiter {
    private static final DefaultRedisScript<Long> TAKE = new DefaultRedisScript<>("""
        local count = redis.call('INCR', KEYS[1])
        if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
        local ttl = redis.call('TTL', KEYS[1])
        if ttl < 0 then return -1 end
        if count > tonumber(ARGV[2]) then return math.max(ttl, 1) end
        return 0
        """, Long.class);

    public McpRateLimit {
        Objects.requireNonNull(redis);
        if (!namespace.matches("[A-Za-z0-9_-]{1,64}") || peer < 1 || tenant < 1 || subject < 1 || client < 1
                || seconds < 1 || seconds > 3600) throw new IllegalArgumentException("Invalid MCP limits");
    }

    @Override public long retryAfter(String remote, McpGateway.Actor actor) {
        if (actor == null) {
            // A missing switch after restart or a Redis failure must not open the resource.
            if (!"enabled".equals(redis.opsForValue().get("mcp:" + namespace + ":status")))
                throw new IllegalStateException("MCP disabled");
            return take("peer", peer, remote);
        }
        long wait = take("tenant", tenant, actor.tenant());
        if (wait == 0) wait = take("subject", subject, actor.tenant(), actor.subject());
        if (wait == 0) wait = take("client", client, actor.tenant(), actor.client());
        return wait;
    }

    private long take(String bucket, int limit, String... parts) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                if (part == null || part.isBlank()) throw new IllegalArgumentException("Missing limit key");
                hash.update((part.length() + ":" + part).getBytes(StandardCharsets.UTF_8));
            }
            String key = "mcp:" + namespace + ":" + bucket + ":" + HexFormat.of().formatHex(hash.digest());
            Long wait = redis.execute(TAKE, List.of(key), Integer.toString(seconds), Integer.toString(limit));
            if (wait == null || wait < 0) throw new IllegalStateException("No valid limit window");
            return wait;
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
