package com.cloudsync.service;

import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.RegisterRequest;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UserResponse;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.EmailAlreadyRegisteredException;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.repository.UserRepository;
import com.cloudsync.security.IssuedToken;
import com.cloudsync.security.TokenService;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Registration, login and "who am I". All authentication business rules live here, not in the controller.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    /** BCrypt silently ignores everything after the 72nd byte, so longer passwords are refused. */
    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    private static final String BAD_LOGIN_MESSAGE = "Invalid email or password";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;

    /**
     * A hash of a throwaway password. When a login names an unknown email we still compare against
     * this hash, so unknown emails and wrong passwords take about the same time and cannot be told
     * apart by measuring the response time.
     */
    private final String dummyHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, TokenService tokenService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.dummyHash = passwordEncoder.encode("not-a-real-password-" + UUID.randomUUID());
    }

    public UserResponse register(RegisterRequest request) {
        if (exceedsBcryptLimit(request.password())) {
            throw new InvalidRequestException("Password must be at most 72 bytes long when encoded as UTF-8");
        }
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmail(email)) {
            throw new EmailAlreadyRegisteredException();
        }

        // Only the BCrypt hash is stored. The plain password is never saved or logged.
        User user = new User(request.name().trim(), email, passwordEncoder.encode(request.password()));
        try {
            // saveAndFlush sends the INSERT immediately, so a unique-constraint violation surfaces here.
            user = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // Two registrations with the same email raced past the check above.
            // The database's unique constraint on email is what really guarantees uniqueness.
            throw new EmailAlreadyRegisteredException();
        }
        log.info("Registered new user {}", user.getId());
        return UserResponse.from(user);
    }

    public TokenResponse login(LoginRequest request) {
        Optional<User> found = userRepository.findByEmail(normalizeEmail(request.email()));

        // Always run exactly one BCrypt comparison, whether or not the user exists.
        boolean tooLong = exceedsBcryptLimit(request.password());
        String candidate = tooLong ? "" : request.password();
        String hash = found.map(User::getPasswordHash).orElse(dummyHash);
        boolean passwordMatches = passwordEncoder.matches(candidate, hash);

        if (found.isEmpty() || tooLong || !passwordMatches) {
            // One message for every failure: the caller cannot learn which emails have accounts.
            // The email is not logged either (personal data, and a log-injection risk).
            log.warn("Failed login attempt");
            throw new AuthenticationFailedException(BAD_LOGIN_MESSAGE);
        }

        User user = found.get();
        IssuedToken token = tokenService.issue(user.getId(), user.getRole());
        log.info("User {} logged in", user.getId());
        return new TokenResponse(token.value(), "Bearer", token.expiresInSeconds());
    }

    /** The user id comes from the verified token (see CurrentUser), never from the request. */
    public UserResponse currentUser(UUID userId) {
        return userRepository.findById(userId)
                .map(UserResponse::from)
                // A valid token for a user that no longer exists is treated as not authenticated.
                .orElseThrow(() -> new AuthenticationFailedException("Authentication required"));
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean exceedsBcryptLimit(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_PASSWORD_BYTES;
    }
}
