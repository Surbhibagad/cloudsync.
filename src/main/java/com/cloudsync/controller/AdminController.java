package com.cloudsync.controller;

import com.cloudsync.dto.ReconciliationReport;
import com.cloudsync.service.StorageReconciler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operations for administrators. Everything under {@code /api/v1/admin/**} requires the ADMIN role;
 * that rule lives in SecurityConfig, so a normal user gets 403 before this class is reached.
 */
@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Admin", description = "Operations for administrators (ADMIN role only)")
@SecurityRequirement(name = "bearerAuth")
public class AdminController {

    private final StorageReconciler reconciler;

    public AdminController(StorageReconciler reconciler) {
        this.reconciler = reconciler;
    }

    @Operation(summary = "Run storage reconciliation now",
            description = "Compares the objects in storage with the database records and, unless dry-run is configured, "
                    + "removes orphaned objects (see ARCHITECTURE.md for the safeguards). Returns what it found.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The run finished"),
            @ApiResponse(responseCode = "403", description = "The caller is not an administrator"),
            @ApiResponse(responseCode = "503", description = "Object storage unavailable")
    })
    @PostMapping("/reconcile")
    public ReconciliationReport reconcile() {
        return reconciler.reconcile();
    }
}
