package com.cloudsync.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.dto.ReconciliationReport;
import com.cloudsync.dto.UsageByType;
import com.cloudsync.dto.UsageResponse;
import com.cloudsync.entity.Role;
import com.cloudsync.security.JsonAccessDeniedHandler;
import com.cloudsync.security.JsonAuthenticationEntryPoint;
import com.cloudsync.security.SecurityConfig;
import com.cloudsync.security.TokenService;
import com.cloudsync.service.StorageReconciler;
import com.cloudsync.service.UsageService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** HTTP contract and access rules of the usage and admin endpoints, with the real security chain. */
@WebMvcTest({UsageController.class, AdminController.class})
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class UsageAdminControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TokenService tokenService;

    @MockitoBean
    private UsageService usageService;
    @MockitoBean
    private StorageReconciler reconciler;

    private final UUID userId = UUID.randomUUID();

    private String bearer(Role role) {
        return "Bearer " + tokenService.issue(userId, role).value();
    }

    @Test
    void usageRequiresAToken() throws Exception {
        mockMvc.perform(get("/api/v1/usage")).andExpect(status().isUnauthorized());
        verifyNoInteractions(usageService);
    }

    @Test
    void usageIsReportedForTheUserInTheToken() throws Exception {
        when(usageService.usage(userId)).thenReturn(new UsageResponse(
                400, 100, 1000, 500, 2, 50.0, List.of(new UsageByType("text/plain", 2L, 400L))));

        mockMvc.perform(get("/api/v1/usage").header("Authorization", bearer(Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(400))
                .andExpect(jsonPath("$.reservedBytes").value(100))
                .andExpect(jsonPath("$.quotaBytes").value(1000))
                .andExpect(jsonPath("$.availableBytes").value(500))
                .andExpect(jsonPath("$.percentUsed").value(50.0))
                .andExpect(jsonPath("$.byContentType[0].contentType").value("text/plain"));
        verify(usageService).usage(userId);
    }

    @Test
    void reconcileRequiresAToken() throws Exception {
        mockMvc.perform(post("/api/v1/admin/reconcile")).andExpect(status().isUnauthorized());
        verifyNoInteractions(reconciler);
    }

    @Test
    void reconcileIsForbiddenForOrdinaryUsers() throws Exception {
        mockMvc.perform(post("/api/v1/admin/reconcile").header("Authorization", bearer(Role.USER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(reconciler);
    }

    @Test
    void reconcileRunsForAdministratorsAndReturnsTheReport() throws Exception {
        when(reconciler.reconcile()).thenReturn(new ReconciliationReport(10, 1, 2, 1, false, false, 0));

        mockMvc.perform(post("/api/v1/admin/reconcile").header("Authorization", bearer(Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.objectsScanned").value(10))
                .andExpect(jsonPath("$.orphansDeleted").value(1))
                .andExpect(jsonPath("$.deletionBlocked").value(false));
    }
}
