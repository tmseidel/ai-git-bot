package org.remus.giteabot.config;

import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;

/** The application's {@code messages} bundles for controller tests that build controllers without Spring. */
public final class TestMessageSources {

    private TestMessageSources() {
    }

    /** A message source over {@code messages*.properties}, read as UTF-8. */
    public static MessageSource messages() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        return messageSource;
    }
}
