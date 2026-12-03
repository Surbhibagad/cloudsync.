package com.cloudsync.controller;

import com.cloudsync.dto.UsageResponse;
import com.cloudsync.security.CurrentUser;
import com.cloudsync.service.UsageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/v1/usage}: how much of the quota the caller uses. The user comes from the token. */
@RestController
@RequestMapping("/api/v1/usage")
@Tag(name = "Usage", description = "Storage usage and quota")
@SecurityRequirement(name = "bearerAuth")
public class UsageController {

    private final UsageService usageService;

    public UsageController(UsageService usageService) {
        this.usageService = usageService;
    }

    @Operation(summary = "Storage usage",
            description = "Bytes used by finished files, bytes reserved by uploads in progress, the quota, what is still "
                    + "available, and a breakdown per content type.")
    @GetMapping
    public UsageResponse usage(@Parameter(hidden = true) Authentication authentication) {
        return usageService.usage(CurrentUser.id(authentication));
    }
}
