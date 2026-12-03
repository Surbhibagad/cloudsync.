package com.cloudsync.security;

import com.cloudsync.config.CorsProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The security rules of the whole application.
 *
 * <p>Rules, evaluated top to bottom (first match wins):
 * <ol>
 *   <li>register, login, health and the API documentation (Swagger UI): public</li>
 *   <li>{@code /api/v1/admin/**}: ADMIN role only</li>
 *   <li>everything else: any authenticated user. Unknown URLs need a valid token too,
 *       so the API never reveals which paths exist.</li>
 * </ol>
 *
 * <p>Authentication works through Spring Security's Bearer-token filter
 * ({@code BearerTokenAuthenticationFilter}): it reads {@code Authorization: Bearer <jwt>}, has the
 * {@code JwtDecoder} verify signature, expiry and issuer, and stores the result in the security context.
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(CorsProperties.class)
public class SecurityConfig {

    private static final String LOGIN_PATH = "/api/v1/auth/login";
    private static final String REGISTER_PATH = "/api/v1/auth/register";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JsonAuthenticationEntryPoint authenticationEntryPoint,
                                                   JsonAccessDeniedHandler accessDeniedHandler,
                                                   CorsConfigurationSource corsConfigurationSource) throws Exception {
        http
                // The API authenticates with a header token, not cookies, so a browser never attaches
                // credentials by itself and CSRF protection has nothing to protect.
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .bearerTokenResolver(bearerTokenResolver())
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, REGISTER_PATH, LOGIN_PATH).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/health", "/api/v1/health/**",
                                "/actuator/health", "/actuator/health/**").permitAll()
                        // API documentation. Only describes the endpoints, it exposes no data. Disabled
                        // entirely with SWAGGER_ENABLED=false (the paths then answer 404 instead).
                        .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        // Spring forwards unhandled errors to /error. Without this the real error
                        // would be hidden behind a 401.
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated());
        return http.build();
    }

    /**
     * Ignores any Authorization header on login and register. Otherwise a client that still sends an
     * old, expired token while logging in again would be rejected with 401 before the login even runs.
     */
    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver defaultResolver = new DefaultBearerTokenResolver();
        return request -> {
            String path = request.getRequestURI();
            boolean publicAuthCall = "POST".equals(request.getMethod())
                    && (LOGIN_PATH.equals(path) || REGISTER_PATH.equals(path));
            return publicAuthCall ? null : defaultResolver.resolve(request);
        };
    }

    /**
     * Converts a verified JWT into a Spring Security authentication:
     * the "sub" claim becomes the principal name (the user id), and each entry of the "roles" claim
     * becomes an authority such as ROLE_USER, which is what {@code hasRole("ADMIN")} checks.
     */
    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * CORS: which browser origins may call this API. Explicit allow-list from configuration.
     * A wildcard is refused at startup. Credentials (cookies) are not allowed, because the API
     * does not use them. Only the Authorization and Content-Type headers are accepted.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        List<String> origins = properties.allowedOrigins().stream().map(String::trim).toList();
        if (origins.stream().anyMatch(origin -> origin.isEmpty() || origin.contains("*"))) {
            throw new IllegalStateException(
                    "CORS_ALLOWED_ORIGINS must list explicit origins such as http://localhost:5500 (no wildcards)");
        }

        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cors.setExposedHeaders(List.of("Content-Disposition"));
        cors.setAllowCredentials(false);
        cors.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    /**
     * BCrypt with cost factor 12: each hash takes a fraction of a second, which makes guessing
     * passwords offline slow. BCrypt adds a random salt to every hash by itself.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * Intentionally empty. Passwords are checked by AuthService, and requests are authenticated by
     * tokens, so Spring's username/password machinery is unused. Defining this bean stops Spring Boot
     * from creating a default user with a random password that it prints to the log.
     */
    @Bean
    public UserDetailsService userDetailsService() {
        return new InMemoryUserDetailsManager();
    }
}
