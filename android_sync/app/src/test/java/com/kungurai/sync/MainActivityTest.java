package com.kungurai.sync;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.companion.CompanionDeviceManager;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.AssociationInfoBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MainActivityTest {
    @Before public void resetPrefs() {
        Application app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().clear().commit();
        SyncService.resetAutoStateForTest();
    }

    @Test @Config(qualifiers = "w360dp-h480dp-notnight-mdpi")
    public void compactWindowKeepsPrimaryActionAndNavigationReachable() throws Exception {
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            flushUi();
            View root = layout(a, 360, 480);
            ScrollView scroll = root.findViewWithTag("page_scroll");
            Button primary = root.findViewWithTag("primary_sync");
            assertTrue(android.graphics.Color.luminance(findButton(root, "Связь").getCurrentTextColor()) < .2);
            assertTrue(primary.getBackground() instanceof android.graphics.drawable.RippleDrawable);
            assertTrue(primary.getWidth() > 0 && primary.getWidth() <= 360);
            assertTrue(primary.getHeight() >= 48);
            assertTrue("Main page must scroll on short windows", scroll.getChildAt(0).getHeight() > scroll.getHeight());
            assertTextNotClipped(root);
            snapshot(root, "compact-360x480");
        }
    }

    @Test @Config(qualifiers = "w320dp-h400dp-mdpi")
    public void largeTextOnNarrowWindowWrapsAndScrolls() throws Exception {
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity a = ctl.get();
            a.getResources().getConfiguration().fontScale = 1.5f;
            a.getResources().getDisplayMetrics().scaledDensity = 1.5f;
            ctl.setup();
            flushUi();
            View root = layout(a, 320, 400);
            assertTextNotClipped(root);
            assertNotNull(findButton(root, "Журнал"));
            assertNotNull(findButton(root, "Сервер"));
            snapshot(root, "narrow-large-font");
            ScrollView page = root.findViewWithTag("page_scroll");
            page.scrollTo(0, ((View) root.findViewWithTag("primary_sync").getParent()).getBottom() - page.getHeight());
            snapshot(root, "narrow-action");
        }
    }

    @Test @Config(qualifiers = "w840dp-h600dp-mdpi")
    public void unfoldedWindowShowsReadableColumns() throws Exception {
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 840, 600);
            assertTextNotClipped(root);
            snapshot(root, "unfolded-840x600");
            ScrollView page = root.findViewWithTag("page_scroll");
            page.scrollTo(0, page.getChildAt(0).getHeight());
            snapshot(root, "stages-840x600");
        }
    }

    @Test @Config(qualifiers = "w360dp-h480dp-mdpi")
    public void journalCopiesWholeHistoryAndDoesNotRefreshWhileSelecting() throws Exception {
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            Store.clearLog(a);
            for (int i = 0; i < 240; i++) Store.log(a, "Тестовое событие " + i);
            flushUi();
            View root = layout(a, 360, 480);
            findButton(root, "Журнал").performClick();
            root = layout(a, 360, 480);
            TextView journal = root.findViewWithTag("journal_text");
            assertTrue(journal.isTextSelectable());
            String before = journal.getText().toString();
            Store.log(a, "Новое событие после открытия");
            assertEquals(before, journal.getText().toString());
            root.findViewWithTag("copy_log").performClick();
            String copied = a.getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString();
            assertTrue(copied.contains("Тестовое событие 0\n"));
            assertTrue(copied.contains("Тестовое событие 239"));
            assertTrue(copied.contains("Новое событие после открытия"));
            assertTextNotClipped(root);
            snapshot(root, "journal-360x480");
            Bundle state = new Bundle();
            a.onSaveInstanceState(state);
            assertEquals(2, state.getInt("tab"));
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-notnight-mdpi")
    public void serverTabStartsEmptyAndSavesManualSettings() throws Exception {
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            Store.prefs(a).edit().clear().commit();
            flushUi();
            View root = layout(a, 360, 640);
            findButton(root, "Сервер").performClick();
            flushUi();
            root = layout(a, 360, 640);
            EditText url = root.findViewWithTag("server_url"), key = root.findViewWithTag("server_key");
            assertEquals("", url.getText().toString());
            assertEquals("", key.getText().toString());
            assertTrue(((TextView) root.findViewWithTag("server_info")).getText().toString().contains("не настроен"));
            assertTextNotClipped(root);
            snapshot(root, "server-empty-360x640");
            url.setText("http://192.168.1.20:8080/");
            key.setText("arc_pat_testtoken123456");
            root.findViewWithTag("server_save").performClick();
            assertEquals("http://192.168.1.20:8080", Store.serverUrl(a));
            assertEquals("arc_pat_testtoken123456", Store.apiKey(a));
            assertTrue(((TextView) root.findViewWithTag("server_info")).getText().toString().contains("введено вручную"));
            assertFalse(((TextView) root.findViewWithTag("server_info")).getText().toString().contains("testtoken1234"));
            root = layout(a, 360, 640);
            assertTextNotClipped(root);
            snapshot(root, "server-saved-360x640");
            ScrollView page = root.findViewWithTag("page_scroll");
            page.scrollTo(0, page.getChildAt(0).getHeight());
            snapshot(root, "server-actions-360x640");
            url.setText("not a url");
            root.findViewWithTag("server_save").performClick();
            assertEquals("http://192.168.1.20:8080", Store.serverUrl(a));
            assertTrue(((TextView) root.findViewWithTag("server_result")).isShown());
            root = layout(a, 360, 640);
            assertTextNotClipped(root);
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi")
    public void readinessCardHidesWhenReadyAndCopyReflectsCapsule90Seconds() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        String mac = "AA:BB:CC:DD:EE:FF";
        Store.prefs(app).edit().putString("address", mac).commit();

        // Initially issues exist (no BT perms, no CDM assoc, battery restricted) -> card visible
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            flushUi();
            View root = layout(a, 360, 640);
            assertTrue(findButton(root, "Записи").isSelected());
            findButton(root, "Связь").performClick();
            flushUi();
            layout(a, 360, 640);
            View readiness = root.findViewWithTag("readiness_card");
            assertEquals(View.VISIBLE, readiness.getVisibility());
            assertEquals(View.GONE, root.findViewWithTag("background_ready").getVisibility());
            String allText = collectText(root);
            assertTrue(allText.contains("90 секунд в фоне"));
            assertTrue(allText.contains("WAKE"));
            assertFalse(allText.contains("G0"));
            assertFalse("No Pocket screen copy in Capsule app", allText.contains("Pocket"));
            assertTrue(allText.contains("Готовность автоприёма"));
            assertTextNotClipped(root);
            snapshot(root, "readiness-360x640");
        }

        // Now satisfy every readiness condition -> card must be GONE
        shadowOf(app).grantPermissions(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.POST_NOTIFICATIONS);
        BluetoothAdapter adapter = app.getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setEnabled(true);
        CompanionDeviceManager cdm = app.getSystemService(CompanionDeviceManager.class);
        shadowOf(cdm).addAssociation(AssociationInfoBuilder.newBuilder()
                .setId(1)
                .setPackageName(app.getPackageName())
                .setDeviceMacAddress(mac)
                .build());
        shadowOf(app.getSystemService(PowerManager.class)).setIgnoringBatteryOptimizations(app.getPackageName(), true);
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        Store.saveManual(app, "https://notes.example.org", "arc_pat_demo1234567890", false);

        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            flushUi();
            View root = layout(a, 360, 640);
            assertTrue(findButton(root, "Записи").isSelected());
            findButton(root, "Связь").performClick();
            flushUi();
            layout(a, 360, 640);
            View readiness = root.findViewWithTag("readiness_card");
            assertEquals(View.GONE, readiness.getVisibility());
            assertEquals(View.VISIBLE, root.findViewWithTag("background_ready").getVisibility());
            assertTrue(collectText(root).contains("Автоприём включён"));
            snapshot(root, "ready-360x640");
            assertTextNotClipped(root);
        }
    }

    @Test @Config(qualifiers = "w320dp-h480dp-night-mdpi")
    public void nightLargeFontAllFourTabsStayLightAndReadable() throws Exception {
        RuntimeEnvironment.setFontScale(1.5f);
        Application app = RuntimeEnvironment.getApplication();
        Files.write(Store.meta(app, "test.wav").toPath(), new JSONObject().put("n", "test.wav")
                .put("t", "meeting").put("sz", 2097152).put("state", "error")
                .put("error", "Сервер отклонил запрос").put("got", 1700000000000L).toString().getBytes(StandardCharsets.UTF_8));
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = ctl.get();
            flushUi();
            View root = layout(a, 320, 480);
            assertTrue(android.graphics.Color.luminance(findButton(root, "Связь").getCurrentTextColor()) < .2);
            assertTextNotClipped(root);
            snapshot(root, "night-320x480");
            findButton(root, "Записи").performClick();
            flushUi();
            layout(a, 320, 480);
            assertTrue(collectText(root).contains("Сервер отклонил запрос"));
            assertTextNotClipped(root);
            snapshot(root, "records-night");
            ScrollView page = root.findViewWithTag("page_scroll");
            page.scrollTo(0, page.getChildAt(0).getHeight());
            snapshot(root, "record-error-night");
            findButton(root, "Журнал").performClick();
            flushUi();
            layout(a, 320, 480);
            assertTextNotClipped(root);
            page.scrollTo(0, 0);
            snapshot(root, "journal-night");
            findButton(root, "Сервер").performClick();
            flushUi();
            layout(a, 320, 480);
            assertTextNotClipped(root);
            page.scrollTo(0, 0);
            snapshot(root, "server-night");
        } finally {
            RuntimeEnvironment.setFontScale(1f);
        }
    }

    @Test @Config(qualifiers = "w412dp-h850dp-notnight-mdpi")
    public void activeTransferShowsProgressAndCancel() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF").commit();
        java.lang.reflect.Field running = SyncService.class.getDeclaredField("running");
        running.setAccessible(true);
        running.setBoolean(null, true);
        SyncService.phase = "receiving";
        SyncService.status = "Принимаем записи с Capsule";
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 412, 850);
            assertTrue(root.findViewWithTag("sync_progress").isShown());
            assertTrue(root.findViewWithTag("cancel_sync").isShown());
            assertFalse(root.findViewWithTag("primary_sync").isEnabled());
            assertTextNotClipped(root);
            snapshot(root, "transfer-412x850");
        } finally {
            SyncService.resetAutoStateForTest();
        }
    }

    private static void writeEntry(Application app, JSONObject item) throws Exception {
        Files.write(Store.meta(app, item.getString("n")).toPath(), item.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi", shadows = StoreUploadTest.DirectoryOs.class)
    public void archivesAllVisibleErrorsIncludingLaterPagesAndRestoresOne() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF").commit();
        for (int i = 0; i < 21; i++) {
            writeEntry(app, new JSONObject().put("n", "old" + i + ".wav").put("t", "note").put("d", 14)
                    .put("got", 1797800000000L + i * 60000L).put("state", "error")
                    .put("error", "Аудио отсутствует на телефоне"));
        }
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 360, 640);
            findButton(root, "Показать ошибки · 21").performClick();
            layout(ctl.get(), 360, 640);
            assertTextNotClipped(root);
            assertNull(findButton(root, "Повторить отправку"));
            assertTrue(collectText(root).contains("Проверь оригинал на Capsule"));
            snapshot(root, "errors-archive-list");
            findButton(root, "Все ошибки в архив").performClick();
            flushUi();
            android.app.AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
            assertEquals(21, Store.count(app, "error"));
            findButton(root, "Все ошибки в архив").performClick();
            flushUi();
            dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            for (int i = 0; i < 30 && findButton(root, "Архив ошибок · 21") == null; i++) flushUi();
            layout(ctl.get(), 360, 640);
            assertEquals(0, Store.count(app, "error"));
            assertNull(findButton(root, "Повторить отправку"));
            assertFalse(collectText(root).contains("Телефон пока не получал"));
            snapshot(root, "clean-archived");
            findButton(root, "Архив ошибок · 21").performClick();
            layout(ctl.get(), 360, 640);
            assertTextNotClipped(root);
            snapshot(root, "archive-view");
            findButton(root, "Вернуть из архива").performClick();
            for (int i = 0; i < 30 && Store.count(app, "error") != 1; i++) flushUi();
            assertEquals(1, Store.count(app, "error"));
            assertFalse(Store.hasPending(app));
        }
    }

    @Test @Config(qualifiers = "w320dp-h400dp-mdpi", shadows = StoreUploadTest.DirectoryOs.class)
    public void singleErrorCanBeArchivedWithoutAFilterAndStaysHiddenAfterRecreation() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF").commit();
        writeEntry(app, new JSONObject().put("n", "one.wav").put("t", "note")
                .put("state", "error").put("error", "Проверь исходную запись на Capsule"));
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 320, 400);
            assertTextNotClipped(root);
            findButton(root, "Убрать в архив").performClick();
            for (int i = 0; i < 30 && findButton(root, "Архив ошибок · 1") == null; i++) flushUi();
            ctl.recreate();
            flushUi();
            root = layout(ctl.get(), 320, 400);
            assertNotNull(findButton(root, "Архив ошибок · 1"));
            findButton(root, "Связь").performClick();
            flushUi();
            assertFalse(collectText(root).contains("Есть ошибки"));
            assertFalse(collectText(root).contains("Принято сервером"));
            assertFalse(collectText(root).contains("Повторить отправку записей с ошибкой"));
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi")
    public void showsRetryTimeAndPreviousHttpResultOnLatestRecording() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        long start = java.time.LocalDateTime.of(2026, 12, 21, 1, 8, 6)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF").commit();
        writeEntry(app, new JSONObject().put("n", "retry.wav").put("t", "note").put("d", 42)
                .put("ts", start / 1000).put("got", start + 74000).put("state", "queued")
                .put("error", "Сервер временно недоступен — повтор позже").put("code", 502)
                .put("attempts", 3).put("nextAttempt", start + 469000));
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 360, 640);
            View latest = root.findViewWithTag("latest_record");
            String title = collectText(latest);
            for (String expected : new String[]{"HTTP 502", "Попыток: 3", "Автоповтор не раньше", "01:15:55"})
                assertTrue(title, title.contains(expected));
            assertFalse(title.contains("Принято сервером"));
            assertTextNotClipped(root);
            snapshot(root, "retry-502");
        }
    }

    @Test @Config(qualifiers = "w412dp-h850dp-night-mdpi")
    public void pairedOpensLightHistoryWithReceiptTimesAndOlderErrorsBelow() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        long start = java.time.LocalDateTime.of(2026, 12, 20, 14, 32, 7)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF")
                .putLong("last_link_ok", start + 53000).putInt("last_link_confirmed", 1).commit();
        writeEntry(app, new JSONObject().put("n", "a.wav").put("t", "note").put("d", 42)
                .put("ts", start / 1000).put("got", start + 49000).put("sent", start + 57000)
                .put("code", 202).put("state", "done").put("sz", 87450));
        for (int i = 0; i < 2; i++) {
            writeEntry(app, new JSONObject().put("n", "m" + i + ".wav").put("t", "meeting")
                    .put("mid", "id_MEET").put("source", "device").put("si", i).put("st", 2)
                    .put("d", i == 0 ? 900 : 74).put("ts", start / 1000 - 7200)
                    .put("got", start - 6180000 + i * 12000).put("sent", start - 6100000 + i * 4000)
                    .put("code", 200).put("state", "done").put("sz", 1024000));
        }
        Files.write(Store.audio(app, "z.wav", "ogg").toPath(), new byte[]{1, 2, 3});
        writeEntry(app, new JSONObject().put("n", "z.wav").put("t", "note").put("ts", 0)
                .put("id", "z").put("f", "ogg").put("sz", 3)
                .put("got", start - 86400000).put("state", "error").put("error", "Проверь доступ к серверу"));
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 412, 850);
            assertTrue(findButton(root, "Записи").isSelected());
            View latest = root.findViewWithTag("latest_record");
            String title = collectText(latest);
            for (String expected : new String[]{"Заметка", "00:42", "20.12.2026", "14:32:07",
                    "14:32:56", "Принято сервером", "14:33:04"}) assertTrue(title, title.contains(expected));
            assertFalse(title.contains("a.wav"));
            assertTrue(collectText(root).contains("Встреча  ·  16:14"));
            assertTrue(collectText(root).contains("Время записи неизвестно"));
            assertTextNotClipped(root);
            snapshot(root, "history-412x850");
            findButton(latest, "Подробнее").performClick();
            assertTrue(collectText(latest).contains("a.wav"));
            root.findViewWithTag("record_filter").performClick();
            flushUi();
            layout(ctl.get(), 412, 850);
            assertFalse(collectText(root).contains("Встреча"));
            assertTrue(collectText(root).contains("Проверь доступ к серверу"));
            assertNotNull(findButton(root, "Повторить отправку"));
            assertTextNotClipped(root);
            snapshot(root, "history-filter-412x850");
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-mdpi")
    public void emptySessionDoesNotImplyNoRecordingOnCapsule() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Store.prefs(app).edit().putString("address", "AA:BB:CC:DD:EE:FF")
                .putLong("last_link_ok", 1797772000000L).putInt("last_link_confirmed", 0).commit();
        try (ActivityController<MainActivity> ctl = Robolectric.buildActivity(MainActivity.class).setup()) {
            flushUi();
            View root = layout(ctl.get(), 360, 640);
            assertTrue(collectText(root).contains("напрямую по Wi-Fi"));
            assertTrue(collectText(root).contains("файлов к передаче не было"));
            assertTextNotClipped(root);
            snapshot(root, "empty-360x640");
            findButton(root, "Проверить связь").performClick();
            flushUi();
            assertNotNull(root.findViewWithTag("primary_sync"));
        }
    }

    private static void flushUi() throws InterruptedException {
        Thread.sleep(60);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static String collectText(View v) {
        StringBuilder sb = new StringBuilder();
        collectText(v, sb);
        return sb.toString();
    }

    private static void collectText(View v, StringBuilder sb) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) sb.append(((TextView) v).getText()).append('\n');
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectText(g.getChildAt(i), sb);
        }
    }

    private static View layout(MainActivity a, int width, int height) {
        View root = a.getWindow().getDecorView();
        for (int i = 0; i < 3; i++) {
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, width, height);
        }
        return root;
    }

    private static Button findButton(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                Button found = findButton(g.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void assertTextNotClipped(View v) {
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (t.getLayout() != null && t.getText().length() > 0) {
                int lines = t.getLayout().getLineCount();
                for (int line = 0; line < lines; line++) {
                    assertEquals(0, t.getLayout().getEllipsisCount(line));
                    assertTrue("Text width clipped: " + t.getText(), t.getLayout().getLineMax(line)
                            <= t.getWidth() - t.getCompoundPaddingLeft() - t.getCompoundPaddingRight() + 1);
                }
                assertEquals("Text clipped: " + t.getText(), t.getText().length(), t.getLayout().getLineEnd(lines - 1));
                assertTrue("Text height clipped: " + t.getText(), t.getHeight() - t.getCompoundPaddingTop() - t.getCompoundPaddingBottom() >= t.getLayout().getHeight());
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int edge = 0;
            for (int i = 0; i < g.getChildCount(); i++) {
                View child = g.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE) continue;
                if (g instanceof android.widget.LinearLayout) {
                    boolean vertical = ((android.widget.LinearLayout) g).getOrientation() == android.widget.LinearLayout.VERTICAL;
                    assertTrue("Overlapping views in " + g, (vertical ? child.getTop() : child.getLeft()) >= edge);
                    edge = vertical ? child.getBottom() : child.getRight();
                    assertTrue("Child outside parent " + child, child.getRight() <= g.getWidth()
                            && child.getBottom() <= g.getHeight());
                }
                assertTextNotClipped(child);
            }
        }
    }

    private static void snapshot(View root, String name) throws Exception {
        Bitmap b = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(b));
        File out = new File("build/reports/ui/" + name + ".png");
        out.getParentFile().mkdirs();
        try (FileOutputStream stream = new FileOutputStream(out)) { b.compress(Bitmap.CompressFormat.PNG, 100, stream); }
        b.recycle();
    }
}
