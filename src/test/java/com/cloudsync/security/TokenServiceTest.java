package com.cloudsync.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudsync.config.JwtConfig;
import com.cloudsync.config.JwtProperties;
import com.cloudsync.entity.Role;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Tests token creation and the validation rules of the real decoder, with no Spring context. */
class TokenServiceTest {

    /** Base64 of 32 ASCII bytes. For tests only. */
    private static final String SECRET = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    private final JwtProperties properties = new JwtProperties(SECRET, 60, "cloudsync-test");
    private final JwtConfig config = new JwtConfig();
    private final SecretKey key = config.jwtSecretKey(properties);
    private final JwtEncoder encoder = config.jwtEncoder(key);
    private final JwtDecoder decoder = config.jwtDecoder(key, properties);

    private final TokenService tokenService = new TokenService(encoder, properties, Clock.systemUTC());

    @Test
    void issuedTokenCarriesTheExpectedClaimsAndNothingPersonal() {
        UUID userId = UUID.randomUUID();

        IssuedToken token = tokenService.issue(userId, Role.USER);
        Jwt jwt = decoder.decode(token.value());

        assertThat(jwt.getSubject()).isEqualTo(userId.toString());
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("cloudsync-test");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("USER");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(60));
        assertThat(token.expiresInSeconds()).isEqualTo(3600);
        // No email, name or password inside the token.
        assertThat(jwt.getClaims().keySet()).containsExactlyInAnyOrder("iss", "sub", "iat", "exp", "jti", "roles");
    }

    @Test
    void everyTokenGetsAUniqueId() {
        UUID userId = UUID.randomUUID();

        String first = decoder.decode(tokenService.issue(userId, Role.USER).value()).getId();
        String second = decoder.decode(tokenService.issue(userId, Role.USER).value()).getId();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void expiredTokenIsRejected() {
        Clock twoHoursAgo = Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC);
        String expired = new TokenService(encoder, properties, twoHoursAgo).issue(UUID.randomUUID(), Role.USER).value();

        assertThatThrownBy(() -> decoder.decode(expired)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        SecretKey otherKey = new SecretKeySpec(
                "ffffffffffffffffffffffffffffffff".getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        JwtEncoder otherEncoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(otherKey));
        String forged = new TokenService(otherEncoder, properties, Clock.systemUTC())
                .issue(UUID.randomUUID(), Role.ADMIN).value();

        assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        JwtProperties otherIssuer = new JwtProperties(SECRET, 60, "someone-else");
        String token = new TokenService(encoder, otherIssuer, Clock.systemUTC())
                .issue(UUID.randomUUID(), Role.USER).value();

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void aSecretThatIsTooShortStopsTheApplication() {
        String shortSecret = Base64.getEncoder().encodeToString("only-16-bytes-ok".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> config.jwtSecretKey(new JwtProperties(shortSecret, 60, "x")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("too short")
                .hasMessageNotContaining(shortSecret);
    }

    @Test
    void aSecretThatIsNotBase64StopsTheApplication() {
        assertThatThrownBy(() -> config.jwtSecretKey(new JwtProperties("REPLACE_WITH_GENERATED_SECRET", 60, "x")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not valid Base64")
                .hasMessageNotContaining("REPLACE_WITH_GENERATED_SECRET");
    }

    @Test
    void propertiesNeverPrintTheSecret() {
        assertThat(properties.toString()).doesNotContain(SECRET);
    }
}
