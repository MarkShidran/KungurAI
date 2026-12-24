package com.kungurai.sync;

import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Правила очереди без Android-зависимостей; проверяются host-тестом. */
final class UploadPolicy {
    static final long MIN_RETRY_MS = 30_000;
    static final long MAX_RETRY_MS = 6 * 60 * 60_000L;
    static final long MAX_RETRY_AFTER_MS = 24 * 60 * 60_000L;

    private UploadPolicy() {}

    static boolean accepted(int code) { return code >= 200 && code < 300; }

    static boolean retryable(int code) {
        return code <= 0 || code == 408 || code == 425 || code == 429 || code >= 500;
    }

    static boolean pending(String state) {
        return "queued".equals(state) || "uploading".equals(state);
    }

    static boolean receipt(String state, int code, long sent) {
        return "done".equals(state) && accepted(code) && sent > 0;
    }

    static boolean safeName(String name) {
        return name != null && !name.isEmpty() && name.length() <= 128
                && name.matches("[A-Za-z0-9_.-]+") && !name.contains("..");
    }

    static boolean format(String fmt) { return "ogg".equals(fmt) || "wav".equals(fmt); }

    static boolean complete(long expected, boolean exists, long actual) {
        return exists && expected > 0 && expected == actual;
    }

    static long backoff(int attempts) {
        return Math.min(MAX_RETRY_MS, MIN_RETRY_MS * (1L << Math.min(10, Math.max(0, attempts - 1))));
    }

    static long retryAfter(String value, long now) {
        if (value == null || value.length() > 128) return 0;
        try {
            long seconds = Long.parseLong(value.trim());
            return Math.min(MAX_RETRY_AFTER_MS / 1000, Math.max(0, seconds)) * 1000;
        } catch (Exception ignored) {
            try {
                long at = ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli();
                return Math.min(MAX_RETRY_AFTER_MS, Math.max(0, at - now));
            } catch (Exception invalid) { return 0; }
        }
    }

    static String baseUrl(String value) {
        String base = value == null ? "" : value.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        try {
            URI u = new URI(base);
            if (!("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                    || u.getHost() == null || u.getUserInfo() != null
                    || u.getRawQuery() != null || u.getRawFragment() != null) return "";
            return base;
        } catch (Exception invalid) { return ""; }
    }

    /** Token as accepted for "Authorization: Bearer": trimmed, no "Bearer " prefix; "" if unusable. */
    static String cleanKey(String value) {
        String key = value == null ? "" : value.trim();
        if (key.regionMatches(true, 0, "Bearer ", 0, 7)) key = key.substring(7).trim();
        return key.matches("[A-Za-z0-9._~+/=-]{1,512}") ? key : "";
    }

    /** https always; plain http only for local/private hosts unless the user allowed any http host. */
    static boolean cleartextAllowed(String base, boolean allowAnyHttp) {
        try {
            URI u = new URI(base);
            if ("https".equalsIgnoreCase(u.getScheme())) return true;
            if (!"http".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) return false;
            return allowAnyHttp || localHost(u.getHost());
        } catch (Exception invalid) { return false; }
    }

    static boolean localHost(String rawHost) {
        String host = rawHost.toLowerCase(java.util.Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.startsWith("[")) { // IPv6 literal: loopback, unique-local fc00::/7, link-local fe80::/10
            return host.equals("[::1]") || host.startsWith("[fc") || host.startsWith("[fd")
                    || host.startsWith("[fe8") || host.startsWith("[fe9") || host.startsWith("[fea") || host.startsWith("[feb");
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})").matcher(host);
        if (m.matches()) {
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            if (a > 255 || b > 255 || Integer.parseInt(m.group(3)) > 255 || Integer.parseInt(m.group(4)) > 255) return false;
            return a == 127 || a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
                    || (a == 169 && b == 254) || (a == 100 && b >= 64 && b <= 127);
        }
        return host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".lan") || host.endsWith(".home.arpa") || host.indexOf('.') < 0;
    }

    static String httpError(int code) {
        switch (code) {
            case 401: case 403: return "Доступ отклонён — проверьте ключ доступа (arc_pat_…) в разделе «Сервер» или обновите его с устройства";
            case 413: return "Запись превышает лимит сервера; аудио сохранено";
            case 422: return "Сервер не обработал запись (HTTP 422); аудио сохранено";
            case 408: case 504: return "Тайм-аут сервера — повтор позже; возможна повторная обработка";
            case 502: return "Сервер не подтвердил обработку. Аудио на телефоне.";
            case 429: case 503: return "Сервер занят или ограничил частоту — повтор позже";
            default: return retryable(code) ? "Сервер временно недоступен — повтор позже"
                    : "Сервер отклонил запрос; аудио сохранено, доступен ручной повтор";
        }
    }
}
