package jp.vemi.mirel.foundation.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import freemarker.template.Configuration;
import jp.vemi.mirel.foundation.service.EmailTemplateService;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class CloudflareEmailSenderTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger redirected = new AtomicInteger();
    private final AtomicReference<String> request = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private HttpServer server;
    private int status = 200;
    private String response;
    private long delayMs;
    private long bodyDelayMs;
    private static final String TO = "recipient@example.invalid";
    private static final String TOKEN = "fixture-private-token";
    private static final String ACCEPTED = "{\"success\":true,\"errors\":[],\"messages\":[],\"result\":{\"message_id\":\"<fixture@example.invalid>\",\"delivered\":[],\"queued\":[\"recipient@example.invalid\"],\"permanent_bounces\":[],\"suppressed_recipients\":[]}}";

    @BeforeEach void start() throws Exception {
        response=ACCEPTED;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/send", exchange->{
            calls.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMs>0) {try{Thread.sleep(delayMs);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
            if(status==307)exchange.getResponseHeaders().set("Location", "/redirected");
            byte[] b=response.getBytes(StandardCharsets.UTF_8);
            try {exchange.sendResponseHeaders(status,b.length);if(bodyDelayMs>0){try{Thread.sleep(bodyDelayMs);}catch(InterruptedException e){Thread.currentThread().interrupt();}}exchange.getResponseBody().write(b);}finally{exchange.close();}
        });
        server.createContext("/redirected", exchange->{redirected.incrementAndGet();exchange.sendResponseHeaders(200,-1);exchange.close();});
        server.start();
    }
    @AfterEach void stop(){if(server!=null)server.stop(0);}
    private CloudflareEmailSender sender(Duration timeout){return new CloudflareEmailSender(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/send"),TOKEN,"no-reply@mail.mirel.vemi.jp",timeout);}

    @Test void sendsBothBodiesAndRequiresAcceptedRecipient() throws Exception {
        sender(Duration.ofSeconds(2)).send(TO,"subject","OTP fixture text","<p>OTP fixture html</p>");
        JsonNode payload=json.readTree(request.get());
        assertEquals("no-reply@mail.mirel.vemi.jp",payload.path("from").asText());
        assertEquals(TO,payload.path("to").get(0).asText());
        assertEquals("subject",payload.path("subject").asText());
        assertEquals("OTP fixture text",payload.path("text").asText());
        assertEquals("<p>OTP fixture html</p>",payload.path("html").asText());
        assertEquals("Bearer "+TOKEN,authorization.get());assertEquals(1,calls.get());
    }
    @Test void rejectsSuppressionBounceWrongRecipientMissingIdAndInvalidEnvelope(){
        for(String bad:new String[]{ACCEPTED.replace("<fixture@example.invalid>",""),ACCEPTED.replace("recipient@example.invalid","someone@example.invalid"),ACCEPTED.replace("\"suppressed_recipients\":[]","\"suppressed_recipients\":[\"recipient@example.invalid\"]"),ACCEPTED.replace("\"permanent_bounces\":[]","\"permanent_bounces\":[\"recipient@example.invalid\"]"),ACCEPTED.replace("true","false"),"garbage fixture-private-token recipient@example.invalid",ACCEPTED+"{}",ACCEPTED.replace("\"success\":true","\"success\":false,\"success\":true")}){
            response=bad;
            RuntimeException failure=assertThrows(RuntimeException.class,()->sender(Duration.ofSeconds(2)).send(TO,"subject","secret-otp-fixture","<p>fixture</p>"));
            assertFalse(failure.toString().contains(TOKEN));assertFalse(failure.toString().contains(TO));assertFalse(failure.toString().contains("secret-otp-fixture"));assertNull(failure.getCause());
        }
        assertEquals(8,calls.get());
    }
    @Test void redirectAndProviderRejectionsNeverRetry(){
        for(int code:new int[]{307,400,403,429,500}){status=code;assertThrows(RuntimeException.class,()->sender(Duration.ofSeconds(2)).send(TO,"subject","text","<p>html</p>"));}
        assertEquals(5,calls.get());assertEquals(0,redirected.get());
    }
    @Test void timeoutAfterHeadersFailClosedWithoutRetry(){
        bodyDelayMs=900;
        assertThrows(RuntimeException.class,()->sender(Duration.ofMillis(300)).send(TO,"subject","text","<p>html</p>"));
        assertEquals(1,calls.get());
    }
    @Test void oversizedResponseFailClosedWithoutRetry(){
        response="x".repeat(100_000);
        assertThrows(RuntimeException.class,()->sender(Duration.ofSeconds(2)).send(TO,"subject","text","<p>html</p>"));
        assertEquals(1,calls.get());
    }
    @Test void immediateDeliveryIsAccepted() {
        response=ACCEPTED.replace("\"delivered\":[]","\"delivered\":[\"recipient@example.invalid\"]").replace("\"queued\":[\"recipient@example.invalid\"]","\"queued\":[]");
        sender(Duration.ofSeconds(2)).send(TO,"subject","text","<p>html</p>");assertEquals(1,calls.get());
    }
    @Test void invalidRecipientTokenOrMissingBodyDoesNotSend(){
        assertThrows(RuntimeException.class,()->sender(Duration.ofSeconds(2)).send("bad\naddress@example.invalid","subject","text","<p>html</p>"));
        assertThrows(RuntimeException.class,()->sender(Duration.ofSeconds(2)).send(TO,"subject","","<p>html</p>"));
        assertThrows(RuntimeException.class,()->new CloudflareEmailSender(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/send"),"bad\r\ntoken","no-reply@mail.mirel.vemi.jp",Duration.ofSeconds(2)));
        assertEquals(0,calls.get());
    }
    @Test void plainTextFallbackPreservesOtpAndMagicLinkWithoutStyle(){
        String plain=CloudflareEmailServiceImpl.toPlainText("<html><head><style>SECRET_STYLE</style></head><body><p>OTP 123456</p><a href=\"https://example.invalid/auth?token=fixture&amp;next=1\">Open</a></body></html>");
        assertTrue(plain.contains("123456"));assertTrue(plain.contains("https://example.invalid/auth?token=fixture&next=1"));assertFalse(plain.contains("SECRET_STYLE"));
    }

    @Test void allRealTemplatesKeepTheirActionableContentInTextAlternative() throws Exception {
        Configuration config=new Configuration(Configuration.VERSION_2_3_32);
        config.setClassForTemplateLoading(CloudflareEmailSenderTest.class,"/templates");
        config.setDefaultEncoding("UTF-8");
        EmailTemplateService renderer=new EmailTemplateService(config);
        String magic="https://mirel.example.invalid/auth/magic-verify?token=fixture";
        for(String template:new String[]{"otp-login","otp-password-reset","otp-email-verification"}) {
            String html=renderer.processTemplate(template,Map.of("otpCode","123456","expirationMinutes",5,"magicLink",magic,"domain","mirel.example.invalid"));
            String text=CloudflareEmailServiceImpl.toPlainText(html);
            assertTrue(text.contains("123456"),template);assertTrue(text.contains(magic),template);assertTrue(text.contains("5"),template);
        }
        String setup="https://mirel.example.invalid/auth/setup-account?token=fixture";
        String account=renderer.processTemplate("account-setup",Map.of("displayName","Fixture User","username","fixture","email",TO,"setupLink",setup));
        assertTrue(CloudflareEmailServiceImpl.toPlainText(account).contains(setup));
        String pwd="https://mirel.example.invalid/auth/password-reset?token=fixture";
        String reset=renderer.processTemplate("password-reset-link",Map.of("resetLink",pwd,"expirationHours",24));
        assertTrue(CloudflareEmailServiceImpl.toPlainText(reset).contains(pwd));
    }
}
