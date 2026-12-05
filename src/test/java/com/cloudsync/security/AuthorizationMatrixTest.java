package com.cloudsync.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.controller.AdminController;
import com.cloudsync.controller.AuthController;
import com.cloudsync.controller.FileController;
import com.cloudsync.controller.UsageController;
import com.cloudsync.service.AuthService;
import com.cloudsync.service.FileService;
import com.cloudsync.service.StorageReconciler;
import com.cloudsync.service.UsageService;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Authorization matrix: every protected endpoint against three callers (anonymous, USER, ADMIN), written
 * with Spring Security Test's {@code jwt()} post-processor, which places an authenticated JWT in the
 * request without signing anything. It checks only what the SECURITY layer decides (401, 403 or "let
 * through"); the services are mocks, so what happens after the request is let through is tested elsewhere.
 */
@WebMvcTest({FileController.class, UsageController.class, AdminController.class, AuthController.class})
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class AuthorizationMatrixTest {

    private static final String ID = "3f2c1a9e-0d44-4b52-9f4a-1d6a4e0b7c11";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private FileService fileService;
    @MockitoBean
    private UsageService usageService;
    @MockitoBean
    private StorageReconciler reconciler;
    @MockitoBean
    private AuthService authService;

    /** method, path, true when the endpoint is reserved for administrators */
    static Stream<Arguments> protectedEndpoints() {
        return Stream.of(
                Arguments.of("GET", "/api/v1/files", false),
                Arguments.of("GET", "/api/v1/files/duplicates", false),
                Arguments.of("GET", "/api/v1/files/" + ID, false),
                Arguments.of("GET", "/api/v1/files/" + ID + "/download", false),
                Arguments.of("DELETE", "/api/v1/files/" + ID, false),
                Arguments.of("GET", "/api/v1/usage", false),
                Arguments.of("GET", "/api/v1/auth/me", false),
                Arguments.of("POST", "/api/v1/admin/reconcile", true));
    }

    private int status(String method, String path, org.springframework.test.web.servlet.request.RequestPostProcessor caller)
            throws Exception {
        var builder = request(HttpMethod.valueOf(method), path);
        if (caller != null) {
            builder = builder.with(caller);
        }
        return mockMvc.perform(builder).andReturn().getResponse().getStatus();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor caller(String role) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()).claim("roles", java.util.List.of(role)))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    @ParameterizedTest(name = "anonymous {0} {1} -> 401")
    @MethodSource("protectedEndpoints")
    void anonymousCallersAreRejected(String method, String path, boolean adminOnly) throws Exception {
        assertThat(status(method, path, null)).isEqualTo(401);
    }

    @ParameterizedTest(name = "USER {0} {1} (admin only: {2})")
    @MethodSource("protectedEndpoints")
    void ordinaryUsersAreLetThroughExceptOnAdminEndpoints(String method, String path, boolean adminOnly) throws Exception {
        int status = status(method, path, caller("USER"));

        if (adminOnly) {
            assertThat(status).isEqualTo(403);
        } else {
            assertThat(status).isNotIn(401, 403);
        }
    }

    @ParameterizedTest(name = "ADMIN {0} {1}")
    @MethodSource("protectedEndpoints")
    void administratorsAreLetThroughEverywhere(String method, String path, boolean adminOnly) throws Exception {
        assertThat(status(method, path, caller("ADMIN"))).isNotIn(401, 403);
    }

    @Test
    void unknownPathsAreUnauthorizedNotNotFoundForAnonymousCallers() throws Exception {
        // 404 for an anonymous caller would reveal which paths exist.
        assertThat(status("GET", "/api/v1/does-not-exist", null)).isEqualTo(401);
        assertThat(status("GET", "/api/v1/admin/anything", null)).isEqualTo(401);
    }

    @Test
    void adminPathsAreForbiddenForUsersEvenWhenTheyDoNotExist() throws Exception {
        assertThat(status("GET", "/api/v1/admin/anything", caller("USER"))).isEqualTo(403);
    }

    @Test
    void anAuthenticatedTokenWithoutAnyRoleIsNotAnAdministrator() throws Exception {
        var noRole = jwt().jwt(j -> j.subject(UUID.randomUUID().toString()));

        assertThat(status("POST", "/api/v1/admin/reconcile", noRole)).isEqualTo(403);
    }
}
