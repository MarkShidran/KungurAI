package com.kungurai.sync;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/** Один запуск: Capsule → надёжная очередь телефона → сервер. */
public class SyncService extends Service {
    private static final long WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L;
    static final long AUTO_ERROR_COOLDOWN_MS = 8_000L;
    private static final long INITIAL_READY_MS = 18_000L;
    private static final long RETRY_READY_MS = 8_000L;
    private static final long SCAN_RETRY_READY_MS = 10_000L;
    private static final int MAX_TRANSIENT_ATTEMPTS = 3;
    private static final int MAX_SCAN_ATTEMPTS = 2;

    private static volatile boolean running;
    private static long lastAutomaticFailureStart;
    private static volatile long lastSuccessElapsed;
    static volatile String status = "";
    static volatile String phase = "idle";

    private final Object wakeLockSync = new Object();
    private PowerManager.WakeLock wakeLock;
    private volatile Thread worker;
    private volatile BleSession session;
    private volatile boolean cancelled;
    private final Handler main = new Handler(Looper.getMainLooper());

    static void start(Context c) { start(c, true); }
    static synchronized void start(Context c, boolean manual) {
        if (running) {
            if (!manual) Store.log(c, "Автоподключение пропущено — синхронизация уже идёт");
            return;
        }
        if (!manual && !DeviceLink.automatic(c)) {
            Store.log(c, "Автоподключение пропущено — автоприём выключен");
            return;
        }
        boolean permitted = DeviceLink.permitted(c);
        if (!permitted || !DeviceLink.enabled(c)) {
            phase = "unavailable";
            status = permitted ? "Включите Bluetooth на телефоне" : "Разрешите доступ к устройствам поблизости";
            if (!manual) Store.log(c, "Автоподключение пропущено. " + status);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long remaining = AUTO_ERROR_COOLDOWN_MS - (now - lastAutomaticFailureStart);
        if (!manual && lastAutomaticFailureStart != 0 && remaining > 0) {
            Store.log(c, "Автоподключение отложено — пауза между попытками ещё "
                    + ((remaining + 999) / 1000) + " с");
            return;
        }
        try {
            c.startForegroundService(new Intent(c, SyncService.class));
            if (!manual) lastAutomaticFailureStart = now;
        } catch (RuntimeException e) {
            if (!manual) lastAutomaticFailureStart = now;
            phase = "unavailable";
            status = "Откройте приложение для подключения к Capsule";
            Store.log(c, status + " (" + e.getClass().getSimpleName() + ")");
            Uploader.schedule(c);
        }
    }

    static boolean isRunning() { return running; }
    static long lastSuccessAt() { return lastSuccessElapsed; }
    static void cancel(Context c) { c.stopService(new Intent(c, SyncService.class)); }

    static synchronized void markSuccessForTest(long elapsedMs) {
        lastSuccessElapsed = elapsedMs;
        lastAutomaticFailureStart = 0;
    }

    static synchronized void resetAutoStateForTest() {
        lastAutomaticFailureStart = 0;
        lastSuccessElapsed = 0;
        running = false;
        phase = "idle";
        status = "";
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(Notify.ID_SYNC, Notify.progress(this, "Ищем Capsule…"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (RuntimeException e) {
            status = "Нужен доступ к Bluetooth. Откройте приложение.";
            phase = "unavailable";
            Store.log(this, status);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        running = true;
        cancelled = false;
        SyncTileService.requestUpdate(this);
        worker = new Thread(this::work, "kungur-sync");
        worker.start();
        return START_NOT_STICKY;
    }

    private void acquireWakeLock(Context c) {
        synchronized (wakeLockSync) {
            try {
                PowerManager pm = c.getSystemService(PowerManager.class);
                if (pm == null) return;
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KungurAI:SyncService");
                    wakeLock.setReferenceCounted(false);
                }
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
            } catch (RuntimeException ignored) { }
        }
    }

    private void releaseWakeLock() {
        synchronized (wakeLockSync) {
            if (wakeLock != null) {
                try { if (wakeLock.isHeld()) wakeLock.release(); } catch (RuntimeException ignored) { }
                wakeLock = null;
            }
        }
    }

    private void work() {
        Context c = getApplicationContext();
        String failure = null;
        int got = 0;
        acquireWakeLock(c);
        try {
            String addr = Store.address(c);
            if (addr == null) throw new Exception("Сначала подключите Capsule к приложению");
            phase = "waiting";
            progress("Ищем Capsule рядом. Записи передаются автоматически");
            Exception last = null;
            int maxAttempts = MAX_SCAN_ATTEMPTS;
            long readyTimeout = INITIAL_READY_MS;
            for (int attempt = 1; attempt <= maxAttempts && !cancelled; attempt++) {
                BleSession current = new BleSession(c, this::progress);
                session = current;
                try {
                    got = current.run(addr, readyTimeout);
                    last = null;
                    break;
                } catch (InterruptedException e) { throw e;
                } catch (Exception e) {
                    last = e;
                    boolean transientPreHello = current.wasTransientConnectFailure();
                    if (transientPreHello) maxAttempts = MAX_TRANSIENT_ATTEMPTS;
                    Store.log(c, "Подключение " + attempt + ": " + e.getMessage());
                    if (attempt < maxAttempts) {
                        phase = "waiting";
                        progress("Ждём автоматическое окно Capsule; повторяем подключение");
                        readyTimeout = transientPreHello ? RETRY_READY_MS : SCAN_RETRY_READY_MS;
                        Thread.sleep(transientPreHello ? (attempt == 1 ? 800L : 1500L) : 1200L);
                    }
                } finally { session = null; }
            }
            if (last != null) {
                failure = last.getMessage();
                Store.prefs(c).edit().putString("last_link_error", failure).apply();
            } else if (!cancelled) {
                synchronized (SyncService.class) {
                    lastAutomaticFailureStart = 0;
                    lastSuccessElapsed = SystemClock.elapsedRealtime();
                }
                Store.prefs(c).edit().putLong("last_link_ok", System.currentTimeMillis())
                        .putInt("last_link_confirmed", got)
                        .remove("last_link_error").apply();
                Store.log(c, "Передача завершена. На телефоне подтверждено записей: " + got);
            }
            // Сразу отправляем уже принятые записи, даже если BLE оборвался.
            // В фоне Android 15 может отказать в переходе на dataSync — не падаем и
            // полагаемся на expedited/persisted UploadJob + быструю попытку отправки.
            if (!cancelled && Store.hasPending(c)) {
                phase = "cloud";
                progress("Записи на телефоне. Отправляем на сервер…");
                try {
                    startForeground(Notify.ID_SYNC, Notify.progress(this, status),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } catch (RuntimeException e) {
                    Store.log(c, "Фоновый переход dataSync ограничен системой ("
                            + e.getClass().getSimpleName() + "); используем очередь отправки");
                    Uploader.schedule(c);
                }
                Uploader.uploadAll(c);
            }
            if (!cancelled) {
                boolean unavailable = failure != null && failure.contains("Capsule недоступен");
                phase = failure == null ? "done" : unavailable ? "unavailable" : "error";
                status = failure == null ? (got == 0 ? "Новых записей на Capsule нет" : "Принято на телефон: " + got)
                        : unavailable ? "Capsule сейчас спит или вне зоны связи. Повторим, когда появится"
                        : "Передача не завершена: " + Store.redact(c, failure);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            phase = "error";
            status = "Синхронизация прервана. Записи на телефоне сохранены";
            Store.log(c, status + ": " + e.getMessage());
        } finally {
            releaseWakeLock();
            Uploader.schedule(c);
            if (cancelled) { phase = "idle"; status = "Остановлено. Принятые записи сохранены"; }
            // Завершение сериализовано с onStartCommand на main: повторный запуск
            // не должен попасть между сбросом running и stopSelf старого сеанса.
            main.post(() -> {
                running = false;
                SyncTileService.requestUpdate(c);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private void progress(String text) {
        status = text;
        if (text.startsWith("Запись ")) phase = "receiving";
        Notify.update(this, text);
    }

    @Override public void onDestroy() {
        cancelled = true;
        BleSession active = session;
        if (active != null) active.cancel();
        Thread w = worker;
        if (w != null && w.isAlive()) w.interrupt();
        releaseWakeLock();
        super.onDestroy();
    }

    // Android 15 ограничивает длительность dataSync; очередь остаётся на диске.
    @Override public void onTimeout(int startId, int fgsType) {
        cancelled = true;
        releaseWakeLock();
        stopSelf();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
