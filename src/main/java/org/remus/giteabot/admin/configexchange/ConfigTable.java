package org.remus.giteabot.admin.configexchange;

import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One importable configuration table.
 *
 * <p>Instances are declared in {@link ConfigExchangeRegistry}, which is the only
 * place that knows which entity types the configuration document may contain and in
 * which order they are applied. Everything else in this package works generically over
 * this description, so a new field on an entity needs no code here at all, unless it is a
 * credential.</p>
 *
 * @param jsonKey      section name in the document (camelCase of the table)
 * @param type         entity class the section deserializes into
 * @param name         unique business key of a row, used for lookups and skip
 * @param readAll      all rows, for export
 * @param findByName   unique-name lookup; {@code null} when the table has none
 * @param save         persists through the owning service, so validation and
 *                     encryption still apply; {@code null} means the importer has a
 *                     dedicated path for this type (only {@code adminUsers}: the
 *                     plaintext password must be hashed, not stored)
 * @param exportSecrets patches decrypted credentials into the exported node;
 *                     {@code null} when the row has no credentials
 * @param decryptStoredCredentials turns a stored row's ciphertext back into plaintext
 *                     before a document is merged over it and saved again — these services
 *                     encrypt any non-blank credential they are handed, so one the document
 *                     does not declare would otherwise be encrypted twice; {@code null} when
 *                     the row has no encrypted fields or its service keeps the stored value
 *                     on a blank field (the Git integrations)
 * @param validate     import-side guard, or {@code null}
 * @param secretFields credential fields that accept an import-time secret reference; empty
 *                     when the table has none
 */
public record ConfigTable<T>(
        String jsonKey,
        Class<T> type,
        Function<T, String> name,
        Supplier<List<T>> readAll,
        Function<String, Optional<T>> findByName,
        Consumer<T> save,
        BiConsumer<T, ObjectNode> exportSecrets,
        Consumer<T> decryptStoredCredentials,
        Consumer<T> validate,
        List<SecretField> secretFields) {

    public ConfigTable {
        secretFields = List.copyOf(secretFields);
    }

    /**
     * A field whose value is resolved as a secret template before the entity is saved.
     *
     * @param name JSON field name in the document
     * @param kind where in the field's value references may stand
     */
    public record SecretField(String name, Kind kind) {

        /** Where in a field's value secret references may stand. */
        public enum Kind {
            /** The value is one plain string. */
            TEXT,
            /** The value is a JSON document in a string; any string value (not key) may hold references. */
            JSON_VALUES,
            /**
             * The value is an MCP configuration in a string; only its credential fields may hold
             * references, the same fields the MCP client reads as secrets.
             */
            MCP_CREDENTIALS
        }

        public static SecretField text(String name) {
            return new SecretField(name, Kind.TEXT);
        }

        public static SecretField jsonValues(String name) {
            return new SecretField(name, Kind.JSON_VALUES);
        }

        public static SecretField mcpCredentials(String name) {
            return new SecretField(name, Kind.MCP_CREDENTIALS);
        }
    }
}
