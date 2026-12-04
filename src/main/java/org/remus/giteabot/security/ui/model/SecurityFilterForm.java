package org.remus.giteabot.security.ui.model;

import lombok.Data;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * The query string of the Security page, bound by Spring ({@code @ModelAttribute}) and handed to the
 * templates as {@code filter} — the same mechanism as the Review quality page. Every tab keeps it.
 * Periods are in UTC.
 */
@Data
public class SecurityFilterForm {

    public static final String PERIOD_30_DAYS = "30d";
    public static final String PERIOD_12_WEEKS = "12w";
    public static final String PERIOD_QUARTER = "quarter";
    public static final String PERIOD_CUSTOM = "custom";
    public static final String STATE_OPEN = "open";
    public static final String STATE_ALL = "all";
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;
    /** Highest page number accepted, so the row offset ({@code page × size}) always fits an int. */
    public static final int MAX_PAGE = 100_000;
    /** Longest custom period, so one page never reads an unbounded history. */
    public static final int MAX_DAYS = 731;
    /** Longest search text; longer input is cut. */
    public static final int MAX_QUERY_LENGTH = 100;

    private Long bot;
    /** {@code owner/repo}. */
    private String project;
    /** A head branch, exact. */
    private String branch;
    /** {@code open} (default): only branches whose pull request is open; {@code all}: closed ones too. */
    private String state = STATE_OPEN;
    private String period = PERIOD_12_WEEKS;
    /** Custom period: first and last day, {@code yyyy-MM-dd}. */
    private String from;
    private String to;
    /** Minimum severity: {@code all} (default), {@code medium}, {@code high} or {@code critical}. */
    private String severity = "all";
    /** Package ecosystem, e.g. {@code maven}; empty for all. */
    private String ecosystem;
    /** Vulnerability ID, alias or package name. */
    private String q;
    private int page = 1;
    private int size = DEFAULT_PAGE_SIZE;

    /** A period: {@code from} inclusive, {@code to} exclusive. */
    public record Window(Instant from, Instant to) {

        public boolean contains(Instant instant) {
            return instant != null && !instant.isBefore(from) && instant.isBefore(to);
        }
    }

    /** The selected period, ending today (UTC) unless a custom period says otherwise. */
    public Window window(Instant now) {
        ZonedDateTime today = now.atZone(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS);
        Instant end = today.plusDays(1).toInstant();
        return switch (effectivePeriod()) {
            case PERIOD_30_DAYS -> new Window(today.minusDays(29).toInstant(), end);
            case PERIOD_QUARTER -> new Window(today.withDayOfMonth(1)
                    .withMonth(((today.getMonthValue() - 1) / 3) * 3 + 1).toInstant(), end);
            case PERIOD_CUSTOM -> customWindow(end);
            default -> new Window(today.minusWeeks(12).plusDays(1).toInstant(), end);
        };
    }

    private Window customWindow(Instant fallbackEnd) {
        LocalDate first = date(from);
        LocalDate last = date(to);
        if (first == null || last == null || last.isBefore(first)) {
            return new Window(fallbackEnd.minus(84, ChronoUnit.DAYS), fallbackEnd);
        }
        if (ChronoUnit.DAYS.between(first, last) >= MAX_DAYS) {
            first = last.minusDays(MAX_DAYS - 1);
        }
        return new Window(first.atStartOfDay(ZoneOffset.UTC).toInstant(),
                last.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public String effectivePeriod() {
        String value = period == null ? "" : period.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case PERIOD_30_DAYS, PERIOD_QUARTER, PERIOD_CUSTOM -> value;
            default -> PERIOD_12_WEEKS;
        };
    }

    /** Whether branches of merged and closed pull requests count too. */
    public boolean includeClosed() {
        return STATE_ALL.equalsIgnoreCase(state == null ? "" : state.trim());
    }

    /** The lowest severity counted; {@code null} counts every finding, also those without a severity. */
    public VulnerabilitySeverity minSeverity() {
        return switch (effectiveSeverity()) {
            case "critical" -> VulnerabilitySeverity.CRITICAL;
            case "high" -> VulnerabilitySeverity.HIGH;
            case "medium" -> VulnerabilitySeverity.MEDIUM;
            default -> null;
        };
    }

    public String effectiveSeverity() {
        String value = severity == null ? "" : severity.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "critical", "high", "medium" -> value;
            default -> "all";
        };
    }

    /** The ecosystem filter in lower case, or {@code null}. */
    public String effectiveEcosystem() {
        return ecosystem == null || ecosystem.isBlank() ? null : ecosystem.trim().toLowerCase(Locale.ROOT);
    }

    /** The search text in lower case, at most {@link #MAX_QUERY_LENGTH} characters, or {@code null}. */
    public String effectiveQuery() {
        if (q == null || q.isBlank()) {
            return null;
        }
        String value = q.strip().toLowerCase(Locale.ROOT);
        return value.length() > MAX_QUERY_LENGTH ? value.substring(0, MAX_QUERY_LENGTH) : value;
    }

    /** The branch filter, or {@code null}. */
    public String effectiveBranch() {
        return branch == null || branch.isBlank() ? null : branch.strip();
    }

    /** Lower-cased repository owner of {@link #project}, or {@code null}. */
    public String owner() {
        int slash = slash();
        return slash > 0 ? project.substring(0, slash).trim().toLowerCase(Locale.ROOT) : null;
    }

    /** Lower-cased repository name of {@link #project}, or {@code null}. */
    public String repo() {
        int slash = slash();
        return slash > 0 && slash < project.length() - 1
                ? project.substring(slash + 1).trim().toLowerCase(Locale.ROOT) : null;
    }

    /** 0-based page: the requested page, at least the first and at most {@link #MAX_PAGE}. */
    public int pageIndex() {
        return Math.clamp(page - 1, 0, MAX_PAGE - 1);
    }

    /** Rows per page: the requested number, at most {@link #MAX_PAGE_SIZE}. */
    public int effectiveSize() {
        return size > 0 ? Math.min(size, MAX_PAGE_SIZE) : DEFAULT_PAGE_SIZE;
    }

    /** The current query string with {@code name} set to {@code value} (and back on page 1). */
    public String with(String name, Object value) {
        Map<String, Object> params = params();
        if (!"page".equals(name)) {
            params.remove("page");
        }
        params.put(name, value);
        return queryOf(params);
    }

    /** The current query string with several parameters changed, back on page 1. */
    public String with(Map<String, Object> changes) {
        Map<String, Object> params = params();
        params.remove("page");
        params.putAll(changes);
        return queryOf(params);
    }

    /** The current query string without paging, for links between the tabs. */
    public String scope() {
        return queryOf(paramsWithout("page", "size"));
    }

    /** The current parameters as hidden-field values, without {@code excluded}. */
    public Map<String, Object> paramsWithout(String... excluded) {
        Map<String, Object> params = params();
        for (String name : excluded) {
            params.remove(name);
        }
        params.values().removeIf(value -> !present(value));
        return params;
    }

    private Map<String, Object> params() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("bot", bot);
        params.put("project", project);
        params.put("branch", effectiveBranch());
        params.put("state", includeClosed() ? STATE_ALL : null);
        params.put("period", effectivePeriod());
        boolean custom = PERIOD_CUSTOM.equals(effectivePeriod());
        params.put("from", custom ? from : null);
        params.put("to", custom ? to : null);
        params.put("severity", "all".equals(effectiveSeverity()) ? null : effectiveSeverity());
        params.put("ecosystem", effectiveEcosystem());
        params.put("q", q == null || q.isBlank() ? null : q.strip());
        params.put("page", page > 1 ? page : null);
        params.put("size", effectiveSize());
        return params;
    }

    private static String queryOf(Map<String, Object> params) {
        StringJoiner query = new StringJoiner("&");
        params.forEach((key, v) -> {
            if (present(v)) {
                query.add(key + "=" + URLEncoder.encode(String.valueOf(v), StandardCharsets.UTF_8));
            }
        });
        return query.toString();
    }

    private static boolean present(Object value) {
        return value != null && !(value instanceof String s && s.isBlank());
    }

    private int slash() {
        return project == null ? -1 : project.indexOf('/');
    }
}
