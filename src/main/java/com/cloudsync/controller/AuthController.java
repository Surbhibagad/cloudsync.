package com.cloudsync.controller;

import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.RegisterRequest;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UserResponse;
import com.cloudsync.security.CurrentUser;
import com.cloudsync.service.AuthService;
import jakarta.validation.Valid;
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
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** Public. Creates an account (always with the USER role) and returns it WITHOUT any password data. */
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    /** Public. Exchanges email and password for a JWT access token. */
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    /**
     * Protected. Returns the caller's own profile. There is no id parameter: the user is whoever the
     * verified token says, so nobody can ask for another user's data by changing a number.
     */
    @GetMapping("/me")
    public UserResponse me(Authentication authentication) {
        return authService.currentUser(CurrentUser.id(authentication));
    }
}
