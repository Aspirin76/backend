package tw.edu.survey.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@Component
public class JwtIssuer {
    static final String ISSUER = "dynamic-survey";
    static final Duration LIFETIME = Duration.ofHours(24);

    private static final String AUTH_VERSION = "authVersion";

    private final SecretKey signingKey;
    private final Clock clock;
    private final JwtParser parser;

    @Autowired
    public JwtIssuer(@Value("${SURVEY_JWT_SECRET_BASE64:${survey.jwt.secret-base64:}}") String base64Secret) {
        this(base64Secret, Clock.systemUTC());
    }

    JwtIssuer(String base64Secret, Clock clock) {
        this.signingKey = loadKey(base64Secret);
        this.clock = clock;
        this.parser = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(ISSUER)
                .clock(() -> Date.from(clock.instant()))
                .sig().clear().add(Jwts.SIG.HS256).and()
                .build();
    }

    public IssuedToken issue(AuthenticatedUser identity) {
        var issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        var expiresAt = issuedAt.plus(LIFETIME);
        String value = Jwts.builder()
                .issuer(ISSUER)
                .subject(identity.account())
                .id(UUID.randomUUID().toString())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .claim(AUTH_VERSION, identity.authVersion())
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        return new IssuedToken(value, LIFETIME.toSeconds());
    }

    public Optional<VerifiedToken> verify(String value) {
        try {
            var claims = parser.parseSignedClaims(value).getPayload();
            var expiresAt = claims.getExpiration();
            String account = claims.getSubject();
            Integer authVersion = claims.get(AUTH_VERSION, Integer.class);
            if (expiresAt == null || !expiresAt.toInstant().isAfter(clock.instant())
                    || account == null || account.isBlank() || account.length() > 50
                    || authVersion == null || authVersion < 0) {
                return Optional.empty();
            }
            String tokenId = claims.getId();
            if (tokenId == null || !UUID.fromString(tokenId).toString().equals(tokenId)) {
                return Optional.empty();
            }
            return Optional.of(new VerifiedToken(account, authVersion, tokenId, expiresAt.toInstant()));
        } catch (JwtException | IllegalArgumentException invalidToken) {
            return Optional.empty();
        }
    }

    public record VerifiedToken(String account, int authVersion, String tokenId, Instant expiresAt) {
    }

    private static SecretKey loadKey(String configuredSecret) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(configuredSecret.strip());
        } catch (IllegalArgumentException invalidBase64) {
            throw new IllegalStateException("Configure a Base64-encoded 32-byte JWT signing key.");
        }
        if (key.length != 32) {
            throw new IllegalStateException("Configure a Base64-encoded 32-byte JWT signing key.");
        }
        return Keys.hmacShaKeyFor(key);
    }

    public record IssuedToken(String value, long expiresIn) {
        @Override
        public String toString() {
            return "IssuedToken[redacted]";
        }
    }
}
