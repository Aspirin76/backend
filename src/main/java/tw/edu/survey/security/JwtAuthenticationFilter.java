package tw.edu.survey.security;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import tw.edu.survey.dao.QuizUserDao;

final class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final String BEARER_PREFIX = "Bearer ";
    private static final int MAX_TOKEN_LENGTH = 4096;

    private final JwtIssuer jwtIssuer;
    private final QuizUserDao users;

    JwtAuthenticationFilter(JwtIssuer jwtIssuer, QuizUserDao users) {
        this.jwtIssuer = jwtIssuer;
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        bearerToken(request)
                .flatMap(jwtIssuer::verify)
                .flatMap(token -> users.findAuthenticatedAccount(token.account(), token.authVersion(), token.tokenId())
                        .filter(user -> user.account().equals(token.account()))
                        .map(user -> new JwtPrincipal(user.account(), user.role(), token.tokenId(), token.expiresAt(),
                                token.authVersion())))
                .ifPresent(JwtAuthenticationFilter::authenticate);
        chain.doFilter(request, response);
    }

    private static void authenticate(JwtPrincipal principal) {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + principal.role())));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }

    private static Optional<String> bearerToken(HttpServletRequest request) {
        var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!headers.hasMoreElements()) {
            return Optional.empty();
        }
        String header = headers.nextElement();
        if (headers.hasMoreElements() || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return Optional.empty();
        }
        String value = header.substring(BEARER_PREFIX.length()).strip();
        if (value.isEmpty() || value.length() > MAX_TOKEN_LENGTH || value.indexOf(',') >= 0) {
            return Optional.empty();
        }
        return Optional.of(value);
    }
}
