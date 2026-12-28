package org.remus.giteabot.admin.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.ai.openrouter.OpenRouterDataCollection;
import org.remus.giteabot.ai.openrouter.OpenRouterPresets;
import org.remus.giteabot.ai.openrouter.OpenRouterRegion;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@NoArgsConstructor
@Entity
@Table(name = "ai_integrations")
public class AiIntegration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private AiProviderType providerType;

    @Column(nullable = false)
    private String apiUrl;

    @Column(length = 1000)
    @ToString.Exclude
    private String apiKey;

    private String apiVersion;

    @Column(nullable = false)
    private String model;

    // Reasoning models count thinking toward this cap; the form lowers it to 4096 for local providers.
    @Column(nullable = false)
    private int maxTokens = 16000;

    /**
     * If {@code false} (the current default), tool descriptors are sent
     * natively via the provider's {@code tools}/{@code tool_use}/{@code
     * tool_calls} API and the model's structured calls are dispatched
     * directly. If {@code true}, the agent loop falls back to the legacy
     * JSON-in-prompt tool-calling path (the historical behaviour).
     *
     * <p>Native function calling is the <strong>recommended</strong> route
     * for frontier models and is therefore enabled by default for new
     * integrations. The legacy JSON path remains available as a fallback for
     * weaker / smaller models or self-hosted backends where native tool use
     * misbehaves in agentic workflows; operators flip the inverse
     * {@code enableNativeToolCalling} switch in the admin UI (see the
     * transient accessors below). llama.cpp always runs in legacy mode
     * regardless of this flag.
     */
    @Column(name = "use_legacy_tool_calling", nullable = false)
    private boolean useLegacyToolCalling = false;

    /**
     * Enables provider-side prompt caching (cache breakpoints on the system
     * prompt and a rolling breakpoint on the conversation tail). In agentic
     * loops every round re-sends the whole prefix, so cache reads (~0.1x
     * input price) cut the input-token cost of a review run to a fraction.
     *
     * <p>On by default. Currently only consulted by the Anthropic client —
     * providers without a caching API ignore the flag entirely.</p>
     */
    @Column(name = "prompt_caching_enabled", nullable = false)
    private boolean promptCachingEnabled = true;

    /**
     * Constrains replies that must follow the legacy JSON contract to a JSON object: the OpenAI
     * client then sends {@code response_format: {"type": "json_object"}} on the calls the agents
     * mark with {@link org.remus.giteabot.ai.JsonReplyScope}, so a server with constrained
     * decoding (llama.cpp, vLLM) cannot produce anything else. Free-text calls (classic reviews,
     * comment replies) and calls that advertise native tools never carry it.
     *
     * <p>Off by default. Only the OpenAI provider reads it; it matters only with native tool
     * calling off, where the agents use the legacy JSON protocol.</p>
     */
    @Column(name = "structured_output_enabled", nullable = false)
    private boolean structuredOutputEnabled = false;

    @Column(nullable = false)
    private int contextWindowTokens = 200_000;

    /**
     * Maximum number of jobs that may run concurrently for this AI
     * integration. {@code 0} (the default) means unlimited parallel execution
     * (the historical behaviour); a value from {@code 1} to {@code 20} caps
     * the jobs running at the same time and makes further jobs wait for a free
     * slot instead of failing. Enforced by
     */
    @Min(0)
    @Max(20)
    @Column(name = "parallel_worker_limit", nullable = false)
    private int parallelWorkerLimit = 0;

    /**
     * Provider-specific per-model request preset ("flavor"), e.g.
     * {@code "no_reasoning"} for an OpenAI reasoning model whose gateway
     * defaults {@code reasoning_effort} on. Values are provider-defined (see
     * {@link org.remus.giteabot.ai.AiProviderMetadata#getFlavors()}); the
     * conventional value {@code "standard"} selects the provider's default
     * behaviour and is the fallback for unknown ids.
     */
    @Column(name = "model_flavor", nullable = false)
    private String modelFlavor = "standard";

    /**
     * Optional token prices per million tokens, in the currency of the review-quality assumptions.
     * Only used to show recorded token usage as money on the Review quality page; empty means
     * the usage is shown in tokens. Cache prices fall back to the input price.
     */
    @DecimalMin("0")
    @Column(name = "price_input_per_mtok", precision = 12, scale = 4)
    private BigDecimal priceInputPerMtok;

    @DecimalMin("0")
    @Column(name = "price_output_per_mtok", precision = 12, scale = 4)
    private BigDecimal priceOutputPerMtok;

    @DecimalMin("0")
    @Column(name = "price_cache_write_per_mtok", precision = 12, scale = 4)
    private BigDecimal priceCacheWritePerMtok;

    @DecimalMin("0")
    @Column(name = "price_cache_read_per_mtok", precision = 12, scale = 4)
    private BigDecimal priceCacheReadPerMtok;

    @Enumerated(EnumType.STRING)
    @Column(name = "openrouter_region", nullable = false, length = 16)
    private OpenRouterRegion openRouterRegion = OpenRouterRegion.GLOBAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "openrouter_data_collection", nullable = false, length = 16)
    private OpenRouterDataCollection openRouterDataCollection = OpenRouterDataCollection.DENY;

    @Column(name = "openrouter_zdr", nullable = false)
    private boolean openRouterZdr;

    /**
     * Integration that repeats a call when this one's provider reports that the account has no
     * credit left ({@link org.remus.giteabot.ai.AiClient#isCreditExhaustedError}); {@code null} for
     * none. It may use another provider, but must use the same tool-calling mode, because a switch
     * can happen in the middle of an agent conversation. Chains (A → B → C) are allowed, cycles
     * are refused on save.
     */
    @ManyToOne
    @JoinColumn(name = "fallback_integration_id")
    @OnDelete(action = OnDeleteAction.SET_NULL)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private AiIntegration fallbackIntegration;

    /**
     * UI-facing inverse of {@link #useLegacyToolCalling}. The admin form
     * binds to this property so the checkbox semantics read positively
     * ("enable experimental native tool calling") while the persisted
     * column keeps the original {@code use_legacy_tool_calling} meaning.
     * Not a JPA column.
     */
    @Transient
    public boolean isEnableNativeToolCalling() {
        return !useLegacyToolCalling;
    }

    public void setEnableNativeToolCalling(boolean enableNativeToolCalling) {
        this.useLegacyToolCalling = !enableNativeToolCalling;
    }

    /**
     * The tool-calling mode the client of this integration really uses: native unless the legacy
     * protocol is configured, and never for llama.cpp, whose client only speaks the legacy one.
     */
    public boolean usesNativeToolCalling() {
        return !useLegacyToolCalling && providerType != AiProviderType.LLAMACPP;
    }

    /**
     * Whether this is an OpenRouter integration whose model references a preset. The preset then
     * supplies provider routing, data collection and ZDR; the admin form disables those
     * controls. Not a JPA column.
     */
    @Transient
    public boolean isOpenRouterPresetModel() {
        return providerType == AiProviderType.OPENROUTER && OpenRouterPresets.isPresetModel(model);
    }

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /**
     * Returns an unsaved copy of this integration under the same name, with every setting and
     * the API key. The key stays the stored ciphertext; it is never decrypted or re-encrypted.
     * Left out are only the identity ({@code id}) and the timestamps.
     */
    public AiIntegration copy() {
        AiIntegration copy = new AiIntegration();
        copy.setName(name);
        copy.setProviderType(providerType);
        copy.setApiUrl(apiUrl);
        copy.setApiKey(apiKey);
        copy.setApiVersion(apiVersion);
        copy.setModel(model);
        copy.setMaxTokens(maxTokens);
        copy.setUseLegacyToolCalling(useLegacyToolCalling);
        copy.setPromptCachingEnabled(promptCachingEnabled);
        copy.setStructuredOutputEnabled(structuredOutputEnabled);
        copy.setContextWindowTokens(contextWindowTokens);
        copy.setParallelWorkerLimit(parallelWorkerLimit);
        copy.setModelFlavor(modelFlavor);
        copy.setPriceInputPerMtok(priceInputPerMtok);
        copy.setPriceOutputPerMtok(priceOutputPerMtok);
        copy.setPriceCacheWritePerMtok(priceCacheWritePerMtok);
        copy.setPriceCacheReadPerMtok(priceCacheReadPerMtok);
        copy.setOpenRouterRegion(openRouterRegion);
        copy.setOpenRouterDataCollection(openRouterDataCollection);
        copy.setOpenRouterZdr(openRouterZdr);
        copy.setFallbackIntegration(fallbackIntegration);
        return copy;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }
}
