package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Registration, login, JWT validation, cookie flags and logout against the real application and database. */
class AuthenticationIT extends IntegrationTestBase {

    private static String body(String name, String email, String password) {
        return "{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    // ------------------------------------------------------------ registration

    @Test
    void registrationCreatesAUserWithoutExposingThePassword() {
        String email = uniqueEmail();

        ApiClient.Reply reply = api.postJson("/api/v1/auth/register", body("Ada Lovelace", email, PASSWORD), null);

        assertThat(reply.status()).isEqualTo(201);
        assertThat(reply.<String>json("$.email")).isEqualTo(email);
        assertThat(reply.text()).doesNotContain(PASSWORD).doesNotContain("password");
        String stored = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(stored).startsWith("$2").isNotEqualTo(PASSWORD);
    }

    @Test
    void newUsersAlwaysGetTheUserRoleAndTheDefaultQuota() {
        String email = uniqueEmail();
        // A client that tries to choose its own role or quota is ignored.
        api.postJson("/api/v1/auth/register",
                "{\"name\":\"Mallory\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
                        + "\",\"role\":\"ADMIN\",\"storageQuotaBytes\":999999999999}", null);

        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = ?", String.class, email)).isEqualTo("USER");
        assertThat(jdbc.queryForObject("SELECT storage_quota_bytes FROM users WHERE email = ?", Long.class, email))
                .isEqualTo(1_073_741_824L);
    }

    @Test
    void registeringTheSameEmailTwiceIsRefusedCaseInsensitively() {
        String email = uniqueEmail();
        assertThat(api.postJson("/api/v1/auth/register", body("First", email, PASSWORD), null).status()).isEqualTo(201);

        ApiClient.Reply again = api.postJson("/api/v1/auth/register", body("Second", email.toUpperCase(), PASSWORD), null);

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.errorCode()).isEqualTo("EMAIL_ALREADY_REGISTERED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE lower(email) = ?", Long.class, email)).isEqualTo(1L);
    }

    @Test
    void invalidRegistrationsAreRejectedWithFieldDetails() {
        ApiClient.Reply shortPassword = api.postJson("/api/v1/auth/register", body("A", uniqueEmail(), "short"), null);
        ApiClient.Reply badEmail = api.postJson("/api/v1/auth/register", body("A", "not-an-email", PASSWORD), null);
        ApiClient.Reply blankName = api.postJson("/api/v1/auth/register", body(" ", uniqueEmail(), PASSWORD), null);
        ApiClient.Reply malformed = api.postJson("/api/v1/auth/register", "{not json", null);

        assertThat(shortPassword.status()).isEqualTo(400);
        assertThat(shortPassword.errorCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(badEmail.status()).isEqualTo(400);
        assertThat(blankName.status()).isEqualTo(400);
        assertThat(malformed.status()).isEqualTo(400);
    }

    // ------------------------------------------------------------ login

    @Test
    void loginReturnsABearerTokenThatOpensProtectedEndpoints() {
        TestUser user = newUser();

        ApiClient.Reply me = api.get("/api/v1/auth/me", user.token());

        assertThat(me.status()).isEqualTo(200);
        assertThat(me.<String>json("$.email")).isEqualTo(user.email());
        assertThat(me.<String>json("$.id")).isEqualTo(user.id());
    }

    @Test
    void loginIsCaseInsensitiveOnTheEmail() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + user.email().toUpperCase() + "\",\"password\":\"" + PASSWORD + "\"}", null);

        assertThat(reply.status()).isEqualTo(200);
    }

    @Test
    void wrongPasswordAndUnknownEmailGiveTheSameAnswer() {
        TestUser user = newUser();

        ApiClient.Reply wrongPassword = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + user.email() + "\",\"password\":\"definitely-wrong-password\"}", null);
        ApiClient.Reply unknownEmail = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + uniqueEmail() + "\",\"password\":\"definitely-wrong-password\"}", null);

        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(unknownEmail.status()).isEqualTo(401);
        assertThat(wrongPassword.errorCode()).isEqualTo("AUTHENTICATION_FAILED");
        // Same message: the response must not reveal which emails are registered.
        assertThat(wrongPassword.<String>json("$.error.message")).isEqualTo(unknownEmail.<String>json("$.error.message"));
        assertThat(wrongPassword.header("Set-Cookie")).isNull();
    }

    @Test
    void loginSetsAnHttpOnlySameSiteStrictCookieScopedToTheApi() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + user.email() + "\",\"password\":\"" + PASSWORD + "\"}", null);

        String cookie = reply.setCookies().stream().filter(c -> c.startsWith("cloudsync_session=")).findFirst().orElseThrow();
        assertThat(cookie).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/api").contains("Max-Age=");
    }

    // ------------------------------------------------------------ JWT validation

    @Test
    void aMissingTokenIsRejectedWith401AndAJsonBody() {
        ApiClient.Reply reply = api.get("/api/v1/files", null);

        assertThat(reply.status()).isEqualTo(401);
        assertThat(reply.errorCode()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void aForgedTokenWithTheRightSecretIsAccepted_soTheRejectionTestsBelowAreMeaningful() {
        TestUser user = newUser();
        String control = forgeToken(user.id(), ISSUER, Instant.now().plusSeconds(600), JWT_SECRET_BASE64, List.of("USER"));

        assertThat(api.get("/api/v1/usage", control).status()).isEqualTo(200);
    }

    @Test
    void anExpiredTokenIsRejected() {
        TestUser user = newUser();
        String token = forgeToken(user.id(), ISSUER, Instant.now().minusSeconds(120), JWT_SECRET_BASE64, List.of("USER"));

        assertThat(api.get("/api/v1/usage", token).status()).isEqualTo(401);
    }

    @Test
    void aTokenFromAnotherIssuerIsRejected() {
        TestUser user = newUser();
        String token = forgeToken(user.id(), "someone-else", Instant.now().plusSeconds(600), JWT_SECRET_BASE64, List.of("USER"));

        assertThat(api.get("/api/v1/usage", token).status()).isEqualTo(401);
    }

    @Test
    void aTokenSignedWithAnotherSecretIsRejected() {
        TestUser user = newUser();
        String otherSecret = java.util.Base64.getEncoder()
                .encodeToString("a-completely-different-secret-value!".getBytes());
        String token = forgeToken(user.id(), ISSUER, Instant.now().plusSeconds(600), otherSecret, List.of("USER"));

        assertThat(api.get("/api/v1/usage", token).status()).isEqualTo(401);
    }

    @Test
    void aTamperedPayloadIsRejected() {
        TestUser user = newUser();
        String[] parts = user.token().split("\\.");
        String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]));
        String tampered = payload.replace("\"USER\"", "\"ADMIN\"");
        assertThat(tampered).isNotEqualTo(payload);
        String forged = parts[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(tampered.getBytes())
                + "." + parts[2];

        assertThat(api.post("/api/v1/admin/reconcile", forged).status()).isEqualTo(401);
    }

    @Test
    void anUnsignedAlgNoneTokenIsRejected() {
        TestUser user = newUser();
        java.util.Base64.Encoder enc = java.util.Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes());
        String payload = enc.encodeToString(("{\"sub\":\"" + user.id() + "\",\"iss\":\"" + ISSUER
                + "\",\"roles\":[\"ADMIN\"],\"exp\":" + (Instant.now().getEpochSecond() + 600) + "}").getBytes());

        assertThat(api.get("/api/v1/usage", header + "." + payload + ".").status()).isEqualTo(401);
    }

    @Test
    void garbageAndMalformedAuthorizationHeadersAreRejected() {
        assertThat(api.get("/api/v1/usage", "not.a.jwt").status()).isEqualTo(401);
        assertThat(api.get("/api/v1/usage", "").status()).isEqualTo(401);
        assertThat(api.getWithRawAuthorization("/api/v1/usage", "Basic dXNlcjpwYXNz").status()).isEqualTo(401);
        assertThat(api.getWithRawAuthorization("/api/v1/usage", "Bearer").status()).isEqualTo(401);
    }

    // ------------------------------------------------------------ cookie authentication

    @Test
    void theSessionCookieAuthenticatesGetRequests() {
        TestUser user = newUser();

        assertThat(api.getWithCookie("/api/v1/auth/me", user.token()).status()).isEqualTo(200);
    }

    @Test
    void cookieRequestsThatChangeStateNeedTheCsrfHeader() {
        TestUser user = newUser();
        String id = uploadOk(user, "csrf.txt", text("csrf test " + System.nanoTime()));

        ApiClient.Reply without = api.deleteWithCookie("/api/v1/files/" + id, user.token(), false);
        assertThat(without.status()).isEqualTo(403);
        assertThat(without.errorCode()).isEqualTo("CSRF_REJECTED");
        assertThat(fileRows(user)).isEqualTo(1);

        ApiClient.Reply with = api.deleteWithCookie("/api/v1/files/" + id, user.token(), true);
        assertThat(with.status()).isEqualTo(204);
    }

    @Test
    void bearerRequestsDoNotNeedTheCsrfHeader() {
        TestUser user = newUser();
        String id = uploadOk(user, "bearer.txt", text("bearer test " + System.nanoTime()));

        assertThat(api.delete("/api/v1/files/" + id, user.token()).status()).isEqualTo(204);
    }

    @Test
    void logoutClearsTheCookieAndWorksEvenWithAStaleToken() {
        ApiClient.Reply reply = api.postJsonWithCookie("/api/v1/auth/logout", "{}", "stale-or-garbage-token", true);

        assertThat(reply.status()).isEqualTo(204);
        String cleared = reply.setCookies().stream().filter(c -> c.startsWith("cloudsync_session=")).findFirst().orElseThrow();
        assertThat(cleared).contains("Max-Age=0");
    }
}
