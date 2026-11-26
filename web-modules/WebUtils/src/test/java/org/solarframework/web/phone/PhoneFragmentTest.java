package org.solarframework.web.phone;

import org.junit.jupiter.api.Test;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

// renders the fragment the way a Spring host does, since Thymeleaf refuses some expressions only at render time (T(...) inside a <script> did, on 19 Nov 2026)
class PhoneFragmentTest {

    private static String render(String stored) {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine.process("phone-host", new Context(null, Map.of("stored", stored)));
    }

    @Test
    void aStoredNumberOpensOnItsCountryWithItsNationalDigits() {
        String html = render("+447400123456");
        assertTrue(html.contains("data-region=\"GB\""), html);
        assertTrue(html.contains("value=\"7400123456\""), html);
        assertTrue(html.contains("name=\"Phone\" value=\"+447400123456\""), html);
        assertTrue(html.contains("[\"MU\",230,\"Mauritius\""), "the country list reaches the script");
    }

    @Test
    void anOldNumberWithoutDialCodeOpensOnTheFallback() {
        assertTrue(render("5712 3456").contains("data-region=\"MU\""));
    }
}
