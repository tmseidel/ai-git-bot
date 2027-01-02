package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The place of a Bitbucket Cloud pull request comment in the diff.
 *
 * @param path    the commented file
 * @param startTo first line of a range in the new version, {@code null} for a single line
 * @param to      the line, or the last one of the range, in the new version; {@code null} for a comment
 *                on the whole file
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record BitbucketInline(String path, @JsonProperty("start_to") Integer startTo, Integer to) {
}
