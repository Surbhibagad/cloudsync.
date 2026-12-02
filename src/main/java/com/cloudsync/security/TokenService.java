package com.cloudsync.security;

import com.cloudsync.config.JwtProperties;
import com.cloudsync.entity.Role;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * Creates signed JWT access tokens.
 *
 * <p>A token contains only what the API needs to recognise the caller:
 * <ul>
 *   <li>{@code iss}: who issued it (this application)</li>
 *   <li>{@code sub}: the user's id (UUID), the ONLY identity the API trusts</li>
 *   <li>{@code iat} / {@code exp}: issued-at and expiry</li>
 *   <li>{@code jti}: a unique id for this token</li>
 *   <li>{@code roles}: authorization roles</li>
 * </ul>
 * No email, name or password. A JWT is only signed, not encrypted: anyone holding it can read it.
 */
@Component
public class TokenService {

    private final JwtEncoder jwtEncoder;
    private final JwtProperties properties;
    private final Clock clock;

    public TokenService(JwtEncoder jwtEncoder, JwtProperties properties, Clock clock) {
        this.jwtEncoder = jwtEncoder;
        this.properties = properties;
        this.clock = clock;
    }

    public IssuedToken issue(UUID userId, Role role) {
        Instant issuedAt = Instant.now(clock);
        Duration lifetime = Duration.ofMinutes(properties.expirationMinutes());

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(userId.toString())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(lifetime))
                .id(UUID.randomUUID().toString())
                .claim("roles", List.of(role.name()))
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        Jwt jwt = jwtEncoder.encode(JwtEncoderParameters.from(header, claims));
        return new IssuedToken(jwt.getTokenValue(), lifetime.toSeconds());
    }
}
