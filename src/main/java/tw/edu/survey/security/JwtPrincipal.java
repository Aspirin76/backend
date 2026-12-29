package tw.edu.survey.security;

import java.time.Instant;

public record JwtPrincipal(String account, String role, String tokenId, Instant expiresAt, int authVersion) {
}
