package org.remus.giteabot.agent.tools;

import org.remus.giteabot.config.AgentConfigProperties;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The validation tools (mvn, gradle, npm, …). Unlike the built-ins they are NOT hard-coded — they
 * are sourced from {@link AgentConfigProperties.ValidationConfig#getAvailableTools()} so operators
 * can extend the list by config alone. Per-tool descriptions for the native API are looked up in
 * {@link #DESCRIPTIONS}; unknown entries fall back to a generic description so a new tool added to
 * the config is immediately exposed to the LLM.
 */
final class ValidationToolDefinitions {

    /**
     * Human-readable native-API descriptions for the validation tools shipped by
     * default. A tool added to {@code agent.validation.available-tools} that is
     * not listed here is still exposed to the LLM, just with a generic description.
     */
    private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
            Map.entry("mvn",     "Run Apache Maven in the workspace root (e.g. compile, test, verify)."),
            Map.entry("gradle",  "Run Gradle in the workspace root (e.g. compileJava, test)."),
            Map.entry("npm",     "Run npm in the workspace root (e.g. run build, test, ci)."),
            Map.entry("yarn",    "Run Yarn in the workspace root (e.g. install, add <pkg>, run build, test, audit)."),
            Map.entry("dotnet",  "Run the .NET CLI in the workspace root (e.g. build, test)."),
            Map.entry("moon",    "Run Moon CI in a Moon workspace (e.g. ci --base HEAD :build)."),
            Map.entry("cargo",   "Run Cargo in the workspace root (e.g. build, test)."),
            Map.entry("go",      "Run the Go toolchain in the workspace root (e.g. build ./..., test ./...)."),
            Map.entry("python3", "Run python3 in the workspace root (e.g. -m py_compile some/file.py). Inline code (-c) is refused."),
            Map.entry("ruby",    "Run ruby in the workspace root (e.g. -c some/file.rb). Inline code (-e) is refused."),
            Map.entry("make",    "Run GNU make in the workspace root."),
            Map.entry("cmake",   "Run CMake in the workspace root (e.g. --build . --config Debug)."),
            Map.entry("execute", "Run a validation script committed inside the repository (e.g. scripts/validate.sh).")
    );

    /**
     * One line per validation tool for the prompt's tool-selection strategy — the counterpart of
     * {@link ToolDefinition#usageHint()}, since validation tools have no declaration to carry it.
     * A tool with no entry here contributes nothing, which is the norm: `mvn` or `gradle` need no
     * explanation of when to run them.
     */
    private static final Map<String, String> USAGE_HINTS = Map.of(
            "execute", "**A repository with no build command**: `execute` runs a committed script, for example `scripts/validate.sh`; exit code 0 passes.",
            "npm", "**An npm-managed or unmarked repository**: `npm` runs installs and scripts. In a Yarn-managed repository it is refused (`yarn.lock`, `packageManager: yarn@…` or a committed `.yarn/releases` release) — use `yarn` there.",
            "yarn", "**A Yarn-managed repository** (`yarn.lock`, `packageManager: yarn@…` or a committed `.yarn/releases` release): install, add and remove dependencies with `yarn` — it activates the version the project pins. Never run npm or create a `package-lock.json` here; in an npm-managed or unmarked repository `yarn` is refused.",
            "moon", "**A Moon monorepo**: in a Moon workspace, run `moon ci --base HEAD [targets]` (for example `moon ci --base HEAD :build`); the explicit `HEAD` base avoids needing the target branch's history."
    );

    private final AgentConfigProperties agentConfig;

    ValidationToolDefinitions(AgentConfigProperties agentConfig) {
        this.agentConfig = agentConfig;
    }

    /** The configured validation tool names, in configuration order. */
    List<String> names() {
        return agentConfig.getValidation().getAvailableTools();
    }

    /** Whether {@code name} (already normalized) is a configured validation tool. */
    boolean contains(String name) {
        return names().contains(name);
    }

    /** The shipped description of a validation tool; empty for one only the configuration knows. */
    Optional<String> knownDescription(String name) {
        return Optional.ofNullable(DESCRIPTIONS.get(name));
    }

    /** The strategy line of a validation tool, if it needs one. */
    Optional<String> usageHint(String name) {
        return Optional.ofNullable(USAGE_HINTS.get(name));
    }

    /** The native-API description of a validation tool, generic for one only the configuration knows. */
    String description(String name) {
        return DESCRIPTIONS.getOrDefault(name,
                "Run `" + name + "` in the workspace root with the given positional arguments.");
    }
}
