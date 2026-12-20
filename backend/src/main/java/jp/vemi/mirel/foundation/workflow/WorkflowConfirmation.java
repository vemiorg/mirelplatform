package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import jp.vemi.mirel.foundation.service.EmailService;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;

/**
 * Single-use, action-bound confirmation. Never store a code in a case or send it to an operation.
 */
@Component
@RequiredArgsConstructor
class WorkflowConfirmation {
    private final WorkflowDirectory directory;
    private final WorkflowStore store;
    private final ObjectProvider<StringRedisTemplate> redis;
    private final ObjectProvider<EmailService> mail;
    private final SecureRandom random = new SecureRandom();

    private String digest(Object... values) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(store.json(values).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    void check(Actor a, Command cmd, boolean send) {
        var address = directory.email(a);
        var client = redis.getObject();
        String key = "wf:confirm:" + digest(a.tenant(), a.id());
        if (send) {
            require(
                    Boolean.TRUE.equals(
                            client.opsForValue()
                                    .setIfAbsent(key + ":limit", "1", Duration.ofMinutes(1))),
                    "確認コードは1分後に再送できます");
            String code = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000));
            client.opsForValue()
                    .set(key, digest(a, address, cmd.withoutCode(), code), Duration.ofMinutes(5));
            try {
                mail.getObject()
                        .sendPlainTextEmail(
                                address,
                                "ワークフローの本人確認",
                                "ご自身で依頼した場合のみ入力してください。対象 "
                                        + a.tenant()
                                        + " / "
                                        + cmd.action()
                                        + " / "
                                        + Objects.toString(cmd.caseId(), "新規申請")
                                        + "\n確認コード（5分有効） "
                                        + code);
            } catch (RuntimeException ex) {
                client.delete(key);
                throw ex;
            }
        } else {
            require(text(cmd.code(), 8), "確認コードを入力してください");
            var expected = client.opsForValue().getAndDelete(key);
            require(
                    expected != null
                            && expected.equals(digest(a, address, cmd.withoutCode(), cmd.code())),
                    "確認コードまたは操作内容が一致しません。再発行してください");
        }
    }
}
