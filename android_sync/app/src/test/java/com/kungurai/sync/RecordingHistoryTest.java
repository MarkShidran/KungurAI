package com.kungurai.sync;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class RecordingHistoryTest {
    private static final long TS = 1_800_000_000L;
    private static final long GOT = TS * 1000 + 500;
    private static final long SENT = GOT + 1000;

    private static JSONObject part(String source, int index, int total) throws Exception {
        return new JSONObject().put("source", source).put("n", "part" + index)
                .put("t", "meeting").put("mid", "meet").put("si", index).put("st", total)
                .put("d", 31).put("ts", TS).put("got", GOT).put("sent", SENT)
                .put("state", "done").put("code", 201);
    }

    private static RecordingHistory.Entry one(JSONObject... files) {
        List<RecordingHistory.Entry> history = RecordingHistory.group(List.of(files));
        assertEquals(1, history.size());
        return history.get(0);
    }

    private static void partial(JSONObject... parts) {
        RecordingHistory.Entry entry = one(parts);
        assertFalse(entry.complete);
        assertEquals("Встреча", entry.title());
        assertEquals("Сервер принял частей: " + parts.length, entry.status());
    }

    @Test public void archivedPartNeverHidesNewFailureOrAnActiveTransfer() throws Exception {
        JSONObject archived = part("A", 0, 2).put("state", "error").put("archivedError", true);
        JSONObject next = part("A", 1, 2);
        RecordingHistory.Entry entry = one(archived, next);
        assertTrue(entry.archivedOnly());
        assertFalse(entry.failed);
        assertFalse(entry.status().contains("Принято сервером"));
        entry = one(archived, next.put("state", "queued"));
        assertTrue(entry.pending);
        assertFalse(entry.archivedOnly());
        entry = one(archived, next.put("state", "error"));
        assertTrue(entry.failed);
        assertFalse(entry.archivedOnly());
    }

    @Test public void requiresEveryIndexExactlyOnceAndMatchingTotals() throws Exception {
        partial(part("A", 0, 2));
        partial(part("A", 1, 2), part("A", 2, 2));
        partial(part("A", 0, 2), part("A", 0, 2).put("n", "duplicate"));
        partial(part("A", 0, 1), part("A", 1, 2));
        partial(part("A", 0, 0));
        partial(part("A", 0, 2), part("A", 1, 0));
        partial(part("A", 0, -1), part("A", 1, 2));
        partial(part("A", 0, 2), part("A", 1, 2).put("st", (Object) null));
    }

    @Test public void malformedIndicesAndTotalsCannotProveCompleteness() throws Exception {
        partial(part("A", 0, 1).put("si", 0.5));
        partial(part("A", 0, 1).put("st", 4294967297L));
    }

    @Test public void separatesDevicesAndFilesWithIdenticalNames() throws Exception {
        for (String type : List.of("note", "meeting")) {
            JSONObject a = part("A", 0, 1).put("t", type).put("mid", "");
            JSONObject b = part("B", 0, 1).put("t", type).put("mid", "");
            List<RecordingHistory.Entry> history = RecordingHistory.group(List.of(a, b));
            assertEquals(2, history.size());
            assertNotEquals(history.get(0).key, history.get(1).key);
            a.remove("source");
            b.remove("source");
            history = RecordingHistory.group(List.of(a, b));
            assertEquals(2, history.size());
            assertNotEquals(history.get(0).key, history.get(1).key);
        }
    }

    @Test public void missingIdentityDoesNotJoinUnrelatedReceipts() throws Exception {
        for (Object missing : List.of("", "  ", JSONObject.NULL)) {
            JSONObject a = part("A", 0, 2).put("source", missing);
            JSONObject b = part("A", 1, 2).put("source", missing);
            assertEquals(2, RecordingHistory.group(List.of(a, b)).size());
        }
        partial(part("A", 0, 1).put("mid", "../bad"));
    }

    @Test public void ordersPartsAndHistoryUsingPhoneMillisAndCapsuleSeconds() throws Exception {
        JSONObject last = part("A", 1, 2).put("got", GOT + 3000).put("ts", TS + 30);
        JSONObject first = part("A", 0, 2).put("sent", SENT + 4000);
        JSONObject other = part("B", 0, 1).put("ts", TS + 1);
        JSONObject note = part("A", 0, 1).put("t", "note").put("got", 0).put("ts", TS + 2);
        JSONObject older = part("C", 0, 1).put("ts", TS - 60);
        List<RecordingHistory.Entry> history = RecordingHistory.group(
                List.of(older, last, other, first, note));
        assertEquals(4, history.size());
        RecordingHistory.Entry meeting = history.get(0);
        assertEquals(List.of(first, last), meeting.parts);
        assertEquals(TS * 1000, meeting.start);
        assertEquals(GOT + 3000, meeting.got);
        assertEquals(SENT + 4000, meeting.sent);
        assertEquals("Встреча  ·  01:02", meeting.title());
        assertEquals("Принято сервером", meeting.status());
        assertEquals("Заметка  ·  00:31", history.get(1).title());
        assertSame(other, history.get(2).parts.get(0));
        assertSame(older, history.get(3).parts.get(0));
    }

    @Test public void countsOnlyReceiptsAndPrioritizesErrorsOverUpload() throws Exception {
        JSONObject a = part("A", 0, 2).put("code", 422);
        JSONObject b = part("A", 1, 2).put("state", "uploading");
        RecordingHistory.Entry entry = one(a, b);
        assertEquals(0, entry.accepted);
        assertEquals(0, entry.sent);
        assertEquals("Нужна проверка", entry.status());
        assertTrue(one(a.put("code", 200).put("sent", 0), b).failed);
        assertEquals("Отправляется на сервер", one(a.put("sent", SENT), b).status());
        assertEquals("Ждёт отправки", one(a, b.put("state", "queued")).status());
    }

    @Test public void handlesUnknownTimesAndLocalDayBoundary() throws Exception {
        RecordingHistory.Entry entry = one(part("A", 0, 1).put("ts", TS * 1000).put("d", 0));
        assertEquals(0, entry.start);
        assertEquals("Встреча", entry.title());
        assertEquals("1:01:01", RecordingHistory.duration(3661));
        long midnight = LocalDate.of(2026, 12, 20).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        assertEquals("00:00:01", RecordingHistory.event(midnight + 1234, midnight));
        assertEquals("20.12.2026 · 00:00:00", RecordingHistory.event(midnight, midnight - 1));
        assertEquals(RecordingHistory.date(midnight), RecordingHistory.event(midnight, 0));
    }
}
