package org.remus.giteabot.mcp;

/**
 * The OAuth token request of an MCP server failed. The message never contains the client secret
 * or a token, so it may reach the log and tool results.
 */
public class McpOAuthException extends RuntimeException {

    public McpOAuthException(String message) {
        super(message);
    }

    public McpOAuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
