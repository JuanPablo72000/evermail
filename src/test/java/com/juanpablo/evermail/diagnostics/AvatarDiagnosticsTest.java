package com.juanpablo.evermail.diagnostics;

import com.juanpablo.evermail.support.BackendFixture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AvatarDiagnosticsTest extends BackendFixture {
    @Test void readsActiveGoogleAccountFromCurrentSchema() throws Exception {
        transactions.read(connection -> {
            try (var statement = connection.prepareStatement(AvatarDiagnostics.ACTIVE_GOOGLE_ACCOUNT);
                 var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals(account.getId().toString(), row.getString(1));
                assertNotNull(row.getString(2));
                assertNotNull(row.getString(3));
                assertNotNull(row.getString(4));
                assertTrue(row.getLong(5) > 0);
                assertEquals(account.getEmail(), row.getString(6));
            }
            return null;
        });
    }
}
