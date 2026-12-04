package com.cloudsync.controller;

import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.RegisterRequest;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UserResponse;
import com.cloudsync.security.AuthCookies;
import com.cloudsync.security.CurrentUser;
import com.cloudsync.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP layer of authentication. It validates input ({@code @Valid}), calls the service and shapes
 * the response. It contains no business logic.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Create an account, log in, and see who you are")
public class AuthController {

    private final AuthService authService;
    private final boolean cookieSecure;

    /**
     * @param cookieSecure whether the session cookie gets the {@code Secure} attribute (HTTPS only).
     *                     {@code false} by default so http://localhost works; set COOKIE_SECURE=true in production.
     */
    public AuthController(AuthService authService,
                          @Value("${cloudsync.security.cookie-secure:false}") boolean cookieSecure) {
        this.authService = authService;
        this.cookieSecure = cookieSecure;
    }

    /** Public. Creates an account (always with the USER role) and returns it WITHOUT any password data. */
    @Operation(summary = "Register a new account",
            description = "Always creates the USER role. The password must be 10 to 72 characters.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Account created"),
            @ApiResponse(responseCode = "400", description = "Validation failed"),
            @ApiResponse(responseCode = "409", description = "Email already registered")
    })
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    /**
     * Public. Exchanges email and password for a JWT access token. The same token is also set as an
     * HttpOnly cookie, which is what the browser frontend uses (its JavaScript never handles the token).
     */
    @Operation(summary = "Log in",
            description = "Returns a Bearer token for scripts and Swagger, and sets the HttpOnly session cookie "
                    + "used by the browser frontend.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Logged in"),
            @ApiResponse(responseCode = "401", description = "Wrong email or password (same answer for both)")
    })
    @PostMapping("/login")
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        TokenResponse token = authService.login(request);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE,
                        AuthCookies.issue(token.accessToken(), token.expiresInSeconds(), cookieSecure).toString())
                .body(token);
    }

    /**
     * Public. Deletes the session cookie in the browser. A JWT is stateless, so this cannot revoke a token that was
     * copied elsewhere (it simply expires); it ends the browser session. Always succeeds, even when the
     * cookie is already gone or expired.
     */
    @Operation(summary = "Log out", description = "Clears the session cookie. Tokens are not revoked server-side.")
    @ApiResponse(responseCode = "204", description = "Cookie cleared")
    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, AuthCookies.clear(cookieSecure).toString())
                .build();
    }

    /**
     * Protected. Returns the caller's own profile. There is no id parameter: the user is whoever the
     * verified token says, so nobody can ask for another user's data by changing a number.
     */
    @Operation(summary = "Who am I", security = @SecurityRequirement(name = "bearerAuth"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The caller's profile"),
            @ApiResponse(responseCode = "401", description = "Missing, invalid or expired token")
    })
    @GetMapping("/me")
    public UserResponse me(@Parameter(hidden = true) Authentication authentication) {
        return authService.currentUser(CurrentUser.id(authentication));
    }
}
