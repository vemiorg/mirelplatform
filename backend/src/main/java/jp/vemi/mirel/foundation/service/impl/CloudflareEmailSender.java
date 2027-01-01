package jp.vemi.mirel.foundation.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Single-attempt transactional Cloudflare Email Sending REST transport. */
final class CloudflareEmailSender {
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final String PUBLIC_FAILURE = "\u30e1\u30fc\u30eb\u9001\u4fe1\u306b\u5931\u6557\u3057\u307e\u3057\u305f";
    private final URI endpoint;
    private final String token;
    private final String from;
    private final Duration timeout;
    private final HttpClient client;
    private final ObjectMapper json = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static CloudflareEmailSender production(String accountId, String token, String from) {
        if (accountId == null || !accountId.matches("[a-fA-F0-9]{32}")) throw failure("configuration");
        return new CloudflareEmailSender(URI.create("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/email/sending/send"), token, from, REQUEST_TIMEOUT);
    }

    // Package-private endpoint seam for loopback tests; production URL is fixed above.
    CloudflareEmailSender(URI endpoint, String token, String from, Duration timeout) {
        if (token == null || token.isBlank() || !token.matches("[\\x21-\\x7e]{1,4096}") || !validAddress(from)
                || timeout == null || timeout.isZero() || timeout.isNegative()) throw failure("configuration");
        this.endpoint = endpoint;
        this.token = token;
        this.from = from;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    void send(String to, String subject, String text, String html) {
        if (!validAddress(to) || subject == null || subject.isBlank() || subject.contains("\r") || subject.contains("\n")
                || text == null || text.isBlank() || html == null || html.isBlank()) throw failure("invalid_message");
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            byte[] body = json.writeValueAsBytes(Map.of("from", from, "to", List.of(to), "subject", subject, "text", text, "html", html));
            HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            // Bound the whole response-body future, not just connection/headers. No redirects,
            // no application retry or provider fallback on ambiguous acceptance.
            pending = client.sendAsync(request, info -> new LimitedBodySubscriber());
            HttpResponse<byte[]> response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) throw failure(switch(response.statusCode()) {
                case 400 -> "invalid_request";
                case 401, 403 -> "authorization_or_sender_policy";
                case 409 -> "sender_not_ready";
                case 429 -> "rate_limited";
                case 500, 502, 503, 504 -> "provider_error";
                default -> "http_rejected";
            });
            JsonNode envelope = json.readTree(response.body());
            if (envelope == null || !envelope.isObject() || !envelope.path("success").isBoolean() || !envelope.path("success").booleanValue()
                    || !emptyArray(envelope.path("errors")) || !envelope.path("messages").isArray()) throw failure("invalid_receipt");
            JsonNode result = envelope.path("result"), id = result.path("message_id");
            if (!id.isTextual() || id.textValue().isBlank() || id.textValue().length() > 512
                    || !id.textValue().matches("[\\x20-\\x7e]+")
                    || !emptyArray(result.path("permanent_bounces")) || !emptyArray(result.path("suppressed_recipients"))) throw failure("recipient_not_accepted");
            JsonNode delivered = result.path("delivered"), queued = result.path("queued");
            if (!delivered.isArray() || !queued.isArray() || delivered.size() + queued.size() != 1
                    || !accepted(delivered, to) && !accepted(queued, to)) throw failure("recipient_not_accepted");
        } catch (DeliveryFailure e) {
            throw e;
        } catch (InterruptedException e) {
            if (pending != null) pending.cancel(true);
            Thread.currentThread().interrupt();
            throw failure("outcome_unknown");
        } catch (TimeoutException e) {
            if (pending != null) pending.cancel(true);
            throw failure("outcome_unknown");
        } catch (Exception e) {
            if (pending != null) pending.cancel(true);
            // Provider error body, recipient, request, token and original exception never escape.
            throw failure("outcome_unknown");
        }
    }

    private static boolean validAddress(String s) {
        return s != null && s.length() <= 254 && s.matches("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?");
    }
    private static boolean emptyArray(JsonNode n){return n.isArray() && n.isEmpty();}
    private static boolean accepted(JsonNode array, String to){
        if (array.size() != 1 || !array.get(0).isTextual()) return false;
        String received = array.get(0).textValue();
        int a = received.lastIndexOf('@'), b = to.lastIndexOf('@');
        return a > 0 && b > 0 && received.substring(0,a).equals(to.substring(0,b))
                && received.substring(a+1).equalsIgnoreCase(to.substring(b+1));
    }

    static final class DeliveryFailure extends RuntimeException {
        private final String category;
        DeliveryFailure(String category){super(PUBLIC_FAILURE);this.category=category;}
        String category(){return category;}
    }
    private static DeliveryFailure failure(String category){return new DeliveryFailure(category);}

    /** Prevent oversized/malformed provider response from growing memory unbounded. */
    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;
        private boolean done;
        @Override public CompletionStage<byte[]> getBody(){return delegate.getBody();}
        @Override public void onSubscribe(Flow.Subscription value){subscription=value;delegate.onSubscribe(value);}
        @Override public void onNext(List<ByteBuffer> items){
            if(done)return;
            for(ByteBuffer item:items){bytes+=item.remaining();if(bytes>MAX_RESPONSE_BYTES){done=true;subscription.cancel();delegate.onError(new IOException("response too large"));return;}}
            delegate.onNext(items);
        }
        @Override public void onError(Throwable error){if(!done){done=true;delegate.onError(error);}}
        @Override public void onComplete(){if(!done){done=true;delegate.onComplete();}}
    }
}
