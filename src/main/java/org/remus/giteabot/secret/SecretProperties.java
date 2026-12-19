package org.remus.giteabot.secret;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Secret-resolution configuration, prefix {@code giteabot.secret}. All properties are
 * env-overridable ({@code GITEABOT_SECRET_ENV_WHITELIST},
 * {@code GITEABOT_SECRET_FILE_WHITELISTED_PATHS}).
 */
@Data
@Component
@ConfigurationProperties(prefix = "giteabot.secret")
public class SecretProperties {

    private Env env = new Env();

    private File file = new File();

    @Data
    public static class Env {

        /**
         * Names of the environment variables an {@code ${env:NAME}} reference is allowed to
         * read, as a comma-separated list. Empty by default, which disables the environment
         * secret source entirely; a reference to a name that is not listed stays unresolved
         * instead of failing.
         * <p>
         * Names are matched verbatim, so they are case-sensitive just like the environment
         * of the process itself is on Linux.
         */
        private List<String> whitelist = List.of();
    }

    @Data
    public static class File {

        /**
         * Absolute paths of the directories whose files {@code ${file:/path/to/file}} references
         * are allowed to read, including their subdirectories, as a comma-separated list. Empty
         * by default, which disables the file secret source entirely; a referenced file outside
         * every listed directory stays unresolved instead of failing.
         * <p>
         * Neither entries nor references may contain {@code ..} segments. A symlink is followed
         * only if its target lies inside a listed directory as well. Some locations are never
         * readable, see {@link FileSecretSource}; listing one of them prevents the application
         * from starting.
         */
        private List<String> whitelistedPaths = List.of();
    }
}
