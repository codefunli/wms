package com.wms.common.i18n;

import java.util.List;
import java.util.Locale;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

/**
 * The request language comes from the Accept-Language header (see design doc 9.9).
 * Only vi and en are supported; anything else falls back to vi.
 */
@Configuration
public class LocaleConfig {

    public static final Locale VI = Locale.forLanguageTag("vi");
    public static final Locale EN = Locale.ENGLISH;
    public static final List<Locale> SUPPORTED = List.of(VI, EN);

    @Bean
    public LocaleResolver localeResolver() {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setSupportedLocales(SUPPORTED);
        resolver.setDefaultLocale(VI);
        return resolver;
    }

    /** Normalizes a client-supplied code ("en-US", "EN", "vi") to a supported tag, or null when unsupported. */
    public static String normalize(String tag) {
        if (tag == null) {
            return null;
        }
        String lang = Locale.forLanguageTag(tag.replace('_', '-')).getLanguage();
        return SUPPORTED.stream().map(Locale::getLanguage).filter(lang::equals).findFirst().orElse(null);
    }
}
