package org.remus.giteabot.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Optional InsightAll integration settings.
 *
 * <p>Task suggestions are enabled only when both the API URL and the integration token are
 * configured. Leaving either blank keeps the feature off; a review is then posted exactly as
 * before without calling InsightAll.</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "insightall")
public class InsightAllProperties {

    /** Base URL of the InsightAll service, e.g. {@code https://insightall.example.com}. */
    private String apiUrl = "";

    /** Bearer token of the READ-ONLY integration allowed to request task suggestions. */
    private String integrationToken = "";

    /** True when both required settings are present; otherwise the feature is disabled. */
    public boolean configured() {
        return apiUrl != null && !apiUrl.isBlank()
                && integrationToken != null && !integrationToken.isBlank();
    }
}
