package org.remus.giteabot.security.model;

/**
 * A package as named by a package URL ({@code pkg:type/namespace/name@version}).
 *
 * @param type      purl type / ecosystem ({@code npm}, {@code maven}, {@code golang}, ...)
 * @param namespace purl namespace; may be {@code null}
 * @param name      package name
 * @param version   version; may be {@code null}
 */
public record PackageCoordinates(String type, String namespace, String name, String version) {
}
