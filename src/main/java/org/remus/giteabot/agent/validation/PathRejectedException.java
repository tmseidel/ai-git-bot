package org.remus.giteabot.agent.validation;

import java.io.IOException;

/**
 * A caller-supplied path that {@link Workspace#resolve} refuses: blank, absolute, escaping the
 * checkout, through a symlinked directory or into {@code .git}. It is an {@link IOException} so a tool
 * can let it propagate with its other I/O failures; the message is meant for the model as it stands.
 */
public class PathRejectedException extends IOException {

    public PathRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
