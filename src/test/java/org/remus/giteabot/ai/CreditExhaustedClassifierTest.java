package org.remus.giteabot.ai;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.remus.giteabot.ai.anthropic.AnthropicAiClient;
import org.remus.giteabot.ai.google.GoogleAiClient;
import org.remus.giteabot.ai.ollama.OllamaClient;
import org.remus.giteabot.ai.openai.OpenAiClient;
import org.remus.giteabot.ai.openai.OpenAiFlavor;
import org.remus.giteabot.ai.openrouter.OpenRouterClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchRuntimeException;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * {@link AiClient#isCreditExhaustedError} per provider, on the error the real client throws for
 * the provider's documented response (#767). Only exhausted credit may switch to a fallback
 * integration: malformed requests, prompt-too-long, authentication, rate limits and overloads must
 * not, although several of them share the status code.
 */
class CreditExhaustedClassifierTest {

    private static final Provider ANTHROPIC = new Provider("Anthropic", "/v1/messages",
            http -> new AnthropicAiClient(http, "test-model", 32, true, false, false, "high"));
    private static final Provider OPENAI = new Provider("OpenAI", "/v1/chat/completions",
            http -> new OpenAiClient(http, "test-model", 32, true, OpenAiFlavor.STANDARD, null, false));
    private static final Provider OPENROUTER = new Provider("OpenRouter", "/v1/chat/completions",
            http -> new OpenRouterClient(http, "test-model", 32, true, "AI Git Bot"));
    private static final Provider GOOGLE = new Provider("Google", "/v1beta/models/test-model:generateContent",
            http -> new GoogleAiClient(http, "test-model", 32, true));
    private static final Provider OLLAMA = new Provider("Ollama", "/api/chat",
            http -> new OllamaClient(http, "test-model", 32, true));

    @ParameterizedTest(name = "{0}")
    @MethodSource("exhausted")
    void exhaustedCreditIsRecognised(Case c) {
        Failure failure = fail(c);

        assertThat(failure.client().isCreditExhaustedError(failure.error())).isTrue();
        // ...and is none of the other classes, which would retry or shorten the prompt instead.
        assertThat(failure.client().isProviderUnavailableError(failure.error())).isFalse();
        HttpClientErrorException http = ProviderErrorResponse.httpError(failure.error()) instanceof
                HttpClientErrorException clientError ? clientError : null;
        if (http != null) {
            assertThat(failure.client().isPromptTooLongError(http)).isFalse();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("notExhausted")
    void otherFailuresAreNotExhaustedCredit(Case c) {
        Failure failure = fail(c);

        assertThat(failure.client().isCreditExhaustedError(failure.error())).isFalse();
    }

    static Stream<Case> exhausted() {
        return Stream.of(
                new Case("Anthropic: credit balance too low", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is \
                        too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase \
                        credits."}}""", null),
                new Case("Anthropic: organization spend limit", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"You have reached your \
                        specified API usage limits. You will regain access on 2027-01-01 at 00:00 UTC."}}""", null),
                new Case("Anthropic: workspace spend limit", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"You have reached your \
                        specified workspace API usage limits. You will regain access on 2027-01-01 at 00:00 UTC."}}\
                        """, null),
                new Case("Anthropic: tier spend cap", ANTHROPIC, 429, """
                        {"type":"error","error":{"type":"rate_limit_error","message":"You have reached your API \
                        usage limits: your organization has crossed its monthly API usage threshold.",\
                        "details":{"error_code":"enforced_spend_limit_reached"}}}""", null),
                new Case("OpenAI: insufficient quota", OPENAI, 429, """
                        {"error":{"message":"You exceeded your current quota, please check your plan and billing \
                        details.","type":"insufficient_quota","param":null,"code":"insufficient_quota"}}""", null),
                new Case("OpenRouter: account balance", OPENROUTER, 402, """
                        {"error":{"code":402,"message":"Insufficient credits",\
                        "metadata":{"limit_source":"openrouter_credits"}}}""", null),
                new Case("OpenRouter: key credit limit", OPENROUTER, 402, """
                        {"error":{"code":402,"message":"Key limit exceeded",\
                        "metadata":{"limit_source":"openrouter_key_limit"}}}""", null),
                new Case("OpenRouter: workspace budget", OPENROUTER, 402, """
                        {"error":{"code":402,"message":"Budget exceeded",\
                        "metadata":{"limit_source":"openrouter_workspace_budget"}}}""", null),
                new Case("OpenRouter: 402 without metadata", OPENROUTER, 402, """
                        {"error":{"code":402,"message":"Insufficient credits"}}""", null),
                new Case("Google: prepay balance (402)", GOOGLE, 402, """
                        {"error":{"code":402,"message":"Prepay credits exhausted","status":"FAILED_PRECONDITION"}}\
                        """, null),
                new Case("Google: prepayment credits depleted (429)", GOOGLE, 429, """
                        {"error":{"code":429,"message":"Your prepayment credits are depleted. Please go to AI \
                        Studio at https://ai.studio/projects to manage your project and billing.",\
                        "status":"RESOURCE_EXHAUSTED"}}""", null));
    }

    static Stream<Case> notExhausted() {
        return Stream.of(
                new Case("Anthropic: malformed request", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"messages: field \
                        required"}}""", null),
                new Case("Anthropic: prompt too long", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"prompt is too long: \
                        210000 tokens > 200000 maximum"}}""", null),
                new Case("Anthropic: request quotes the credit message", ANTHROPIC, 400, """
                        {"type":"error","error":{"type":"invalid_request_error","message":"messages.0.content: \
                        invalid"},"echo":"Your credit balance is too low to access the Anthropic API"}""", null),
                new Case("Anthropic: authentication", ANTHROPIC, 401, """
                        {"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""",
                        null),
                new Case("Anthropic: billing details", ANTHROPIC, 402, """
                        {"type":"error","error":{"type":"billing_error","message":"There is an issue with your \
                        billing or payment information."}}""", null),
                new Case("Anthropic: rate limit", ANTHROPIC, 429, """
                        {"type":"error","error":{"type":"rate_limit_error","message":"Number of request tokens \
                        has exceeded your per-minute rate limit"}}""", "30"),
                new Case("Anthropic: overloaded", ANTHROPIC, 529, """
                        {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""", null),
                new Case("OpenAI: rate limit", OPENAI, 429, """
                        {"error":{"message":"Rate limit reached for requests","type":"requests",\
                        "code":"rate_limit_exceeded"}}""", null),
                new Case("OpenAI: invalid key", OPENAI, 401, """
                        {"error":{"message":"Incorrect API key provided","type":"invalid_request_error",\
                        "code":"invalid_api_key"}}""", null),
                new Case("OpenAI: context length", OPENAI, 400, """
                        {"error":{"message":"This model's maximum context length is 128000 tokens",\
                        "type":"invalid_request_error","code":"context_length_exceeded"}}""", null),
                new Case("OpenRouter: in-flight budget", OPENROUTER, 402, """
                        {"error":{"code":402,"message":"In-flight budget exceeded",\
                        "metadata":{"limit_source":"openrouter_in_flight_budget"}}}""", "5"),
                new Case("OpenRouter: rate limit", OPENROUTER, 429, """
                        {"error":{"code":429,"message":"Rate limit exceeded"}}""", null),
                new Case("Google: quota exhausted", GOOGLE, 429, """
                        {"error":{"code":429,"message":"Resource has been exhausted (e.g. check quota).",\
                        "status":"RESOURCE_EXHAUSTED"}}""", null),
                new Case("Ollama: never", OLLAMA, 402, """
                        {"error":"insufficient credits"}""", null));
    }

    private static Failure fail(Case c) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://provider.example");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpHeaders headers = new HttpHeaders();
        if (c.retryAfter() != null) {
            headers.set(HttpHeaders.RETRY_AFTER, c.retryAfter());
        }
        server.expect(requestTo("https://provider.example" + c.provider().path()))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatusCode.valueOf(c.status()))
                        .contentType(MediaType.APPLICATION_JSON).headers(headers).body(c.body()));
        AiClient client = c.provider().client().apply(builder.build());

        RuntimeException error = catchRuntimeException(() -> client.chat(
                List.of(), "Review this change", List.of(), "You are a reviewer.", null));

        server.verify();
        assertThat(error).as("the provider call fails").isNotNull();
        return new Failure(client, error);
    }

    private record Provider(String name, String path, Function<RestClient, AiClient> client) {}

    private record Failure(AiClient client, RuntimeException error) {}

    private record Case(String name, Provider provider, int status, String body, String retryAfter) {
        @Override
        @NonNull
        public String toString() {
            return name;
        }
    }
}
