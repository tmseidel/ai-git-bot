package org.remus.giteabot.util;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;

import java.util.ArrayList;
import java.util.List;

/**
 * One bot and/or one repository, as the dashboard filters select them. Owner and repository name
 * are in lower case and compared case-insensitively; the repository only narrows the rows when
 * both are set.
 *
 * @param bot   the bot id, or {@code null} for every bot
 * @param owner the lower-cased repository owner, or {@code null}
 * @param repo  the lower-cased repository name, or {@code null}
 */
public record RepositoryScope(Long bot, String owner, String repo) {

    /** The scope a filter selects with a bot and an "owner/repo" project (either may be absent). */
    public static RepositoryScope of(Long bot, String project) {
        int slash = project == null ? -1 : project.indexOf('/');
        String owner = slash > 0 ? project.substring(0, slash).trim() : null;
        String repo = slash > 0 && slash < project.length() - 1 ? project.substring(slash + 1).trim() : null;
        return new RepositoryScope(bot, TextSupport.lowerOrNull(owner), TextSupport.lowerOrNull(repo));
    }

    /** The Criteria conditions narrowing rows whose bot, owner and name are at the given paths. */
    public List<Predicate> predicates(CriteriaBuilder cb, Path<Long> botPath, Path<String> ownerPath,
                                      Path<String> repoPath) {
        return matching(cb, botPath, cb.lower(ownerPath), cb.lower(repoPath));
    }

    /**
     * Like {@link #predicates(CriteriaBuilder, Path, Path, Path)}, for columns stored in lower case:
     * plain equality, which can use their index. A {@code null} bot path leaves the bot out.
     */
    public List<Predicate> lowerCasedPredicates(CriteriaBuilder cb, Path<Long> botPath, Path<String> ownerPath,
                                                Path<String> repoPath) {
        return matching(cb, botPath, ownerPath, repoPath);
    }

    private List<Predicate> matching(CriteriaBuilder cb, Path<Long> botPath, Expression<String> owner,
                                     Expression<String> repo) {
        List<Predicate> predicates = new ArrayList<>();
        if (bot != null && botPath != null) {
            predicates.add(cb.equal(botPath, bot));
        }
        if (this.owner != null && this.repo != null) {
            predicates.add(cb.equal(owner, this.owner));
            predicates.add(cb.equal(repo, this.repo));
        }
        return predicates;
    }
}
