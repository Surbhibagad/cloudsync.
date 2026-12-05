package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Who may call what, with real tokens and real roles stored in PostgreSQL. */
class AuthorizationIT extends IntegrationTestBase {

    @Test
    void anonymousCallersCannotReachAnyProtectedEndpoint() {
        String someId = "3f2c1a9e-0d44-4b52-9f4a-1d6a4e0b7c11";
        assertThat(api.get("/api/v1/files", null).status()).isEqualTo(401);
        assertThat(api.get("/api/v1/files/" + someId, null).status()).isEqualTo(401);
        assertThat(api.get("/api/v1/files/" + someId + "/download", null).status()).isEqualTo(401);
        assertThat(api.delete("/api/v1/files/" + someId, null).status()).isEqualTo(401);
        assertThat(api.get("/api/v1/usage", null).status()).isEqualTo(401);
        assertThat(api.post("/api/v1/admin/reconcile", null).status()).isEqualTo(401);
        assertThat(api.upload(null, "a.txt", text("x")).status()).isEqualTo(401);
    }

    @Test
    void publicEndpointsStayPublic() {
        assertThat(api.get("/api/v1/health", null).status()).isEqualTo(200);
        assertThat(api.get("/api/v1/health/dependencies", null).status()).isEqualTo(200);
    }

    @Test
    void anOrdinaryUserIsForbiddenFromAdminEndpoints() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.post("/api/v1/admin/reconcile", user.token());

        assertThat(reply.status()).isEqualTo(403);
        assertThat(reply.errorCode()).isEqualTo("FORBIDDEN");
    }

    @Test
    void anAdministratorMayRunTheReconciler() {
        TestUser admin = newAdmin();

        ApiClient.Reply reply = api.post("/api/v1/admin/reconcile", admin.token());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.<Object>json("$.objectsScanned")).isNotNull();
    }

    @Test
    void aTokenKeepsTheRoleItWasIssuedWith() {
        // Tokens are stateless: promoting a user does not change tokens that already exist.
        TestUser user = newUser();
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?::uuid", user.id());

        assertThat(api.post("/api/v1/admin/reconcile", user.token()).status()).isEqualTo(403);

        String fresh = login(user.email(), PASSWORD);
        assertThat(api.post("/api/v1/admin/reconcile", fresh).status()).isEqualTo(200);
    }

    @Test
    void unknownPathsDoNotRevealThemselvesToAnonymousCallers() {
        assertThat(api.get("/api/v1/nothing-here", null).status()).isEqualTo(401);
    }
}
