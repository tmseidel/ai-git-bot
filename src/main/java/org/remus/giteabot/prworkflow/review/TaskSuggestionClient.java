package org.remus.giteabot.prworkflow.review;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.config.InsightAllProperties;
import org.remus.giteabot.util.JsonNodes;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Small client for InsightAll's read-only MR task-suggestion endpoint.
 *
 * <p>The call is advisory: non-2xx responses, timeouts, malformed JSON and missing configuration
 * all produce an empty list and a log line. It never throws on a remote failure, never retries,
 * and sends only the repository full name and MR number — no diff, title, task id or token other
 * than the configured integration bearer.</p>
 */
@Slf4j
@Component
public class TaskSuggestionClient {

    static final String SUGGESTIONS_PATH = "/api/integrations/gitea/task-suggestions/";
    static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);

    private final InsightAllProperties properties;
    private final RestClient restClient;

    @Autowired
    public TaskSuggestionClient(InsightAllProperties properties,
                                ObjectProvider<RestClient.Builder> restClientBuilders) {
        this(properties, restClientBuilders, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
    }

    TaskSuggestionClient(InsightAllProperties properties,
                         ObjectProvider<RestClient.Builder> restClientBuilders,
                         Duration connectTimeout, Duration readTimeout) {
        this.properties = properties;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = restClientBuilders.getObject()
                .requestFactory(requestFactory)
                .build();
    }

    /** True when both the API URL and integration token are configured. */
    public boolean enabled() {
        return properties.configured();
    }

    /**
     * Fetches advisory task suggestions for one MR. Best effort: returns an empty list on any
     * disabled configuration, error response, timeout or parse error.
     */
    public List<TaskSuggestion> fetch(String repoFullName, Long prNumber) {
        if (!properties.configured() || repoFullName == null || repoFullName.isBlank()
                || prNumber == null) {
            return List.of();
        }
        String url = endpoint();
        try {
            ResponseEntity<JsonNode> response = restClient.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + properties.getIntegrationToken().strip())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new SuggestionRequest(repoFullName.strip(), prNumber))
                    .retrieve()
                    .toEntity(JsonNode.class);
            if (response == null || !response.getStatusCode().is2xxSuccessful()) {
                log.warn("InsightAll task suggestions returned HTTP {} for {} #{}",
                        response == null ? "unknown" : response.getStatusCode().value(),
                        repoFullName, prNumber);
                return List.of();
            }
            return parse(response.getBody());
        } catch (RuntimeException e) {
            log.warn("Could not fetch InsightAll task suggestions for {} #{}: {}",
                    repoFullName, prNumber, e.getMessage());
            return List.of();
        }
    }

    String endpoint() {
        String base = properties.getApiUrl() == null ? "" : properties.getApiUrl().strip();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + SUGGESTIONS_PATH;
    }

    static List<TaskSuggestion> parse(JsonNode response) {
        if (response == null || !response.isObject()) {
            return List.of();
        }
        JsonNode suggestions = response.get("suggestions");
        if (suggestions == null || !suggestions.isArray()) {
            return List.of();
        }
        List<TaskSuggestion> result = new ArrayList<>();
        for (JsonNode item : suggestions) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String title = JsonNodes.strippedTextOrNull(item, "title");
            String projectName = JsonNodes.strippedTextOrNull(item, "project_name");
            String evidence = JsonNodes.strippedTextOrNull(item, "evidence");
            String confirmUrl = JsonNodes.strippedTextOrNull(item, "confirm_url");
            if (title == null || projectName == null || evidence == null || confirmUrl == null) {
                continue;
            }
            result.add(new TaskSuggestion(title, projectName, evidence, confirmUrl));
        }
        return result;
    }

    record SuggestionRequest(@JsonProperty("repo_full_name") String repoFullName, long number) {
    }
}
