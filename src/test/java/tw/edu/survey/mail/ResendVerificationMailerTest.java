package tw.edu.survey.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ResendVerificationMailerTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicReference<CapturedRequest> received = new AtomicReference<>();
    private HttpServer mockResend;
    private ResendVerificationMailer mailer;
    private volatile int statusCode;
    private volatile String responseBody;

    @BeforeEach
    void startMockResend() throws IOException {
        statusCode = 200;
        responseBody = "{\"id\":\"test-id\"}";
        mockResend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockResend.createContext("/emails", exchange -> {
            try (exchange) {
                var payload = json.readTree(exchange.getRequestBody().readAllBytes());
                received.set(new CapturedRequest(exchange.getRequestMethod(),
                        exchange.getRequestHeaders().getFirst("Authorization"), payload));
                byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(statusCode, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        mockResend.start();
        mailer = new ResendVerificationMailer(true, "fixture-key", "Survey <sender@example.invalid>",
                URI.create("http://127.0.0.1:" + mockResend.getAddress().getPort() + "/emails"));
    }

    @AfterEach
    void stopMockResend() {
        mockResend.stop(0);
    }

    @Test
    void postsTheResendContractAndReadsTheAcceptedMessageId() {
        String url = "https://survey.example.invalid/verify-email#token=synthetic";
        assertThat(mailer.send("member@example.invalid", url)).isTrue();
        var call = received.get();
        assertThat(call.method()).isEqualTo("POST");
        assertThat(call.authorization()).isEqualTo("Bearer fixture-key");
        assertThat(call.payload().path("to").path(0).asString()).isEqualTo("member@example.invalid");
        assertThat(call.payload().path("from").asString()).isEqualTo("Survey <sender@example.invalid>");
        assertThat(call.payload().path("text").asString()).contains(url);
    }

    @Test
    void treatsRateLimitsAndMissingMessageIdsAsDeliveryFailures() {
        statusCode = 429;
        assertThat(mailer.send("member@example.invalid", "https://survey.example.invalid/verify-email")).isFalse();
        statusCode = 200;
        responseBody = "{}";
        assertThat(mailer.send("member@example.invalid", "https://survey.example.invalid/verify-email")).isFalse();
    }

    @Test
    void requiresBothSettingsAndRejectsPlainHttpToAnExternalHost() {
        var local = URI.create("http://127.0.0.1:8080/emails");
        assertThat(new ResendVerificationMailer(true, "", "sender@example.invalid", local).isConfigured()).isFalse();
        assertThat(new ResendVerificationMailer(true, "fixture-key", "", local).isConfigured()).isFalse();
        assertThat(new ResendVerificationMailer(false, "fixture-key", "sender@example.invalid", local)
                .isConfigured()).isFalse();
        assertThrows(IllegalArgumentException.class, () -> new ResendVerificationMailer(true, "fixture-key",
                "sender@example.invalid", URI.create("http://external.example.invalid/emails")));
    }

    private record CapturedRequest(String method, String authorization, JsonNode payload) {
        @Override
        public String toString() {
            return "CapturedRequest[redacted]";
        }
    }
}
