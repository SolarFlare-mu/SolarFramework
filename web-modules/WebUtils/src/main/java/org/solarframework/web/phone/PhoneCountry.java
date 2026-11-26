package org.solarframework.web.phone;

import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberType;
import com.google.i18n.phonenumbers.PhoneNumberUtil.ValidationResult;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.solarframework.web.phone.Phone.UTIL;

// one entry of the phone field's country menu; the lengths let the browser refuse a number before it is sent
public record PhoneCountry(String region, int dialCode, String name, String example, int shortest, int longest) {
    private static final List<PhoneCountry> ALL = UTIL.getSupportedRegions().stream().map(PhoneCountry::of).sorted(Comparator.comparing(PhoneCountry::name)).toList();
    private static final String JSON = ALL.stream().map(PhoneCountry::toJson).collect(Collectors.joining(",", "[", "]"));

    public static List<PhoneCountry> all() {
        return ALL;
    }
    public static String json() { // what the phone field's script reads, written once: there is no JSON library this module can count on
        return JSON;
    }

    private static PhoneCountry of(String region) {
        int dial = UTIL.getCountryCodeForRegion(region);
        PhoneNumber sample = UTIL.getExampleNumberForType(region, PhoneNumberType.MOBILE);
        if (sample == null) sample = UTIL.getExampleNumber(region);
        List<Integer> lengths = IntStream.rangeClosed(2, 17).filter(n -> isPossibleLength(dial, n)).boxed().toList(); // asked by trying each length, since the metadata holding them is not public
        return new PhoneCountry(region, dial, Locale.of("", region).getDisplayCountry(Locale.UK), sample == null ? "" : UTIL.format(sample, PhoneNumberUtil.PhoneNumberFormat.NATIONAL), lengths.isEmpty() ? 4 : lengths.getFirst(), lengths.isEmpty() ? 15 : lengths.getLast());
    }
    private static boolean isPossibleLength(int dial, int length) {
        ValidationResult r = UTIL.isPossibleNumberWithReason(new PhoneNumber().setCountryCode(dial).setNationalNumber(Long.parseLong("2".repeat(length))));
        return r == ValidationResult.IS_POSSIBLE || r == ValidationResult.IS_POSSIBLE_LOCAL_ONLY;
    }
    private String toJson() {
        return "[\"" + region + "\"," + dialCode + ",\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"" + example + "\"," + shortest + "," + longest + "]";
    }
}
