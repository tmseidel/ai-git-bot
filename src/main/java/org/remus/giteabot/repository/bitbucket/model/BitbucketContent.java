package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

/**
 * API response model for the text Bitbucket Cloud embeds in issues, issue comments and pull
 * request comments.
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class BitbucketContent {
    private String raw;
    private String markup;
    private String html;

    /** A text to post, as markdown. */
    public static BitbucketContent ofRaw(String raw) {
        BitbucketContent content = new BitbucketContent();
        content.setRaw(raw);
        return content;
    }

    /** The markdown source, or the rendered HTML when the source is missing. */
    public String text() {
        return raw != null ? raw : html;
    }
}
