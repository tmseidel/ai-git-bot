package org.remus.giteabot.ai.openrouter;

/**
 * Recognises OpenRouter <a href="https://openrouter.ai/docs/guides/features/presets">preset</a> references.
 *
 * <p>A preset is referenced in the model ID, as {@code @preset/slug} or {@code model@preset/slug}. Request
 * fields take precedence over preset fields (shallow merge), so requests for preset models leave out the
 * {@code provider} block the client otherwise sends. Presets do not configure plugins, so the plugin
 * opt-outs are sent for every model.</p>
 */
public final class OpenRouterPresets {

    /** Marks a preset reference in a model ID; also read by the admin form's script. */
    public static final String MODEL_MARKER = "@preset/";

    private OpenRouterPresets() {
    }

    public static boolean isPresetModel(String model) {
        return model != null && model.contains(MODEL_MARKER);
    }
}
