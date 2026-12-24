package com.kungurai.sync;

import android.Manifest;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.MacAddress;
import android.os.PowerManager;

import java.util.List;

/** Привязка — разрешение Android наблюдать устройство, а не признак соединения. */
final class DeviceLink {
    private DeviceLink() {}

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean enabled(Context c) {
        if (!permitted(c)) return false;
        BluetoothManager m = c.getSystemService(BluetoothManager.class);
        BluetoothAdapter a = m == null ? null : m.getAdapter();
        return a != null && a.isEnabled();
    }

    /** Проверяет, что сохранённый адрес Capsule действительно есть в списке CDM-ассоциаций ОС. */
    static boolean associated(Context c) {
        String address = Store.address(c);
        if (address == null) return false;
        CompanionDeviceManager manager = c.getSystemService(CompanionDeviceManager.class);
        if (manager == null) return false;
        try {
            List<AssociationInfo> list = manager.getMyAssociations();
            if (list == null) return false;
            for (AssociationInfo info : list) {
                MacAddress mac = info.getDeviceMacAddress();
                if (mac != null && address.equalsIgnoreCase(mac.toString())) return true;
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean batteryUnrestricted(Context c) {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean notificationsAllowed(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            return nm != null && nm.areNotificationsEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean automatic(Context c) { return Store.prefs(c).getBoolean("auto_sync", true); }

    static void observe(Context c) {
        String address = Store.address(c);
        if (address == null || !permitted(c)) return;
        CompanionDeviceManager manager = c.getSystemService(CompanionDeviceManager.class);
        if (manager == null) return;
        try {
            if (automatic(c)) manager.startObservingDevicePresence(address);
            else manager.stopObservingDevicePresence(address);
            Store.prefs(c).edit().remove("presence_error").apply();
        } catch (Exception e) {
            String msg = "Автоподключение недоступно. Проверьте привязку в приложении.";
            if (!msg.equals(Store.prefs(c).getString("presence_error", "")))
                Store.log(c, msg + " (" + e.getClass().getSimpleName() + ")");
            Store.prefs(c).edit().putString("presence_error", msg).apply();
        }
    }
}
