package com.kungurai.sync;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Read-only view of the phone's receipts. A meeting can also have parts sent directly over Wi-Fi. */
final class RecordingHistory {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private RecordingHistory() {}

    static String date(long ms) {
        return DATE.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()));
    }

    static String event(long ms, long start) {
        ZoneId zone = ZoneId.systemDefault();
        var event = Instant.ofEpochMilli(ms).atZone(zone);
        if (start > 0 && event.toLocalDate().equals(Instant.ofEpochMilli(start).atZone(zone).toLocalDate()))
            return TIME.format(event);
        return DATE.format(event);
    }

    static String duration(long seconds) {
        return seconds >= 3600
                ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    static final class Entry {
        final List<JSONObject> parts = new ArrayList<>();
        final boolean meeting;
        final String key;
        long start, got, sent, seconds;
        int total, accepted;
        boolean failed, hasArchived, pending, uploading, complete, unknownDuration;

        Entry(String key, boolean meeting) {
            this.key = key;
            this.meeting = meeting;
        }

        void summarize() {
            parts.sort(Comparator.comparingInt(p -> partNumber(p, "si")));
            boolean consistent = key.startsWith("meeting:");
            for (int i = 0; i < parts.size(); i++) {
                JSONObject p = parts.get(i);
                long ts = p.optLong("ts");
                // Capsule sends UTC seconds, phone receipts are milliseconds.
                if (ts >= 1704067200L && ts <= 4102444799L && (start == 0 || ts * 1000 < start))
                    start = ts * 1000;
                got = Math.max(got, p.optLong("got"));
                long length = p.optLong("d");
                if (length > 0 && length <= 0xffffffffL) seconds += length;
                else unknownDuration = true;
                int count = partNumber(p, "st");
                if (partNumber(p, "si") != i || count != parts.size()) consistent = false;
                total = Math.max(total, count);
                if (Store.receipt(p)) {
                    accepted++;
                    sent = Math.max(sent, p.optLong("sent"));
                } else if (UploadPolicy.pending(p.optString("state"))) {
                    pending = true;
                    uploading |= "uploading".equals(p.optString("state"));
                } else if (Store.archived(p)) hasArchived = true;
                else failed = true;
            }
            complete = !meeting || consistent;
        }

        // An archived part cannot hide a new failure or an outstanding transfer.
        boolean archivedOnly() { return hasArchived && !pending && !failed; }

        String status() {
            if (failed) return "Нужна проверка";
            if (pending) return uploading ? "Отправляется на сервер" : "Ждёт отправки";
            if (hasArchived) return "В архиве · нет подтверждения";
            if (!complete) return "Сервер принял частей: " + accepted;
            return "Принято сервером";
        }

        String title() {
            String type = meeting ? "Встреча" : "note".equals(parts.get(0).optString("t")) ? "Заметка" : "Запись";
            if (unknownDuration || !complete) return type;
            return type + "  ·  " + duration(seconds);
        }
    }

    // optInt truncates fractional values and can wrap large indices to zero.
    private static int partNumber(JSONObject part, String field) {
        Object value = part.opt(field);
        if (!(value instanceof Number)) return -1;
        double n = ((Number) value).doubleValue();
        return n >= 0 && n == (int) n ? (int) n : -1;
    }

    private static String source(JSONObject item) {
        Object value = item.opt("source");
        return value instanceof String ? (String) value : "";
    }

    private static String meetingKey(String source, Object mid) {
        if (source.trim().isEmpty() || !(mid instanceof String) || !BleProtocol.validMeetingId((String) mid))
            return null;
        return "meeting:" + source + "/" + mid;
    }

    static List<Entry> group(List<JSONObject> files) {
        Map<String, Entry> groups = new LinkedHashMap<>();
        for (JSONObject p : files) {
            boolean meeting = "meeting".equals(p.optString("t"));
            String key = meeting ? meetingKey(source(p), p.opt("mid")) : null;
            if (key == null) {
                // A filename alone cannot establish that two records belong together.
                key = "file:" + source(p) + "/" + p.optString("n");
                if (groups.containsKey(key)) key += "#" + groups.size();
            }
            groups.computeIfAbsent(key, k -> new Entry(k, meeting)).parts.add(p);
        }
        List<Entry> history = new ArrayList<>(groups.values());
        for (Entry entry : history) entry.summarize();
        history.sort(Comparator.comparingLong((Entry e) -> e.got > 0 ? e.got : e.start)
                .thenComparingLong(e -> e.start).reversed());
        return history;
    }
}
