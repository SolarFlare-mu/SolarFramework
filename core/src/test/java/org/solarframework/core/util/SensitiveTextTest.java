package org.solarframework.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SensitiveTextTest {

    @Test
    void hidesTheValueOfASecretPair() {
        assertEquals("password=[hidden] and user=bob", SensitiveText.mask("password=hunter2 and user=bob"));
        assertEquals("{\"apiKey\": [hidden], \"name\": \"Ana\"}", SensitiveText.mask("{\"apiKey\": \"abc 123\", \"name\": \"Ana\"}"));
        assertEquals("JSESSIONID=[hidden]; theme=dark", SensitiveText.mask("JSESSIONID=8F2A1C; theme=dark"));
    }

    @Test
    void hidesCredentialsAddressesAndKeysWrittenAlone() {
        assertEquals("Authorization: [hidden]", SensitiveText.mask("Authorization: Bearer eyJhbGciOi.payload.sig"));
        assertEquals("No account for [hidden]", SensitiveText.mask("No account for ana.lee+work@mail.example.mu"));
        assertEquals("key [hidden] refused", SensitiveText.mask("key sk_live_4eC39HqLyjWDarjtT1zdp7dcXYZ12345 refused"));
    }

    @Test
    void leavesOrdinaryMessagesAsTheyAre() {
        String binder = "Failed to convert value of type 'null' to required type 'boolean'";
        assertEquals(binder, SensitiveText.mask(binder));
        assertEquals("No vacancy with ID=42 at org.maucareers.mu.Vacancy.form(Vacancy.java:88)", SensitiveText.mask("No vacancy with ID=42 at org.maucareers.mu.Vacancy.form(Vacancy.java:88)"));
        assertEquals("savingTheContactDetailsLastMovesTheDocumentsStageOn", SensitiveText.mask("savingTheContactDetailsLastMovesTheDocumentsStageOn"), "a long name with no digit is not a key");
        assertNull(SensitiveText.mask(null));
    }
}
