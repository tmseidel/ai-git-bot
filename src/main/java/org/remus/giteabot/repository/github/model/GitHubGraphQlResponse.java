package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Answer of GitHub's GraphQL API, which reports errors with status 200.
 *
 * @param data   what was asked for
 * @param errors what went wrong, {@code null} when nothing did
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitHubGraphQlResponse<T>(T data, List<Error> errors) {

    public boolean hasErrors() {
        return errors != null && !errors.isEmpty();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Error(String message) {
    }
}
