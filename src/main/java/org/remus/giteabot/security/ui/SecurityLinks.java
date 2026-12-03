package org.remus.giteabot.security.ui;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.review.structured.ReviewLinkStyle;
import org.remus.giteabot.review.structured.ReviewLinkStyles;
import org.remus.giteabot.review.structured.model.ReviewSide;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Browser links of the Security page: pull requests and files at a scanned commit, through each
 * scan's bot and its Git integration. A deleted bot or a provider without such pages costs the
 * link, not the page; the tables then print plain text.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class SecurityLinks {

    private final BotRepository botRepository;
    private final RepositoryPlatformFactory platformFactory;

    /** The links a page needs, for the bots of its rows; the bots are loaded at once. */
    interface Links {

        Links NONE = new Links() {
            @Override
            public String pullRequest(Long botId, String owner, String repo, Long number) {
                return null;
            }

            @Override
            public String file(Long botId, String owner, String repo, String commit, String path, Integer line) {
                return null;
            }
        };

        /** {@code null} when no link can be built. */
        String pullRequest(Long botId, String owner, String repo, Long number);

        /** {@code null} when no link can be built. */
        String file(Long botId, String owner, String repo, String commit, String path, Integer line);
    }

    Links forBots(Collection<Long> botIds) {
        Map<Long, Bot> bots = botRepository.findAllById(botIds.stream().filter(Objects::nonNull)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Bot::getId, bot -> bot, (a, b) -> a));
        Map<Long, RepositoryPlatform> platforms = new HashMap<>();
        return new Links() {
            @Override
            public String pullRequest(Long botId, String owner, String repo, Long number) {
                RepositoryPlatform platform = platform(botId);
                return platform == null || number == null ? null
                        : platform.getPullRequestWebUrl(owner, repo, number).orElse(null);
            }

            @Override
            public String file(Long botId, String owner, String repo, String commit, String path, Integer line) {
                RepositoryPlatform platform = platform(botId);
                Bot bot = bots.get(botId);
                if (platform == null || commit == null || path == null || path.isBlank()) {
                    return null;
                }
                ReviewLinkStyle style = ReviewLinkStyles.forProvider(bot.getGitIntegration().getProviderType(),
                        platform, owner, repo, commit);
                return style.fileUrl(new ReviewLinkStyle.FileRef(path, ReviewSide.HEAD, line, null));
            }

            private RepositoryPlatform platform(Long botId) {
                Bot bot = botId == null ? null : bots.get(botId);
                if (bot == null || bot.getGitIntegration() == null) {
                    return null;
                }
                if (!platforms.containsKey(botId)) {
                    RepositoryPlatform platform = null;
                    try {
                        platform = platformFactory.getPlatform(bot.getGitIntegration());
                    } catch (RuntimeException e) {
                        log.debug("No Git platform for bot {}: {}", botId, e.getMessage());
                    }
                    platforms.put(botId, platform);
                }
                return platforms.get(botId);
            }
        };
    }
}
