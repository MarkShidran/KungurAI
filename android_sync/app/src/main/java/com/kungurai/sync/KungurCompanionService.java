package com.kungurai.sync;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceService;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/** Observe presence, and retry rapidly within Capsule's 90s BLE window. */
public class KungurCompanionService extends CompanionDeviceService {
    static final long[] RETRY_DELAYS_MS = {10_000L, 25_000L, 60_000L};
    private static final long RUNNING_RECHECK_MS = 5_000L;
    private static final long DUPLICATE_APPEAR_MS = 500L;
    private static final long BRIEF_WAKELOCK_MS = 5_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean present;
    private boolean waitingForSync;
    private int attempts;
    private long appearedAt;
    private PowerManager.WakeLock retryWakeLock;

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            if (!present) {
                releaseWakeLock();
                return;
            }
            if (!DeviceLink.automatic(KungurCompanionService.this)) {
                Store.log(KungurCompanionService.this, "Автоподключение пропущено — автоприём выключен");
                releaseWakeLock();
                return;
            }
            if (appearedAt > 0 && SyncService.lastSuccessAt() >= appearedAt) {
                Store.log(KungurCompanionService.this, "Повтор не нужен — сеанс с Capsule уже завершён успешно");
                releaseWakeLock();
                return;
            }
            if (SyncService.isRunning()) {
                if (!waitingForSync) {
                    Store.log(KungurCompanionService.this, "Автоподключение отложено — синхронизация уже идёт");
                    waitingForSync = true;
                }
                releaseWakeLock(); // SyncService держит собственный PARTIAL_WAKE_LOCK
                main.postDelayed(this, RUNNING_RECHECK_MS);
                return;
            }
            waitingForSync = false;
            acquireWakeLock(BRIEF_WAKELOCK_MS);
            try {
                SyncService.start(KungurCompanionService.this, false);
            } finally {
                long delay = nextDelayMs(attempts);
                attempts++;
                boolean keepAwakeForFastRetry = delay <= 30_000L
                        && DeviceLink.permitted(KungurCompanionService.this)
                        && DeviceLink.enabled(KungurCompanionService.this);
                if (keepAwakeForFastRetry) {
                    acquireWakeLock(delay + BRIEF_WAKELOCK_MS);
                } else {
                    releaseWakeLock();
                }
                main.postDelayed(this, delay);
            }
        }
    };

    static long nextDelayMs(int attemptIndex) {
        int idx = Math.max(0, Math.min(attemptIndex, RETRY_DELAYS_MS.length - 1));
        return RETRY_DELAYS_MS[idx];
    }

    @Override public void onDeviceAppeared(AssociationInfo info) { appeared(); }
    @Override public void onDeviceAppeared(String address) { appeared(); }

    void appeared() {
        long now = SystemClock.elapsedRealtime();
        if (present && appearedAt > 0 && now - appearedAt < DUPLICATE_APPEAR_MS) return;
        present = true;
        waitingForSync = false;
        attempts = 0;
        appearedAt = now;
        Store.log(this, "Capsule появился рядом");
        main.removeCallbacks(retry);
        main.post(retry);
    }

    @Override public void onDeviceDisappeared(AssociationInfo info) { disappeared(); }
    @Override public void onDeviceDisappeared(String address) { disappeared(); }

    void disappeared() {
        present = false;
        main.removeCallbacks(retry);
        releaseWakeLock();
    }

    private void acquireWakeLock(long timeoutMs) {
        try {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm == null) return;
            if (retryWakeLock == null) {
                retryWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KungurAI:CompanionRetry");
                retryWakeLock.setReferenceCounted(false);
            }
            retryWakeLock.acquire(timeoutMs);
        } catch (RuntimeException ignored) { }
    }

    private void releaseWakeLock() {
        PowerManager.WakeLock wl = retryWakeLock;
        if (wl != null) {
            try { if (wl.isHeld()) wl.release(); } catch (RuntimeException ignored) { }
        }
    }

    @Override public void onDestroy() {
        disappeared();
        super.onDestroy();
    }
}
