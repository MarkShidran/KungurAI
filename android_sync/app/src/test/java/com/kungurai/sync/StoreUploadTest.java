package com.kungurai.sync;

import static org.junit.Assert.*;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Реальный файловый Store и переходы Uploader; без сети/сервера. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = StoreUploadTest.DirectoryOs.class)
public class StoreUploadTest {
    /** Robolectric ShadowLinux uses RandomAccessFile, which cannot open directories.
     * Translate only directory descriptors to real host FileChannels, including force(true).
     * Ordinary files, rename, file fsync and errors still use the real implementation. */
    @Implements(Os.class)
    public static class DirectoryOs {
        private static final Map<FileDescriptor, FileChannel> directories = new IdentityHashMap<>();
        static int directorySyncs;

        @Implementation protected static FileDescriptor open(String path, int flags, int mode) throws ErrnoException {
            if (!new File(path).isDirectory()) return Shadow.directlyOn(Os.class, "open",
                    ClassParameter.from(String.class, path), ClassParameter.from(int.class, flags),
                    ClassParameter.from(int.class, mode));
            try {
                FileDescriptor descriptor = new FileDescriptor();
                directories.put(descriptor, FileChannel.open(new File(path).toPath(), StandardOpenOption.READ));
                return descriptor;
            } catch (IOException e) { throw new ErrnoException("open", OsConstants.EIO, e); }
        }

        @Implementation protected static void fsync(FileDescriptor fd) throws ErrnoException {
            FileChannel channel = directories.get(fd);
            if (channel == null) {
                Shadow.directlyOn(Os.class, "fsync", ClassParameter.from(FileDescriptor.class, fd));
                return;
            }
            try { channel.force(true); directorySyncs++; }
            catch (IOException e) { throw new ErrnoException("fsync", OsConstants.EIO, e); }
        }

        @Implementation protected static void close(FileDescriptor fd) throws ErrnoException {
            FileChannel channel = directories.remove(fd);
            if (channel == null) {
                Shadow.directlyOn(Os.class, "close", ClassParameter.from(FileDescriptor.class, fd));
                return;
            }
            try { channel.close(); }
            catch (IOException e) { throw new ErrnoException("close", OsConstants.EIO, e); }
        }

        @Resetter public static void reset() throws IOException {
            for (FileChannel channel : directories.values()) channel.close();
            directories.clear();
            directorySyncs = 0;
        }
    }

    private Context c;
    private static final String NAME = "rec000001.wav";
    private static final byte[] AUDIO = {1, 2, 3, 4, 5};

    @Before public void setup() {
        c = RuntimeEnvironment.getApplication();
        c.getSystemService(JobScheduler.class).cancelAll();
        Store.prefs(c).edit().clear().commit();
        Uploader.forceExpeditedFailureForTest = false;
        Uploader.jobStopped();
    }

    private JSONObject item(String name) throws Exception {
        return new JSONObject().put("n", name).put("id", name.replace(".wav", ""))
                .put("t", "note").put("f", "ogg").put("sz", AUDIO.length)
                .put("state", "queued");
    }

    private JSONObject commit(String name) throws Exception {
        Files.write(Store.part(c, name).toPath(), AUDIO);
        Store.commit(c, name, item(name));
        return Store.readJson(Store.meta(c, name));
    }

    private void connect() {
        Store.prefs(c).edit().putString("url", "https://example.invalid").commit();
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        assertNotNull(cm.getActiveNetwork());
        NetworkCapabilities caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance();
        org.robolectric.Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        org.robolectric.Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        org.robolectric.Shadows.shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(), caps);
    }

    @Test public void unconfirmedNoteSurvivesWhileNextOneSucceeds() throws Exception {
        connect();
        String other = "rec000002.wav";
        commit(NAME);
        commit(other);
        List<String> posted = new ArrayList<>();
        assertFalse(Uploader.drain(c, (ctx, url, key, entry) -> {
            String name = entry.getString("n");
            posted.add(name);
            return new Uploader.Response(NAME.equals(name) ? 502 : 200, 0);
        }));
        assertEquals(List.of(NAME, other), posted);
        JSONObject retry = Store.readJson(Store.meta(c, NAME));
        assertEquals("queued", retry.getString("state"));
        assertEquals(502, retry.getInt("code"));
        assertEquals(1, retry.getInt("attempts"));
        assertTrue(retry.getLong("nextAttempt") > System.currentTimeMillis());
        assertFalse(Uploader.hasImmediatePending(c));
        assertArrayEquals(AUDIO, Files.readAllBytes(Store.audio(c, NAME, "ogg").toPath()));
        assertTrue(Store.receipt(Store.readJson(Store.meta(c, other))));
        assertFalse(Store.audio(c, other, "ogg").exists());
        assertTrue(Store.logTail(c, 10).contains("HTTP 502) · " + NAME));
        Store.writeJson(Store.meta(c, NAME), retry.put("nextAttempt", 0));
        assertTrue(Uploader.drain(c, (ctx, url, key, entry) -> new Uploader.Response(200, 0)));
        assertTrue(Store.receipt(Store.readJson(Store.meta(c, NAME))));
        assertFalse(Store.audio(c, NAME, "ogg").exists());
    }

    @Test public void sameMeetingWaitsButOtherCapsuleAndFreshNotesProceed() throws Exception {
        JSONObject one = item(NAME).put("t", "meeting").put("source", "A").put("mid", "m")
                .put("si", 0).put("nextAttempt", 100);
        JSONObject two = item("b.wav").put("t", "meeting").put("source", "A").put("mid", "m").put("si", 1);
        JSONObject other = item("c.wav").put("t", "meeting").put("source", "B").put("mid", "m");
        assertNull(Uploader.nextReady(List.of(one, two), 99, Set.of()));
        assertSame(other, Uploader.nextReady(List.of(one, two, other), 99, Set.of()));
        assertSame(one, Uploader.nextReady(List.of(one, two), 100, Set.of()));
        assertNull(Uploader.nextReady(List.of(one, two), 101, Set.of(NAME)));
        JSONObject fresh = item("d.wav");
        assertSame(fresh, Uploader.nextReady(List.of(one, two, fresh), 101, Set.of()));
    }

    @Test public void serverLimitOnLaterItemProtectsWholeAudioQueue() throws Exception {
        commit(NAME);
        JSONObject other = commit("z.wav");
        Uploader.applyResponse(c, other, 503, 90000);
        assertFalse(Uploader.hasImmediatePending(c));
        long until = other.getLong("serverPauseUntil");
        assertEquals(NAME, Uploader.nextReady(Store.items(c), until, Set.of()).getString("n"));
        Uploader.applyResponse(c, other, 429, 0);
        assertFalse(Uploader.hasImmediatePending(c));
        assertFalse(other.has("serverPauseUntil"));
        assertEquals(NAME, Uploader.nextReady(Store.items(c), other.getLong("nextAttempt"), Set.of()).getString("n"));
    }

    @Test public void widespreadOutageStopsAfterTwoUnconfirmedPosts() throws Exception {
        connect();
        commit(NAME);
        commit("rec000002.wav");
        commit("rec000003.wav");
        List<String> posted = new ArrayList<>();
        assertFalse(Uploader.drain(c, (ctx, url, key, entry) -> {
            posted.add(entry.getString("n"));
            return new Uploader.Response(502, 0);
        }));
        assertEquals(List.of(NAME, "rec000002.wav"), posted);
        assertEquals(3, Store.items(c).size());
        assertEquals("rec000003.wav", Uploader.nextReady(Store.items(c), Long.MAX_VALUE, Set.of()).getString("n"));
    }

    @Test public void archivingDoesNotLoseAudioOrIssueReceiptAndCanBeReversed() throws Exception {
        JSONObject old = commit(NAME);
        Uploader.applyResponse(c, old, 422, 0);
        Notify.summary(c);
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        assertEquals(1, nm.getActiveNotifications().length);
        assertEquals(1, Store.setArchived(c, Store.items(c), true));
        Notify.summary(c, true);
        assertEquals(0, nm.getActiveNotifications().length);
        assertEquals(0, Store.count(c, "error"));
        assertFalse(Store.hasPending(c));
        assertEquals("Очередь отправки пуста", Uploader.status(c));
        Store.retryErrors(c);
        Store.retryErrors(c, Set.of(NAME));
        Store.prune(c);
        JSONObject archived = Store.readJson(Store.meta(c, NAME));
        assertTrue(Store.archived(archived));
        assertEquals(422, archived.getInt("code"));
        assertFalse(Store.receipt(archived));
        assertTrue(Store.have(c, NAME));
        assertArrayEquals(AUDIO, Files.readAllBytes(Store.audio(c, NAME, "ogg").toPath()));
        assertEquals(1, Store.setArchived(c, Store.items(c), false));
        assertEquals(1, Store.count(c, "error"));
        assertFalse(Store.hasPending(c));
        Store.retryErrors(c);
        assertTrue(Store.hasPending(c));
    }

    @Test public void archiveIgnoresQueuedInFlightSuccessfulAndChangedErrors() throws Exception {
        JSONObject old = commit(NAME);
        Uploader.applyResponse(c, old, 422, 0);
        JSONObject waiting = commit("wait.wav");
        Uploader.applyResponse(c, waiting, 502, 0);
        JSONObject active = commit("active.wav").put("state", "uploading");
        Store.writeJson(Store.meta(c, "active.wav"), active);
        Uploader.applyResponse(c, commit("ok.wav"), 200, 0);
        List<JSONObject> before = Store.items(c);
        Uploader.applyResponse(c, old, 413, 0);
        assertEquals(0, Store.setArchived(c, before, true));
        assertEquals(1, Store.count(c, "error"));
        assertEquals(1, Store.setArchived(c, Store.items(c), true));
        assertEquals(1, Store.count(c, "queued"));
        assertEquals(1, Store.count(c, "uploading"));
        assertEquals(1, Store.count(c, "done"));
        assertTrue(Store.receipt(Store.readJson(Store.meta(c, "ok.wav"))));
        assertEquals(waiting.toString(), Store.readJson(Store.meta(c, "wait.wav")).toString());
        assertEquals(active.toString(), Store.readJson(Store.meta(c, "active.wav")).toString());
    }

    @Test public void obsoleteErrorsWithMissingAudioStayArchivedAcrossReads() throws Exception {
        Store.writeJson(Store.meta(c, NAME), item(NAME).put("state", "done").put("code", 422));
        assertEquals(1, Store.count(c, "error"));
        assertEquals(1, Store.setArchived(c, Store.items(c), true));
        Store.retryErrors(c);
        assertEquals(0, Store.count(c, "error"));
        assertTrue(Store.archived(Store.items(c).get(0)));
        assertFalse(Store.have(c, NAME));
        assertFalse(Store.hasPending(c));
    }

    @Test public void durableReceiptIsScopedToOriginalCapsule() throws Exception {
        Store.prefs(c).edit().putString("address", "AA:BB:CC:DD:EE:FF").commit();
        JSONObject o = commit(NAME);
        assertEquals("AA:BB:CC:DD:EE:FF", o.getString("source"));
        assertFalse(o.getBoolean("cloudAck"));
        Uploader.applyResponse(c, o, 202, 0);
        JSONObject receipt = Store.readJson(Store.meta(c, NAME));
        assertTrue(Store.receipt(receipt));
        assertEquals("AA:BB:CC:DD:EE:FF", receipt.getString("source"));
        Store.prefs(c).edit().putString("address", "00:11:22:33:44:55").commit();
        assertNotEquals(Store.address(c), receipt.getString("source"));
    }

    @Test public void commitMakesDurableAudioMetadataAndSchedulesRecovery() throws Exception {
        JSONObject o = commit(NAME);
        assertTrue(Store.have(c, NAME));
        assertArrayEquals(AUDIO, Files.readAllBytes(Store.audio(c, NAME, "ogg").toPath()));
        assertFalse(Store.part(c, NAME).exists());
        assertEquals("queued", o.getString("state"));
        assertEquals(Store.crc32(Store.audio(c, NAME, "ogg")), o.getLong("crc32"));
        assertEquals(0, o.getInt("attempts"));
        assertTrue("audio rename and metadata rename must sync their directories", DirectoryOs.directorySyncs >= 3);
        JobInfo job = c.getSystemService(JobScheduler.class).getPendingJob(Uploader.JOB_ID);
        assertNotNull(job);
        assertTrue(job.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job.getNetworkType());
        JobInfo expedited = c.getSystemService(JobScheduler.class).getPendingJob(Uploader.JOB_ID_EXPEDITED);
        assertNotNull(expedited);
        assertTrue(expedited.isExpedited());
        assertFalse(expedited.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_ANY, expedited.getNetworkType());
    }

    @Test public void repeatedSchedulingDoesNotReplaceOrResetExistingJob() throws Exception {
        commit(NAME);
        JobScheduler js = c.getSystemService(JobScheduler.class);
        JobInfo first = js.getPendingJob(Uploader.JOB_ID);
        JobInfo firstExp = js.getPendingJob(Uploader.JOB_ID_EXPEDITED);
        commit("rec000002.wav");
        Uploader.schedule(c);
        assertSame(first, js.getPendingJob(Uploader.JOB_ID));
        assertSame(firstExp, js.getPendingJob(Uploader.JOB_ID_EXPEDITED));
        assertEquals(2, js.getAllPendingJobs().size());
    }

    @Test public void expeditedFailureFallsBackToPersistedJob() throws Exception {
        Uploader.forceExpeditedFailureForTest = true;
        try {
            commit(NAME);
            JobScheduler js = c.getSystemService(JobScheduler.class);
            JobInfo persisted = js.getPendingJob(Uploader.JOB_ID);
            assertNotNull(persisted);
            assertTrue(persisted.isPersisted());
            assertNull(js.getPendingJob(Uploader.JOB_ID_EXPEDITED));
        } finally {
            Uploader.forceExpeditedFailureForTest = false;
        }
    }

    @Test public void backoffDelayedQueueSchedulesPersistedOnlyWithoutExpedited() throws Exception {
        JSONObject o = commit(NAME).put("attempts", 1);
        c.getSystemService(JobScheduler.class).cancelAll();
        Uploader.applyResponse(c, o, 503, 300_000);
        Uploader.schedule(c);
        JobScheduler js = c.getSystemService(JobScheduler.class);
        assertNotNull(js.getPendingJob(Uploader.JOB_ID));
        assertNull(js.getPendingJob(Uploader.JOB_ID_EXPEDITED));
    }

    @Test public void partialCommitCannotProduceAnAckReceipt() throws Exception {
        Files.write(Store.part(c, NAME).toPath(), new byte[]{1, 2});
        assertThrows(Exception.class, () -> Store.commit(c, NAME, item(NAME)));
        assertFalse(Store.have(c, NAME));
        assertFalse(Store.meta(c, NAME).exists());
        assertTrue(Store.part(c, NAME).exists());
    }

    @Test public void metadataAloneOrTemporaryMetadataCannotAcknowledgeAudio() throws Exception {
        Store.writeJson(Store.meta(c, NAME), item(NAME));
        assertFalse(Store.have(c, NAME));
        Store.meta(c, NAME).delete();
        Store.writeJson(new File(Store.meta(c, NAME).getPath() + ".tmp"), item(NAME));
        assertFalse(Store.have(c, NAME));
        assertTrue(Store.items(c).isEmpty());
    }

    @Test public void missingTruncatedAndSameLengthCorruptAudioCannotAcknowledge() throws Exception {
        commit(NAME);
        File f = Store.audio(c, NAME, "ogg");
        Files.write(f.toPath(), new byte[]{1});
        assertFalse(Store.have(c, NAME));
        Files.write(f.toPath(), new byte[]{5, 4, 3, 2, 1});
        assertFalse(Store.have(c, NAME));
        assertTrue(f.delete());
        assertFalse(Store.have(c, NAME));
    }

    @Test public void corruptMetadataRemainsVisibleAndNeverAcknowledges() throws Exception {
        Files.write(Store.meta(c, NAME).toPath(), "{broken".getBytes(StandardCharsets.UTF_8));
        assertFalse(Store.have(c, NAME));
        assertEquals("error", Store.items(c).get(0).getString("state"));
        assertEquals("error", Store.readJson(Store.meta(c, NAME)).getString("state"));
        assertTrue(new File(Store.meta(c, NAME).getPath() + ".corrupt").exists());
        assertFalse(Store.have(c, NAME));
    }

    @Test public void interruptedUploadingRecoversToDelayedQueue() throws Exception {
        JSONObject o = commit(NAME).put("state", "uploading").put("attempts", 2);
        Store.writeJson(Store.meta(c, NAME), o);
        long now = System.currentTimeMillis();
        Store.recoverUploads(c);
        JSONObject recovered = Store.readJson(Store.meta(c, NAME));
        assertEquals("queued", recovered.getString("state"));
        assertEquals(2, recovered.getInt("attempts"));
        assertTrue(recovered.getLong("nextAttempt") >= now + UploadPolicy.MIN_RETRY_MS);
        assertFalse(recovered.getString("error").isEmpty());
        assertTrue(Store.have(c, NAME));
    }

    @Test public void http422RetainsAudioAndPersistsActionableError() throws Exception {
        JSONObject o = commit(NAME).put("attempts", 1);
        Uploader.applyResponse(c, o, 422, 0);
        JSONObject result = Store.readJson(Store.meta(c, NAME));
        assertEquals("error", result.getString("state"));
        assertEquals(422, result.getInt("code"));
        assertFalse(result.getString("error").isEmpty());
        assertTrue(Store.audio(c, NAME, "ogg").isFile());
        assertTrue(Store.have(c, NAME));
        Store.prune(c);
        assertTrue(Store.audio(c, NAME, "ogg").isFile());
    }

    @Test public void successDeletesAudioOnlyAfterReceiptAndReceiptDoesNotExpire() throws Exception {
        JSONObject o = commit(NAME);
        Uploader.applyResponse(c, o, 202, 0);
        assertFalse(Store.audio(c, NAME, "ogg").exists());
        assertTrue(Store.have(c, NAME));
        JSONObject sent = Store.readJson(Store.meta(c, NAME));
        assertEquals("done", sent.getString("state"));
        sent.put("sent", 1); // старше старого лимита 30 дней
        Store.writeJson(Store.meta(c, NAME), sent);
        Store.prune(c);
        assertTrue(Store.meta(c, NAME).isFile());
        assertTrue(Store.have(c, NAME));
    }

    @Test public void failureSavingSuccessReceiptCannotDeleteAudio() throws Exception {
        JSONObject o = commit(NAME);
        assertTrue(new File(Store.meta(c, NAME).getPath() + ".tmp").mkdir());
        assertThrows(Exception.class, () -> Uploader.applyResponse(c, o, 200, 0));
        assertTrue(Store.audio(c, NAME, "ogg").isFile());
        assertEquals("queued", Store.readJson(Store.meta(c, NAME)).getString("state"));
    }

    @Test public void oldDone422WithoutAudioIsNotAReceipt() throws Exception {
        JSONObject o = item(NAME).put("state", "done").put("sent", 100).put("code", 422);
        Store.writeJson(Store.meta(c, NAME), o);
        assertFalse(Store.have(c, NAME));
        assertEquals("error", Store.items(c).get(0).getString("state"));
        Store.retryErrors(c);
        JSONObject retained = Store.readJson(Store.meta(c, NAME));
        assertEquals("error", retained.getString("state"));
        assertTrue(retained.getString("error").contains("исходную запись на Capsule"));
    }

    @Test public void retryableResponsePersistsBackoffAndNeverDeletes() throws Exception {
        JSONObject o = commit(NAME).put("attempts", 3);
        long now = System.currentTimeMillis();
        Uploader.applyResponse(c, o, 503, 300_000);
        JSONObject retry = Store.readJson(Store.meta(c, NAME));
        assertEquals("queued", retry.getString("state"));
        assertEquals(503, retry.getInt("code"));
        assertTrue(retry.getLong("nextAttempt") >= now + 300_000);
        assertTrue(Store.audio(c, NAME, "ogg").exists());
        Store.retryErrors(c);
        assertEquals(retry.getLong("nextAttempt"), Store.readJson(Store.meta(c, NAME)).getLong("nextAttempt"));
    }

    @Test public void retryOneRecordingLeavesOtherErrorsAndReceiptsAlone() throws Exception {
        Uploader.applyResponse(c, commit(NAME), 401, 0);
        Uploader.applyResponse(c, commit("other.wav"), 401, 0);
        Uploader.applyResponse(c, commit("done.wav"), 202, 0);
        Store.retryErrors(c, Set.of(NAME, "done.wav"));
        assertEquals("queued", Store.readJson(Store.meta(c, NAME)).getString("state"));
        assertEquals("error", Store.readJson(Store.meta(c, "other.wav")).getString("state"));
        assertTrue(Store.receipt(Store.readJson(Store.meta(c, "done.wav"))));
    }

    @Test public void manualRetryRequeues401ButCannotInventMissingAudio() throws Exception {
        JSONObject o = commit(NAME);
        Uploader.applyResponse(c, o, 401, 0);
        Store.retryErrors(c);
        assertEquals("queued", Store.readJson(Store.meta(c, NAME)).getString("state"));
        Uploader.applyResponse(c, Store.readJson(Store.meta(c, NAME)), 401, 0);
        Store.audio(c, NAME, "ogg").delete();
        Store.retryErrors(c);
        assertEquals("error", Store.readJson(Store.meta(c, NAME)).getString("state"));
    }

    @Test public void oldAndNewLogLinesAreRedactedBeforeExportOrDisplay() throws Exception {
        Store.prefs(c).edit().putString("key", "live-test-key").commit();
        File log = new File(c.getFilesDir(), "log.txt");
        Files.write(log.toPath(), "old Authorization: Bearer old-secret\nhttps://host/path?key=older-secret\n".getBytes(StandardCharsets.UTF_8));
        Store.log(c, "new live-test-key password=hunter2 {\"ssid\":\"Office\",\"pass\":\"wifiSecret99\"}");
        String exported = Store.exportLog(c);
        for (String secret : new String[]{"live-test-key", "old-secret", "older-secret", "hunter2", "wifiSecret99"}) {
            assertFalse(exported.contains(secret));
            assertFalse(Store.logTail(c, 40).contains(secret));
        }
        assertFalse(new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8).contains("live-test-key"));
        Store.clearLog(c);
        assertEquals("", Store.exportLog(c));
    }

    @Test public void missingConnectionDoesNotTurnQueueIntoSuccess() throws Exception {
        commit(NAME);
        assertFalse(Uploader.uploadAll(c));
        JSONObject queued = Store.readJson(Store.meta(c, NAME));
        assertEquals("queued", queued.getString("state"));
        assertEquals(0, queued.getInt("attempts"));
        assertFalse(queued.getString("error").isEmpty());
        assertFalse(Uploader.isRunning());
        assertTrue(Store.audio(c, NAME, "ogg").exists());
    }

    @Test public void namesCannotEscapePrivateQueue() {
        assertThrows(IllegalArgumentException.class, () -> Store.meta(c, "../secret"));
        assertThrows(IllegalArgumentException.class, () -> Store.audio(c, NAME, "../secret"));
        assertFalse(Store.have(c, "../secret"));
    }

    @Test public void serverSettingsAreEmptyByDefaultAndManualOverridesDevice() {
        assertEquals("", Store.serverUrl(c));
        assertEquals("", Store.apiKey(c));
        assertEquals("none", Store.serverSource(c));
        assertTrue(Store.saveDeviceCredentials(c, " https://device.example/ ", "arc_pat_device"));
        assertEquals("https://device.example/", Store.serverUrl(c));
        assertEquals("arc_pat_device", Store.apiKey(c));
        assertEquals("device", Store.serverSource(c));
        // Absent HELLO fields keep saved values; present ones replace only the device layer.
        assertTrue(Store.saveDeviceCredentials(c, null, null));
        assertEquals("arc_pat_device", Store.apiKey(c));
        assertNull(Store.saveManual(c, "http://192.168.1.10:8080/", "Bearer arc_pat_manual", false));
        assertEquals("http://192.168.1.10:8080", Store.serverUrl(c));
        assertEquals("arc_pat_manual", Store.apiKey(c));
        assertEquals("manual", Store.serverSource(c));
        assertTrue(Store.saveDeviceCredentials(c, "https://other.example", "arc_pat_new"));
        assertEquals("http://192.168.1.10:8080", Store.serverUrl(c));
        assertEquals("arc_pat_manual", Store.apiKey(c));
        // Blank key keeps the manual key; a manual URL never inherits the device key.
        assertNull(Store.saveManual(c, "https://mine.example", "", false));
        assertEquals("arc_pat_manual", Store.apiKey(c));
        Store.prefs(c).edit().remove("manual_key").commit();
        assertEquals("", Store.apiKey(c));
        assertTrue(Store.clearManual(c));
        assertEquals("https://other.example", Store.serverUrl(c));
        assertEquals("arc_pat_new", Store.apiKey(c));
    }

    @Test public void invalidManualSettingsAreRejectedWithoutSaving() {
        for (String bad : new String[]{"foo", "ftp://host", "https://user:pw@host", "https://host?token=x", "https://host#x"})
            assertNotNull(bad, Store.saveManual(c, bad, "", false));
        assertNotNull(Store.saveManual(c, "https://ok.example", "bad key\r\nX: y", false));
        assertEquals("", Store.manualUrl(c));
        assertEquals("", Store.manualKey(c));
    }

    @Test public void logsRedactDeviceAndManualKeys() throws Exception {
        Store.saveDeviceCredentials(c, "https://d.example", "devicekey-123456");
        Store.saveManual(c, "https://m.example", "manualkey-654321", false);
        Store.clearLog(c);
        Store.log(c, "x devicekey-123456 y manualkey-654321 z arc_pat_zzz999");
        String log = Store.exportLog(c);
        assertFalse(log.contains("devicekey-123456") || log.contains("manualkey-654321") || log.contains("arc_pat_zzz999"));
    }

    @Test public void cleartextToRemoteHostIsDeferredUntilAllowed() throws Exception {
        commit(NAME);
        connect();
        Store.saveManual(c, "http://notes.example.org", "arc_pat_k", false);
        assertFalse(UploadPolicy.cleartextAllowed(Store.serverUrl(c), Store.allowHttp(c)));
        assertFalse(Uploader.uploadAll(c));
        JSONObject o = Store.readJson(Store.meta(c, NAME));
        assertEquals("queued", o.getString("state"));
        assertEquals(0, o.optInt("attempts"));
        assertTrue(Store.audio(c, NAME, "ogg").isFile());
        assertTrue(o.getString("error"), o.getString("error").contains("HTTP разрешён только для локальной сети"));
    }
}
