package org.remus.giteabot.repository.gitlab.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The place of a GitLab discussion in the diff of a merge request.
 *
 * @param positionType {@code text} for a line, {@code file} for the whole file
 * @param oldLine      the line in the old version; GitLab requires it for an unchanged line and refuses
 *                     it for an added one
 * @param newLine      the line in the new version
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitLabPosition(
        @JsonProperty("position_type") String positionType,
        @JsonProperty("base_sha") String baseSha,
        @JsonProperty("head_sha") String headSha,
        @JsonProperty("start_sha") String startSha,
        @JsonProperty("old_path") String oldPath,
        @JsonProperty("new_path") String newPath,
        @JsonProperty("old_line") Integer oldLine,
        @JsonProperty("new_line") Integer newLine) {
}
