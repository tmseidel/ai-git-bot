package org.remus.giteabot.repository.model;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * Provider-agnostic top-level comment on an issue.
 *
 * @param author    who wrote the comment; {@link IssueAuthor#UNKNOWN} when the provider did not
 *                  report it
 * @param body      the comment text; never {@code null}, empty when the provider sent none
 * @param createdAt when the comment was written; {@code null} when the provider's timestamp is
 *                  missing or cannot be parsed
 * @param system    whether the provider generated the note itself rather than a user writing it
 *                  (GitLab's system notes, such as "changed the description")
 */
public record IssueComment(IssueAuthor author, String body, Instant createdAt, boolean system) {

    public IssueComment {
        author = author != null ? author : IssueAuthor.UNKNOWN;
        body = body != null ? body : "";
    }

    /** A comment a user wrote. */
    public IssueComment(IssueAuthor author, String body, Instant createdAt) {
        this(author, body, createdAt, false);
    }

    /** Parses an ISO-8601 timestamp with offset, as all providers send them; {@code null} when it cannot. */
    public static Instant parseTimestamp(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(timestamp).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
