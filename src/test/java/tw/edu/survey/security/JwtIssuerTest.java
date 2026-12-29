package tw.edu.survey.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.jsonwebtoken.Jwts;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

class JwtIssuerTest {
    @Test
    void signsTheExpectedIdentityForExactlyTwentyFourHours() {
        var signingKey = Jwts.SIG.HS256.key().build();
        var base64 = Base64.getEncoder().encodeToString(signingKey.getEncoded());
        var now = Instant.parse("2026-12-21T05:00:00Z");
        var issuer = new JwtIssuer(base64, Clock.fixed(now, ZoneOffset.UTC));
        var identity = new AuthenticatedUser("member_21", "MEMBER", 4);
        var issued = issuer.issue(identity);
        var parser = Jwts.parser().verifyWith(signingKey).requireIssuer(JwtIssuer.ISSUER)
                .clock(() -> Date.from(now)).build();

        var parsed = parser.parseSignedClaims(issued.value());
        var claims = parsed.getPayload();
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo("HS256");
        assertThat(claims.getSubject()).isEqualTo("member_21");
        assertThat(claims.get("authVersion", Integer.class)).isEqualTo(4);
        assertThat(claims.getIssuedAt().toInstant()).isEqualTo(now);
        assertThat(claims.getExpiration().toInstant()).isEqualTo(now.plus(Duration.ofHours(24)));
        assertThat(issued.expiresIn()).isEqualTo(86400);
        assertThat(UUID.fromString(claims.getId())).isNotNull();
        assertThat(parser.parseSignedClaims(issuer.issue(identity).value()).getPayload().getId())
                .isNotEqualTo(claims.getId());
    }

    @Test
    void acceptsTokenBeforeExpirationButRejectsItAtTheExpirationInstant() {
        var key = Jwts.SIG.HS256.key().build();
        var base64 = Base64.getEncoder().encodeToString(key.getEncoded());
        var now = Instant.parse("2026-12-21T05:00:00Z");
        var exp = now.plus(JwtIssuer.LIFETIME);
        var token = new JwtIssuer(base64, Clock.fixed(now, ZoneOffset.UTC))
                .issue(new AuthenticatedUser("member_21", "MEMBER", 4)).value();

        var beforeExpiration = new JwtIssuer(base64, Clock.fixed(exp.minusMillis(1), ZoneOffset.UTC));
        assertThat(beforeExpiration.verify(token)).hasValueSatisfying(verified -> {
            assertThat(verified.account()).isEqualTo("member_21");
            assertThat(verified.authVersion()).isEqualTo(4);
            assertThat(verified.expiresAt()).isEqualTo(exp);
            assertThat(UUID.fromString(verified.tokenId())).isNotNull();
        });

        var atExpiration = new JwtIssuer(base64, Clock.fixed(exp, ZoneOffset.UTC));
        assertThat(atExpiration.verify(token)).isEmpty();
    }

    @Test
    void refusesAnUnconfiguredOrIncorrectlySizedSigningKey() {
        var clock = Clock.systemUTC();
        assertThrows(IllegalStateException.class, () -> new JwtIssuer("", clock));
        assertThrows(IllegalStateException.class, () -> new JwtIssuer("not valid base64", clock));
        var tooShort = Base64.getEncoder().encodeToString(new byte[16]);
        assertThrows(IllegalStateException.class, () -> new JwtIssuer(tooShort, clock));
    }
}
