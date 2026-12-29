package tw.edu.survey.mail;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ResendVerificationMailer {
    private static final Logger LOG = LoggerFactory.getLogger(ResendVerificationMailer.class);

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final boolean enabled;
    private final String apiKey;
    private final String sender;
    private final URI sendUrl;

    public ResendVerificationMailer(@Value("${survey.resend.enabled:true}") boolean enabled,
            @Value("${survey.resend.api-key:}") String apiKey, @Value("${survey.resend.from:}") String sender,
            @Value("${survey.resend.send-url:https://api.resend.com/emails}") URI sendUrl) {
        this.enabled = enabled;
        this.apiKey = apiKey.strip();
        this.sender = sender.strip();
        this.sendUrl = sendUrl;
        if (!"https".equalsIgnoreCase(sendUrl.getScheme()) && !("http".equalsIgnoreCase(sendUrl.getScheme())
                && "127.0.0.1".equals(sendUrl.getHost()))) {
            throw new IllegalArgumentException("Resend requires HTTPS or an HTTP test endpoint on loopback.");
        }
    }

    public boolean isConfigured() {
        return enabled && !apiKey.isEmpty() && !sender.isEmpty();
    }

    public boolean send(String recipient, String verificationLink) {
        return sendMessage(recipient, "問序會員信箱驗證",
                "請開啟下方連結並按下確認驗證。連結在 24 小時內有效。\n\n"
                        + verificationLink + "\n\n如果你沒有申請問卷網站會員，可忽略此信。");
    }

    public boolean sendEmailChange(String recipient, String verificationLink) {
        return sendMessage(recipient, "問序會員更換信箱驗證",
                "請開啟下方連結並確認更換信箱。連結在 24 小時內有效。\n\n"
                        + verificationLink + "\n\n如果你沒有申請更換信箱，可忽略此信。");
    }

    public boolean sendPasswordReset(String recipient, String resetLink, int validityMinutes) {
        return sendMessage(recipient, "問序會員重設密碼",
                "請開啟下方連結設定新密碼。連結在 %d 分鐘內有效，且只能使用一次。\n\n".formatted(validityMinutes)
                        + resetLink + "\n\n如果你沒有申請重設密碼，可忽略此信。");
    }

    private boolean sendMessage(String recipient, String subject, String message) {
        try {
            String body = json.writeValueAsString(Map.of(
                    "from", sender, "to", List.of(recipient), "subject", subject, "text", message));

            var request = HttpRequest.newBuilder(sendUrl).timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOG.warn("Resend verification request returned status {}", response.statusCode());
                return false;
            }
            String messageId = json.readTree(response.body()).path("id").asString("");
            return !messageId.isBlank();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | JacksonException | IllegalArgumentException failure) {
            LOG.warn("Resend verification request could not be completed");
            return false;
        }
    }
}
