package org.remus.giteabot.repository;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.repository.model.InlineComment;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Posts inline comments one by one, for providers and comments that cannot go out in one request. */
@Slf4j
public final class InlineComments {

    private InlineComments() {
    }

    /**
     * Posts each comment; a failure is logged and does not stop the others.
     *
     * @param pullRequest names the pull request in the log
     * @param post        posts one comment and throws when that fails
     * @return the comments that were posted
     */
    public static List<InlineComment> postEach(List<InlineComment> comments, String pullRequest,
                                               Consumer<InlineComment> post) {
        List<InlineComment> posted = new ArrayList<>();
        for (InlineComment comment : comments) {
            try {
                post.accept(comment);
                posted.add(comment);
            } catch (RuntimeException e) {
                log.warn("Could not comment on {}:{} of {}: {}", comment.path(), comment.endLine(), pullRequest,
                        e.getMessage());
            }
        }
        return posted;
    }
}
