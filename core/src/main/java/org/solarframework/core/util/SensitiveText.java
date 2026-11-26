package org.solarframework.core.util;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Hides the secrets a piece of free text can carry (an exception message, a log line) before it leaves the process.
// A key is judged by SensitiveColumns, so columns and text share one list of secret names.
public class SensitiveText {
    public static final String HIDDEN = "[hidden]";
    private static final List<String> ALSO_SECRET_IN_TEXT = List.of("session", "cookie", "authorization"); // not in NEVER_SERVED: a column such as SessionTimeoutMinutes must still be served
    private static final Pattern CREDENTIAL = Pattern.compile("(?i)\\b(bearer|basic)\\s+[\\w.~+/=-]+");
    private static final Pattern PAIR = Pattern.compile("([\"']?)([A-Za-z][\\w.-]*)\\1(\\s*[:=]\\s*)(\\[hidden]|\"[^\"]*\"|'[^']*'|[^\\s,;&}\\]]+)");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern LONG_RUN = Pattern.compile("(?=[\\w+/-]*\\d)(?=[\\w+/-]*[A-Za-z])\\b[\\w+/-]{32,}={0,2}"); // a key or an id; a long name with no digit is left alone

    public static String mask(String text) {
        if (text == null || text.isEmpty()) return text;
        String masked = CREDENTIAL.matcher(text).replaceAll(HIDDEN);
        masked = PAIR.matcher(masked).replaceAll(SensitiveText::maskPairValue);
        masked = EMAIL.matcher(masked).replaceAll(HIDDEN);
        return LONG_RUN.matcher(masked).replaceAll(HIDDEN);
    }
    private static String maskPairValue(MatchResult pair) {
        return Matcher.quoteReplacement(isSecretName(pair.group(2)) ? pair.group(1) + pair.group(2) + pair.group(1) + pair.group(3) + HIDDEN : pair.group());
    }
    public static boolean isSecretName(String name) {
        return SensitiveColumns.isSensitive(name) || ALSO_SECRET_IN_TEXT.stream().anyMatch(name.toLowerCase()::contains);
    }
}
