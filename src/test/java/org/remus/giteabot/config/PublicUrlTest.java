package org.remus.giteabot.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublicUrlTest {

    @AfterEach
    void resetRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @ParameterizedTest
    @CsvSource({
            "https://bot.example.com, https://bot.example.com",
            "' https://bot.example.com// ', https://bot.example.com",
            "https://example.com/bot/, https://example.com/bot",
            "http://my_bot:8080, http://my_bot:8080",
            "http://[::1]:8080/, http://[::1]:8080"
    })
    void configured_trimsWhitespaceAndTrailingSlashes(String configured, String expected) {
        assertThat(new PublicUrl(configured).configured()).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bot.example.com", "bot.example.com:8080", "//bot.example.com", "ftp://bot.example.com", "https://",
            "https://:8080", "https://bot.example.com:port", "https://bot.example.com?x=1", "https://bot.example.com/#top",
            "https://admin:s3cret@bot.example.com", "https://bot.example.com/api/webhook/s3cret"})
    void rejectsAValueThatIsNoBaseUrl(String configured) {
        assertThatThrownBy(() -> new PublicUrl(configured))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_PUBLIC_URL")
                .hasMessageNotContaining("s3cret");
    }

    @Test
    void orCurrentRequest_prefersTheConfiguredUrl() {
        assertThat(new PublicUrl("https://bot.example.com").orCurrentRequest()).isEqualTo("https://bot.example.com");
    }

    @Test
    void orCurrentRequest_fallsBackToTheRequestAddress() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ctx/bots");
        request.setServerName("bot.internal");
        request.setServerPort(8081);
        request.setContextPath("/ctx");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        PublicUrl publicUrl = new PublicUrl(" ");

        assertThat(publicUrl.configured()).isEmpty();
        assertThat(publicUrl.orCurrentRequest()).isEqualTo("http://bot.internal:8081/ctx");
    }
}
