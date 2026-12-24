package com.kungurai.sync;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Не сохраняем ключи, URL с секретами и ответы сервера в диагностике. */
final class LogRedactor {
    private static final Pattern AUTH = Pattern.compile("(?i)\\b(?:Bearer|Basic)\\s+[^\\s,;\\\"'}]+");
    private static final Pattern FIELD = Pattern.compile(
            "(?i)([\\\"']?\\b(?:authorization|proxy-authorization|api[_-]?key|access[_-]?token|refresh[_-]?token|token|key|password|passwd|pass|secret|cookie|set-cookie)\\b[\\\"']?\\s*[:=]\\s*)(?:\\\"(?:[^\\\"\\\\]|\\\\.)*\\\"|'(?:[^'\\\\]|\\\\.)*'|[^\\s,;}]+)");
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s<>\\\"']+");
    private static final Pattern HEX = Pattern.compile("(?i)(?<![a-z0-9])[a-f0-9]{40,}(?![a-z0-9])");
    private static final Pattern PAT = Pattern.compile("(?i)\\barc_pat_[A-Za-z0-9_-]+");
    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?");

    private LogRedactor() {}

    static String redact(String text, String key) {
        String s = text == null ? "" : text;
        if (key != null && !key.isEmpty()) {
            s = s.replace(key, "[REDACTED]");
            s = s.replace(URLEncoder.encode(key, StandardCharsets.UTF_8), "[REDACTED]");
        }
        s = PAT.matcher(s).replaceAll("[REDACTED]");
        s = AUTH.matcher(s).replaceAll("[AUTH REDACTED]");
        s = FIELD.matcher(s).replaceAll("$1[REDACTED]");
        s = URL.matcher(s).replaceAll("[URL REDACTED]");
        s = HEX.matcher(s).replaceAll("[REDACTED]");
        return JWT.matcher(s).replaceAll("[REDACTED]");
    }
}
