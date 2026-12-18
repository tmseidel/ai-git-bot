package org.remus.giteabot.mcpserver;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.remus.giteabot.config.ApplicationVersion;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * The read-only MCP server for workflow-run usage data: a stateless Streamable HTTP endpoint at
 * {@value #ENDPOINT} with the tools of {@link UsageMcpTools}, behind its own security chain.
 *
 * <p>The chain is ordered before the {@code /api/**} chain (which permits everything) and the web
 * UI chains (which redirect to a login page): a request without a valid access token is answered
 * with {@code 401} and never reaches the server. While the server is switched off on the System
 * settings page, every request is answered with {@code 404}, whatever its credentials.</p>
 */
@Configuration
public class UsageMcpServerConfig {

    /** The path of the MCP endpoint. */
    public static final String ENDPOINT = "/mcp";

    private static final String INSTRUCTIONS = """
            Read-only access to AI-Git-Bot workflow runs (the Workflow runs page): list and filter runs, \
            then drill into one run's AI interactions, tool calls and raw payloads.""";

    @Bean
    public HttpServletStatelessServerTransport usageMcpTransport() {
        return HttpServletStatelessServerTransport.builder()
                .jsonMapper(McpJsonDefaults.getMapper())
                .messageEndpoint(ENDPOINT)
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStatelessServerTransport> usageMcpServlet(
            HttpServletStatelessServerTransport transport) {
        ServletRegistrationBean<HttpServletStatelessServerTransport> registration =
                new ServletRegistrationBean<>(transport, ENDPOINT);
        registration.setName("usageMcpServer");
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean(destroyMethod = "close")
    public McpStatelessSyncServer usageMcpServer(HttpServletStatelessServerTransport transport, UsageMcpTools tools,
                                                 ApplicationVersion version) {
        return McpServer.sync(transport)
                .serverInfo("ai-git-bot-usage", version.get())
                .instructions(INSTRUCTIONS)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                // The tools bind and check their arguments themselves (ToolArgumentReader), naming the
                // refused argument and value; the SDK's schema check would answer first, less precisely.
                .validateToolInputs(false)
                .tools(tools.specifications())
                .build();
    }

    /**
     * Bearer-token authentication for {@value #ENDPOINT}: no session, no CSRF token (there is no
     * cookie to ride on), no redirect to a login page.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain usageMcpSecurityFilterChain(HttpSecurity http, McpServerAccessService accessService) {
        http
                .securityMatcher(ENDPOINT, ENDPOINT + "/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().hasAuthority(McpTokenAuthenticationFilter.AUTHORITY))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(McpTokenAuthenticationFilter::unauthorized)
                        .accessDeniedHandler((request, response, denied) ->
                                McpTokenAuthenticationFilter.unauthorized(request, response, null)))
                .addFilterBefore(new McpTokenAuthenticationFilter(accessService), AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
