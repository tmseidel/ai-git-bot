package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * API response model for the text Bitbucket Cloud embeds in issues, issue comments and pull
 * request comments.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BitbucketContent {
    private String raw;
    private String markup;
    private String html;

    /** The markdown source, or the rendered HTML when the source is missing. */
    public String text() {
        return raw != null ? raw : html;
    }
}
