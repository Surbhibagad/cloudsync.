package com.cloudsync.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.config.JwtProperties;
import com.cloudsync.controller.AuthController;
import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.RegisterRequest;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UserResponse;
import com.cloudsync.entity.Role;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.EmailAlreadyRegisteredException;
import com.cloudsync.service.AuthService;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Runs the real Spring Security filter chain (JWT decoding, authorization rules, CORS, JSON error
 * responses) in front of AuthController. Only AuthService is mocked, so no database is needed.
 * Tokens are real signed JWTs, created with the same encoder the application uses.
 */
@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=" + AuthSecurityTest.SECRET,
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class AuthSecurityTest {

    /** Base64 of 32 ASCII bytes. For tests only. */
    static final String SECRET = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    private static final String ME = "/api/v1/auth/me";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String REGISTER = "/api/v1/auth/register";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TokenService tokenService;
    @Autowired
    private JwtEncoder jwtEncoder;
    @Autowired
    private JwtProperties jwtProperties;

    @MockitoBean
    private AuthService authService;

    // ================= registration =================

    @Test
    void registrationIsPublicAndNeverReturnsPasswordData() throws Exception {
        when(authService.register(any(RegisterRequest.class)))
                .thenReturn(new UserResponse(UUID.randomUUID(), "Ada Lovelace", "ada@example.com", Instant.now()));

        mockMvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Ada Lovelace","email":"ada@example.com","password":"correct-horse-battery"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("ada@example.com"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void registrationWithInvalidInputIsRejectedAndTheResponseDoesNotEchoThePassword() throws Exception {
        String body = mockMvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"","email":"not-an-email","password":"tiny-pw"}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("name: must not be blank")
                .contains("email: must be a valid email address")
                .contains("password: must be between 10 and 72 characters")
                .doesNotContain("tiny-pw");
        verifyNoInteractions(authService);
    }

    @Test
    void theRegistrationRequestHasNoFieldThroughWhichAClientCouldChooseARoleOrId() {
        // Whatever the JSON mapper does with unknown fields, a value can only reach the service
        // through these three components. There is no role or id to set.
        assertThat(Arrays.stream(RegisterRequest.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactly("name", "email", "password");
    }

    @Test
    void registrationWithAnExistingEmailReturns409() throws Exception {
        when(authService.register(any(RegisterRequest.class))).thenThrow(new EmailAlreadyRegisteredException());

        mockMvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Ada","email":"ada@example.com","password":"correct-horse-battery"}"""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("EMAIL_ALREADY_REGISTERED"));
    }

    @Test
    void malformedJsonReturns400WithoutParserDetails() throws Exception {
        mockMvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"));
    }

    // ================= login =================

    @Test
    void loginWithCorrectCredentialsReturnsAToken() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenReturn(new TokenResponse("signed-jwt", "Bearer", 3600));

        mockMvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"ada@example.com","password":"correct-horse-battery"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("signed-jwt"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresInSeconds").value(3600));
    }

    @Test
    void loginWithAnInvalidPasswordReturns401WithAGenericMessage() throws Exception {
        when(authService.login(any(LoginRequest.class)))
                .thenThrow(new AuthenticationFailedException("Invalid email or password"));

        mockMvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"ada@example.com","password":"wrong-password-123"}"""))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.error.message").value("Invalid email or password"));
    }

    @Test
    void loginWithMissingFieldsReturns400() throws Exception {
        mockMvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(authService);
    }

    @Test
    void loginStillWorksWhenTheClientSendsAnOldExpiredToken() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenReturn(new TokenResponse("new-jwt", "Bearer", 3600));

        mockMvc.perform(post(LOGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken(Duration.ofHours(2)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"ada@example.com","password":"correct-horse-battery"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-jwt"));
    }

    // ================= unauthorized access =================

    @Test
    void protectedEndpointWithoutATokenReturns401InTheStandardFormat() throws Exception {
        mockMvc.perform(get(ME))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        verifyNoInteractions(authService);
    }

    @Test
    void anyOtherUrlRequiresAuthenticationSoUnknownPathsAreNotRevealed() throws Exception {
        mockMvc.perform(get("/api/v1/files"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void aValidTokenGivesAccessAndTheUserIdComesFromTheToken() throws Exception {
        UUID userId = UUID.randomUUID();
        when(authService.currentUser(userId))
                .thenReturn(new UserResponse(userId, "Ada Lovelace", "ada@example.com", Instant.now()));

        mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken(userId, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(userId.toString()))
                .andExpect(jsonPath("$.email").value("ada@example.com"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        verify(authService).currentUser(userId);
    }

    @Test
    void aUserIdSuppliedByTheClientIsIgnored() throws Exception {
        UUID tokenUser = UUID.randomUUID();
        UUID someoneElse = UUID.randomUUID();
        when(authService.currentUser(tokenUser))
                .thenReturn(new UserResponse(tokenUser, "Me", "me@example.com", Instant.now()));

        mockMvc.perform(get(ME)
                        .param("userId", someoneElse.toString())
                        .param("id", someoneElse.toString())
                        .header("X-User-Id", someoneElse.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken(tokenUser, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(tokenUser.toString()));

        verify(authService).currentUser(tokenUser);
        verify(authService, never()).currentUser(someoneElse);
    }

    // ================= invalid tokens (all must be a plain 401) =================

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        expectUnauthorized(expiredToken(Duration.ofHours(2)));
    }

    @Test
    void aTokenThatExpiredOneMinuteAgoIsRejected() throws Exception {
        // Issued 61 minutes ago with a 60 minute lifetime: expired for 1 minute. No grace period.
        expectUnauthorized(expiredToken(Duration.ofMinutes(61)));
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRejected() throws Exception {
        SecretKey attackerKey = new SecretKeySpec(
                "ffffffffffffffffffffffffffffffff".getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        JwtEncoder attackerEncoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(attackerKey));
        String forged = new TokenService(attackerEncoder, jwtProperties, Clock.systemUTC())
                .issue(UUID.randomUUID(), Role.ADMIN).value();

        expectUnauthorized(forged);
    }

    @Test
    void aTokenWithATamperedSignatureIsRejected() throws Exception {
        String[] parts = validToken(UUID.randomUUID(), Role.USER).split("\\.");
        char first = parts[2].charAt(0);
        String tamperedSignature = (first == 'A' ? 'B' : 'A') + parts[2].substring(1);

        expectUnauthorized(parts[0] + "." + parts[1] + "." + tamperedSignature);
    }

    @Test
    void aTokenWhoseContentWasChangedIsRejected() throws Exception {
        // An attacker rewrites the payload to claim the ADMIN role but cannot recompute the signature.
        String[] parts = validToken(UUID.randomUUID(), Role.USER).split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("USER", "ADMIN");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));

        expectUnauthorized(parts[0] + "." + forgedPayload + "." + parts[2]);
    }

    @Test
    void aTokenFromAnotherIssuerIsRejected() throws Exception {
        JwtProperties other = new JwtProperties(jwtProperties.secret(), 60, "evil-issuer");
        String token = new TokenService(jwtEncoder, other, Clock.systemUTC()).issue(UUID.randomUUID(), Role.USER).value();

        expectUnauthorized(token);
    }

    @Test
    void anUnsignedTokenWithAlgorithmNoneIsRejected() throws Exception {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(
                ("{\"sub\":\"" + UUID.randomUUID() + "\",\"iss\":\"cloudsync-test\",\"exp\":9999999999,\"roles\":[\"ADMIN\"]}")
                        .getBytes(StandardCharsets.UTF_8));

        expectUnauthorized(header + "." + payload + ".");
    }

    @Test
    void garbageInsteadOfATokenIsRejected() throws Exception {
        expectUnauthorized("this-is-not-a-jwt");
    }

    @Test
    void anotherAuthenticationSchemeIsNotAccepted() throws Exception {
        mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNzd29yZA=="))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void theErrorForABadTokenIsTheSameGenericMessageWhateverTheReason() throws Exception {
        String expiredBody = mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + expiredToken(Duration.ofHours(2))))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String garbageBody = mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, "Bearer garbage"))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        // Only the timestamp differs. The decoder's own message (which names the failure) is never shown.
        assertThat(expiredBody.replaceAll("\"timestamp\":\"[^\"]*\"", ""))
                .isEqualTo(garbageBody.replaceAll("\"timestamp\":\"[^\"]*\"", ""))
                .doesNotContainIgnoringCase("signature")
                .doesNotContainIgnoringCase("jwt");
    }

    // ================= authorization rules =================

    @Test
    void aNormalUserIsForbiddenFromAdminUrls() throws Exception {
        mockMvc.perform(get("/api/v1/admin/anything")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken(UUID.randomUUID(), Role.USER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void anAdminPassesTheAdminRuleAndOnlyGetsNotFoundBecauseNoAdminEndpointExistsYet() throws Exception {
        mockMvc.perform(get("/api/v1/admin/anything")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken(UUID.randomUUID(), Role.ADMIN)))
                .andExpect(status().isNotFound());
    }

    @Test
    void adminUrlsWithoutATokenAreUnauthorizedNotForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/anything"))
                .andExpect(status().isUnauthorized());
    }

    // ================= CORS =================

    @Test
    void aPreflightFromTheConfiguredFrontendOriginIsAllowed() throws Exception {
        mockMvc.perform(options(LOGIN)
                        .header(HttpHeaders.ORIGIN, "http://localhost:5500")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5500"));
    }

    @Test
    void aPreflightFromAnyOtherOriginIsRefused() throws Exception {
        mockMvc.perform(options(LOGIN)
                        .header(HttpHeaders.ORIGIN, "http://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());
    }

    // ================= helpers =================

    private void expectUnauthorized(String token) throws Exception {
        mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        // A rejected token must never get as far as the controller or the service.
        verifyNoInteractions(authService);
    }

    private String validToken(UUID userId, Role role) {
        return tokenService.issue(userId, role).value();
    }

    /** A correctly signed token that was issued {@code age} ago, so it is expired if age > 60 minutes. */
    private String expiredToken(Duration age) {
        Clock past = Clock.fixed(Instant.now().minus(age), ZoneOffset.UTC);
        return new TokenService(jwtEncoder, jwtProperties, past).issue(UUID.randomUUID(), Role.USER).value();
    }
}
