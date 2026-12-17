package com.example.mandujoa;

import com.example.mandujoa.application.auth.SessionPrincipal;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

/**
 * Every MockMvc request of a test that imports this runs signed in (ADR 0009), as the owner of the
 * demo organization, with a CSRF token. The user is created in the test database on first use, so
 * the session check finds it as it would a real one.
 *
 * Tests of login itself do not import this; they sign in through {@code /api/auth/login}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class SignedInTestConfiguration {

    public static final String OWNER_EMAIL = "test-owner@mandujoa.test";
    static final String DEMO_SLUG = "demo";

    @Bean
    MockMvcBuilderCustomizer signedInByDefault(JdbcTemplate jdbc) {
        RequestPostProcessor owner = request -> as(jdbc, demoOrganization(jdbc), OWNER_EMAIL, "OWNER").postProcessRequest(request);
        return builder -> builder.defaultRequest(MockMvcRequestBuilders.get("/").with(csrf()).with(owner));
    }

    /** Signs a request in as [email] with [role] in [organizationId], creating the user if needed. */
    public static RequestPostProcessor as(JdbcTemplate jdbc, UUID organizationId, String email, String role) {
        UUID userId = user(jdbc, organizationId, email, role);
        var principal = new SessionPrincipal(userId, 0, Instant.now());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
    }

    /** The user's ID; created with a membership in [organizationId] the first time. */
    public static UUID user(JdbcTemplate jdbc, UUID organizationId, String email, String role) {
        List<UUID> found = jdbc.queryForList("SELECT id FROM app_users WHERE lower(email) = lower(?)", UUID.class, email);
        if (!found.isEmpty()) return found.get(0);
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users (id, email) VALUES (?, ?)", id, email);
        jdbc.update("INSERT INTO organization_memberships (organization_id, user_id, role) VALUES (?, ?, ?)", organizationId, id, role);
        return id;
    }

    public static UUID demoOrganization(JdbcTemplate jdbc) {
        jdbc.update("INSERT INTO organizations (name, slug) VALUES ('Demo organization', ?) ON CONFLICT (slug) DO NOTHING", DEMO_SLUG);
        return jdbc.queryForObject("SELECT id FROM organizations WHERE slug = ?", UUID.class, DEMO_SLUG);
    }
}
