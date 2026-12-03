package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.PackageCoordinates;
import org.remus.giteabot.util.TextSupport;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Helpers shared by the report parsers. Report content is untrusted input: every text is cut to a
 * column-sized length with control characters removed, and only {@code http(s)} URLs survive.
 */
public final class ReportText {

    static final int MAX_ID = 128;
    static final int MAX_TITLE = 512;
    static final int MAX_NAME = 255;
    static final int MAX_VERSION = 128;
    static final int MAX_PATH = 512;
    static final int MAX_PURL = 512;
    static final int MAX_URL = 1024;
    static final int MAX_REFERENCES = 20;
    static final int MAX_FIXED_VERSIONS = 10;
    static final int MAX_TOOL = 128;
    static final int MAX_TOOL_VERSION = 64;

    /** Location used when a finding names no manifest. */
    public static final String UNKNOWN_LOCATION = "(unknown)";

    private static final Pattern VULNERABILITY_ID = Pattern.compile(
            "(?<![A-Za-z0-9-])(CVE-\\d{4}-\\d{4,}|GHSA(?:-[23456789cfghjmpqrvwx]{4}){3}|GO-\\d{4}-\\d{4,}"
                    + "|PYSEC-\\d{4}-\\d+|RUSTSEC-\\d{4}-\\d{4}|OSV-\\d{4}-\\d+|GMS-\\d{4}-\\d+|MAL-\\d{4}-\\d+"
                    + "|DLA-\\d+-\\d+|DSA-\\d+-\\d+|RHSA-\\d{4}:\\d+|ALSA-\\d{4}:\\d+|USN-\\d+-\\d+"
                    + "|SNYK-[A-Z0-9]+(?:-[A-Z0-9]+)*-\\d+)(?![A-Za-z0-9])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern COMMIT_SHA = Pattern.compile("^[0-9a-fA-F]{7,64}$");

    /** purl type per osv.dev ecosystem name (lower case). */
    private static final Map<String, String> PURL_TYPE_BY_ECOSYSTEM = Map.ofEntries(
            Map.entry("npm", "npm"), Map.entry("maven", "maven"), Map.entry("go", "golang"),
            Map.entry("golang", "golang"), Map.entry("pypi", "pypi"), Map.entry("pip", "pypi"),
            Map.entry("crates.io", "cargo"), Map.entry("cargo", "cargo"), Map.entry("rubygems", "gem"),
            Map.entry("gem", "gem"), Map.entry("bundler", "gem"), Map.entry("nuget", "nuget"),
            Map.entry("packagist", "composer"), Map.entry("composer", "composer"), Map.entry("pub", "pub"),
            Map.entry("hex", "hex"), Map.entry("yarn", "npm"), Map.entry("pnpm", "npm"),
            Map.entry("gradle", "maven"), Map.entry("jar", "maven"), Map.entry("pom", "maven"),
            Map.entry("gomod", "golang"), Map.entry("gobinary", "golang"), Map.entry("poetry", "pypi"),
            Map.entry("pipenv", "pypi"), Map.entry("conan", "conan"), Map.entry("swift", "swift"),
            Map.entry("cocoapods", "cocoapods"));

    private ReportText() {
    }

    /** {@code value} without control characters (except newline/tab), stripped and cut to {@code max}. */
    public static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        String cleaned = CONTROL.matcher(value).replaceAll("").strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        return TextSupport.truncate(cleaned, max);
    }

    /** Single-line variant of {@link #clip}: whitespace runs collapse into one space. */
    public static String clipLine(String value, int max) {
        String clipped = clip(value, Integer.MAX_VALUE);
        return clipped == null ? null : TextSupport.truncate(TextSupport.collapseWhitespace(clipped), max);
    }

    /** {@code value} when it is an absolute {@code http(s)} URL of reasonable length; {@code null} otherwise. */
    public static String httpUrl(String value) {
        if (value == null) {
            return null;
        }
        String candidate = value.strip();
        if (candidate.isEmpty() || candidate.length() > MAX_URL) {
            return null;
        }
        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null || uri.getHost() == null) {
                return null;
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            return lower.equals("http") || lower.equals("https") ? candidate : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Vulnerability IDs mentioned in {@code text}, normalised, in order of appearance. */
    public static Set<String> idsIn(String text) {
        Set<String> ids = new LinkedHashSet<>();
        if (text == null) {
            return ids;
        }
        Matcher matcher = VULNERABILITY_ID.matcher(text);
        while (matcher.find()) {
            ids.add(normalizeId(matcher.group(1)));
        }
        return ids;
    }

    /**
     * Canonical spelling of a vulnerability ID: GHSA IDs as {@code GHSA-xxxx-xxxx-xxxx} (lower-case
     * body), everything else upper case. Unrecognised IDs are kept but cut and upper-cased.
     */
    public static String normalizeId(String id) {
        if (id == null) {
            return null;
        }
        String stripped = id.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.regionMatches(true, 0, "GHSA-", 0, 5)) {
            return "GHSA-" + stripped.substring(5).toLowerCase(Locale.ROOT);
        }
        return TextSupport.truncate(stripped.toUpperCase(Locale.ROOT), MAX_ID);
    }

    /** The ID a catalogue entry is filed under: the first CVE, else the first GHSA, else the first. */
    public static String primaryOf(Collection<String> ids) {
        String ghsa = null;
        String first = null;
        for (String id : ids) {
            if (id == null) {
                continue;
            }
            if (first == null) {
                first = id;
            }
            if (id.startsWith("CVE-")) {
                return id;
            }
            if (ghsa == null && id.startsWith("GHSA-")) {
                ghsa = id;
            }
        }
        return ghsa != null ? ghsa : first;
    }

    /** Whether {@code value} looks like a commit SHA. */
    public static boolean isCommitSha(String value) {
        return value != null && COMMIT_SHA.matcher(value.strip()).matches();
    }

    /**
     * Repository-relative manifest path: URL scheme and query removed, backslashes turned into
     * slashes, {@code basePath} (or a leading {@code /} / {@code ./}) stripped.
     */
    public static String normalizeManifest(String raw, String basePath) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN_LOCATION;
        }
        String path = raw.strip().replace('\\', '/');
        if (path.regionMatches(true, 0, "file://", 0, 7)) {
            path = path.substring(7);
        }
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        if (basePath != null && !basePath.isBlank()) {
            String base = basePath.strip().replace('\\', '/');
            if (!base.endsWith("/")) {
                base = base + "/";
            }
            if (path.startsWith(base)) {
                path = path.substring(base.length());
            }
        }
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        path = path.replaceAll("/{2,}", "/");
        String clipped = clip(path, MAX_PATH);
        return clipped == null ? UNKNOWN_LOCATION : clipped;
    }

    /**
     * The longest directory prefix (ending in {@code /}) shared by all absolute paths, or
     * {@code null} when there are none or they share only the root.
     */
    public static String commonDirectory(List<String> paths) {
        String common = null;
        for (String raw : paths) {
            if (raw == null) {
                continue;
            }
            String path = raw.replace('\\', '/');
            if (!path.startsWith("/")) {
                return null;
            }
            String dir = path.substring(0, path.lastIndexOf('/') + 1);
            if (common == null) {
                common = dir;
                continue;
            }
            int i = 0;
            int max = Math.min(common.length(), dir.length());
            while (i < max && common.charAt(i) == dir.charAt(i)) {
                i++;
            }
            common = common.substring(0, common.lastIndexOf('/', i - 1) + 1);
        }
        return common == null || common.length() <= 1 ? null : common;
    }

    /** Parses a package URL; {@code null} when {@code purl} is not one. */
    public static PackageCoordinates parsePurl(String purl) {
        if (purl == null) {
            return null;
        }
        String value = purl.strip();
        if (!value.regionMatches(true, 0, "pkg:", 0, 4)) {
            return null;
        }
        value = value.substring(4);
        int hash = value.indexOf('#');
        if (hash >= 0) {
            value = value.substring(0, hash);
        }
        int question = value.indexOf('?');
        if (question >= 0) {
            value = value.substring(0, question);
        }
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        int slash = value.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        String type = value.substring(0, slash).toLowerCase(Locale.ROOT);
        String rest = value.substring(slash + 1);
        String version = null;
        int at = rest.lastIndexOf('@');
        if (at > 0) {
            version = decode(rest.substring(at + 1));
            rest = rest.substring(0, at);
        }
        int lastSlash = rest.lastIndexOf('/');
        String namespace = lastSlash > 0 ? decode(rest.substring(0, lastSlash)) : null;
        String name = decode(lastSlash > 0 ? rest.substring(lastSlash + 1) : rest);
        if (name == null || name.isBlank()) {
            return null;
        }
        return new PackageCoordinates(type, namespace, name, version);
    }

    /** A package URL for the coordinates, percent-encoding nothing but {@code @} in names. */
    public static String buildPurl(String type, String namespace, String name, String version) {
        StringBuilder sb = new StringBuilder("pkg:").append(type == null ? "generic" : type).append('/');
        if (namespace != null && !namespace.isBlank()) {
            sb.append(namespace.replace("@", "%40")).append('/');
        }
        sb.append(name.replace("@", "%40"));
        if (version != null && !version.isBlank()) {
            sb.append('@').append(version);
        }
        return TextSupport.truncate(sb.toString(), MAX_PURL);
    }

    /** purl type of an ecosystem / package-type name used by scanners; {@code null} when unknown. */
    public static String purlType(String ecosystem) {
        if (ecosystem == null) {
            return null;
        }
        String lower = ecosystem.strip().toLowerCase(Locale.ROOT);
        String mapped = PURL_TYPE_BY_ECOSYSTEM.get(lower);
        if (mapped != null) {
            return mapped;
        }
        int colon = lower.indexOf(':');
        return colon > 0 ? PURL_TYPE_BY_ECOSYSTEM.get(lower.substring(0, colon)) : null;
    }

    /** purl type implied by a manifest or lock file name; {@code null} when unknown. */
    public static String ecosystemOfManifest(String manifestPath) {
        if (manifestPath == null) {
            return null;
        }
        String file = manifestPath.substring(manifestPath.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (file.equals("package-lock.json") || file.equals("package.json") || file.equals("yarn.lock")
                || file.equals("pnpm-lock.yaml") || file.equals("npm-shrinkwrap.json")) {
            return "npm";
        }
        if (file.equals("pom.xml") || file.endsWith(".jar") || file.endsWith(".war") || file.endsWith(".ear")
                || file.equals("gradle.lockfile") || file.endsWith(".gradle") || file.endsWith(".gradle.kts")) {
            return "maven";
        }
        if (file.equals("go.mod") || file.equals("go.sum")) {
            return "golang";
        }
        if (file.equals("requirements.txt") || file.equals("poetry.lock") || file.equals("pipfile.lock")
                || file.equals("pyproject.toml") || file.equals("uv.lock") || file.equals("setup.py")) {
            return "pypi";
        }
        if (file.equals("cargo.lock") || file.equals("cargo.toml")) {
            return "cargo";
        }
        if (file.equals("gemfile.lock") || file.equals("gemfile")) {
            return "gem";
        }
        if (file.equals("composer.lock") || file.equals("composer.json")) {
            return "composer";
        }
        if (file.equals("packages.lock.json") || file.endsWith(".csproj") || file.equals("packages.config")) {
            return "nuget";
        }
        return null;
    }

    /**
     * Splits a scanner's package name into namespace and name: {@code group:artifact} for Maven,
     * {@code @scope/name} for npm, the module prefix for Go.
     *
     * @return {@code [namespace, name]}; namespace may be {@code null}
     */
    public static String[] splitName(String type, String fullName) {
        if (fullName == null) {
            return new String[]{null, null};
        }
        String value = fullName.strip();
        if ("maven".equals(type)) {
            int colon = value.indexOf(':');
            if (colon > 0 && colon < value.length() - 1) {
                return new String[]{value.substring(0, colon), value.substring(colon + 1)};
            }
            return new String[]{null, value};
        }
        if ("npm".equals(type) && value.startsWith("@")) {
            int slash = value.indexOf('/');
            if (slash > 0) {
                return new String[]{value.substring(0, slash), value.substring(slash + 1)};
            }
        }
        if ("golang".equals(type) || "composer".equals(type)) {
            int slash = value.lastIndexOf('/');
            if (slash > 0) {
                return new String[]{value.substring(0, slash), value.substring(slash + 1)};
            }
        }
        return new String[]{null, value};
    }

    /** Parses an ISO date or date-time; {@code null} when it is neither. */
    public static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (Exception ignored) {
            // try the next form
        }
        try {
            return Instant.parse(text);
        } catch (Exception ignored) {
            // try the next form
        }
        try {
            return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text)
                    .atStartOfDay().toInstant(ZoneOffset.UTC);
        } catch (Exception e) {
            return null;
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }
}
