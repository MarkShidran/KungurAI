package com.kungurai.sync;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * One blocking BLE attempt, on a worker thread. The parent owns retries and upload execution.
 * Create a fresh instance for each run(address); cancel() may be called from onDestroy().
 */
@SuppressLint("MissingPermission")
final class BleSession {
    interface Progress { void on(String text); }

    private static final long READY_MS = 20_000;
    private static final long POST_SCAN_SETTLE_MS = 150;
    private static final long CONNECT_MS = 15_000;
    private static final String WAKE = "KungurAI Capsule недоступен: устройство может спать или радио выключено. "
            + "Разбудите его (двойной клик WAKE) и держите рядом — автосвязь появится сама";

    private final Context ctx;
    private final Progress progress;
    private final Object state = new Object();
    private final BleSessionIo io = new BleSessionIo();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic ctrl, data;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private Thread worker;
    private boolean started, closed, connected;
    private volatile boolean foundInScan, reachedHello;

    BleSession(Context ctx, Progress progress) {
        this.ctx = ctx;
        this.progress = progress;
    }

    /** Idempotent; wakes scans, GATT/response waits and pairing. run() throws InterruptedException. */
    void cancel() {
        io.cancel();
        synchronized (state) {
            if (worker != null) worker.interrupt();
        }
        close();
    }

    private boolean current(BluetoothGatt g) { return !closed && g != null && g == gatt; }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            synchronized (state) {
                if (!current(g)) return;
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true;
                    io.complete(BleSessionIo.Kind.CONNECT, null, status);
                } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected = false;
                    io.fail(new IOException(WAKE + " (BLE " + status + ")"));
                }
            }
        }

        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            complete(g, BleSessionIo.Kind.MTU, null, status);
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            complete(g, BleSessionIo.Kind.SERVICES, null, status);
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            complete(g, BleSessionIo.Kind.DESCRIPTOR, d, status);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            complete(g, BleSessionIo.Kind.WRITE, c, status);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            synchronized (state) {
                if (!current(g) || !connected) return;
                if (c == data) io.data(value);
                else if (c == ctrl) io.control(value);
            }
        }
    };

    private void complete(BluetoothGatt g, BleSessionIo.Kind kind, Object target, int status) {
        synchronized (state) {
            if (current(g)) io.complete(kind, target, status);
        }
    }

    /** True if Capsule advertised and was found, but GATT setup failed before HELLO (e.g. Samsung GATT 133). */
    boolean wasTransientConnectFailure() { return foundInScan && !reachedHello; }

    /** Number of durably held records acknowledged in this attempt. Failure is never success. */
    int run(String address) throws Exception { return run(address, READY_MS); }

    int run(String address, long readyTimeoutMs) throws Exception {
        synchronized (state) {
            io.check();
            if (started) throw new IOException("BLE: для повтора нужен новый сеанс");
            started = true;
            worker = Thread.currentThread();
        }
        try {
            BluetoothManager manager = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) throw new IOException("Bluetooth недоступен на телефоне");
            if (!adapter.isEnabled()) throw new IOException("Bluetooth выключен на телефоне — включите его");
            if (address == null || !BluetoothAdapter.checkBluetoothAddress(address))
                throw new IOException("Не задан корректный адрес KungurAI Capsule");
            BluetoothDevice device = adapter.getRemoteDevice(address);
            awaitReady(adapter, address, readyTimeoutMs);
            foundInScan = true;
            // Короткая пауза после stopScan снижает вероятность Samsung GATT 133.
            Thread.sleep(POST_SCAN_SETTLE_MS);
            io.check();
            progress.on("KungurAI Capsule найден. Подключение…");
            BleSessionIo.Pending connection = io.begin(BleSessionIo.Kind.CONNECT, null);
            synchronized (state) {
                io.check();
                // Default PHY works with both 1M and 2M radios. Do not force 2M for connection setup.
                gatt = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
                if (gatt == null) throw new IOException("Не удалось начать BLE-подключение. " + WAKE);
            }
            success(io.await(connection, CONNECT_MS, WAKE), "Подключение");

            operation(BleSessionIo.Kind.MTU, null, "MTU", 10_000,
                    g -> g.requestMtu(517) ? BluetoothStatusCodes.SUCCESS : -1);
            synchronized (state) {
                io.check();
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); // best effort hint
                try {
                    gatt.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
                            BluetoothDevice.PHY_OPTION_NO_PREFERRED);
                } catch (RuntimeException ignored) {
                    // Best effort: устройства без LE 2M продолжают на 1M PHY.
                }
            }
            operation(BleSessionIo.Kind.SERVICES, null, "Поиск сервиса KungurAI", 15_000,
                    g -> g.discoverServices() ? BluetoothStatusCodes.SUCCESS : -1);
            synchronized (state) {
                io.check();
                BluetoothGattService service = gatt.getService(Store.SVC);
                if (service == null) throw new IOException("На устройстве нет BLE-сервиса KungurAI Capsule");
                ctrl = service.getCharacteristic(Store.CTRL);
                data = service.getCharacteristic(Store.DATA);
                if (ctrl == null || data == null)
                    throw new IOException("BLE-сервис KungurAI Capsule неполный: нет CTRL или DATA");
                if ((ctrl.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0)
                    throw new IOException("BLE-сервис KungurAI Capsule не принимает команды");
            }
            enableNotify(ctrl);
            enableNotify(data);

            JSONObject hello = command("HELLO", "hello", 15_000, device, null);
            reachedHello = true;
            // HELLO may carry server_url/api_key (secure link only). Missing fields keep the saved
            // values; a present field replaces only the device-provided layer, never manual settings.
            io.check();
            if (!Store.saveDeviceCredentials(ctx, optionalString(hello, "server_url", "url"),
                    optionalString(hello, "api_key", "key")))
                throw new IOException("Не удалось сохранить настройки сервера с устройства");

            // No Wi-Fi/files are required. Old firmware does not advertise clock.
            int clockCapability = hello.optInt("clock", 0);
            String timeCommand = BleProtocol.timeCommand(clockCapability, System.currentTimeMillis());
            if (timeCommand != null) {
                JSONObject clock = command(timeCommand, "time", 10_000, null, null);
                if (!clock.optBoolean("ok", false)) {
                    Store.log(ctx, "Capsule не смог обновить часы; передача записей продолжается");
                } else if (!clock.optBoolean("rtc_saved", false)) {
                    Store.log(ctx, "Часы Capsule обновлены, но сохранить время в RTC не удалось");
                } else {
                    Store.log(ctx, "Часы Capsule обновлены с телефона и сохранены");
                }
            } else if (clockCapability >= 1) {
                Store.log(ctx, "Время телефона вне допустимого диапазона — часы Capsule не изменены");
            }

            // Scope receipts to the associated device, never replay a different Capsule's queue.
            if (hello.optInt("receipts", 0) >= 1) {
                for (JSONObject item : Store.items(ctx)) {
                    if (!Store.receipt(item) || item.optBoolean("cloudAck", false)
                            || !address.equals(item.optString("source"))) continue;
                    String name = item.getString("n");
                    command("CLOUD " + name + " " + item.getInt("code"), "cloud", 10_000, null, name);
                    item.put("cloudAck", true);
                    Store.writeJson(Store.meta(ctx, name), item);
                }
            }

            List<JSONObject> files = list();
            progress.on("На устройстве к отправке: " + files.size());
            int received = BleProtocol.receiveAll(files, new BleProtocol.Files<JSONObject>() {
                private int index;
                @Override public boolean have(JSONObject item) throws Exception {
                    io.check();
                    boolean durable = Store.have(ctx, string(item, "n"));
                    io.check();
                    return durable;
                }
                @Override public void fetch(JSONObject item) throws Exception {
                    fetchFile(item, index + 1, files.size());
                }
                @Override public void acknowledge(JSONObject item) throws Exception {
                    String name = string(item, "n");
                    command("ACK " + name, "ack", 10_000, null, name);
                    index++;
                }
                @Override public void finish() throws Exception {
                    command("BYE", "bye", 5_000, null, null);
                }
            });
            io.check();
            return received;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedException("Передача отменена");
        } catch (Exception e) {
            io.check(); // cancellation takes precedence over a racing closed-GATT/permission error
            if (e instanceof SecurityException)
                throw new IOException("Разрешите доступ к устройствам поблизости для Bluetooth", e);
            throw e;
        } finally {
            close();
            synchronized (state) { worker = null; }
        }
    }

    private void awaitReady(BluetoothAdapter adapter, String address, long readyTimeoutMs) throws Exception {
        long seconds = Math.max(1, readyTimeoutMs / 1000);
        progress.on("Ожидание Capsule (до " + seconds + " с). Ищем его автоматическое окно связи");
        BleSessionIo.Pending ready = io.begin(BleSessionIo.Kind.READY, null);
        ScanCallback callback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                synchronized (state) {
                    if (closed || scanCallback != this || result == null || !result.isConnectable()) return;
                    if (address.equals(result.getDevice().getAddress()))
                        io.complete(BleSessionIo.Kind.READY, null, BluetoothGatt.GATT_SUCCESS);
                }
            }
            @Override public void onBatchScanResults(List<ScanResult> results) {
                for (ScanResult result : results) onScanResult(0, result);
            }
            @Override public void onScanFailed(int code) {
                synchronized (state) {
                    if (!closed && scanCallback == this)
                        io.fail(new IOException("Поиск Bluetooth недоступен (код " + code
                                + "). Включите Bluetooth и повторите передачу"));
                }
            }
        };
        try {
            synchronized (state) {
                io.check();
                scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) throw new IOException("Радио Bluetooth на телефоне недоступно");
                scanCallback = callback;
                scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setDeviceAddress(address).build()),
                        new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                                .setReportDelay(0).build(), callback);
            }
            success(io.await(ready, readyTimeoutMs, WAKE), "Поиск KungurAI Capsule");
        } finally {
            stopScanning();
        }
    }

    private interface StartOperation { int start(BluetoothGatt g) throws Exception; }

    private int operationStatus(BleSessionIo.Kind kind, Object target, String what,
                                long timeoutMs, StartOperation start) throws Exception {
        BleSessionIo.Pending operation = io.begin(kind, target);
        synchronized (state) {
            io.check();
            if (closed || !connected || gatt == null) throw new IOException(WAKE);
            int rc = start.start(gatt);
            if (rc != BluetoothStatusCodes.SUCCESS)
                throw new IOException(what + ": Android не начал операцию (код " + rc + ")");
        }
        return io.await(operation, timeoutMs, what);
    }

    private void operation(BleSessionIo.Kind kind, Object target, String what,
                           long timeoutMs, StartOperation start) throws Exception {
        success(operationStatus(kind, target, what, timeoutMs, start), what);
    }

    private static void success(int status, String what) throws IOException {
        if (status != BluetoothGatt.GATT_SUCCESS)
            throw new IOException(what + ": устройство отклонило BLE-операцию (статус " + status + ")");
    }

    private void enableNotify(BluetoothGattCharacteristic characteristic) throws Exception {
        BluetoothGattDescriptor descriptor = characteristic.getDescriptor(Store.CCCD);
        if ((characteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 || descriptor == null)
            throw new IOException("BLE-сервис KungurAI Capsule не поддерживает уведомления");
        synchronized (state) {
            io.check();
            if (!gatt.setCharacteristicNotification(characteristic, true))
                throw new IOException("Android не включил BLE-уведомления");
        }
        operation(BleSessionIo.Kind.DESCRIPTOR, descriptor, "Подписка на уведомления", 10_000,
                g -> g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE));
    }

    private int writeStatus(String command, long timeoutMs) throws Exception {
        byte[] bytes = BleProtocol.command(command);
        io.requireIdle();
        return operationStatus(BleSessionIo.Kind.WRITE, ctrl, command.split(" ")[0], timeoutMs,
                g -> g.writeCharacteristic(ctrl, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT));
    }

    private void write(String command) throws Exception { success(writeStatus(command, 10_000), command.split(" ")[0]); }

    private static boolean authenticationError(int status) {
        return status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
                || status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION;
    }

    private JSONObject command(String command, String want, long timeoutMs,
                               BluetoothDevice device, String name) throws Exception {
        if (device != null && device.getBondState() != BluetoothDevice.BOND_BONDED)
            progress.on("Если Android попросит сопряжение, подтвердите его на телефоне");
        int status = writeStatus(command, device == null ? 10_000 : 60_000);
        if (device != null && authenticationError(status)) {
            if (device.getBondState() == BluetoothDevice.BOND_BONDED)
                throw new IOException("KungurAI Capsule сопряжён, но не разрешил защищённый канал. "
                        + "Откройте BLE-окно (двойной клик WAKE) и повторите подключение (BLE " + status + ")");
            progress.on("Сопряжение: подтвердите запрос на телефоне");
            if (device.getBondState() == BluetoothDevice.BOND_NONE && !device.createBond())
                throw new IOException("Android не начал сопряжение с KungurAI Capsule");
            long bondingStarted = now(), deadline = bondingStarted + 60_000;
            boolean sawBonding = false;
            while (device.getBondState() != BluetoothDevice.BOND_BONDED) {
                io.check();
                int bondState = device.getBondState();
                sawBonding |= bondState == BluetoothDevice.BOND_BONDING;
                // createBond() starts asynchronously; allow its first state update to arrive.
                if (bondState == BluetoothDevice.BOND_NONE && (sawBonding || now() - bondingStarted >= 3000))
                    throw new IOException("Сопряжение не завершено — подтвердите запрос сопряжения на телефоне");
                if (now() >= deadline) throw new IOException("Истекло время ожидания сопряжения");
                Thread.sleep(200);
            }
            status = writeStatus(command, 10_000); // one explicit retry, only for a real security failure
        }
        success(status, command.split(" ")[0]);
        JSONObject response = response(now() + timeoutMs, command.split(" ")[0]);
        expect(response, want);
        if (name != null) BleProtocol.sameName(name, string(response, "n"));
        return response;
    }

    private List<JSONObject> list() throws Exception {
        write("LIST");
        List<JSONObject> items = new ArrayList<>();
        Set<String> names = new HashSet<>();
        long deadline = now() + 30_000;
        for (;;) {
            JSONObject item = response(deadline, "LIST");
            if (string(item, "ev").equals("list_end")) {
                if (number(item, "n") != items.size()) throw new IOException("LIST: список получен не полностью");
                return items;
            }
            expect(item, "item");
            String name = BleProtocol.name(string(item, "n"));
            BleProtocol.format(string(item, "f"));
            BleProtocol.size(number(item, "sz"));
            if (items.size() >= BleProtocol.MAX_FILES || !names.add(name))
                throw new IOException("LIST: слишком много записей или повтор имени");
            items.add(item);
        }
    }

    private JSONObject response(long deadline, String what) throws Exception {
        long left = deadline - now();
        if (left <= 0) throw new IOException(what + ": устройство не ответило. " + WAKE);
        BleSessionIo.Event event = io.poll(left);
        if (event == null) throw new IOException(what + ": устройство не ответило. " + WAKE);
        if (event.data != null) throw new IOException(what + ": неожиданные данные файла");
        return parse(event.line);
    }

    private static JSONObject parse(String line) throws IOException {
        final JSONObject object;
        try {
            JSONTokener parser = new JSONTokener(line);
            Object value = parser.nextValue();
            if (!(value instanceof JSONObject) || parser.nextClean() != 0)
                throw new JSONException("Not one object");
            object = (JSONObject) value;
        } catch (JSONException e) {
            // Do not include the raw response: HELLO carries server credentials.
            throw new IOException("BLE: повреждённый JSON-ответ устройства");
        }
        String event = string(object, "ev");
        if (event.equals("error")) {
            String code = string(object, "msg");
            String message;
            switch (code) {
                case "nofile":
                case "nofile_or_offset": message = "запись недоступна на устройстве"; break;
                case "nomem": message = "на устройстве недостаточно памяти"; break;
                case "io": message = "ошибка чтения записи на устройстве"; break;
                case "transfer": message = "передача прервана"; break;
                case "list": message = "ошибка чтения списка записей"; break;
                case "receipt": message = "ошибка сохранения квитанции"; break;
                case "unknown":
                case "command": message = "устройство не распознало команду"; break;
                default: message = "устройство отклонило команду";
            }
            throw new IOException("KungurAI Capsule: " + message);
        }
        return object;
    }

    private static String string(JSONObject object, String field) throws IOException {
        Object value = object.opt(field);
        if (!(value instanceof String)) throw new IOException("BLE: неверное поле ответа «" + field + "»");
        return (String) value;
    }

    /** First present string among the names (null if absent); a non-string value is a protocol error. */
    private static String optionalString(JSONObject object, String... fields) throws IOException {
        for (String field : fields) {
            if (!object.has(field) || object.isNull(field)) continue;
            return string(object, field);
        }
        return null;
    }

    private static long number(JSONObject object, String field) throws IOException {
        Object value = object.opt(field);
        if (!(value instanceof Integer) && !(value instanceof Long))
            throw new IOException("BLE: неверное целое число «" + field + "»");
        return ((Number) value).longValue();
    }

    private static void expect(JSONObject response, String event) throws IOException {
        if (!string(response, "ev").equals(event))
            throw new IOException("BLE: неожиданный ответ, ожидался «" + event + "»");
    }

    private void fetchFile(JSONObject item, int index, int total) throws Exception {
        String name = string(item, "n");
        long size = number(item, "sz");
        File part = Store.part(ctx, name);
        long startedAt = now(), lastUi = 0;
        long start;
        BleProtocol.Transfer transfer;
        try (RandomAccessFile file = new RandomAccessFile(part, "rw")) {
            if (file.length() > size) file.setLength(0);
            start = file.length();
            transfer = new BleProtocol.Transfer(name, size, start);
            file.seek(start);
            write("GET " + name + " " + start);
            long lastRx = now();
            while (!transfer.complete()) {
                io.check();
                BleSessionIo.Event event = io.poll(200);
                if (event != null) {
                    lastRx = now();
                    if (event.data != null) {
                        transfer.packet(event.data); // validate before touching the file
                        file.write(event.data, 4, event.data.length - 4);
                    } else {
                        JSONObject eof = parse(event.line);
                        expect(eof, "eof");
                        transfer.eof(string(eof, "n"), number(eof, "sz"), string(eof, "crc"));
                    }
                }
                long time = now();
                if (time - lastUi >= 700) {
                    lastUi = time;
                    long rate = (transfer.received() - start) * 1000 / Math.max(1, time - startedAt);
                    progress.on(String.format(Locale.US, "Запись %d из %d: %d%% · %d КБ/с",
                            index, total, size > 0 ? transfer.received() * 100 / size : 100, rate / 1024));
                }
                if (time - lastRx >= 20_000)
                    throw new IOException("Передача остановилась. Разбудите KungurAI Capsule, откройте BLE-окно (двойной клик WAKE) и держите рядом");
            }
            io.check();
            file.getFD().sync();
        }
        io.check();
        long crc = Store.crc32(part);
        io.check();
        try {
            transfer.verify(part.length(), crc);
        } catch (IOException e) {
            // Keep useful contiguous partials on transport failure, discard corrupt complete files.
            try (RandomAccessFile file = new RandomAccessFile(part, "rw")) {
                file.setLength(0);
                file.getFD().sync();
            }
            throw e;
        }
        io.requireIdle();
        Store.commit(ctx, name, item); // audio and metadata are durable before any ACK
        Uploader.schedule(ctx);       // persisted recovery; foreground upload execution belongs to SyncService
        io.check();
        long elapsed = Math.max(1, now() - startedAt);
        Store.log(ctx, String.format(Locale.US, "принято %s: %d КБ за %.1f с (%d КБ/с)",
                name, size / 1024, elapsed / 1000.0, (size - start) * 1000 / elapsed / 1024));
    }

    private static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }

    private void stopScanning() {
        BluetoothLeScanner oldScanner;
        ScanCallback oldCallback;
        synchronized (state) {
            oldScanner = scanner;
            oldCallback = scanCallback;
            scanner = null;
            scanCallback = null;
        }
        if (oldScanner != null && oldCallback != null) {
            try { oldScanner.stopScan(oldCallback); } catch (RuntimeException ignored) { }
        }
    }

    /** Detach first so late callbacks and repeated cancel/finally calls cannot act on closed GATT. */
    private void close() {
        BluetoothGatt oldGatt;
        synchronized (state) {
            if (closed) return;
            closed = true;
            connected = false;
            oldGatt = gatt;
            gatt = null;
        }
        io.fail(new IOException("BLE: сеанс закрыт"));
        stopScanning();
        if (oldGatt != null) {
            try { oldGatt.disconnect(); } catch (RuntimeException ignored) { }
            try { oldGatt.close(); } catch (RuntimeException ignored) { }
        }
    }
}
