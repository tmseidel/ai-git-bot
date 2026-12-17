package org.remus.giteabot.mcpserver;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * Authenticates requests to the MCP endpoint by their {@code Authorization: Bearer} access token.
 * The principal is the admin the token belongs to, with the single authority {@value #AUTHORITY}:
 * the token opens the MCP endpoint and nothing else.
 *
 * <p>While the server is switched off it answers {@code 404} before looking at the credentials,
 * so a disabled server is not advertised. Responses are written directly, not through
 * {@code sendError}: an error dispatch would run through the web UI chain and redirect to its
 * login page.</p>
 *
 * <p>Not a bean: Spring Boot would register a {@code Filter} bean for every request.</p>
 */
class McpTokenAuthenticationFilter extends OncePerRequestFilter {

    /** The authority of a request carrying a valid token. */
    static final String AUTHORITY = "MCP_USAGE_READ";

    private static final String BEARER = "Bearer ";

    private final McpServerAccessService accessService;

    McpTokenAuthenticationFilter(McpServerAccessService accessService) {
        this.accessService = accessService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!accessService.isEnabled()) {
            write(response, HttpServletResponse.SC_NOT_FOUND, "Not Found");
            return;
        }
        Optional<String> owner = bearerToken(request).flatMap(accessService::ownerOf);
        if (owner.isPresent()) {
            UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                    owner.get(), null, List.of(new SimpleGrantedAuthority(AUTHORITY)));
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
        }
        try {
            chain.doFilter(request, response);
        } finally {
            if (owner.isPresent()) {
                SecurityContextHolder.clearContext();
            }
        }
    }

    private static Optional<String> bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= BEARER.length()
                || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return Optional.empty();
        }
        return Optional.of(header.substring(BEARER.length()).strip());
    }

    /** The answer to a request without a valid token. */
    static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                             AuthenticationException exception) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"ai-git-bot-mcp\"");
        write(response, HttpServletResponse.SC_UNAUTHORIZED,
                "Unauthorized: send 'Authorization: Bearer <token>' with an MCP access token from System settings");
    }

    private static void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.TEXT_PLAIN_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(message);
        response.getWriter().flush();
    }
}
