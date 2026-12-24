package com.kungurai.sync;

/** Plain-JVM tests: run via android_app/run-upload-host-tests.sh (no Gradle/SDK). */
public final class UploadPolicyHostTest {
    private static int checks;
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        for (int code : new int[]{200, 201, 202, 204, 299}) check(UploadPolicy.accepted(code), "2xx receipt " + code);
        for (int code : new int[]{-1, 0, 199, 300, 301, 400, 401, 403, 408, 413, 422, 429, 500, 503, 504})
            check(!UploadPolicy.accepted(code), "no deletion for " + code);
        for (int code : new int[]{-1, 0, 408, 425, 429, 500, 502, 503, 504})
            check(UploadPolicy.retryable(code), "retry " + code);
        for (int code : new int[]{301, 302, 307, 308, 400, 401, 403, 404, 413, 415, 422})
            check(!UploadPolicy.retryable(code), "manual correction " + code);
        check(!UploadPolicy.receipt("done", 422, 123), "legacy 422 is not success");
        check(!UploadPolicy.receipt("done", 200, 0), "no timestamp is not durable receipt");
        check(!UploadPolicy.receipt("uploading", 200, 123), "inflight is not durable receipt");
        check(UploadPolicy.receipt("done", 202, 123), "meeting accepted");
        check(UploadPolicy.pending("uploading") && UploadPolicy.pending("queued"), "recover inflight");
        check(!UploadPolicy.pending("done") && !UploadPolicy.pending("error"), "terminal states");
        check(UploadPolicy.complete(10, true, 10), "complete audio");
        check(!UploadPolicy.complete(10, false, 10), "missing audio");
        check(!UploadPolicy.complete(10, true, 9), "truncated audio");
        check(!UploadPolicy.complete(10, true, 11), "oversized audio");
        check(!UploadPolicy.complete(0, true, 0), "empty audio");
        check(UploadPolicy.backoff(1) == 30_000 && UploadPolicy.backoff(2) == 60_000, "exponential backoff");
        check(UploadPolicy.backoff(Integer.MAX_VALUE) == UploadPolicy.MAX_RETRY_MS, "backoff bounded");
        check(UploadPolicy.backoff(0) == 30_000, "legacy attempts");
        check(UploadPolicy.retryAfter("120", 0) == 120_000, "Retry-After seconds");
        check(UploadPolicy.retryAfter("9223372036854775807", 0) == UploadPolicy.MAX_RETRY_AFTER_MS, "no overflow");
        check(UploadPolicy.retryAfter("-12", 0) == 0, "negative delay");
        check(UploadPolicy.retryAfter("Thu, 01 Jan 1970 00:02:00 GMT", 0) == 120_000, "HTTP date");
        check(UploadPolicy.retryAfter("Thu, 01 Jan 1970 00:02:00 GMT", 130_000) == 0, "past date");
        check(UploadPolicy.retryAfter("bad", 0) == 0 && UploadPolicy.retryAfter(null, 0) == 0, "invalid retry header");
        check("https://example.test/api".equals(UploadPolicy.baseUrl(" https://example.test/api/// ")), "trailing slash normalized");
        for (String bad : new String[]{"", "foo", "file:///tmp", "https://user:secret@host", "https://host?key=secret", "https://host#secret"})
            check(UploadPolicy.baseUrl(bad).isEmpty(), "invalid/credentialed URL");
        // KungurAI: self-hosted URLs, cleartext policy and token hygiene.
        for (String local : new String[]{"http://localhost:8080", "http://127.0.0.1", "http://192.168.1.10:8080", "http://10.0.0.5",
                "http://172.16.0.1", "http://172.31.255.254", "http://169.254.1.1", "http://100.64.0.1", "http://nas.local",
                "http://kungur", "http://notes.lan:8080", "http://[::1]:8080", "http://[fd12:3456::1]", "https://notes.example.org"})
            check(UploadPolicy.cleartextAllowed(UploadPolicy.baseUrl(local), false), "allowed without opt-in " + local);
        for (String remote : new String[]{"http://notes.example.org", "http://8.8.8.8", "http://172.32.0.1", "http://172.15.0.1",
                "http://192.169.0.1", "http://100.128.0.1", "http://192.168.1.example.com", "http://1.2.3.4.5", "http://[2001:db8::1]"})
            check(!UploadPolicy.cleartextAllowed(UploadPolicy.baseUrl(remote), false), "refused without opt-in " + remote);
        check(UploadPolicy.cleartextAllowed("http://notes.example.org", true), "explicit opt-in allows http");
        check(!UploadPolicy.cleartextAllowed("ftp://notes.example.org", true), "ftp never");
        check(!UploadPolicy.cleartextAllowed("", true), "empty never");
        check("arc_pat_AbC-123_x".equals(UploadPolicy.cleanKey("  arc_pat_AbC-123_x \n")), "key trimmed");
        check("arc_pat_abc".equals(UploadPolicy.cleanKey("Bearer arc_pat_abc")), "Bearer prefix stripped");
        for (String bad : new String[]{"", null, "a b", "arc\r\nX-Evil: 1", "ключ", "a\"b", "x".repeat(513)})
            check(UploadPolicy.cleanKey(bad).isEmpty(), "unusable key");
        check(UploadPolicy.httpError(502).contains("Аудио на телефоне"), "502 message");
        String patLog = LogRedactor.redact("token arc_pat_AbCdEf123456_-x {\"pass\":\"secret42\"} leaked", "");
        check(!patLog.contains("arc_pat_AbCd") && !patLog.contains("secret42") && patLog.contains("leaked"), "arc_pat_ and pass redacted");
        for (String bad : new String[]{"../secret", "a/b", "a\\b", "a\nb", "..", ""})
            check(!UploadPolicy.safeName(bad), "safe path");
        check(UploadPolicy.safeName("20261031_120000_NOTE.wav"), "firmware names");
        check(UploadPolicy.format("ogg") && UploadPolicy.format("wav") && !UploadPolicy.format("mp3"), "wire formats");
        String secret = "a+b /?&sensitive";
        String log = "known=" + secret + " encoded=a%2Bb+%2F%3F%26sensitive\n"
                + "Authorization: Bearer old-secret\n{\"api_key\":\"legacy words\"}\n"
                + "https://user:pass@host/path?token=url-secret\npassword=hunter2\n"
                + "0123456789abcdef0123456789abcdef0123456789abcdef\n"
                + "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.signature";
        String safe = LogRedactor.redact(log, secret);
        for (String value : new String[]{secret, "a%2Bb", "old-secret", "legacy words", "url-secret", "hunter2", "0123456789abcdef", "eyJhbG"})
            check(!safe.contains(value), "redacted " + value);
        check(LogRedactor.redact("HTTP 422: запись сохранена", "").equals("HTTP 422: запись сохранена"), "diagnostics survive");
        check(LogRedactor.redact(null, null).isEmpty(), "null safe");
        System.out.println("Upload policy/redaction: " + checks + " checks passed");
    }
}
