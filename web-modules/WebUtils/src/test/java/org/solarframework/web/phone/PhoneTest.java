package org.solarframework.web.phone;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PhoneTest {

    @Test
    void storesTheInternationalFormWhateverSpacingWasTyped() {
        assertEquals("+23057123456", Phone.international("+230 5712 3456"));
        assertEquals("+447400123456", Phone.international("+44 07400 123456")); // the trunk 0 a reader types out of habit is dropped
    }

    @Test
    void refusesANumberThatCannotExistInItsCountry() {
        assertNull(Phone.international("+230 123"));
        assertNull(Phone.international("57123456")); // no dial code: the field always sends one, so a bare number was not typed in it
        assertFalse(Phone.isValid("+230 123"));
    }

    @Test
    void anEmptyNumberIsLeftToNotBlank() {
        assertTrue(Phone.isValid(null));
        assertTrue(Phone.isValid(" "));
    }

    @Test
    void readsAnOldNumberWithoutDialCodeAsTheFallbackCountry() {
        assertEquals("MU", Phone.regionOf("5712 3456", "MU"));
        assertEquals("57123456", Phone.nationalOf("5712 3456", "MU"));
        assertEquals("GB", Phone.regionOf("+447400123456", "MU"));
        assertEquals("not a number", Phone.nationalOf("not a number", "MU"));
    }

    @Test
    void theCountryMenuKnowsMauritiusLengths() {
        PhoneCountry mu = PhoneCountry.all().stream().filter(c -> c.region().equals("MU")).findFirst().orElseThrow();
        assertEquals(230, mu.dialCode());
        assertEquals("Mauritius", mu.name());
        assertTrue(mu.shortest() <= 7 && mu.longest() >= 8, "a landline has 7 digits and a mobile 8");
        assertTrue(PhoneCountry.json().contains("[\"MU\",230,\"Mauritius\""));
    }
}
