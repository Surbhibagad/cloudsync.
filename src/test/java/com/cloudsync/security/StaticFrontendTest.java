package com.cloudsync.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudsync.config.ClockConfig;
import com.cloudsync.config.JwtConfig;
import com.cloudsync.controller.UsageController;
import com.cloudsync.service.UsageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The browser frontend is served by this application from src/main/resources/static. These tests check
 * that the pages are public (the data is not), that unknown paths still need a login, and that the
 * Content-Security-Policy header is attached.
 */
@WebMvcTest(UsageController.class)
@Import({SecurityConfig.class, JwtConfig.class, ClockConfig.class,
        JsonAuthenticationEntryPoint.class, JsonAccessDeniedHandler.class, TokenService.class})
@TestPropertySource(properties = {
        "cloudsync.security.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "cloudsync.security.jwt.expiration-minutes=60",
        "cloudsync.security.jwt.issuer=cloudsync-test",
        "cloudsync.cors.allowed-origins=http://localhost:5500"
})
class StaticFrontendTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UsageService usageService;

    @Test
    void everyPageAndAssetIsPublic() throws Exception {
        for (String path : new String[] {"/login.html", "/register.html", "/index.html", "/files.html", "/upload.html",
                "/file.html", "/profile.html", "/css/app.css", "/js/api.js", "/js/shell.js", "/favicon.svg"}) {
            mockMvc.perform(get(path)).andExpect(status().isOk());
        }
    }

    @Test
    void pagesCarryTheContentSecurityPolicy() throws Exception {
        mockMvc.perform(get("/login.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy",
                        org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("default-src 'self'"),
                                org.hamcrest.Matchers.containsString("frame-ancestors 'none'"),
                                org.hamcrest.Matchers.containsString("object-src 'none'"))))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    void thePolicyAllowsNoInlineScriptsOrInlineEventHandlers() throws Exception {
        for (String page : new String[] {"/login.html", "/register.html", "/index.html", "/files.html", "/upload.html",
                "/file.html", "/profile.html"}) {
            mockMvc.perform(get(page))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("onclick="))))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("style="))))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.matchesPattern("(?s).*<script(?![^>]*\\bsrc=)[^>]*>.*"))));
        }
    }

    @Test
    void theApiSendsThePolicyToo() throws Exception {
        mockMvc.perform(get("/api/v1/usage"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("Content-Security-Policy"));
    }

    @Test
    void unknownPathsStillRequireALogin() throws Exception {
        mockMvc.perform(get("/some-unknown-page.html")).andExpect(status().isUnauthorized());
    }
}
