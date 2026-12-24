package com.kungurai.sync;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

final class Notify {
    static final int ID_SYNC = 1, ID_SUMMARY = 2;
    private static final String CH_SYNC = "sync", CH_DONE = "done";

    private Notify() {}

    private static NotificationManager nm(Context c) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel(CH_SYNC, "Синхронизация",
                NotificationManager.IMPORTANCE_LOW));
        m.createNotificationChannel(new NotificationChannel(CH_DONE, "Отправка на сервер",
                NotificationManager.IMPORTANCE_DEFAULT));
        return m;
    }

    private static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
    }

    static Notification progress(Context c, String text) {
        nm(c);
        return new Notification.Builder(c, CH_SYNC)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("KungurAI Capsule")
                .setContentText(text)
                .setContentIntent(open(c))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    static void update(Context c, String text) {
        try { nm(c).notify(ID_SYNC, progress(c, text)); }
        catch (SecurityException ignored) { /* Отказ от уведомлений не останавливает передачу. */ }
    }

    /** Итог отправки на сервер (без спама: только если что-то ушло или застряло). */
    static void summary(Context c) { summary(c, false); }

    static synchronized void summary(Context c, boolean archiveChanged) {
        int queued = 0, err = 0, done = 0;
        for (org.json.JSONObject item : Store.items(c)) {
            if (Store.archived(item)) continue;
            if (Store.receipt(item)) done++;
            else if (UploadPolicy.pending(item.optString("state"))) queued++;
            else err++;
        }
        String signature = queued + ":" + err + ":" + done + ":0";
        if (queued + err == 0 && (archiveChanged || done == 0)) {
            // Moving an error to the archive must not announce a successful upload.
            nm(c).cancel(ID_SUMMARY);
            Store.prefs(c).edit().putString("notified_queue", signature).apply();
            return;
        }
        if (signature.equals(Store.prefs(c).getString("notified_queue", ""))) return;
        String text = queued == 0 && err == 0 ? "Сервер принял записи: " + done
                : "На телефоне ждут отправки: " + queued + (err > 0 ? ". Требуют проверки: " + err : "");
        try { nm(c).notify(ID_SUMMARY, new Notification.Builder(c, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("KungurAI Capsule")
                .setContentText(text)
                .setContentIntent(open(c))
                .setOnlyAlertOnce(archiveChanged)
                .setAutoCancel(true)
                .build());
            Store.prefs(c).edit().putString("notified_queue", signature).apply();
        } catch (SecurityException ignored) { }
    }
}
