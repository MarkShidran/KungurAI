package com.kungurai.sync;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.content.Intent;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.quicksettings.Tile;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.AssociationInfoBuilder;
import org.robolectric.shadows.ShadowLooper;

import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/** Тесты фоновой надёжности: KungurCompanionService, RecoveryReceiver, DeviceLink, SyncTileService. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = StoreUploadTest.DirectoryOs.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class BackgroundReliabilityTest {
    private Application app;
    private static final String MAC = "AA:BB:CC:DD:EE:FF";

    @Before public void setup() {
        app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().clear().commit();
        Store.clearLog(app);
        SyncService.resetAutoStateForTest();
        Uploader.jobStopped();
    }

    private void grantBluetoothAndEnable() {
        shadowOf(app).grantPermissions(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.POST_NOTIFICATIONS);
        BluetoothAdapter adapter = app.getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setEnabled(true);
    }

    @Test public void recoveryReceiverIgnoresBluetoothOffAndActsOnBluetoothOn() throws Exception {
        Store.prefs(app).edit().putString("address", MAC).commit();
        Files.write(Store.part(app, "rec000001.wav").toPath(), new byte[]{1, 2, 3, 4});
        JSONObject meta = new JSONObject().put("n", "rec000001.wav").put("id", "rec000001")
                .put("t", "note").put("f", "ogg").put("sz", 4).put("state", "queued");
        Store.commit(app, "rec000001.wav", meta);
        app.getSystemService(android.app.job.JobScheduler.class).cancelAll();

        RecoveryReceiver receiver = new RecoveryReceiver();
        Intent off = new Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
                .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF);
        receiver.onReceive(app, off);
        assertNull("STATE_OFF must not trigger recovery scheduling",
                app.getSystemService(android.app.job.JobScheduler.class).getPendingJob(Uploader.JOB_ID));

        Intent turningOff = new Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
                .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_TURNING_OFF);
        receiver.onReceive(app, turningOff);
        assertNull("STATE_TURNING_OFF must not trigger recovery scheduling",
                app.getSystemService(android.app.job.JobScheduler.class).getPendingJob(Uploader.JOB_ID));

        Intent on = new Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
                .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_ON);
        receiver.onReceive(app, on);
        assertNotNull("STATE_ON must trigger recovery scheduling",
                app.getSystemService(android.app.job.JobScheduler.class).getPendingJob(Uploader.JOB_ID));
    }

    @Test public void deviceLinkDetectsLostAssociationBatteryAndNotifications() {
        Store.prefs(app).edit().putString("address", MAC).commit();
        assertFalse(DeviceLink.associated(app));

        CompanionDeviceManager cdm = app.getSystemService(CompanionDeviceManager.class);
        AssociationInfo info = AssociationInfoBuilder.newBuilder()
                .setId(1)
                .setPackageName(app.getPackageName())
                .setDeviceMacAddress(MAC)
                .build();
        shadowOf(cdm).addAssociation(info);
        assertTrue(DeviceLink.associated(app));

        // Different address is not associated
        Store.prefs(app).edit().putString("address", "11:22:33:44:55:66").commit();
        assertFalse(DeviceLink.associated(app));

        PowerManager pm = app.getSystemService(PowerManager.class);
        assertFalse(DeviceLink.batteryUnrestricted(app));
        shadowOf(pm).setIgnoringBatteryOptimizations(app.getPackageName(), true);
        assertTrue(DeviceLink.batteryUnrestricted(app));

        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(false);
        assertFalse(DeviceLink.notificationsAllowed(app));
        shadowOf(nm).setNotificationsEnabled(true);
        assertTrue(DeviceLink.notificationsAllowed(app));
    }

    @Test public void automaticSkipsExplainSettingsAndCooldownWithoutStartingAnotherService() {
        ServiceController<KungurCompanionService> ctl = Robolectric.buildService(KungurCompanionService.class).create();
        Store.prefs(app).edit().putBoolean("auto_sync", false).commit();
        ctl.get().appeared();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(Store.exportLog(app).contains("автоприём выключен"));
        ctl.destroy();

        Store.prefs(app).edit().putBoolean("auto_sync", true).putString("address", MAC).commit();
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_SCAN);
        SyncService.start(app, false);
        assertTrue(Store.exportLog(app).contains("Разрешите доступ"));
        grantBluetoothAndEnable();
        BluetoothAdapter adapter = app.getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setEnabled(false);
        SyncService.start(app, false);
        assertTrue(Store.exportLog(app).contains("Включите Bluetooth"));
        assertNull(shadowOf(app).getNextStartedService());

        shadowOf(adapter).setEnabled(true);
        SyncService.start(app, false);
        assertNotNull(shadowOf(app).getNextStartedService());
        SyncService.start(app, false);
        assertNull(shadowOf(app).getNextStartedService());
        assertTrue(Store.exportLog(app).contains("пауза между попытками"));
        assertFalse(Store.exportLog(app).contains(MAC));
        SyncService.start(app, true);
        assertNotNull(shadowOf(app).getNextStartedService());
    }

    @Test public void runningSessionLogsWaitOnceAcrossRepeatedPolls() throws Exception {
        java.lang.reflect.Field running = SyncService.class.getDeclaredField("running");
        running.setAccessible(true);
        running.setBoolean(null, true);
        ServiceController<KungurCompanionService> ctl = Robolectric.buildService(KungurCompanionService.class).create();
        try {
            ctl.get().appeared();
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.SECONDS);
            assertEquals(1, Store.exportLog(app).lines().filter(s -> s.contains("уже идёт")).count());
            assertNull(shadowOf(app).getNextStartedService());
        } finally {
            ctl.destroy();
            SyncService.resetAutoStateForTest();
        }
    }

    @Test public void companionRetriesInside90sWindowAndNeverSticksOnPresentOrSuccess() {
        grantBluetoothAndEnable();
        Store.prefs(app).edit().putString("address", MAC).putBoolean("auto_sync", true).commit();

        assertEquals(10_000L, KungurCompanionService.nextDelayMs(0));
        assertEquals(25_000L, KungurCompanionService.nextDelayMs(1));
        assertEquals(60_000L, KungurCompanionService.nextDelayMs(2));
        assertEquals(60_000L, KungurCompanionService.nextDelayMs(5));

        ServiceController<KungurCompanionService> ctl = Robolectric.buildService(KungurCompanionService.class).create();
        KungurCompanionService svc = ctl.get();
        ShadowLooper mainLooper = shadowOf(Looper.getMainLooper());

        // First appearance starts SyncService immediately
        svc.appeared();
        mainLooper.idle();
        Intent firstStart = shadowOf(app).getNextStartedService();
        assertNotNull("First onDeviceAppeared must start SyncService", firstStart);
        assertEquals(SyncService.class.getName(), firstStart.getComponent().getClassName());

        // Fast retry inside 90s window after 10s
        mainLooper.idleFor(10, TimeUnit.SECONDS);
        Intent secondStart = shadowOf(app).getNextStartedService();
        assertNotNull("First retry after 10s must start SyncService", secondStart);

        // Second retry after 25s
        mainLooper.idleFor(25, TimeUnit.SECONDS);
        Intent thirdStart = shadowOf(app).getNextStartedService();
        assertNotNull("Second retry after 25s must start SyncService", thirdStart);

        // Simulate successful BYE completion -> retries stop for this appearance
        SyncService.markSuccessForTest(SystemClock.elapsedRealtime());
        mainLooper.idleFor(60, TimeUnit.SECONDS);
        assertNull("After successful BYE, stale retries must stop", shadowOf(app).getNextStartedService());

        // New recording 15 seconds later WITHOUT onDeviceDisappeared -> must NOT stick on present
        mainLooper.idleFor(15, TimeUnit.SECONDS);
        svc.appeared();
        mainLooper.idle();
        Intent freshStart = shadowOf(app).getNextStartedService();
        assertNotNull("Repeated onDeviceAppeared after BYE must start immediately", freshStart);

        ctl.destroy();
    }

    @Test public void syncTileReflectsStateAndTriggersSyncOrOpensActivity() throws Exception {
        ServiceController<SyncTileService> ctl = Robolectric.buildService(SyncTileService.class).create();
        SyncTileService tileSvc = ctl.get();
        Tile tile = tileSvc.getQsTile();
        assertNotNull(tile);

        // Unpaired -> inactive, prompts to connect Capsule; clicking opens MainActivity
        tileSvc.onStartListening();
        assertEquals("KungurAI Sync", tile.getLabel().toString());
        assertEquals(Tile.STATE_INACTIVE, tile.getState());
        assertEquals("Подключить Capsule", tile.getSubtitle().toString());
        tileSvc.onClick();
        Intent opened = shadowOf(app).getNextStartedActivity();
        assertNotNull("Clicking unpaired tile must open MainActivity", opened);
        assertEquals(MainActivity.class.getName(), opened.getComponent().getClassName());

        // Paired + BT ready + empty queue -> "Готово"
        grantBluetoothAndEnable();
        Store.prefs(app).edit().putString("address", MAC).commit();
        tileSvc.updateTile();
        assertEquals(Tile.STATE_INACTIVE, tile.getState());
        assertEquals("Готово", tile.getSubtitle().toString());

        // Queued recording -> shows queue count
        Files.write(Store.part(app, "rec000002.wav").toPath(), new byte[]{1, 2, 3, 4});
        Store.commit(app, "rec000002.wav", new JSONObject().put("n", "rec000002.wav")
                .put("id", "rec000002").put("t", "note").put("f", "ogg").put("sz", 4).put("state", "queued"));
        tileSvc.updateTile();
        assertEquals("В очереди: 1", tile.getSubtitle().toString());

        // Clicking ready tile starts SyncService
        tileSvc.onClick();
        Intent started = shadowOf(app).getNextStartedService();
        assertNotNull(started);
        assertEquals(SyncService.class.getName(), started.getComponent().getClassName());
    }
}
