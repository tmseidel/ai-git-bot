package org.remus.giteabot.admin.configexchange;

import jakarta.persistence.ManyToOne;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.AdminService;
import org.remus.giteabot.admin.BotRepository;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.mcp.McpConfigurationParser;
import org.remus.giteabot.secret.SecretTemplate;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.systemsettings.SystemPromptService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.Map;

/**
 * Reads and writes the instance configuration document.
 *
 * <p>The document is a projection of the entity model: one array per importable table,
 * entities serialized with their own field names, {@code @ManyToOne} references
 * reduced to {@code {"name": …}}. That is why there is no DTO and no schema version — a
 * new entity field flows through both directions without a code change, and an
 * unknown key is simply ignored on import.</p>
 *
 * <p>Credential fields named by {@link ConfigTable#secretFields()} may hold a
 * {@code ${type:key}} secret reference. They are resolved once, before the row is saved, and
 * the resolved value is persisted like a literal credential. An unresolved, empty or invalid
 * reference aborts the whole import; neither the placeholder nor a blank credential is stored,
 * and the error message never includes a resolved value. The export escapes the references it
 * finds in these fields, so that importing an exported document stores them unchanged.</p>
 *
 * <p>Import semantics (see {@code doc/DEPLOYMENT.md}): validate, strip identity,
 * resolve references, then save through the owning service. A row whose name already
 * exists is overridden field by field instead of created again — either a Flyway seed or a
 * row an earlier import created, which is what makes importing the same document twice
 * create nothing.</p>
 *
 * <p>A document that cannot produce an administrator is refused before the first row is
 * written ({@link #requireAdministrator}). The import runs while no admin user exists, so an
 * applied document without one would leave that gate open: the next start would import the
 * document again, over the rows the previous import created, and {@code /setup} — a
 * permit-all page — would stay claimable on a persistent instance until somebody used it.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfigExchangeService {

    private static final ObjectMapper MAPPER = ConfigExchangeJson.mapper();

    private final ConfigExchangeRegistry registry;
    private final SecretTemplateParser secretTemplateParser;
    private final McpConfigurationParser mcpConfigurationParser;
    private final AdminService adminService;
    private final SystemPromptService systemPromptService;
    private final BotRepository botRepository;

    /**
     * Applies every section of the document in registry order.
     *
     * @return the number of rows created, for the boot log
     * @throws IllegalArgumentException when the document declares no administrator with a
     *         password (nothing at all is applied), or on the first invalid entry, naming
     *         section and index
     */
    @Transactional
    public int importDocument(JsonNode root) {
        requireAdministrator(root);
        int created = 0;
        Map<Class<?>, Function<String, Optional<Object>>> lookups = registry.lookups();
        Set<String> declared = new HashSet<>();
        for (ConfigTable<?> table : registry.tables()) {
            JsonNode section = root.path(table.jsonKey());
            if (!section.isArray()) {
                continue;
            }
            created += importSection(table, section, lookups, declared);
        }
        return created;
    }

    /**
     * Refuses a document that declares no administrator with a password.
     *
     * <p>This gate is the difference between "applied" and "applied again on every start": the
     * importer runs only while no admin user exists, so an applied document that creates none
     * leaves {@link AdminService#isSetupRequired()} true — a persistent instance would merge the
     * document over its own previous import on every restart, and its {@code /setup} page would
     * stay available to whoever reaches it first. An exported document never carries a password
     * (hashes do not leave the instance), so an export must have one added before it is used as
     * a document.</p>
     *
     * <p>Runs before the first row is written, so a refused document imports nothing at all.</p>
     *
     * @throws IllegalArgumentException naming {@code adminUsers}, never a section index
     */
    private static void requireAdministrator(JsonNode root) {
        for (JsonNode entry : root.path("adminUsers")) {
            String username = entry.path("username").asString(null);
            String password = entry.path("password").asString(null);
            if (username != null && !username.isBlank()
                    && password != null && !password.isBlank()) {
                return;
            }
        }
        throw new IllegalArgumentException("adminUsers: the document declares no administrator "
                + "with a password, so the instance cannot be set up from it (an exported "
                + "document never carries one) — nothing was imported");
    }

    private <T> int importSection(ConfigTable<T> table, JsonNode section,
                                  Map<Class<?>, Function<String, Optional<Object>>> lookups,
                                  Set<String> declared) {
        int created = 0;
        int index = 0;
        for (JsonNode node : section) {
            int position = index++;
            try {
                JsonNode resolved = resolveSecretReferences(table, node);
                if (table.save() == null) {
                    created += importAdminUser(resolved);
                } else if (importOne(table, resolved, lookups, declared)) {
                    created++;
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException(
                        table.jsonKey() + "[" + position + "]: " + e.getMessage(), e);
            }
        }
        return created;
    }

    private <T> boolean importOne(ConfigTable<T> table, JsonNode node,
                                  Map<Class<?>, Function<String, Optional<Object>>> lookups,
                                  Set<String> declared) {
        T entity = MAPPER.treeToValue(node, table.type());
        EntityIdentity.strip(entity);
        AssociationResolver.resolve(entity, lookups);
        EventHookEndpointScope.apply(entity, node, lookups);
        applyDefaults(table.type(), entity);
        AssociationResolver.linkChildren(entity);
        if (table.validate() != null) {
            table.validate().accept(entity);
        }

        String name = table.name().apply(entity);
        Optional<T> existing = table.findByName() == null || name == null
                ? Optional.empty()
                : table.findByName().apply(name);
        if (existing.isEmpty()) {
            table.save().accept(entity);
            remember(declared, table, name);
            log.debug("Config import: {} '{}' created", table.jsonKey(), name);
            return true;
        }

        if (!remember(declared, table, name)) {
            log.info("Config import: {} '{}' is declared more than once — keeping the first entry",
                    table.jsonKey(), name);
            return false;
        }

        T target = existing.get();
        if (table.decryptStoredCredentials() != null) {
            // The service encrypts whatever it is handed, so a credential the document does not
            // declare has to be plaintext again before the row is saved a second time.
            table.decryptStoredCredentials().accept(target);
        }
        if (EntityIdentity.isDefaultEntry(target)) {
            log.warn("Config import: overriding the seeded default {} '{}' from the document",
                    table.jsonKey(), name);
        }
        EntityMerge.apply(entity, target, node);
        // The bot scope is an internal id, which the merge leaves alone: set what the document
        // declares on the row itself.
        EventHookEndpointScope.apply(target, node, lookups);
        table.save().accept(target);
        log.info("Config import: {} '{}' overridden by the document", table.jsonKey(), name);
        return false;
    }

    /** @return {@code false} when the document already declared this row earlier in the run */
    private static boolean remember(Set<String> declared, ConfigTable<?> table, String name) {
        return name == null || declared.add(table.jsonKey() + ":" + name);
    }

    /**
     * The mandatory default system prompt is not part of the document, so a bot without
     * one gets the seeded default. The tool configuration needs no help: {@code
     * BotService.save} assigns the default itself when the field is empty.
     */
    private void applyDefaults(Class<?> type, Object entity) {
        if (type == Bot.class && ((Bot) entity).getSystemPrompt() == null) {
            ((Bot) entity).setSystemPrompt(systemPromptService.findDefault()
                    .orElseThrow(() -> new IllegalStateException("No default system prompt "
                            + "exists; migration V3 did not run")));
        }
    }

    /**
     * Admin accounts are the one row type whose document form is not the entity: the
     * password arrives in plaintext (a secret reference is already resolved) and
     * must be hashed, so the generic save path is bypassed for
     * {@link org.remus.giteabot.admin.entity.AdminUser}.
     *
     * <p>{@link #requireAdministrator} has already refused a document without any usable
     * administrator, so a passwordless entry that reaches this method is an extra one — an
     * exported document carries only usernames, because hashes never leave the instance. It is
     * skipped with a warning rather than failing the whole import.</p>
     */
    private int importAdminUser(JsonNode node) {
        String username = node.path("username").asString(null);
        String password = node.path("password").asString(null);
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username is required");
        }
        if (password == null || password.isBlank()) {
            log.warn("Config import: adminUsers '{}' has no password (exported documents never "
                    + "carry one) — create the account at /setup", username);
            return 0;
        }
        if (password.length() < 8) {
            throw new IllegalArgumentException("password must be at least 8 characters");
        }
        if (adminService.findByUsername(username).isPresent()) {
            log.info("Config import: adminUsers '{}' already exists — keeping it", username);
            return 0;
        }
        adminService.createAdmin(username, password);
        return 1;
    }

    /**
     * Returns a copy of one entry with the table's credential fields resolved. The caller's tree is
     * never mutated: a resolved credential must not leak back into the document object.
     */
    private JsonNode resolveSecretReferences(ConfigTable<?> table, JsonNode node) {
        if (table.secretFields().isEmpty()) {
            return node;
        }
        if (!(node instanceof ObjectNode object)) {
            throw new IllegalArgumentException("entry must be a JSON object");
        }
        ObjectNode resolved = object.deepCopy();
        for (ConfigTable.SecretField field : table.secretFields()) {
            JsonNode declared = object.get(field.name());
            if (declared == null || declared.isNull()) {
                continue;
            }
            if (!declared.isString()) {
                throw new IllegalArgumentException(field.name() + " must be a string");
            }
            resolved.put(field.name(),
                    rewriteSecretField(field, declared.asString(), this::resolveSecretValue));
        }
        return resolved;
    }

    /**
     * Passes every value of the field that may hold a secret reference through {@code rewrite},
     * which receives the location of the value and the value itself. A field without {@code ${} is
     * kept exactly as written.
     *
     * <p>JSON fields are parsed first, which keeps quotes, backslashes and newlines in a resolved
     * secret escaped correctly. In an MCP configuration only the credentials are rewritten, not
     * the server URL in particular; a {@code $${...}} escape there is imported as a {@code ${...}}
     * reference that the MCP client resolves at request time.</p>
     *
     * @throws IllegalArgumentException when a JSON field that needs rewriting is not valid JSON
     */
    private String rewriteSecretField(ConfigTable.SecretField field, String value,
                                      BiFunction<String, String, String> rewrite) {
        if (!value.contains("${")) {
            return value;
        }
        try {
            return switch (field.kind()) {
                case TEXT -> rewrite.apply(field.name(), value);
                case JSON_VALUES -> MAPPER.writeValueAsString(
                        rewriteJsonStrings(MAPPER.readTree(value), field.name(), rewrite));
                case MCP_CREDENTIALS ->
                        mcpConfigurationParser.replaceCredentials(value, field.name(), rewrite);
            };
        } catch (JacksonException e) {
            throw new IllegalArgumentException(
                    field.name() + " contains secret references or escapes but is not valid JSON", e);
        }
    }

    /** Strict resolution: unlike at request time, an unresolved credential must not reach storage. */
    private String resolveSecretValue(String field, String value) {
        try {
            SecretTemplate template = secretTemplateParser.parse(value);
            return template.exposeOrThrow();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(field + ": " + e.getMessage(), e);
        }
    }

    /** Returns {@code node} with every string leaf rewritten; objects and arrays change in place. */
    private static JsonNode rewriteJsonStrings(JsonNode node, String path,
                                               BiFunction<String, String, String> rewrite) {
        if (node.isString()) {
            return StringNode.valueOf(rewrite.apply(path, node.asString()));
        }
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> entry : List.copyOf(object.properties())) {
                String childPath = path + "." + entry.getKey();
                object.set(entry.getKey(), rewriteJsonStrings(entry.getValue(), childPath, rewrite));
            }
        } else if (node instanceof ArrayNode array) {
            for (int index = 0; index < array.size(); index++) {
                array.set(index,
                        rewriteJsonStrings(array.get(index), path + "[" + index + "]", rewrite));
            }
        }
        return node;
    }

    /** Every table as a document — what {@code GET /config/export} returns. */
    @Transactional(readOnly = true)
    public ObjectNode export() {
        ObjectNode root = MAPPER.createObjectNode();
        for (ConfigTable<?> table : registry.tables()) {
            writeSection(table, root);
        }
        return root;
    }

    private <T> void writeSection(ConfigTable<T> table, ObjectNode root) {
        ArrayNode items = root.putArray(table.jsonKey());
        for (T entity : table.readAll().get()) {
            ObjectNode node = MAPPER.valueToTree(entity);
            flattenAssociations(node, entity);
            EventHookEndpointScope.export(entity, node, this::botName);
            if (table.exportSecrets() != null) {
                table.exportSecrets().accept(entity, node);
            }
            escapeSecretReferences(table, node);
            ConfigExchangeJson.clean(node);
            items.add(node);
        }
    }

    /**
     * Escapes the references a stored credential contains. The importer would otherwise resolve
     * them: a reference the MCP client resolves on every request would become a fixed value, or
     * reject the document.
     */
    private void escapeSecretReferences(ConfigTable<?> table, ObjectNode node) {
        for (ConfigTable.SecretField field : table.secretFields()) {
            JsonNode stored = node.get(field.name());
            if (stored == null || !stored.isString()) {
                continue;
            }
            try {
                node.put(field.name(), rewriteSecretField(field, stored.asString(),
                        (path, value) -> secretTemplateParser.escape(value)));
            } catch (IllegalArgumentException e) {
                // One malformed row must not make the whole export unavailable.
                log.warn("Config export: {} '{}' is exported as stored: {}", table.jsonKey(),
                        node.path("name").asString(""), e.getMessage());
            }
        }
    }

    /** Bot id → name, for the reference a document carries instead of an internal id. */
    private Optional<String> botName(Long botId) {
        return botRepository.findById(botId).map(Bot::getName);
    }

    /**
     * Replaces a serialized {@code @ManyToOne} object with {@code {"name": …}}.
     *
     * <p>Without this an exported bot would carry a full copy of its integrations,
     * which would also bypass the per-table secret handling (the nested copy still
     * holds ciphertext).</p>
     */
    private void flattenAssociations(ObjectNode node, Object entity) {
        for (Field field : entity.getClass().getDeclaredFields()) {
            if (!field.isAnnotationPresent(ManyToOne.class)) {
                continue;
            }
            Object reference = EntityIdentity.read(entity, field);
            if (reference == null) {
                node.remove(field.getName());
                continue;
            }
            ObjectNode nameOnly = MAPPER.createObjectNode();
            nameOnly.put("name", AssociationResolver.nameOf(reference));
            node.set(field.getName(), nameOnly);
        }
    }
}
