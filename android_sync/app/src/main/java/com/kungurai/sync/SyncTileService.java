package com.kungurai.sync;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Плитка в шторке быстрых настроек для ручной проверки связи и очереди. */
public class SyncTileService extends TileService {

    static void requestUpdate(Context c) {
        try {
            requestListeningState(c.getApplicationContext(), new ComponentName(c, SyncTileService.class));
        } catch (RuntimeException ignored) { }
    }

    @Override public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Override public void onClick() {
        super.onClick();
        if (Store.address(this) == null || !DeviceLink.permitted(this) || !DeviceLink.enabled(this)) {
            Intent open = new Intent(this, MainActivity.class)
                    .putExtra("connection", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    PendingIntent pi = PendingIntent.getActivity(this, 10, open,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    startActivityAndCollapse(pi);
                } else {
                    startActivityAndCollapse(open);
                }
            } catch (RuntimeException e) {
                startActivity(open);
            }
            return;
        }
        DeviceLink.observe(this);
        SyncService.start(this, true);
        Uploader.kick(this);
        updateTile();
    }

    void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("KungurAI Sync");
        boolean active = SyncService.isRunning() || Uploader.isRunning();
        boolean paired = Store.address(this) != null;
        boolean ready = paired && DeviceLink.permitted(this) && DeviceLink.enabled(this);
        int queued = Store.count(this, "queued") + Store.count(this, "uploading");
        int errors = Store.count(this, "error");
        if (active) {
            tile.setState(Tile.STATE_ACTIVE);
            tile.setSubtitle("cloud".equals(SyncService.phase) || Uploader.isRunning()
                    ? "Отправка на сервер…" : "Синхронизация…");
        } else if (!ready) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle(!paired ? "Подключить Capsule"
                    : !DeviceLink.permitted(this) ? "Нужен доступ BT" : "Включите Bluetooth");
        } else if (queued > 0) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("В очереди: " + queued);
        } else if (errors > 0) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("Ошибок: " + errors);
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("Готово");
        }
        tile.updateTile();
    }
}
