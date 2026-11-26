package org.solarframework.web.phone;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;

import java.util.Optional;

// a telephone number as the phone field sends it: "+" and the dial code first, so no country has to be guessed
public final class Phone {
    static final PhoneNumberUtil UTIL = PhoneNumberUtil.getInstance();

    private Phone() {}

    public static String international(String typed) { // the E.164 form ("+23057123456") to store, or null when it is not a real number
        return parse(typed, "ZZ").filter(UTIL::isValidNumber).map(n -> UTIL.format(n, PhoneNumberUtil.PhoneNumberFormat.E164)).orElse(null);
    }
    public static boolean isValid(String typed) { // empty counts as valid: whether the number is required is @NotBlank's to say
        return typed == null || typed.isBlank() || international(typed) != null;
    }
    public static String regionOf(String stored, String fallback) { // the country a stored number belongs to; one written without "+" is read as the fallback's
        return parse(stored, fallback).map(UTIL::getRegionCodeForNumber).filter(r -> !"ZZ".equals(r)).orElse(fallback);
    }
    public static String nationalOf(String stored, String fallback) { // the digits after the dial code, or what was stored when it cannot be read
        return parse(stored, fallback).map(UTIL::getNationalSignificantNumber).orElse(stored);
    }

    private static Optional<PhoneNumber> parse(String typed, String region) {
        if (typed == null || typed.isBlank()) return Optional.empty();
        try {
            return Optional.of(UTIL.parse(typed, region));
        } catch (NumberParseException _) {
            return Optional.empty();
        }
    }
}
