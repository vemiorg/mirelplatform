package jp.vemi.mirel.foundation.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.*;
import java.time.Duration;
import java.util.*;
import jp.vemi.mirel.apps.mste.mcp.DraftReviews.Decision;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import jp.vemi.mirel.foundation.service.EmailService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.AccessDeniedException;

/** Single attempt, bound to the authenticated person, recipient and complete decision. */
record ReviewConfirmation(StringRedisTemplate redis, EmailService mail) {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper JSON = new ObjectMapper();
    static final class TooFrequent extends RuntimeException {}

    private String digest(Object... values) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(values)));
    }

    void send(Owner owner, String email, Decision d) throws Exception {
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("pm:review:limit:" + digest(owner.subject()),
                "1", Duration.ofMinutes(1)))) throw new TooFrequent();
        var code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100000000));
        String key = "pm:review:code:" + digest(owner);
        redis.opsForValue().set(key, digest(owner, email, d, code), Duration.ofMinutes(5));
        try {
            mail.sendPlainTextEmail(email, "ProMarker 操作の確認", """
                次の操作をご自身で依頼した場合のみ、管理画面に確認コードを入力してください。
                コードは AI を含む第三者に渡さないでください。
                %s / %s / %s
                %s %s → %s
                SHA-256 %s
                確認コード（5分以内に1回） %s
                """.formatted(owner.tenant(), d.target().scope(), d.target().id(),
                    d.action().equals("approve") ? "承認" : "公開", Objects.toString(d.active(), "未公開"),
                    d.target().serial(), d.pin(), code));
        } catch (RuntimeException e) {
            redis.delete(key);
            throw e;
        }
    }

    void verify(Owner owner, String email, Decision d, String code) throws Exception {
        var expected = redis.opsForValue().getAndDelete("pm:review:code:" + digest(owner));
        if (expected == null || code == null || !code.matches("[0-9]{8}") || !expected.equals(digest(owner,email,d,code)))
            throw new AccessDeniedException("confirmation required");
    }
}
