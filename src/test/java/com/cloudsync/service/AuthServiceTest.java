package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudsync.dto.LoginRequest;
import com.cloudsync.dto.RegisterRequest;
import com.cloudsync.dto.TokenResponse;
import com.cloudsync.dto.UserResponse;
import com.cloudsync.entity.Role;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.EmailAlreadyRegisteredException;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.repository.UserRepository;
import com.cloudsync.security.IssuedToken;
import com.cloudsync.security.TokenService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class AuthServiceTest {

    private static final String PASSWORD = "correct-horse-battery";

    private final UserRepository users = mock(UserRepository.class);
    // Real BCrypt (so hashing is genuinely tested) at the lowest cost (4) to keep tests fast.
    private final PasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));
    private final TokenService tokens = mock(TokenService.class);

    private final AuthService service = new AuthService(users, encoder, tokens);

    // ---------- registration ----------

    @Test
    void registerStoresOnlyTheBcryptHashNeverThePlainPassword() {
        when(users.existsByEmail("ada@example.com")).thenReturn(false);
        when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserResponse response = service.register(new RegisterRequest("  Ada Lovelace ", "  Ada@Example.COM ", PASSWORD));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        User user = saved.getValue();

        assertThat(user.getPasswordHash()).isNotEqualTo(PASSWORD).startsWith("$2");
        assertThat(encoder.matches(PASSWORD, user.getPasswordHash())).isTrue();
        assertThat(user.getEmail()).isEqualTo("ada@example.com");
        assertThat(user.getName()).isEqualTo("Ada Lovelace");
        assertThat(user.getRole()).isEqualTo(Role.USER);
        assertThat(response.email()).isEqualTo("ada@example.com");
    }

    @Test
    void registerRejectsAnEmailThatIsAlreadyTaken() {
        when(users.existsByEmail("ada@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.register(new RegisterRequest("Ada", "ada@example.com", PASSWORD)))
                .isInstanceOf(EmailAlreadyRegisteredException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void registerMapsADatabaseUniqueViolationToEmailAlreadyRegistered() {
        // Two requests with the same email can both pass the existsByEmail check. The database
        // constraint then rejects the second one, and that must still become a clean 409.
        when(users.existsByEmail("ada@example.com")).thenReturn(false);
        when(users.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThatThrownBy(() -> service.register(new RegisterRequest("Ada", "ada@example.com", PASSWORD)))
                .isInstanceOf(EmailAlreadyRegisteredException.class);
    }

    @Test
    void registerRejectsPasswordsLongerThan72BytesBecauseBcryptWouldIgnoreTheRest() {
        // 40 characters but 80 bytes in UTF-8, so the character-count validation alone would let it through.
        String longInBytes = "é".repeat(40);

        assertThatThrownBy(() -> service.register(new RegisterRequest("Ada", "ada@example.com", longInBytes)))
                .isInstanceOf(InvalidRequestException.class);
        verify(users, never()).saveAndFlush(any());
    }

    // ---------- login ----------

    @Test
    void loginWithCorrectPasswordIssuesATokenForThatUser() {
        UUID id = UUID.randomUUID();
        User user = userWithPassword(id, PASSWORD);
        when(users.findByEmail("ada@example.com")).thenReturn(Optional.of(user));
        when(tokens.issue(id, Role.USER)).thenReturn(new IssuedToken("signed-jwt", 3600));

        TokenResponse response = service.login(new LoginRequest("ADA@Example.com", PASSWORD));

        assertThat(response.accessToken()).isEqualTo("signed-jwt");
        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresInSeconds()).isEqualTo(3600);
    }

    @Test
    void loginWithWrongPasswordFailsAndIssuesNoToken() {
        User user = userWithPassword(UUID.randomUUID(), PASSWORD);
        when(users.findByEmail("ada@example.com")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login(new LoginRequest("ada@example.com", "wrong-password-123")))
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Invalid email or password");
        verify(tokens, never()).issue(any(), any());
    }

    @Test
    void loginWithUnknownEmailGivesTheSameErrorAsAWrongPassword() {
        when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login(new LoginRequest("nobody@example.com", "whatever-password")))
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Invalid email or password");
        verify(tokens, never()).issue(any(), any());
    }

    @Test
    void loginStillRunsABcryptComparisonWhenTheEmailIsUnknown() {
        // Timing protection: an unknown email must cost about as much as a wrong password,
        // otherwise response times would reveal which emails have accounts.
        when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login(new LoginRequest("nobody@example.com", "whatever-password")))
                .isInstanceOf(AuthenticationFailedException.class);

        verify(encoder, times(1)).matches(eq("whatever-password"), anyString());
    }

    @Test
    void loginRejectsAPasswordThatOnlyMatchesBecauseBcryptTruncatesAfter72Bytes() {
        String stored = "a".repeat(72);
        User user = userWithPassword(UUID.randomUUID(), stored);
        when(users.findByEmail("ada@example.com")).thenReturn(Optional.of(user));

        // Without the guard, BCrypt would compare only the first 72 bytes and accept this.
        assertThatThrownBy(() -> service.login(new LoginRequest("ada@example.com", stored + "b")))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    // ---------- current user ----------

    @Test
    void currentUserReturnsTheProfileWithoutAnyPasswordData() {
        UUID id = UUID.randomUUID();
        // Build the user BEFORE stubbing: creating it calls the spied encoder, and calling a mock
        // while another stubbing is half-finished makes Mockito throw UnfinishedStubbingException.
        User user = userWithPassword(id, PASSWORD);
        when(users.findById(id)).thenReturn(Optional.of(user));

        UserResponse response = service.currentUser(id);

        assertThat(response.id()).isEqualTo(id);
        assertThat(response.email()).isEqualTo("ada@example.com");
        assertThat(response.toString()).doesNotContain("$2").doesNotContain(PASSWORD);
    }

    @Test
    void currentUserTreatsAValidTokenForADeletedUserAsNotAuthenticated() {
        UUID id = UUID.randomUUID();
        when(users.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.currentUser(id)).isInstanceOf(AuthenticationFailedException.class);
    }

    private User userWithPassword(UUID id, String plainPassword) {
        User user = new User("Ada Lovelace", "ada@example.com", encoder.encode(plainPassword));
        // The id is normally assigned by the database layer on save. Tests set it directly.
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
