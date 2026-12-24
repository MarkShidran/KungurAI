package com.kungurai.sync;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/** Один отправитель для foreground, UI и JobScheduler; только 2xx удаляет аудио. */
final class Uploader {
    static final int JOB_ID = 1;
    static final int JOB_ID_EXPEDITED = 2;
    private static final long GAP_MS = 1100;
    private static final ReentrantLock WORK = new ReentrantLock();
    private static final Object SCHEDULER = new Object(), IMMEDIATE = new Object();
    private static boolean jobActive, replaceFinishedJob;
    private static Thread immediateWorker;
    private static long kickVersion, lastRequest;
    private static volatile boolean running;
    static volatile String status = "";
    static volatile boolean forceExpeditedFailureForTest;

    private Uploader() {}

    /**
     * Persisted job (JOB_ID) сохраняет очередь после перезагрузки и держит backoff.
     * Expedited job (JOB_ID_EXPEDITED) даёт мгновенную доставку в Doze; при отказе системы
     * безопасно полагаемся на обычный persisted job.
     */
    static void schedule(Context context) {
        Context c = context.getApplicationContext();
        synchronized (SCHEDULER) {
            try {
                if (!Store.hasPending(c) || jobActive) return;
                JobScheduler js = c.getSystemService(JobScheduler.class);
                if (js == null) throw new IllegalStateException();
                boolean persistedOk = !replaceFinishedJob && js.getPendingJob(JOB_ID) != null;
                if (!persistedOk) {
                    JobInfo persisted = new JobInfo.Builder(JOB_ID, new ComponentName(c, UploadJob.class))
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .setBackoffCriteria(UploadPolicy.MIN_RETRY_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                            .setPersisted(true).build();
                    if (js.schedule(persisted) != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException();
                }
                replaceFinishedJob = false;
                if (hasImmediatePending(c) && js.getPendingJob(JOB_ID_EXPEDITED) == null) {
                    scheduleExpedited(c, js);
                }
            } catch (Exception e) {
                status = "Не удалось запланировать отправку — откройте приложение для повтора";
                Store.log(c, status);
            }
        }
    }

    private static void scheduleExpedited(Context c, JobScheduler js) {
        try {
            if (forceExpeditedFailureForTest) throw new IllegalArgumentException("test expedited failure");
            JobInfo expedited = new JobInfo.Builder(JOB_ID_EXPEDITED, new ComponentName(c, UploadJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setExpedited(true)
                    .build();
            if (js.schedule(expedited) != JobScheduler.RESULT_SUCCESS) {
                Store.log(c, "Ускоренная отправка не принята системой; используется обычная очередь");
            }
        } catch (RuntimeException e) {
            Store.log(c, "Ускоренная отправка недоступна (" + e.getClass().getSimpleName() + "); используется обычная очередь");
        }
    }

    static boolean hasImmediatePending(Context c) {
        return nextReady(Store.items(c), System.currentTimeMillis(), Set.of()) != null;
    }

    /** Быстрая попытка в процессе приложения + долговечное восстановление через job. */
    static void kick(Context context) {
        Context c = context.getApplicationContext();
        schedule(c);
        synchronized (IMMEDIATE) {
            kickVersion++;
            if (immediateWorker != null) return;
            immediateWorker = new Thread(() -> {
                try {
                    for (;;) {
                        long version;
                        synchronized (IMMEDIATE) { version = kickVersion; }
                        uploadAll(c);
                        synchronized (IMMEDIATE) {
                            if (version == kickVersion) {
                                immediateWorker = null;
                                return;
                            }
                        }
                    }
                } finally {
                    synchronized (IMMEDIATE) {
                        if (immediateWorker == Thread.currentThread()) immediateWorker = null;
                    }
                }
            }, "kungur-upload-now");
            immediateWorker.start();
        }
    }

    /** Ручной повтор только исправимых error; backoff queued при onResume сохраняется. */
    static void retryErrors(Context c) { retryErrors(c, null); }

    static void retryErrors(Context c, Set<String> names) {
        try { Store.retryErrors(c, names); }
        catch (Exception e) { Store.log(c, "Не удалось сохранить ручной повтор"); }
        kick(c);
    }

    static boolean isRunning() { return running; }

    static String status(Context c) {
        if (running) return status;
        int pending = 0, errors = 0;
        boolean delayed = false;
        for (JSONObject o : Store.items(c)) {
            if (UploadPolicy.pending(o.optString("state"))) {
                pending++;
                delayed |= o.optLong("nextAttempt") > System.currentTimeMillis();
            } else if ("error".equals(o.optString("state")) && !Store.archived(o)) errors++;
        }
        if (pending > 0) {
            if (!online(c)) return "Нет интернета — ждут отправки: " + pending;
            if (Store.serverUrl(c).trim().isEmpty()) return "Нет адреса сервера — укажите его в разделе «Сервер» или подключитесь к устройству";
            return (delayed ? "Ожидают автоматического повтора: " : "Ждут отправки: ") + pending
                    + (errors > 0 ? " · ошибок: " + errors : "");
        }
        return errors > 0 ? "Требуют внимания: " + errors + " · подробности в разделе «Записи»"
                : "Очередь отправки пуста";
    }

    /** Блокирующий вызов для рабочего потока. true = нет queued/uploading; error сохранены. */
    static boolean uploadAll(Context context) {
        Context c = context.getApplicationContext();
        schedule(c); // защищает и старые вызовы uploadAll без предварительного schedule
        boolean locked = false;
        try {
            WORK.lockInterruptibly();
            locked = true;
            running = true;
            status = "Проверка очереди отправки…";
            Store.recoverUploads(c);
            return drain(c, Uploader::post);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            Store.log(c, "Ошибка сохранения очереди — аудио сохранено, повтор позже");
            return false;
        } finally {
            if (locked) {
                running = false;
                try { status = status(c); } catch (Exception e) { status = "Не удалось прочитать очередь"; }
                WORK.unlock();
                // onStopJob уже запросил retry; не заменять его job и не сбрасывать backoff.
                if (!Thread.currentThread().isInterrupted()) schedule(c);
                try { Notify.summary(c); } catch (RuntimeException ignored) { }
                SyncTileService.requestUpdate(c);
            }
        }
    }

    // Keep the order of one meeting. A deferred file cannot hold unrelated recordings.
    // Retry-After and 429 are shared server limits, even when reported by a later item.
    static JSONObject nextReady(List<JSONObject> items, long now, Set<String> attempted) {
        JSONObject ready = null;
        Set<List<String>> meetings = new HashSet<>();
        for (JSONObject it : items) {
            if (!UploadPolicy.pending(it.optString("state"))) continue;
            long due = it.optLong("nextAttempt");
            if (it.optLong("serverPauseUntil") > now || (it.optInt("code") == 429 && due > now))
                return null;
            if ("meeting".equals(it.optString("t")) && !it.optString("mid").isEmpty()
                    && !meetings.add(List.of(it.optString("source"), it.optString("mid")))) continue;
            // Prefer new work and then the oldest due retry. Ties keep file order.
            if (due <= now && !attempted.contains(it.optString("n"))
                    && (ready == null || due < ready.optLong("nextAttempt"))) ready = it;
        }
        return ready;
    }

    interface Transport {
        Response post(Context c, String base, String key, JSONObject item) throws Exception;
    }

    static boolean drain(Context c, Transport transport) throws Exception {
        Set<String> attempted = new HashSet<>();
        int consecutiveFailures = 0;
        for (;;) {
            checkInterrupted();
            List<JSONObject> items = Store.items(c);
            if (items.stream().noneMatch(it -> UploadPolicy.pending(it.optString("state")))) {
                Store.prune(c);
                return true;
            }
            JSONObject next = nextReady(items, System.currentTimeMillis(), attempted);
            if (!online(c)) {
                deferQueue(c, "Нет интернета — отправка продолжится автоматически");
                return false;
            }
            String rawBase = Store.serverUrl(c), base = UploadPolicy.baseUrl(rawBase);
            if (base.isEmpty()) {
                deferQueue(c, rawBase.trim().isEmpty() ? "Нет адреса сервера — укажите его в разделе «Сервер» или подключитесь к устройству"
                        : "Некорректный адрес сервера — проверьте раздел «Сервер»");
                return false;
            }
            if (!UploadPolicy.cleartextAllowed(base, Store.allowHttp(c))) {
                deferQueue(c, "HTTP разрешён только для локальной сети — используйте HTTPS или разрешите HTTP в разделе «Сервер»");
                return false;
            }
            if (next == null) return false; // сохранённый backoff не обходится через kick/onResume
            String problem = Store.audioProblem(c, next);
            if (!problem.isEmpty()) {
                save(c, next, "error", 0, problem, 0);
                continue;
            }
            long wait = GAP_MS - (SystemClock.elapsedRealtime() - lastRequest);
            if (lastRequest != 0 && wait > 0) Thread.sleep(wait);
            checkInterrupted();
            next.put("attempts", Math.min(Integer.MAX_VALUE - 1, Math.max(0, next.optInt("attempts"))) + 1)
                    .put("lastAttempt", System.currentTimeMillis());
            save(c, next, "uploading", 0, "", 0);
            status = "Отправка записи на сервер…";
            lastRequest = SystemClock.elapsedRealtime();
            int code;
            long retryAfter = 0;
            try {
                attempted.add(next.getString("n"));
                Response response = transport.post(c, base, Store.apiKey(c), next);
                code = response.code;
                retryAfter = response.retryAfter;
            } catch (Exception e) {
                boolean interrupted = Thread.currentThread().isInterrupted() || e instanceof InterruptedException;
                String reason = interrupted ? "Отправка прервана — повтор позже"
                        : "Ошибка сети — повтор позже; возможна повторная обработка";
                save(c, next, "queued", -1, reason,
                        System.currentTimeMillis() + UploadPolicy.backoff(next.optInt("attempts")));
                Store.log(c, reason);
                if (interrupted) Thread.currentThread().interrupt();
                return false;
            }
            applyResponse(c, next, code, retryAfter);
            // A second consecutive failure suggests a wider outage. Avoid a burst of POSTs.
            if (UploadPolicy.retryable(code)) {
                if (code == 429 || retryAfter > 0 || ++consecutiveFailures >= 2) return false;
                continue;
            }
            consecutiveFailures = 0;
            if (code == 401 || code == 403) {
                for (JSONObject it : Store.items(c)) {
                    if ("queued".equals(it.optString("state")))
                        save(c, it, "error", 0, "Отправка приостановлена: проверьте доступ к серверу и повторите", 0);
                }
                return !Store.hasPending(c);
            }
        }
    }

    /** Общая точка фиксации ответа; используется также в тестах потери данных. */
    static void applyResponse(Context c, JSONObject it, int code, long retryAfter) throws Exception {
        String file = it.optString("n");
        it.remove("serverPauseUntil");
        if (UploadPolicy.accepted(code)) {
            it.put("sent", System.currentTimeMillis());
            // Сначала долговечная квитанция, только затем удаление; при сбое записи файл остаётся.
            save(c, it, "done", code, "", 0);
            File f = Store.audio(c, it.getString("n"), it.getString("f"));
            if (f.exists() && !f.delete()) Store.log(c, "Принято сервером; очистка аудио будет повторена");
            Store.log(c, "Запись принята сервером: HTTP " + code + " · " + file);
        } else {
            boolean retry = UploadPolicy.retryable(code);
            long now = System.currentTimeMillis();
            long pause = Math.min(UploadPolicy.MAX_RETRY_AFTER_MS, Math.max(0, retryAfter));
            long delay = Math.max(UploadPolicy.backoff(it.optInt("attempts")), pause);
            if (retry && pause > 0) it.put("serverPauseUntil", now + pause);
            save(c, it, retry ? "queued" : "error", code, UploadPolicy.httpError(code),
                    retry ? now + delay : 0);
            Store.log(c, UploadPolicy.httpError(code) + " (HTTP " + code + ") · " + file);
        }
    }

    private static void save(Context c, JSONObject it, String state, int code, String error, long next) throws Exception {
        it.put("state", state).put("code", code).put("error", error).put("nextAttempt", next)
                .put("updated", System.currentTimeMillis());
        Store.writeJson(Store.meta(c, it.getString("n")), it);
    }

    private static void deferQueue(Context c, String reason) throws Exception {
        status = reason;
        for (JSONObject it : Store.items(c)) {
            if ("queued".equals(it.optString("state")) && !reason.equals(it.optString("error"))) {
                // Не было HTTP-попытки: не меняем code/attempts/lastAttempt/nextAttempt.
                it.put("error", reason).put("updated", System.currentTimeMillis());
                Store.writeJson(Store.meta(c, it.getString("n")), it);
            }
        }
    }

    private static boolean online(Context c) {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (RuntimeException e) { return false; }
    }

    /** Блокирующая проверка: GET /health, затем GET /oauth/me с ключом. Тела ответов не читаются и не журналируются. */
    static String checkServer(Context context) {
        Context c = context.getApplicationContext();
        String raw = Store.serverUrl(c), base = UploadPolicy.baseUrl(raw);
        if (raw.trim().isEmpty()) return "Адрес сервера не задан";
        if (base.isEmpty()) return "Некорректный адрес сервера";
        if (!UploadPolicy.cleartextAllowed(base, Store.allowHttp(c)))
            return "HTTP разрешён только для локальной сети — используйте HTTPS или разрешите HTTP";
        try {
            int health = get(base + "/health", null);
            if (health != 200) return "Сервер ответил на /health: HTTP " + health + " — проверьте адрес";
            String key = Store.apiKey(c);
            if (key.isEmpty()) return "Сервер доступен. Ключ доступа не задан";
            int me = get(base + "/oauth/me", key);
            if (me == 200) return "Сервер доступен, ключ принят";
            if (me == 401 || me == 403) return "Сервер доступен, но ключ отклонён (HTTP " + me + ")";
            return "Сервер доступен; проверка ключа: HTTP " + me;
        } catch (Exception e) {
            return "Сервер недоступен: " + e.getClass().getSimpleName();
        }
    }

    private static int get(String url, String key) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(8_000);
            h.setReadTimeout(8_000);
            if (key != null) h.setRequestProperty("Authorization", "Bearer " + key);
            return h.getResponseCode();
        } finally { h.disconnect(); }
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private static Response post(Context c, String base, String key, JSONObject it) throws Exception {
        checkInterrupted();
        boolean meeting = "meeting".equals(it.optString("t"));
        String fmt = it.getString("f"), mid = it.optString("mid");
        File f = Store.audio(c, it.getString("n"), fmt);
        String u = base + "/ingest" + (meeting && !mid.isEmpty()
                ? "?title=" + URLEncoder.encode(mid, StandardCharsets.UTF_8.name()) : "");
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        // HttpURLConnection сам по interrupt не просыпается. Сторож разрывает сокет
        // в том числе при обычном worker.interrupt() из foreground-сервиса.
        Thread owner = Thread.currentThread();
        Thread cancellation = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    if (owner.isInterrupted()) { h.disconnect(); return; }
                    Thread.sleep(100);
                }
            } catch (InterruptedException ignored) { }
        }, "kungur-upload-cancel");
        cancellation.setDaemon(true);
        cancellation.start();
        try {
            h.setInstanceFollowRedirects(false); // не пересылаем Bearer при редиректе
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setConnectTimeout(15_000);
            h.setReadTimeout(210_000);
            h.setFixedLengthStreamingMode(f.length());
            h.setRequestProperty("Content-Type", "ogg".equals(fmt) ? "audio/ogg" : "audio/wav");
            h.setRequestProperty("X-Input-Type", meeting ? "meeting" : "note");
            h.setRequestProperty("X-Filename", it.getString("id") + "." + fmt);
            if (key != null && !key.trim().isEmpty()) h.setRequestProperty("Authorization", "Bearer " + key.trim());
            if (meeting && !mid.isEmpty()) {
                int si = it.optInt("si", 0), st = it.optInt("st", 0), sp = it.optInt("sp", 0);
                h.setRequestProperty("X-Meeting-Id", mid);
                h.setRequestProperty("X-Segment-Index", String.valueOf(si));
                if (sp > 0) h.setRequestProperty("X-Speakers", String.valueOf(sp));
                if (st > 0) {
                    h.setRequestProperty("X-Segment-Total", String.valueOf(st));
                    if (si == st - 1) h.setRequestProperty("X-Segment-Last", "true");
                }
            }
            try (InputStream in = new FileInputStream(f); OutputStream out = h.getOutputStream()) {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) { checkInterrupted(); out.write(buf, 0, n); }
            }
            checkInterrupted();
            int code = h.getResponseCode();
            // Тело ответа может содержать расшифровку/секреты: не читаем и не журналируем.
            return new Response(code, UploadPolicy.retryAfter(h.getHeaderField("Retry-After"), System.currentTimeMillis()));
        } finally {
            cancellation.interrupt();
            h.disconnect();
        }
    }

    static final class Response {
        final int code;
        final long retryAfter;
        Response(int code, long retryAfter) { this.code = code; this.retryAfter = retryAfter; }
    }

    static void jobStarted() { synchronized (SCHEDULER) { jobActive = true; replaceFinishedJob = false; } }
    static void jobStopped() { synchronized (SCHEDULER) { jobActive = false; replaceFinishedJob = false; } }

    static void finishJob(Context c, JobService service, JobParameters params, boolean retry) {
        synchronized (SCHEDULER) {
            // Новые commit во время завершения тоже должны получить следующую попытку.
            boolean again = retry;
            try { again |= Store.hasPending(c); }
            catch (RuntimeException e) { again = true; }
            jobActive = false;
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (params.getJobId() == JOB_ID_EXPEDITED) {
                if (!again && js != null) {
                    try { js.cancel(JOB_ID); } catch (RuntimeException ignored) { }
                }
                service.jobFinished(params, false);
                if (again) schedule(c);
            } else {
                replaceFinishedJob = true;
                if (!again && js != null) {
                    try { js.cancel(JOB_ID_EXPEDITED); } catch (RuntimeException ignored) { }
                }
                service.jobFinished(params, again);
            }
        }
    }
}
