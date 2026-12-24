package com.kungurai.sync;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;

/** Долговечная очередь: queued/uploading/error/done. Только 2xx даёт квитанцию done. */
final class Store {
    static final String TAG = "KungurAISync";
    static final UUID SVC  = UUID.fromString("a7c10001-5e1f-4b8e-9d2a-3c6f8e0b1d42");
    static final UUID CTRL = UUID.fromString("a7c10002-5e1f-4b8e-9d2a-3c6f8e0b1d42");
    static final UUID DATA = UUID.fromString("a7c10003-5e1f-4b8e-9d2a-3c6f8e0b1d42");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final Object LOG_LOCK = new Object();
    private static final String[] DEVICE_FIELDS = {"n", "id", "t", "mid", "si", "st", "sp", "d", "ts", "f", "sz"};

    private Store() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("kungurai_sync", Context.MODE_PRIVATE); }
    static String address(Context c) { return prefs(c).getString("address", null); }

    // Server settings come from two layers. "url"/"key" are written by the device (HELLO);
    // "manual_url"/"manual_key" are typed by the user and always win. Nothing is hard-coded.
    static String deviceUrl(Context c) { return prefs(c).getString("url", ""); }
    static String deviceKey(Context c) { return prefs(c).getString("key", ""); }
    static String manualUrl(Context c) { return prefs(c).getString("manual_url", ""); }
    static String manualKey(Context c) { return prefs(c).getString("manual_key", ""); }
    static boolean allowHttp(Context c) { return prefs(c).getBoolean("allow_http", false); }

    static String serverUrl(Context c) {
        String manual = manualUrl(c).trim();
        return manual.isEmpty() ? deviceUrl(c) : manual;
    }

    /** The device key is never sent to a manually chosen server: the URL's source decides. */
    static String apiKey(Context c) {
        String manual = manualKey(c).trim();
        if (!manual.isEmpty()) return manual;
        return manualUrl(c).trim().isEmpty() ? deviceKey(c) : "";
    }

    /** "manual", "device" or "none". */
    static String serverSource(Context c) {
        if (!manualUrl(c).trim().isEmpty()) return "manual";
        return deviceUrl(c).trim().isEmpty() ? "none" : "device";
    }

    /** Applies HELLO fields; null means the device did not send the field (keep saved value). */
    static boolean saveDeviceCredentials(Context c, String url, String key) {
        if (url == null && key == null) return true;
        SharedPreferences.Editor e = prefs(c).edit();
        if (url != null) e.putString("url", url.trim());
        if (key != null) e.putString("key", UploadPolicy.cleanKey(key));
        return e.commit();
    }

    /**
     * Saves manual settings. Blank url clears the manual URL; blank key keeps the saved manual key.
     * Returns null on success or a user-facing validation error (nothing is saved then).
     */
    static String saveManual(Context c, String url, String key, boolean allowAnyHttp) {
        String base = "";
        if (url != null && !url.trim().isEmpty()) {
            base = UploadPolicy.baseUrl(url);
            if (base.isEmpty()) return "Адрес должен быть вида https://host или http://host:порт без логина, параметров и #";
        }
        String clean = UploadPolicy.cleanKey(key);
        if (key != null && !key.trim().isEmpty() && clean.isEmpty())
            return "Ключ содержит недопустимые символы (ожидается arc_pat_…)";
        SharedPreferences.Editor e = prefs(c).edit().putString("manual_url", base).putBoolean("allow_http", allowAnyHttp);
        if (!clean.isEmpty()) e.putString("manual_key", clean);
        return e.commit() ? null : "Не удалось сохранить настройки";
    }

    static boolean clearManual(Context c) {
        return prefs(c).edit().remove("manual_url").remove("manual_key").remove("allow_http").commit();
    }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "queue");
        if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory())
            throw new IllegalStateException("Не удалось открыть очередь");
        return d;
    }

    private static void checkName(String name) {
        if (!UploadPolicy.safeName(name)) throw new IllegalArgumentException("Недопустимое имя записи");
    }

    static File part(Context c, String name) { checkName(name); return new File(dir(c), name + ".part"); }
    static File meta(Context c, String name) { checkName(name); return new File(dir(c), name + ".json"); }
    static File audio(Context c, String name, String fmt) {
        checkName(name);
        if (!UploadPolicy.format(fmt)) throw new IllegalArgumentException("Недопустимый формат записи");
        return new File(dir(c), name + "." + fmt);
    }

    /** ACK допустим лишь с целым локальным аудио или долговечной квитанцией 2xx. */
    static synchronized boolean have(Context c, String name) {
        if (!UploadPolicy.safeName(name)) return false;
        JSONObject o = readJson(meta(c, name));
        if (o == null || !name.equals(o.optString("n"))) return false;
        if (receipt(o)) return true;
        return audioProblem(c, o).isEmpty();
    }

    static long partSize(Context c, String name) { return part(c, name).length(); }

    static long crc32(File f) throws Exception {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[64 * 1024];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            int n;
            while ((n = r.read(buf)) > 0) crc.update(buf, 0, n);
        }
        return crc.getValue();
    }

    /** Сначала fsync аудио и каталога, затем квитанция приёма; только после этого BLE ACK. */
    static void commit(Context c, String name, JSONObject item) throws Exception {
        synchronized (Store.class) {
            checkName(name);
            if (!name.equals(item.optString("n"))) throw new IOException("Имя записи не совпадает");
            // Повторный ACK/сеанс не должен заменять уже сохранённую запись или квитанцию.
            if (!have(c, name)) {
                File p = part(c, name), a = audio(c, name, item.getString("f"));
                if (!UploadPolicy.complete(item.optLong("sz", -1), p.isFile(), p.length()))
                    throw new IOException("Неполная запись");
                try (RandomAccessFile f = new RandomAccessFile(p, "rw")) { f.getFD().sync(); }
                long checksum = crc32(p);
                if (!p.renameTo(a)) throw new IOException("Не удалось сохранить аудио");
                syncDirectory(dir(c));
                syncDirectory(c.getFilesDir());
                JSONObject o = new JSONObject();
                for (String field : DEVICE_FIELDS) if (item.has(field)) o.put(field, item.get(field));
                long now = System.currentTimeMillis();
                o.put("source", address(c)).put("cloudAck", false)
                        .put("state", "queued").put("got", now).put("updated", now)
                        .put("attempts", 0).put("lastAttempt", 0).put("nextAttempt", 0)
                        .put("code", 0).put("error", "").put("crc32", checksum);
                writeJson(meta(c, name), o);
            }
        }
        // Не держать Store.class при обращении к JobScheduler (порядок блокировок).
        Uploader.schedule(c);
    }

    static synchronized void writeJson(File f, JSONObject o) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("Не удалось сохранить состояние очереди");
        syncDirectory(f.getParentFile());
    }

    private static void syncDirectory(File dir) throws Exception {
        if (!dir.isDirectory()) throw new IOException("Каталог очереди недоступен");
        FileDescriptor fd = Os.open(dir.getPath(), OsConstants.O_RDONLY, 0);
        try { Os.fsync(fd); } finally { Os.close(fd); }
    }

    static synchronized JSONObject readJson(File f) {
        try {
            if (!f.isFile() || f.length() > 64 * 1024) return null;
            return new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }

    static boolean receipt(JSONObject o) {
        return UploadPolicy.receipt(o.optString("state"), o.optInt("code"), o.optLong("sent"));
    }

    /** Пустая строка — файл полный. Сообщения не содержат внешних строк/секретов. */
    static synchronized String audioProblem(Context c, JSONObject o) {
        return audioProblem(c, o, true);
    }

    /** Проверка для списка без перечитывания всего аудио на каждом обновлении. */
    static synchronized boolean canRetry(Context c, JSONObject o) {
        return "error".equals(o.optString("state")) && !archived(o) && audioProblem(c, o, false).isEmpty();
    }

    private static String audioProblem(Context c, JSONObject o, boolean verifyCrc) {
        String n = o.optString("n"), fmt = o.optString("f");
        String type = o.optString("t");
        if (!UploadPolicy.safeName(n) || !UploadPolicy.format(fmt)
                || !UploadPolicy.safeName(o.optString("id"))
                || !("note".equals(type) || "meeting".equals(type))
                || ("meeting".equals(type) && (!UploadPolicy.safeName(o.optString("mid"))
                || o.optInt("si", -1) < 0 || o.optInt("st", 0) < 0
                || (o.optInt("st", 0) > 0 && o.optInt("si") >= o.optInt("st"))
                || o.optInt("sp", 0) < 0 || o.optInt("sp", 0) > 32)))
            return "Повреждены метаданные записи";
        File a = audio(c, n, fmt);
        if (!a.isFile()) return "Аудио отсутствует на телефоне — проверьте исходную запись на Capsule";
        if (!UploadPolicy.complete(o.optLong("sz", -1), true, a.length())) return "Аудио на телефоне неполное — проверьте исходную запись на Capsule";
        if (verifyCrc && o.has("crc32")) {
            try {
                if (crc32(a) != o.optLong("crc32", -1)) return "Аудио на телефоне повреждено — проверьте исходную запись на Capsule";
            } catch (Exception e) { return "Не удалось прочитать локальное аудио"; }
        }
        return "";
    }

    /** Все .json, включая старые имена без .wav. Повреждённая запись видна как error. */
    static synchronized List<JSONObject> items(Context c) {
        File[] fs = dir(c).listFiles((d, n) -> n.endsWith(".json"));
        List<JSONObject> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs);
        for (File f : fs) {
            String name = f.getName().substring(0, f.getName().length() - 5);
            if (!UploadPolicy.safeName(name)) continue;
            JSONObject o = readJson(f);
            try {
                String problem = "";
                if (o == null || !name.equals(o.optString("n"))) {
                    // Сохраняем исходные байты для возможного восстановления, не экспортируем их.
                    File bad = new File(f.getPath() + ".corrupt");
                    if (!bad.exists()) Files.copy(f.toPath(), bad.toPath());
                    o = new JSONObject().put("n", name);
                    problem = "Повреждены метаданные — проверьте исходную запись на Capsule";
                } else if ("done".equals(o.optString("state")) && !receipt(o)) {
                    problem = "Нет подтверждения приёма 2xx; проверьте запись и повторите";
                } else if (!(UploadPolicy.pending(o.optString("state"))
                        || "done".equals(o.optString("state")) || "error".equals(o.optString("state")))) {
                    problem = "Неизвестное состояние записи — требуется повтор";
                }
                if (!problem.isEmpty()) {
                    o.put("state", "error").put("error", problem).put("nextAttempt", 0)
                            .put("updated", System.currentTimeMillis());
                    writeJson(f, o);
                }
            } catch (Exception ignored) {
                // Даже при ошибке диска не выдаём повреждённую запись за успешно отправленную.
                try {
                    if (o == null) o = new JSONObject().put("n", name);
                    o.put("state", "error").put("error", "Ошибка чтения/сохранения очереди");
                } catch (Exception impossible) { continue; }
            }
            out.add(o);
        }
        return out;
    }

    static boolean archived(JSONObject item) {
        return "error".equals(item.optString("state")) && item.optBoolean("archivedError");
    }

    // Only the exact errors the user saw. Never overwrite a re-received file or a retry.
    static synchronized int setArchived(Context c, List<JSONObject> selected, boolean archive) throws Exception {
        int changed = 0;
        for (JSONObject snapshot : selected) {
            if (!"error".equals(snapshot.optString("state")) || archived(snapshot) == archive) continue;
            File file = meta(c, snapshot.getString("n"));
            JSONObject current = readJson(file);
            if (current == null || !current.toString().equals(snapshot.toString())) continue;
            if (archive) current.put("archivedError", true);
            else current.remove("archivedError");
            // Keep the result readable by readJson, including for large legacy metadata.
            if (current.toString().getBytes(StandardCharsets.UTF_8).length > 64 * 1024) continue;
            writeJson(file, current);
            changed++;
        }
        return changed;
    }

    static int count(Context c, String state) {
        int n = 0;
        for (JSONObject o : items(c)) if (state.equals(o.optString("state")) && !archived(o)) n++;
        return n;
    }

    static boolean hasPending(Context c) {
        for (JSONObject o : items(c)) if (UploadPolicy.pending(o.optString("state"))) return true;
        return false;
    }

    /** Вызывать только под блокировкой единственного upload-worker. */
    static synchronized void recoverUploads(Context c) throws Exception {
        for (JSONObject o : items(c)) {
            if ("uploading".equals(o.optString("state"))) {
                o.put("state", "queued").put("nextAttempt", System.currentTimeMillis() + UploadPolicy.MIN_RETRY_MS)
                        .put("error", "Отправка прервана — повтор позже; возможна повторная обработка")
                        .put("updated", System.currentTimeMillis());
                writeJson(meta(c, o.getString("n")), o);
            }
        }
    }

    static void retryErrors(Context c) throws Exception { retryErrors(c, null); }

    static synchronized void retryErrors(Context c, Set<String> names) throws Exception {
        for (JSONObject o : items(c)) {
            if (!"error".equals(o.optString("state")) || archived(o)) continue;
            if (names != null && !names.contains(o.optString("n"))) continue;
            String problem = audioProblem(c, o);
            o.put("error", problem).put("updated", System.currentTimeMillis());
            if (problem.isEmpty()) o.put("state", "queued").put("nextAttempt", 0);
            writeJson(meta(c, o.getString("n")), o);
        }
    }

    /** Убираем только аудио с долговечной квитанцией. Квитанции ACK не истекают. */
    static synchronized void prune(Context c) {
        for (JSONObject o : items(c)) {
            if (receipt(o) && UploadPolicy.format(o.optString("f"))) {
                File a = audio(c, o.optString("n"), o.optString("f"));
                if (a.exists() && !a.delete()) log(c, "Не удалось очистить принятое сервером аудио");
            }
        }
    }

    static String redact(Context c, String msg) {
        String safe = LogRedactor.redact(msg, apiKey(c));
        safe = LogRedactor.redact(safe, deviceKey(c));
        return LogRedactor.redact(safe, manualKey(c));
    }

    static void log(Context c, String msg) {
        synchronized (LOG_LOCK) {
            String safe = redact(c, msg).replace('\r', ' ').replace('\n', ' ');
            if (safe.length() > 2000) safe = safe.substring(0, 2000);
            Log.i(TAG, safe);
            String line = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date()) + "  " + safe + "\n";
            File f = new File(c.getFilesDir(), "log.txt");
            try {
                if (f.length() > 64 * 1024) {
                    String old = redact(c, new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                    int start = old.indexOf('\n', Math.max(0, old.length() - 16 * 1024));
                    Files.write(f.toPath(), (start < 0 ? "" : old.substring(start + 1)).getBytes(StandardCharsets.UTF_8));
                }
                try (FileOutputStream out = new FileOutputStream(f, true)) { out.write(line.getBytes(StandardCharsets.UTF_8)); }
            } catch (Exception ignored) { }
        }
    }

    /** Только отредактированный журнал; без prefs, аудио, ответов сервера и метаданных. */
    static String exportLog(Context c) {
        synchronized (LOG_LOCK) {
            try {
                return redact(c, new String(Files.readAllBytes(new File(c.getFilesDir(), "log.txt").toPath()), StandardCharsets.UTF_8));
            } catch (Exception e) { return ""; }
        }
    }

    static void clearLog(Context c) {
        synchronized (LOG_LOCK) {
            try (FileOutputStream out = new FileOutputStream(new File(c.getFilesDir(), "log.txt"))) {
                out.getFD().sync();
            } catch (Exception ignored) { }
        }
    }

    static String logTail(Context c, int maxLines) {
        if (maxLines <= 0) return "";
        String[] lines = exportLog(c).split("\n");
        StringBuilder out = new StringBuilder();
        for (int i = lines.length - 1; i >= 0 && i >= lines.length - maxLines; i--)
            if (!lines[i].isEmpty()) out.append(lines[i]).append('\n');
        return out.toString();
    }
}
