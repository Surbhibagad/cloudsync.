package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Database failures at the exact moment an upload starts. A spy on the reservation step (the first
 * database call of an upload) throws what the driver throws when the database is unreachable.
 * The whole-database outage with a REAL stopped database is {@link DatabaseOutageIT}.
 */
class DatabaseFailureIT extends IntegrationTestBase {

    @Test
    void whenTheDatabaseFailsBeforeAnythingIsStoredTheClientGets503AndStorageIsUntouched() {
        TestUser user = newUser();
        doThrow(new DataAccessResourceFailureException("connection to db-host-7 refused"))
                .when(reservations).reserve(any(), any(), any(), any(), anyLong());

        ApiClient.Reply reply = api.upload(user.token(), "nodb.txt", textOfSize(1000, "nodb"));

        assertThat(reply.status()).isEqualTo(503);
        assertThat(reply.errorCode()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(reply.text()).doesNotContain("db-host-7").doesNotContain("DataAccess");
        verify(storage, never()).store(any(), any(), anyLong(), any());
        assertThat(objectKeys(user)).isEmpty();
        assertThat(fileRows(user)).isZero();
    }

    @Test
    void aFailureToOpenATransactionIsAlsoA503() {
        TestUser user = newUser();
        doThrow(new CannotCreateTransactionException("Hikari pool exhausted"))
                .when(reservations).reserve(any(), any(), any(), any(), anyLong());

        ApiClient.Reply reply = api.stream(user.token(), "nodb.txt", textOfSize(1000, "nodb2"), "application/octet-stream");

        assertThat(reply.status()).isEqualTo(503);
        assertThat(reply.errorCode()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(objectKeys(user)).isEmpty();
    }

    @Test
    void anUnexpectedBugIsAGeneric500WithoutDetails() {
        TestUser user = newUser();
        doThrow(new IllegalStateException("secret internal detail /etc/app.conf"))
                .when(reservations).reserve(any(), any(), any(), any(), anyLong());

        ApiClient.Reply reply = api.upload(user.token(), "bug.txt", textOfSize(100, "bug"));

        assertThat(reply.status()).isEqualTo(500);
        assertThat(reply.errorCode()).isEqualTo("INTERNAL_ERROR");
        assertThat(reply.text()).doesNotContain("secret internal detail").doesNotContain("/etc/app.conf");
    }

    @Test
    void theServiceWorksNormallyOnceTheFailureIsGone() {
        TestUser user = newUser();
        doThrow(new DataAccessResourceFailureException("down"))
                .when(reservations).reserve(any(), any(), any(), any(), anyLong());
        assertThat(api.upload(user.token(), "a.txt", textOfSize(100, "a")).status()).isEqualTo(503);

        org.mockito.Mockito.reset(reservations);

        assertThat(api.upload(user.token(), "a.txt", textOfSize(100, "a2")).status()).isEqualTo(201);
    }
}
