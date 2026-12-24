package com.kungurai.sync;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.ScanFilter;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothLeDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Четыре коротких экрана: связь, записи, журнал, сервер. Вся страница прокручивается. */
@SuppressLint({"MissingPermission", "SetTextI18n"})
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1, REQ_ASSOC = 2;
    private static final int PAGE_SIZE = 20;

    private int ink, muted, primaryColor, onPrimary, surface, low, container, high,
            primaryContainer, secondaryContainer, outlineVariant, error, errorContainer;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private boolean reading;
    private final int[] scrollPositions = new int[4];
    private int tab;
    private int historyLimit = PAGE_SIZE;
    private boolean onlyErrors, showArchive, liveLog, showingHelp, binding;
    private final Set<String> expanded = new HashSet<>();
    private Set<String> retryableFiles = Set.of();

    private ScrollView scroll;
    private LinearLayout content, navigation, latest, recordList, readinessCard, serverStatusCard;
    private TextView status, backgroundReady, sessionSummary, headline, subtitle,
            deviceState, deviceDetail, cloudState, cloudDetail, journal,
            serverSourceChip, serverInfo, serverResult;
    private ProgressBar progress;
    private Button primary, cancel, retry, bind;
    private String renderedRecords = "", renderedLog = "", renderedReadiness = "";

    private final Runnable ticker = new Runnable() {
        @Override public void run() { refresh(); ui.postDelayed(this, 1200); }
    };

    private void palette() {
        int neutral = getColor(android.R.color.system_neutral1_10);
        int accent = getColor(android.R.color.system_accent1_600);
        boolean fallback = Color.alpha(accent) == 0 || Color.luminance(neutral) < .8 || Color.luminance(accent) > .19;
        surface = fallback ? 0xfff6faf8 : neutral;
        primaryColor = fallback ? 0xff006b57 : accent;
        ink = 0xff1b1b1b;
        onPrimary = Color.WHITE;
        muted = blend(surface, ink, .73f);
        low = blend(surface, ink, .035f);
        container = blend(surface, ink, .065f);
        high = blend(surface, ink, .105f);
        outlineVariant = blend(surface, ink, .25f);
        primaryContainer = fallback ? blend(surface, primaryColor, .18f)
                : getColor(android.R.color.system_accent1_100);
        secondaryContainer = fallback ? blend(surface, primaryColor, .14f)
                : getColor(android.R.color.system_accent2_100);
        error = 0xff8c1d18;
        errorContainer = 0xffffdad6;
    }

    private static int blend(int base, int tint, float fraction) {
        return Color.rgb(Math.round(Color.red(base) * (1 - fraction) + Color.red(tint) * fraction),
                Math.round(Color.green(base) * (1 - fraction) + Color.green(tint) * fraction),
                Math.round(Color.blue(base) * (1 - fraction) + Color.blue(tint) * fraction));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        palette();
        if (Store.address(this) != null && !SyncService.isRunning()
                && !getIntent().getBooleanExtra("connection", false)) {
            tab = 1;
        }
        if (state != null) {
            historyLimit = state.getInt("historyLimit", PAGE_SIZE);
            onlyErrors = state.getBoolean("onlyErrors", false);
            showArchive = state.getBoolean("showArchive", false);
            tab = state.getInt("tab", 0);
            liveLog = state.getBoolean("live", false);
            showingHelp = state.getBoolean("help", false);
            int[] saved = state.getIntArray("scroll");
            if (saved != null && saved.length == 4) System.arraycopy(saved, 0, scrollPositions, 0, 4);
        }
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(surface);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            navigation.setPadding(dp(4), dp(4), dp(4), dp(4) + bars.bottom);
            return insets;
        });
        scroll = new ScrollView(this);
        scroll.setTag("page_scroll");
        scroll.setFillViewport(true);
        FrameLayout frame = new FrameLayout(this);
        content = column();
        content.setPadding(dp(16), dp(16), dp(16), dp(24));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        frame.addView(content, cp);
        // В раскрытом Fold строки остаются читабельными, в узком окне всё переносится.
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int width = Math.min(r - l, dp(840));
            if (content.getLayoutParams().width != width) {
                content.getLayoutParams().width = width;
                content.requestLayout();
            }
        });
        scroll.addView(frame);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        navigation = new LinearLayout(this);
        navigation.setPadding(dp(4), dp(4), dp(4), dp(4));
        navigation.setBackgroundColor(container);
        root.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        root.requestApplyInsets();
        showTab(tab, false);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private GradientDrawable surface(int color, int radius, boolean border) {
        return surface(color, radius, border ? outlineVariant : 0);
    }

    private GradientDrawable surface(int color, int radius, int borderColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (borderColor != 0) d.setStroke(dp(1), borderColor);
        return d;
    }

    private TextView text(LinearLayout parent, String value, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setFontFeatureSettings("kern");
        v.setLineSpacing(dp(2), 1);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(8);
        parent.addView(v, p);
        return v;
    }

    private Button button(LinearLayout parent, String label, boolean accent, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(false);
        b.setStateListAnimator(null);
        b.setAllCaps(false);
        b.setTextColor(accent ? onPrimary : ink);
        b.setBackground(ripple(accent ? primaryColor : secondaryContainer, 24, accent ? onPrimary : ink));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        b.setOnClickListener(action);
        // Keep the icon and label together, but let long labels use the whole row.
        b.addOnLayoutChangeListener((view, left, top, right, bottom, ol, ot, or, ob) -> {
            if (b.getCompoundDrawablesRelative()[0] == null || b.getGravity() != Gravity.CENTER) return;
            int group = dp(28) + (int) Math.ceil(b.getPaint().measureText(b.getText().toString()));
            int pad = Math.max(dp(12), (right - left - group) / 2 - dp(2));
            if (b.getPaddingLeft() != pad) b.setPadding(pad, dp(10), pad, dp(10));
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(6); p.bottomMargin = dp(6);
        parent.addView(b, p);
        return b;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = column();
        c.setPadding(dp(16), dp(16), dp(16), dp(8));
        c.setBackground(surface(low, 20, false));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(10); p.bottomMargin = dp(4);
        parent.addView(c, p);
        return c;
    }

    private RippleDrawable ripple(int background, int radius, int tint) {
        return new RippleDrawable(ColorStateList.valueOf((tint & 0xffffff) | 0x30000000),
                surface(background, radius, false), surface(Color.WHITE, radius, false));
    }

    private Drawable icon(int id, int tint) {
        Drawable d = getDrawable(id).mutate();
        d.setTint(tint);
        return d;
    }

    private void leading(TextView v, int id) {
        if (Integer.valueOf(id).equals(v.getTag(R.id.leading_icon))) return;
        v.setTag(R.id.leading_icon, id);
        Drawable d = icon(id, v.getCurrentTextColor());
        d.setBounds(0, 0, dp(20), dp(20));
        v.setCompoundDrawablesRelative(d, null, null, null);
        v.setCompoundDrawablePadding(dp(8));
    }

    private Button tool(LinearLayout row, String label, int id, boolean accent, View.OnClickListener action) {
        Button b = button(row, "", accent, action);
        b.setContentDescription(label);
        b.setTooltipText(label);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setBackground(ripple(accent ? primaryColor : secondaryContainer, 16, b.getCurrentTextColor()));
        b.setCompoundDrawablesWithIntrinsicBounds(null, icon(id, b.getCurrentTextColor()), null, null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
        lp.setMarginStart(dp(8));
        b.setLayoutParams(lp);
        return b;
    }

    private TextView chip(LinearLayout parent, String label, boolean alert) {
        TextView v = text(parent, label, 12, alert ? error : ink, true);
        v.setBackground(surface(alert ? errorContainer : secondaryContainer, 12, false));
        v.setPadding(dp(12), dp(5), dp(12), dp(5));
        v.getLayoutParams().width = -2;
        return v;
    }

    private Switch toggle(LinearLayout parent, String title, boolean checked) {
        Switch sw = new Switch(this);
        sw.setText(title);
        sw.setTextColor(ink);
        sw.setTextSize(15);
        sw.setSwitchPadding(dp(12));
        sw.setSwitchMinWidth(dp(52));
        sw.setMinHeight(dp(48));
        sw.setBackground(ripple(Color.TRANSPARENT, 16, ink));
        int[][] states = {{android.R.attr.state_checked}, {}};
        GradientDrawable track = surface(high, 16, false);
        track.setSize(dp(52), dp(32));
        track.setPadding(dp(4), dp(4), dp(4), dp(4));
        sw.setTrackDrawable(track);
        sw.setTrackTintList(new ColorStateList(states, new int[]{primaryColor, outlineVariant}));
        GradientDrawable thumb = surface(ink, 12, false);
        thumb.setSize(dp(22), dp(22));
        sw.setThumbDrawable(new InsetDrawable(thumb, 0, dp(5), 0, dp(5)));
        sw.setThumbTintList(new ColorStateList(states, new int[]{onPrimary, muted}));
        sw.setChecked(checked);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(4); p.bottomMargin = dp(4);
        parent.addView(sw, p);
        return sw;
    }

    private EditText field(LinearLayout parent, String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(15);
        e.setTextColor(ink);
        e.setHintTextColor(muted);
        e.setSingleLine(true);
        e.setMinHeight(dp(52));
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        e.setBackground(surface(surface, 12, true));
        e.setInputType(InputType.TYPE_CLASS_TEXT | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS : InputType.TYPE_TEXT_VARIATION_URI));
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(12);
        parent.addView(e, p);
        return e;
    }

    private void showTab(int target, boolean save) {
        int previous = tab;
        if (save) scrollPositions[tab] = scroll.getScrollY();
        tab = target;
        content.removeAllViews();
        content.setFocusableInTouchMode(false);
        navigation.removeAllViews();
        status = backgroundReady = sessionSummary = headline = subtitle = deviceState = deviceDetail = null;
        cloudState = cloudDetail = journal = serverSourceChip = serverInfo = serverResult = null;
        progress = null;
        primary = cancel = retry = bind = null;
        latest = recordList = readinessCard = serverStatusCard = null;
        renderedRecords = ""; renderedLog = ""; renderedReadiness = "";

        text(content, "KUNGURAI SYNC", 12, primaryColor, true).setLetterSpacing(.14f);
        String[] names = {"Связь", "Записи", "Журнал", "Сервер"};
        int[] icons = {R.drawable.ic_link, R.drawable.ic_wave, R.drawable.ic_log, R.drawable.ic_server};
        int pillWidth = getResources().getConfiguration().screenWidthDp < 360 ? dp(52) : dp(60);
        for (int i = 0; i < names.length; i++) {
            final int dest = i;
            Button item = new Button(this);
            item.setText(names[i]);
            item.setAllCaps(false);
            item.setSingleLine(false);
            item.setTextSize(12);
            item.setMinWidth(0);
            item.setMinimumWidth(0);
            item.setSelected(tab == i);
            item.setTextColor(tab == i ? ink : muted);
            item.setStateListAnimator(null);
            item.setBackground(ripple(Color.TRANSPARENT, 24, ink));
            LayerDrawable pill = new LayerDrawable(new Drawable[]{
                    surface(tab == i ? secondaryContainer : Color.TRANSPARENT, 16, false),
                    icon(icons[i], item.getCurrentTextColor())});
            pill.setLayerSize(0, pillWidth, dp(32));
            pill.setLayerGravity(1, Gravity.CENTER);
            item.setCompoundDrawablesWithIntrinsicBounds(null, pill, null, null);
            item.setCompoundDrawablePadding(dp(4));
            item.setMinHeight(dp(68));
            item.setPadding(dp(2), dp(8), dp(2), dp(8));
            if (previous != tab && i == tab) {
                item.setAlpha(.65f);
                item.animate().alpha(1f).setDuration(160).start();
            }
            item.setContentDescription(names[i] + (tab == i ? ", выбран раздел" : ""));
            item.setOnClickListener(v -> {
                if (dest == tab) {
                    scroll.smoothScrollTo(0, 0);
                    return;
                }
                showTab(dest, true);
            });
            navigation.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
        if (tab == 0) connectionPage();
        else if (tab == 1) recordsPage();
        else if (tab == 2) journalPage();
        else serverPage();
        refresh();
        scroll.post(() -> scroll.scrollTo(0, scrollPositions[tab]));
    }

    private void connectionPage() {
        LinearLayout hero = card(content);
        hero.setBackground(surface(primaryContainer, 24, false));
        status = chip(hero, "Связь", false);
        status.setBackground(surface(surface, 12, false));
        int headlineSize = getResources().getConfiguration().screenWidthDp < 360
                || getResources().getConfiguration().screenHeightDp < 500 ? 22 : 28;
        headline = text(hero, "Связь с Capsule", headlineSize, ink, true);
        subtitle = text(hero, "", 14, ink, false);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setContentDescription("Идёт синхронизация");
        progress.setTag("sync_progress");
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(primaryColor));
        progress.setVisibility(View.GONE);
        hero.addView(progress, new LinearLayout.LayoutParams(-1, dp(12)));
        primary = button(hero, "Синхронизировать", true, v -> synchronize());
        leading(primary, R.drawable.ic_sync);
        primary.setTag("primary_sync");
        cancel = button(hero, "Остановить подключение", false, v -> SyncService.cancel(this));
        cancel.setBackground(ripple(surface, 24, ink));
        cancel.setTag("cancel_sync");
        cancel.setVisibility(View.GONE);
        backgroundReady = text(hero, "Автоприём включён", 12, ink, true);
        backgroundReady.setTag("background_ready");
        backgroundReady.setVisibility(View.GONE);
        leading(backgroundReady, R.drawable.ic_check);

        readinessCard = column();
        readinessCard.setTag("readiness_card");
        readinessCard.setPadding(dp(18), dp(16), dp(18), dp(12));
        readinessCard.setBackground(surface(errorContainer, 20, false));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = dp(8); rp.bottomMargin = dp(4);
        content.addView(readinessCard, rp);
        readinessCard.setVisibility(View.GONE);

        LinearLayout path = column();
        // Две колонки только когда ширины достаточно с учётом размера шрифта.
        boolean wide = getResources().getConfiguration().screenWidthDp >= 680
                && getResources().getConfiguration().fontScale <= 1.3f;
        if (wide) path.setOrientation(LinearLayout.HORIZONTAL);
        content.addView(path);
        LinearLayout device = card(path);
        leading(text(device, "Capsule → Телефон", 16, ink, true), R.drawable.ic_bluetooth);
        deviceState = chip(device, "", false);
        deviceDetail = text(device, "", 14, muted, false);
        LinearLayout cloud = card(path);
        leading(text(cloud, "Телефон → Сервер", 16, ink, true), R.drawable.ic_cloud);
        cloudState = chip(cloud, "", false);
        cloudDetail = text(cloud, "", 14, muted, false);
        if (wide) {
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, -2, 1); a.setMargins(0, dp(10), dp(6), dp(4));
            LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, -2, 1); b.setMargins(dp(6), dp(10), 0, dp(4));
            device.setLayoutParams(a); cloud.setLayoutParams(b);
        }
        retry = button(content, "Повторить отправку записей с ошибкой", false, v -> retryUploads(retryableFiles));

        LinearLayout automatic = card(content);
        text(automatic, "Автоприём и справка", 16, ink, true);
        Switch auto = toggle(automatic, "Автоприём с Capsule", DeviceLink.automatic(this));
        auto.setOnCheckedChangeListener((v, checked) -> {
            Store.prefs(this).edit().putBoolean("auto_sync", checked).apply();
            DeviceLink.observe(this);
            refresh();
            Store.log(this, "Автоприём с Capsule: " + (checked ? "включён" : "выключен"));
        });
        text(automatic, "После записи Capsule пробует Wi-Fi. Если остались файлы, двойной клик WAKE открывает Bluetooth-окно на 90 секунд в фоне.", 14, muted, false);
        button(automatic, showingHelp ? "Скрыть справку" : "Подключение и настройки", false, v -> {
            showingHelp = !showingHelp;
            showTab(0, true);
        });
        if (showingHelp) {
            LinearLayout help = card(content);
            text(help, "Передача продлевает окно связи. Даже при отключённом автоприёме Android повторит отправку сохранённых файлов, когда появится интернет.", 14, muted, false);
            text(help, "Если Capsule не отвечает", 18, ink, true);
            text(help, "После записи Capsule сам пробует Wi-Fi. Если связи нет, он повторяет попытки после пробуждения.\n\nРазреши Bluetooth и автоприём здесь. Для первого подключения или проверки сделай на Capsule двойной клик WAKE — откроется Bluetooth-окно на 90 секунд.\n\nТелефон не может разбудить выключенный Capsule; он подключится в следующем окне связи.", 14, muted, false);
            bind = button(help, Store.address(this) == null ? "Подключить Capsule" : "Обновить привязку", false, v -> associate());
            button(help, "Разрешения приложения", false, v -> openAppDetails());
            button(help, "Фоновая работа и батарея", false, v -> openBatterySettings());
            String host = Store.serverUrl(this);
            text(help, "Версия " + BuildConfig.VERSION_NAME + " · сервер: " + safeHost(host), 12, muted, false);
        }
    }

    private void recordsPage() {
        text(content, "Записи", 26, ink, true);
        latest = column();
        content.addView(latest);
        sessionSummary = text(content, "", 13, muted, false);
        sessionSummary.setTag("session_summary");
        recordList = column();
        content.addView(recordList);
    }

    private void journalPage() {
        text(content, "Журнал", 28, ink, true);
        text(content, "Копирование и отправка включают весь журнал. Ключ доступа скрыт.", 14, muted, false);
        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        content.addView(tools, new LinearLayout.LayoutParams(-1, -2));
        tool(tools, "Копировать", R.drawable.ic_copy, true, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("KungurAI Sync", diagnosticLog()));
            Toast.makeText(this, "Журнал скопирован", Toast.LENGTH_SHORT).show();
        }).setTag("copy_log");
        tool(tools, "Поделиться", R.drawable.ic_share, false, v -> {
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, diagnosticLog())
                    .putExtra(Intent.EXTRA_SUBJECT, "KungurAI Sync · журнал");
            startActivity(Intent.createChooser(send, "Поделиться журналом"));
        });
        tool(tools, "Обновить", R.drawable.ic_sync, false, v -> renderLog());
        tool(tools, "Очистить", R.drawable.ic_delete, false, v -> new AlertDialog.Builder(this)
                .setTitle("Очистить журнал?").setMessage("Удалятся только события журнала. Ошибки отправки можно убрать в архив в разделе «Записи».")
                .setNegativeButton("Отмена", null).setPositiveButton("Очистить", (d, w) -> { Store.clearLog(this); renderLog(); }).show());
        Switch live = toggle(content, "Автообновление", liveLog);
        live.setOnCheckedChangeListener((v, checked) -> { liveLog = checked; if (checked) renderLog(); });
        LinearLayout box = card(content);
        journal = text(box, "", 12, ink, false);
        journal.setTag("journal_text");
        journal.setTypeface(Typeface.MONOSPACE);
        journal.setTextIsSelectable(true);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        renderLog();
    }

    private void serverPage() {
        text(content, "Сервер", 28, ink, true);
        text(content, "Адрес вашего сервера KungurAI и ключ доступа (arc_pat_…). Их можно ввести здесь или получить от Capsule по Bluetooth. Введённое вручную важнее.", 14, muted, false);

        serverStatusCard = card(content);
        leading(text(serverStatusCard, "Текущее подключение", 16, ink, true), R.drawable.ic_server);
        serverSourceChip = chip(serverStatusCard, "", false);
        serverInfo = text(serverStatusCard, "", 14, ink, false);
        serverInfo.setTag("server_info");

        LinearLayout form = card(content);
        leading(text(form, "Адрес сервера", 14, ink, true), R.drawable.ic_link);
        EditText url = field(form, "https://notes.example.org", false);
        url.setTag("server_url");
        url.setText(Store.manualUrl(this));

        leading(text(form, "Ключ доступа", 14, ink, true), R.drawable.ic_lock);
        String savedKey = Store.manualKey(this);
        EditText key = field(form, savedKey.isEmpty() ? "arc_pat_…" : "Сохранён " + maskKey(savedKey), true);
        key.setTag("server_key");

        Switch http = toggle(form, "Разрешить HTTP для любого адреса", Store.allowHttp(this));
        http.setTag("allow_http");
        text(form, "Без этой опции HTTP работает только в локальной сети (192.168.x.x, 10.x.x.x, localhost, .local). Для остальных адресов используйте HTTPS: ключ при HTTP передаётся открытым текстом.", 13, muted, false);

        Button saveBtn = button(form, "Сохранить", true, v -> {
            String validation = Store.saveManual(this, url.getText().toString(), key.getText().toString(), http.isChecked());
            if (validation != null) {
                showServerResult(validation, true);
                return;
            }
            Store.log(this, "Настройки сервера сохранены вручную");
            url.setText(Store.manualUrl(this));
            key.setText("");
            String updatedKey = Store.manualKey(this);
            key.setHint(updatedKey.isEmpty() ? "arc_pat_…" : "Сохранён " + maskKey(updatedKey));
            showServerResult("Сохранено", false);
            renderServerInfo();
            SyncTileService.requestUpdate(this);
            kickUploads();
        });
        leading(saveBtn, R.drawable.ic_check);
        saveBtn.setTag("server_save");

        Button checkBtn = button(form, "Проверить сервер", false, v -> {
            showServerResult("Проверяем…", false);
            Context app = getApplicationContext();
            new Thread(() -> {
                String result = Uploader.checkServer(app);
                boolean isErr = !result.startsWith("Сервер доступен, ключ принят")
                        && !result.equals("Сервер доступен. Ключ доступа не задан");
                ui.post(() -> { if (serverResult != null) showServerResult(result, isErr); });
            }, "kungur-server-check").start();
        });
        leading(checkBtn, R.drawable.ic_cloud);
        checkBtn.setTag("server_check");

        serverResult = text(form, "", 14, ink, false);
        serverResult.setTag("server_result");
        serverResult.setPadding(dp(12), dp(10), dp(12), dp(10));
        serverResult.setVisibility(View.GONE);

        Button resetBtn = button(content, "Сбросить ручные настройки", false, v -> new AlertDialog.Builder(this)
                .setTitle("Сбросить настройки сервера?")
                .setMessage("Будут использоваться адрес и ключ, полученные от Capsule. Записи в очереди останутся.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сбросить", (d, w) -> {
                    Store.clearManual(this);
                    Store.log(this, "Ручные настройки сервера сброшены");
                    SyncTileService.requestUpdate(this);
                    showTab(3, false);
                }).show());
        resetBtn.setBackground(ripple(Color.TRANSPARENT, 24, ink));
        resetBtn.setTextColor(muted);

        content.setFocusableInTouchMode(true);
        content.requestFocus();
        renderServerInfo();
    }

    private void showServerResult(String message, boolean alert) {
        if (serverResult == null) return;
        serverResult.setText(message);
        if (message == null || message.isEmpty()) {
            serverResult.setVisibility(View.GONE);
            return;
        }
        serverResult.setVisibility(View.VISIBLE);
        serverResult.setTextColor(alert ? error : ink);
        serverResult.setBackground(surface(alert ? errorContainer : secondaryContainer, 12, false));
    }

    private void renderServerInfo() {
        if (serverInfo == null) return;
        String source = Store.serverSource(this);
        String url = Store.serverUrl(this).trim(), key = Store.apiKey(this);
        boolean configured = !"none".equals(source);
        if (serverStatusCard != null) {
            serverStatusCard.setBackground(surface(configured ? primaryContainer : low, 20, false));
        }
        if (serverSourceChip != null) {
            String chipText = "manual".equals(source) ? "Введено вручную"
                    : "device".equals(source) ? "От Capsule" : "Не настроен";
            serverSourceChip.setText(chipText);
            serverSourceChip.setTextColor(configured ? ink : error);
            serverSourceChip.setBackground(surface(configured ? surface : errorContainer, 12, false));
            serverSourceChip.setTag(R.id.leading_icon, null);
            leading(serverSourceChip, "manual".equals(source) ? R.drawable.ic_check
                    : "device".equals(source) ? R.drawable.ic_bluetooth : R.drawable.ic_warning);
        }
        serverInfo.setText("Источник: " + ("manual".equals(source) ? "введено вручную"
                : "device".equals(source) ? "получено от Capsule" : "не настроен")
                + "\nАдрес: " + (url.isEmpty() ? "не задан" : url)
                + "\nКлюч: " + maskKey(key));
    }

    private static String maskKey(String key) {
        if (key == null || key.isEmpty()) return "не задан";
        return key.length() >= 16 ? "••••" + key.substring(key.length() - 4) : "••••";
    }

    private void refresh() {
        if (reading || disk.isShutdown()) return;
        reading = true;
        boolean history = tab == 1;
        disk.execute(() -> {
            try {
                List<JSONObject> items = Store.items(this);
                Set<String> retryable = new HashSet<>();
                for (JSONObject item : items) {
                    if (Store.canRetry(this, item)) retryable.add(item.optString("n"));
                }
                String fingerprint = history ? items.toString() + retryable : "";
                ui.post(() -> {
                    reading = false;
                    if (isDestroyed()) return;
                    if (tab == 1 && !history) { refresh(); return; }
                    retryableFiles = retryable;
                    renderState(items, fingerprint);
                });
            } catch (RuntimeException e) {
                ui.post(() -> {
                    reading = false;
                    TextView message = tab == 1 ? sessionSummary : subtitle;
                    if (message != null) {
                        message.setText("Не удалось прочитать очередь. Записи не удалены.");
                        message.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void renderState(List<JSONObject> items, String fingerprint) {
        int queued = 0, done = 0, errors = 0;
        for (JSONObject it : items) {
            if (Store.archived(it)) continue;
            String st = it.optString("state");
            if (Store.receipt(it)) done++;
            else if ("error".equals(st)) errors++;
            else queued++;
        }
        if (retry != null) retry.setVisibility(!retryableFiles.isEmpty() ? View.VISIBLE : View.GONE);
        if (tab == 0) {
            boolean paired = Store.address(this) != null, active = SyncService.isRunning();
            boolean associated = paired && DeviceLink.associated(this);
            String phase = SyncService.phase;
            boolean offline = queued > 0 && !online();
            boolean serverEmpty = Store.serverUrl(this).trim().isEmpty();
            renderReadiness(paired, associated);
            boolean attention = errors > 0 || readinessCard.getVisibility() == View.VISIBLE
                    || "error".equals(phase) || (queued > 0 && serverEmpty);
            boolean canSync = paired && DeviceLink.permitted(this) && DeviceLink.enabled(this);
            status.setText(active ? "Синхронизация" : !paired ? "Первый запуск" : attention ? "Нужно внимание"
                    : offline ? "Ждём сеть" : "unavailable".equals(phase) ? "Ждём Capsule"
                    : !DeviceLink.automatic(this) ? "Вручную" : "Готово");
            leading(status, active ? R.drawable.ic_sync : !paired ? R.drawable.ic_bluetooth
                    : attention ? R.drawable.ic_warning : offline ? R.drawable.ic_cloud
                    : "unavailable".equals(phase) ? R.drawable.ic_bluetooth : R.drawable.ic_check);
            progress.setVisibility(active ? View.VISIBLE : View.GONE);
            headline.setText(active ? ("cloud".equals(phase) ? "Отправляем на сервер" : "Связь с Capsule")
                    : !paired ? "Подключи Capsule" : errors > 0 ? "Проверь записи"
                    : queued > 0 ? "Записи на телефоне" : "Связь с Capsule");
            subtitle.setText(active ? SyncService.status : !paired
                    ? "Сделай на Capsule двойной клик WAKE — откроется Bluetooth-окно на 90 секунд."
                    : "unavailable".equals(phase) || "error".equals(phase) || "done".equals(phase) ? SyncService.status
                    : !DeviceLink.automatic(this) ? "Автоприём выключен. Для передачи сделай двойной клик WAKE на Capsule."
                    : "Телефон заберёт записи, когда Capsule выйдет на связь.");
            primary.setText(!paired ? "Подключить Capsule" : !DeviceLink.permitted(this) ? "Разрешить Bluetooth"
                    : !DeviceLink.enabled(this) ? "Включить Bluetooth" : active ? "Синхронизация идёт…" : "Синхронизировать");
            leading(primary, canSync ? R.drawable.ic_sync : R.drawable.ic_bluetooth);
            primary.setEnabled(!active && !binding);
            primary.setVisibility(active ? View.GONE : View.VISIBLE);
            cancel.setVisibility(active ? View.VISIBLE : View.GONE);
            cancel.setText("cloud".equals(phase) ? "Остановить синхронизацию" : "Остановить подключение");

            deviceState.setText(active && !"cloud".equals(phase) ? ("receiving".equals(phase) ? "Принимаем записи" : "Подключаемся")
                    : paired ? (associated ? "Capsule привязан" : "Нужно обновить привязку") : "Не подключён");
            long last = Store.prefs(this).getLong("last_link_ok", 0);
            deviceDetail.setText(!paired ? "Первое подключение: двойной клик WAKE на Capsule, затем «Подключить Capsule»."
                    : active && !"cloud".equals(phase) ? SyncService.status
                    : (DeviceLink.automatic(this) ? "Автоприём включён." : "Подключение вручную.")
                    + (last > 0 ? "\nПоследний сеанс: " + RecordingHistory.date(last) : ""));
            String presence = Store.prefs(this).getString("presence_error", "");
            if (!presence.isEmpty()) deviceDetail.append("\n" + presence);

            boolean cloudAlert = errors > 0 || (queued > 0 && serverEmpty);
            cloudState.setTextColor(cloudAlert ? error : ink);
            cloudState.setBackground(surface(cloudAlert ? errorContainer : secondaryContainer, 12, false));
            cloudState.setText(Uploader.isRunning() ? "Отправляем" : errors > 0 ? "Есть ошибки" : queued > 0
                    ? (serverEmpty ? "Нет адреса сервера" : online() ? "В очереди: " + queued : "Ждём интернет")
                    : done > 0 ? "Принято сервером: " + done
                    : serverEmpty ? "Сервер не задан" : "Очередь пуста");
            cloudDetail.setText(Uploader.isRunning() ? Uploader.status : queued > 0
                    ? (serverEmpty ? "На телефоне сохранено: " + queued + ". Укажите адрес в разделе «Сервер» или получите его от Capsule."
                    : "На телефоне сохранено: " + queued + ". Отправка повторится автоматически. Capsule для этого не нужен.")
                    : errors > 0 ? "Проверь причину в разделе «Записи»."
                    : serverEmpty ? "Укажите адрес сервера в разделе «Сервер» или получите его от Capsule по Bluetooth."
                    : "Сервер: " + safeHost(Store.serverUrl(this)) + ". Новые записи отправятся автоматически.");
        } else if (tab == 1) {
            long last = Store.prefs(this).getLong("last_link_ok", 0);
            int confirmed = Store.prefs(this).getInt("last_link_confirmed", -1);
            String link = last > 0 ? "Связь с Capsule  ·  " + RecordingHistory.date(last)
                    + (confirmed == 0 ? "\nНа момент связи файлов к передаче не было." : "") : "";
            sessionSummary.setText(SyncService.isRunning() ? SyncService.status : link);
            sessionSummary.setVisibility(sessionSummary.length() == 0 ? View.GONE : View.VISIBLE);
            if (!fingerprint.equals(renderedRecords)) {
                renderedRecords = fingerprint;
                renderHistory(RecordingHistory.group(items));
            }
        } else if (tab == 2 && liveLog) {
            renderLog();
        } else if (tab == 3) {
            renderServerInfo();
        }
    }

    private void renderReadiness(boolean paired, boolean associated) {
        if (readinessCard == null) return;
        boolean permitted = DeviceLink.permitted(this);
        boolean enabled = DeviceLink.enabled(this);
        boolean batteryOk = DeviceLink.batteryUnrestricted(this);
        boolean notifyOk = DeviceLink.notificationsAllowed(this);
        boolean lostAssoc = paired && permitted && !associated;
        boolean btOff = permitted && !enabled;

        String fingerprint = DeviceLink.automatic(this) + ":" + paired + ":" + permitted + ":"
                + btOff + ":" + lostAssoc + ":" + batteryOk + ":" + notifyOk;
        if (fingerprint.equals(renderedReadiness)) return;
        renderedReadiness = fingerprint;
        readinessCard.removeAllViews();

        List<String> issues = new ArrayList<>();
        List<String> buttonLabels = new ArrayList<>();
        List<View.OnClickListener> actions = new ArrayList<>();

        if (!permitted) {
            issues.add("Нет разрешения на устройства поблизости (Bluetooth)");
            buttonLabels.add("Разрешить Bluetooth");
            actions.add(v -> requestPerms());
        } else if (btOff) {
            issues.add("Bluetooth на телефоне выключен");
            buttonLabels.add("Включить Bluetooth");
            actions.add(v -> startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)));
        }
        if (lostAssoc) {
            issues.add("Системная привязка Capsule потеряна — автоподключение не сработает");
            buttonLabels.add("Обновить привязку");
            actions.add(v -> associate());
        }
        if (!batteryOk) {
            issues.add("Батарея ограничена системой — выберите в настройках приложения «Батарея → Без ограничений»");
            buttonLabels.add("Батарея → Без ограничений");
            actions.add(v -> openBatterySettings());
        }
        if (!notifyOk) {
            issues.add("Уведомления выключены — Android может ограничивать фоновую передачу");
            buttonLabels.add("Включить уведомления");
            actions.add(v -> openNotificationSettings());
        }

        boolean automatic = DeviceLink.automatic(this);
        backgroundReady.setVisibility(issues.isEmpty() && associated ? View.VISIBLE : View.GONE);
        backgroundReady.setText(automatic ? "Автоприём включён" : "Автоприём выключен");
        leading(backgroundReady, automatic ? R.drawable.ic_check : R.drawable.ic_bluetooth);
        if (!paired || issues.isEmpty()) {
            readinessCard.setVisibility(View.GONE);
            return;
        }
        readinessCard.setVisibility(View.VISIBLE);
        leading(text(readinessCard, "Готовность автоприёма", 16, error, true), R.drawable.ic_warning);
        for (int i = 0; i < issues.size(); i++) {
            text(readinessCard, issues.get(i), 14, ink, false);
            Button fix = button(readinessCard, buttonLabels.get(i), false, actions.get(i));
            fix.setTextColor(error);
            fix.setBackground(ripple(Color.TRANSPARENT, 12, error));
            fix.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            fix.setPadding(0, dp(4), 0, dp(4));
            leading(fix, R.drawable.ic_link);
            fix.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void openAppDetails() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void openBatterySettings() {
        // Прямой переход в карточку приложения (например, «Батарея → Без ограничений»).
        openAppDetails();
    }

    private void openNotificationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (RuntimeException e) {
            openAppDetails();
        }
    }

    private void switchHistory(List<RecordingHistory.Entry> history, boolean errors, boolean archive) {
        onlyErrors = errors;
        showArchive = archive;
        historyLimit = PAGE_SIZE;
        renderHistory(history);
        scroll.scrollTo(0, 0);
    }

    private void changeArchive(List<RecordingHistory.Entry> entries, boolean archive) {
        List<JSONObject> selected = new ArrayList<>();
        for (RecordingHistory.Entry entry : entries) {
            for (JSONObject p : entry.parts) {
                if ("error".equals(p.optString("state")) && Store.archived(p) != archive) selected.add(p);
            }
        }
        disk.execute(() -> {
            int changed = 0;
            try {
                changed = Store.setArchived(this, selected, archive);
            } catch (Exception e) {
                Store.log(this, "Не удалось обновить архив ошибок");
            }
            try { Notify.summary(this, true); } catch (RuntimeException ignored) { }
            SyncTileService.requestUpdate(this);
            String message = changed != selected.size() ? "Часть записей изменилась или недоступна. Проверь список."
                    : archive ? "Ошибки перенесены в архив" : "Ошибки возвращены в «Записи»";
            ui.post(() -> {
                if (isDestroyed()) return;
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                if (!archive && tab == 1 && showArchive) {
                    showArchive = false;
                    renderedRecords = "";
                    scroll.scrollTo(0, 0);
                }
                refresh();
            });
        });
    }

    private void renderHistory(List<RecordingHistory.Entry> history) {
        latest.removeAllViews();
        recordList.removeAllViews();
        int errors = 0, archived = 0, visible = 0;
        for (RecordingHistory.Entry e : history) {
            if (e.failed) errors++;
            if (e.hasArchived) archived++;
            if (!e.archivedOnly()) visible++;
        }
        if (errors == 0) onlyErrors = false;
        if (archived == 0) showArchive = false;
        String scope = "Здесь только передачи через телефон. Записи, отправленные напрямую по Wi-Fi, смотри на сервере.";
        if (history.isEmpty()) {
            LinearLayout empty = card(recordList);
            leading(text(empty, "Телефон пока не получал записей", 19, ink, true), R.drawable.ic_wave);
            text(empty, "Capsule мог отправить запись на сервер напрямую по Wi-Fi. Проверь веб-интерфейс сервера или microSD Capsule.", 15, muted, false);
            button(empty, Store.address(this) == null ? "Подключить Capsule" : "Проверить связь", true, v -> showTab(0, true));
            return;
        }
        if (onlyErrors || showArchive) {
            Button back = button(recordList, "Показать все записи", false, v -> switchHistory(history, false, false));
            back.setTag("record_filter");
            leading(back, R.drawable.ic_wave);
            if (showArchive) {
                text(recordList, "Архив ошибок", 19, ink, true);
                text(recordList, "Эти ошибки скрыты из общего списка. Верни запись из архива, чтобы повторить отправку.", 14, muted, false);
            } else if (errors > 1) {
                int count = errors;
                button(recordList, "Все ошибки в архив", false, v -> new AlertDialog.Builder(this)
                        .setTitle("Убрать все ошибки в архив?")
                        .setMessage("Записей с ошибками: " + count + ". Они исчезнут из списка ошибок и уведомлений. "
                                + "Аудио останется на месте. Записи можно вернуть из архива. Отправки в очереди продолжатся.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("В архив", (d, w) -> changeArchive(history, true)).show());
            }
        } else {
            if (errors > 0 && visible > 1) {
                Button filter = button(recordList, "Показать ошибки · " + errors, false, v -> switchHistory(history, true, false));
                filter.setTag("record_filter");
                leading(filter, R.drawable.ic_warning);
            }
            if (visible == 0) text(recordList, "Все записи с ошибками в архиве", 16, ink, true);
            if (archived > 0) button(recordList, "Архив ошибок · " + archived, false, v -> switchHistory(history, false, true));
            text(recordList, scope, 13, muted, false);
        }
        int shown = 0;
        for (RecordingHistory.Entry e : history) {
            if (showArchive ? !e.hasArchived : onlyErrors ? !e.failed : e.archivedOnly()) continue;
            if (shown == historyLimit) {
                button(recordList, "Показать ещё", false, v -> {
                    historyLimit += PAGE_SIZE;
                    renderHistory(history);
                });
                break;
            }
            if (shown == 1 && !onlyErrors && !showArchive) text(recordList, "Ранее", 18, ink, true);
            renderRecord(e, shown++ == 0 && !onlyErrors && !showArchive);
        }
        text(recordList, "Время по телефону. Подтверждение сервера означает приём файла. Обработка может продолжаться.", 13, muted, false);
    }

    private void renderRecord(RecordingHistory.Entry e, boolean first) {
        LinearLayout c = card(first ? latest : recordList);
        c.setTag(first ? "latest_record" : "record");
        if (first) c.setBackground(surface(primaryContainer, 20, false));
        leading(text(c, e.title(), 18, ink, true), R.drawable.ic_wave);
        text(c, e.start > 0 ? "Начало  " + RecordingHistory.date(e.start) : "Время записи неизвестно", 15, ink, false);
        if (e.meeting && (e.total != 1 || !e.complete)) {
            String count = e.total >= e.parts.size() ? e.parts.size() + " из " + e.total : String.valueOf(e.parts.size());
            text(c, "Получено частей: " + count + (!e.complete && e.total <= e.parts.size() ? " · нет полной сводки" : ""), 14, ink, false);
        }
        if (e.got > 0) text(c, (e.parts.size() > 1 ? "Последняя часть  " : "На телефоне  ")
                + RecordingHistory.event(e.got, e.start), 14, muted, false);
        boolean failed = e.failed && !showArchive;
        String label = showArchive ? "В архиве · нет подтверждения" : e.status();
        if (!showArchive && !failed && !e.pending && e.sent > 0) label += "  " + RecordingHistory.event(e.sent, e.start);
        TextView badge = chip(c, label, failed);
        badge.setTextSize(14);
        if (!failed) badge.setBackground(surface(first ? surface : secondaryContainer, 12, false));
        leading(badge, showArchive ? R.drawable.ic_log : failed ? R.drawable.ic_warning : e.pending ? R.drawable.ic_sync : R.drawable.ic_check);
        if (showArchive || failed || e.pending) {
            for (JSONObject p : e.parts) {
                if (Store.archived(p) != showArchive || (failed && !"error".equals(p.optString("state")))) continue;
                String reason = uploadReason(p);
                if (!Store.receipt(p) && !reason.isEmpty()) {
                    text(c, partLabel(p) + reason, 14, failed ? error : muted, false);
                    String retryInfo = retryInfo(p);
                    if (!retryInfo.isEmpty()) text(c, retryInfo, 14, ink, false);
                    break;
                }
            }
        }
        if (showArchive) {
            button(c, "Вернуть из архива", false, v -> changeArchive(List.of(e), false));
        } else if (failed) {
            Set<String> names = new HashSet<>();
            for (JSONObject p : e.parts) {
                if (retryableFiles.contains(p.optString("n"))) names.add(p.optString("n"));
            }
            if (!names.isEmpty()) button(c, "Повторить отправку", false, v -> retryUploads(names));
            else text(c, "Повтор с телефона недоступен. Проверь оригинал на Capsule.", 14, muted, false);
            button(c, "Убрать в архив", false, v -> changeArchive(List.of(e), true));
        }
        Button toggle = button(c, "Подробнее", false, null);
        toggle.setBackground(ripple(Color.TRANSPARENT, 12, ink));
        toggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        toggle.setPadding(0, 0, 0, 0);
        LinearLayout details = column();
        c.addView(details);
        Runnable update = () -> {
            boolean open = expanded.contains(e.key);
            toggle.setText(open ? "Скрыть детали" : "Подробнее");
            leading(toggle, open ? R.drawable.ic_up : R.drawable.ic_down);
            details.setVisibility(open ? View.VISIBLE : View.GONE);
            if (!open || details.getChildCount() != 0) return;
            for (JSONObject p : e.parts) {
                long seconds = p.optLong("d");
                text(details, partLabel(p) + p.optString("n"), 13, ink, true);
                text(details, (seconds > 0 ? RecordingHistory.duration(seconds) + "  ·  " : "")
                        + android.text.format.Formatter.formatFileSize(this, p.optLong("sz")), 13, muted, false);
                if (p.optLong("got") > 0) text(details, "Получено " + RecordingHistory.date(p.optLong("got")), 13, ink, false);
                if (Store.receipt(p)) text(details, "Сервер принял " + RecordingHistory.date(p.optLong("sent")), 13, ink, false);
                else {
                    String reason = uploadReason(p);
                    if (reason.isEmpty()) reason = "uploading".equals(p.optString("state"))
                            ? "Отправляется на сервер" : "Нет подтверждения сервера";
                    text(details, (Store.archived(p) ? "В архиве · " : "") + reason, 13, ink, false);
                    String retryInfo = retryInfo(p);
                    if (!retryInfo.isEmpty()) text(details, retryInfo, 13, ink, false);
                }
            }
        };
        toggle.setOnClickListener(v -> {
            if (!expanded.add(e.key)) expanded.remove(e.key);
            update.run();
        });
        update.run();
    }

    private static String uploadReason(JSONObject p) {
        String reason = p.optString("error", p.optString("last_error"));
        if (p.optInt("code") == 502 && "queued".equals(p.optString("state"))
                && (reason.isEmpty() || reason.startsWith("Сервер временно недоступен")))
            return UploadPolicy.httpError(502);
        return reason;
    }

    private static String retryInfo(JSONObject p) {
        if (!"queued".equals(p.optString("state")) || p.optLong("nextAttempt") <= 0) return "";
        String http = p.optInt("code") > 0 ? "HTTP " + p.optInt("code") + "  ·  " : "";
        return http + "Попыток: " + p.optInt("attempts") + "\nАвтоповтор не раньше "
                + RecordingHistory.event(p.optLong("nextAttempt"), p.optLong("got"));
    }

    private static String partLabel(JSONObject p) {
        return "meeting".equals(p.optString("t")) && p.optInt("si", -1) >= 0
                ? "Часть " + (p.optInt("si") + 1) + " · " : "";
    }

    private void renderLog() {
        if (journal == null) return;
        String value = Store.logTail(this, 200);
        if (value.isEmpty()) value = "Пока нет событий.";
        if (!value.equals(renderedLog)) { journal.setText(value); renderedLog = value; }
    }

    private String diagnosticLog() {
        return "KungurAI Sync " + BuildConfig.VERSION_NAME + "\nAndroid " + android.os.Build.VERSION.RELEASE
                + " · " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + "\nBluetooth: " + (DeviceLink.enabled(this) ? "включён" : "нет доступа / выключен")
                + "\nCDM-привязка: " + (Store.address(this) == null ? "не задана" : DeviceLink.associated(this) ? "активна" : "потеряна")
                + "\nБатарея без ограничений: " + DeviceLink.batteryUnrestricted(this)
                + "\nУведомления: " + DeviceLink.notificationsAllowed(this)
                + "\nАвтоприём: " + DeviceLink.automatic(this)
                + "\nИсточник сервера: " + Store.serverSource(this)
                + "\n\n" + Store.exportLog(this);
    }

    private static String safeHost(String value) {
        try { String host = Uri.parse(value).getHost(); return host == null ? "не задан" : host; }
        catch (RuntimeException e) { return "не настроен"; }
    }

    private boolean online() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
        return n != null && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private void synchronize() {
        kickUploads();
        if (Store.address(this) == null) { associate(); return; }
        if (!DeviceLink.permitted(this)) { requestPerms(); return; }
        if (!DeviceLink.enabled(this)) {
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return;
        }
        DeviceLink.observe(this);
        SyncService.start(this, true);
        refresh();
    }

    private void requestPerms() {
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.POST_NOTIFICATIONS}, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQ_PERMS) {
            DeviceLink.observe(this);
            if (!DeviceLink.permitted(this)) {
                Toast.makeText(this, "Для связи нужен доступ к устройствам поблизости. Разрешения можно изменить в настройках приложения.", Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }

    private void associate() {
        if (binding) return;
        if (!DeviceLink.permitted(this)) { requestPerms(); return; }
        if (!DeviceLink.enabled(this)) { startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return; }
        binding = true;
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        ScanFilter filter = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(Store.SVC)).build();
        AssociationRequest req = new AssociationRequest.Builder().addDeviceFilter(new BluetoothLeDeviceFilter.Builder()
                .setScanFilter(filter).build()).setSingleDevice(true).build();
        try {
            cdm.associate(req, getMainExecutor(), new CompanionDeviceManager.Callback() {
                @Override public void onAssociationPending(IntentSender sender) {
                    try { startIntentSenderForResult(sender, REQ_ASSOC, null, 0, 0, 0); }
                    catch (IntentSender.SendIntentException e) { binding = false; Store.log(MainActivity.this, "Окно привязки не открылось"); }
                }
                @Override public void onAssociationCreated(AssociationInfo info) {
                    binding = false;
                    if (info.getDeviceMacAddress() == null) return;
                    String address = info.getDeviceMacAddress().toString().toUpperCase(Locale.US);
                    Store.prefs(MainActivity.this).edit().putString("address", address).apply();
                    Store.log(MainActivity.this, "Capsule привязан к приложению");
                    DeviceLink.observe(MainActivity.this);
                    SyncTileService.requestUpdate(MainActivity.this);
                    SyncService.start(MainActivity.this, true);
                    showTab(0, false);
                }
                @Override public void onFailure(CharSequence error) {
                    binding = false;
                    Store.log(MainActivity.this, "Привязка не завершена: " + error);
                    Toast.makeText(MainActivity.this, "На Capsule сделай двойной клик WAKE и повтори привязку", Toast.LENGTH_LONG).show();
                    refresh();
                }
            });
        } catch (RuntimeException e) {
            binding = false;
            Store.log(this, "Не удалось начать привязку: " + e.getClass().getSimpleName());
            Toast.makeText(this, "Не удалось открыть привязку. Проверь разрешения Bluetooth.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQ_ASSOC && result == RESULT_CANCELED) binding = false;
    }

    @Override protected void onResume() {
        super.onResume();
        DeviceLink.observe(this);
        kickUploads();
        ui.removeCallbacks(ticker); ui.post(ticker);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(ticker);
        super.onPause();
    }

    private void kickUploads() {
        if (!disk.isShutdown()) disk.execute(() -> Uploader.kick(getApplicationContext()));
    }

    private void retryUploads(Set<String> names) {
        if (!disk.isShutdown()) disk.execute(() -> {
            Uploader.retryErrors(getApplicationContext(), names);
            ui.post(this::refresh);
        });
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(ticker);
        disk.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        scrollPositions[tab] = scroll.getScrollY();
        out.putInt("tab", tab);
        out.putInt("historyLimit", historyLimit);
        out.putBoolean("onlyErrors", onlyErrors);
        out.putBoolean("showArchive", showArchive);
        out.putIntArray("scroll", scrollPositions);
        out.putBoolean("live", liveLog);
        out.putBoolean("help", showingHelp);
        super.onSaveInstanceState(out);
    }
}
