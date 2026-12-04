package com.cloudsync.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.controller.AdminController;
import com.cloudsync.controller.AuthController;
import com.cloudsync.controller.UsageController;
import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.ReconciliationReport;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UsageResponse;
import com.cloudsync.entity.Role;
import com.cloudsync.service.AuthService;
import com.cloudsync.service.StorageReconciler;
import com.cloudsync.service.UsageService;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Browser authentication with the HttpOnly cookie: login sets it, the security chain accepts it,
 * state-changing cookie requests need the CSRF header, and logout clears it. Real security chain and
 * real signed tokens; only the services are mocked.
 */
@WebMvcTest({AuthController.class, UsageController.class, AdminController.class})
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class CookieAuthenticationTest {

    private static final String CSRF = "X-Requested-With";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TokenService tokenService;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private UsageService usageService;
    @MockitoBean
    private StorageReconciler reconciler;

    private final UUID userId = UUID.randomUUID();

    private Cookie sessionCookie(Role role) {
        return new Cookie(AuthCookies.NAME, tokenService.issue(userId, role).value());
    }

    private void stubUsage() {
        when(usageService.usage(userId)).thenReturn(new UsageResponse(0, 0, 1000, 1000, 0, 0.0, List.of()));
    }

    @Test
    void loginSetsAnHttpOnlySameSiteStrictCookieAndStillReturnsTheTokenBody() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenReturn(new TokenResponse("jwt-value", "Bearer", 3600));

        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\",\"password\":\"correct-horse-battery\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-value"))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.startsWith("cloudsync_session=jwt-value"),
                        org.hamcrest.Matchers.containsString("HttpOnly"),
                        org.hamcrest.Matchers.containsString("SameSite=Strict"),
                        org.hamcrest.Matchers.containsString("Path=/api"),
                        org.hamcrest.Matchers.containsString("Max-Age=3600"))));
    }

    @Test
    void aValidCookieAuthenticatesASafeRequest() throws Exception {
        stubUsage();

        mockMvc.perform(get("/api/v1/usage").cookie(sessionCookie(Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quotaBytes").value(1000));
    }

    @Test
    void aGarbageCookieIsRejectedLikeAnyInvalidToken() throws Exception {
        mockMvc.perform(get("/api/v1/usage").cookie(new Cookie(AuthCookies.NAME, "not-a-jwt")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void anAuthorizationHeaderIsUsedInsteadOfTheCookie() throws Exception {
        stubUsage();
        String bearer = "Bearer " + tokenService.issue(userId, Role.USER).value();

        // The cookie is garbage, but the header is valid: the header wins and the request succeeds.
        mockMvc.perform(get("/api/v1/usage").header("Authorization", bearer)
                        .cookie(new Cookie(AuthCookies.NAME, "garbage")))
                .andExpect(status().isOk());
    }

    @Test
    void aStateChangingRequestWithOnlyTheCookieNeedsTheCsrfHeader() throws Exception {
        mockMvc.perform(post("/api/v1/admin/reconcile").cookie(sessionCookie(Role.ADMIN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CSRF_REJECTED"));
        verifyNoInteractions(reconciler);
    }

    @Test
    void aWrongCsrfHeaderValueIsRejectedToo() throws Exception {
        mockMvc.perform(post("/api/v1/admin/reconcile").cookie(sessionCookie(Role.ADMIN)).header(CSRF, "something-else"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("CSRF_REJECTED"));
    }

    @Test
    void withTheCsrfHeaderTheCookieRequestIsProcessed() throws Exception {
        when(reconciler.reconcile()).thenReturn(new ReconciliationReport(0, 0, 0, 0, false, false, 0));

        mockMvc.perform(post("/api/v1/admin/reconcile").cookie(sessionCookie(Role.ADMIN)).header(CSRF, "CloudSync"))
                .andExpect(status().isOk());
        verify(reconciler).reconcile();
    }

    @Test
    void rolesStillApplyToCookieSessions() throws Exception {
        mockMvc.perform(post("/api/v1/admin/reconcile").cookie(sessionCookie(Role.USER)).header(CSRF, "CloudSync"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void bearerTokenRequestsNeedNoCsrfHeader() throws Exception {
        when(reconciler.reconcile()).thenReturn(new ReconciliationReport(0, 0, 0, 0, false, false, 0));

        mockMvc.perform(post("/api/v1/admin/reconcile")
                        .header("Authorization", "Bearer " + tokenService.issue(userId, Role.ADMIN).value()))
                .andExpect(status().isOk());
    }

    @Test
    void logoutClearsTheCookie() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout").cookie(sessionCookie(Role.USER)).header(CSRF, "CloudSync"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.startsWith("cloudsync_session=;"),
                        org.hamcrest.Matchers.containsString("Max-Age=0"))));
    }

    @Test
    void logoutWorksWithAnExpiredOrBrokenCookieToo() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout").cookie(new Cookie(AuthCookies.NAME, "expired-garbage"))
                        .header(CSRF, "CloudSync"))
                .andExpect(status().isNoContent());
    }

    @Test
    void logoutWithoutAnyCookieIsHarmless() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")).andExpect(status().isNoContent());
    }

    @Test
    void loginIgnoresAStaleCookie() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenReturn(new TokenResponse("fresh", "Bearer", 60));

        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .cookie(new Cookie(AuthCookies.NAME, "stale-garbage")).header(CSRF, "CloudSync")
                        .content("{\"email\":\"a@example.com\",\"password\":\"correct-horse-battery\"}"))
                .andExpect(status().isOk());
    }
}
