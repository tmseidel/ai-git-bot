package org.remus.giteabot.repository.gitlab.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * API response model for a GitLab merge request.
 * Returned by GET /projects/:id/merge_requests/:iid
 *
 * @param diffRefs the commits its diff is made of; {@code null} while GitLab has not prepared the diff
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitLabMergeRequest(@JsonProperty("diff_refs") DiffRefs diffRefs) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DiffRefs(
            @JsonProperty("base_sha") String baseSha,
            @JsonProperty("head_sha") String headSha,
            @JsonProperty("start_sha") String startSha) {
    }
}
