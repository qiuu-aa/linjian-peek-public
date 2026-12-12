package dev.linjian.peek;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.content.Context;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Locale;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

public class MainActivity extends Activity {
    private static final String PREF_A11Y_SETTINGS_OPENED_AT = "a11y_settings_opened_at";
    private static final long A11Y_CONFIRM_WINDOW_MS = 30000L;
    private static final String DEFAULT_UPDATE_URL = "https://raw.githubusercontent.com/qiuu-aa/linjian-peek-public/main/update.json";
    private int latestVersionCode = AppPrefs.APP_VERSION_CODE;
    private String latestVersionName = AppPrefs.APP_VERSION_NAME;
    private String latestApkUrl = "";
    private String latestChangelog = "";
    private TextView brandText, headerTitle, headerSubtitle, statusText, homeModeStatusText, gateStatusText, nowStatePermissionText;
    private TextView weatherLocationsText, themeText;

    private TextView guidianSummaryText, guidianDetailText, guidianSettingsStatusText, guidianAvatarText, versionStatusText, updateChangelogText, licenseSummaryText;
    private Button toggleButton, accessibilityButton, usageAccessButton;
    private Button refreshGateButton, addGateAppButton, addWeatherLocationButton, setCurrentWeatherButton;
    private Button testGuidianButton, saveGuidianSettingsButton, chooseGuidianAvatarButton, guidianThemeDuskButton, guidianThemeCloudButton, guidianThemeBerryButton;
    private Button themeCreamButton, themeBlueButton, themePeachButton, themeNightButton, themeMintButton, themePurpleButton, locationPermissionButton, overlayPermissionButton, notificationListenerButton;
    private Button drawerGateAddButton, checkUpdateButton, downloadUpdateButton;
    private CheckBox remindersEnabled, batteryRuleEnabled, screenRuleEnabled, waterRuleEnabled, restRuleEnabled, cycleEnabled, foregroundPopupEnabled, homeModeEnabled, homeModeForceEnabled, appGateEnabled;
    private CheckBox guidianEnabled, guidianRemoteEnabled, guidianFullscreenEnabled, guidianQuietEnabled;
    private Button tabSettings;

    private View sectionSettings, sectionSee, sectionGate;
    private View topHeader;
    private View drawerTheme, drawerNowState, drawerConnection, drawerPermission, drawerHomeMode, drawerGateAdd, drawerReminder, drawerCycle, drawerAppGate, drawerWeather, drawerVersion;
    private View drawerGuidianSettings;
    private EditText serverUrl, tokenInput, deviceInput, intervalInput, userNameInput, companionNameInput;
    private EditText weatherAliasInput, weatherCityInput, weatherNoteInput;
    private EditText batteryThresholdInput, screenThresholdInput, waterIntervalInput, restIntervalInput;
    private EditText lastPeriodStartInput, cycleLengthInput, periodLengthInput, cycleRemindBeforeInput;
    private EditText targetAppsInput, homeThresholdInput, homeCooldownInput, homeTargetInput, gateAliasInput, gatePackageInput;
    private EditText guidianIntervalInput, guidianCooldownInput, guidianDailyMaxInput, guidianQuietStartInput, guidianQuietEndInput, guidianTargetPackageInput, guidianPromptInput, guidianReasonInput;
    private boolean serviceRunning = false;
    private String currentTab;
    private boolean weatherFetching = false;
    private long lastWeatherFetchAt = 0L;
    private static final int REQ_GUIDIAN_AVATAR = 230723;
    private static final int REQ_DIARY_COVER = 230724;
    private static final int REQ_DIARY_EXPORT = 230725;
    private static final int REQ_DIARY_IMPORT = 230726;
    private static boolean openingShownForProcess = false;

    private TextView calendarHeroTitle, calendarHeroDetail, calendarMonthTitle, calendarSelectedTitle, calendarSelectedDetail;
    private LinearLayout calendarGrid, calendarSelectedEventsContainer;
    private Calendar calendarVisibleMonth = Calendar.getInstance();
    private int calendarSelectedDay = Calendar.getInstance().get(Calendar.DAY_OF_MONTH);
    private boolean guardianCalendarDetailOpen = false;
    private boolean diaryPageOpen = false, diaryContentOpen = false;
    private String diaryBookId = "", diarySelectedDate = "", diaryCurrentEntryId = "";
    private FrameLayout diaryDateDrawerOverlay;
    private LinearLayout diaryDateDrawerPanel;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final Runnable refreshTick = new Runnable() {
        @Override public void run() { serviceRunning = CompanionService.isRunning(); updateUI(); uiHandler.postDelayed(this, 1500); }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!getIntent().hasExtra("life_destination")) {
            startActivity(new Intent(this, LifeActivity.class)); finish(); return;
        }
        currentTab = getIntent().getStringExtra("life_destination");
        if ("diary".equals(currentTab) || "calendar".equals(currentTab)) {
            ScrollView page = new ScrollView(this);
            page.setPadding(dp(18), dp(16), dp(18), 0);
            setContentView(page);
            applyVisualTheme();
            if ("diary".equals(currentTab)) {
                sectionSee = page;
                String entryId = getIntent().getStringExtra("entry");
                JSONObject entry = entryId == null ? null : DiaryState.entryById(this, entryId);
                if (entry == null) showDiaryHomePage();
                else {
                    diaryPageOpen = diaryContentOpen = true;
                    diaryBookId = entry.optString("book_id");
                    showDiaryDatePage(entry.optString("date"), entryId);
                }
            } else {
                sectionGate = page;
                showGuardianCalendarDetailPage();
            }
            return;
        }
        if (!"settings".equals(currentTab)) { finish(); return; }
        setContentView(R.layout.activity_main);
        bindViews();
        buildSettings();
        loadSettings();
        if (foregroundPopupEnabled != null) foregroundPopupEnabled.setOnCheckedChangeListener((v, checked) ->
                AppPrefs.get(this).edit().putBoolean(AppPrefs.KEY_FOREGROUND_POPUP, checked).apply());
        if (appGateEnabled != null) appGateEnabled.setOnCheckedChangeListener((v, checked) ->
                AppPrefs.get(this).edit().putBoolean(AppGate.KEY_ENABLED, checked).apply());
        Button saveRules = actionButton("保存提醒设置", false);
        saveRules.setOnClickListener(v -> { saveSettings(); Toast.makeText(this, "提醒已保存", Toast.LENGTH_SHORT).show(); });
        ((LinearLayout) drawerReminder).addView(saveRules);
        Button saveCycle = actionButton("保存周期设置", false);
        saveCycle.setOnClickListener(v -> { saveSettings(); Toast.makeText(this, "周期已保存", Toast.LENGTH_SHORT).show(); });
        ((LinearLayout) drawerCycle).addView(saveCycle);
        if (!getPackageName().endsWith(".lifetest.review")) NowState.start(this);

        DebugState.append(this, "先生的小口袋公开版 v" + AppPrefs.APP_VERSION_NAME + " 已打开");
        if (!getPackageName().endsWith(".lifetest.review") && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 13);
        serviceRunning = CompanionService.isRunning();
        updateUI();

        if (accessibilityButton != null) accessibilityButton.setOnClickListener(v -> { if (recentlyOpenedAccessibilitySettings() && !isAccessibilityServiceEnabled()) showAccessibilityHelpDialog(); else openAccessibilitySettings(); });
        if (usageAccessButton != null) usageAccessButton.setOnClickListener(v -> openUsageAccessSettings());
        if (locationPermissionButton != null) locationPermissionButton.setOnClickListener(v -> requestLocationPermission());
        if (overlayPermissionButton != null) overlayPermissionButton.setOnClickListener(v -> openOverlayPermissionSettings());
        if (notificationListenerButton != null) notificationListenerButton.setOnClickListener(v -> openNotificationListenerSettings());
        if (toggleButton != null) toggleButton.setOnClickListener(v -> { if (serviceRunning) stopCompanionService(); else startCompanionService(); });
        if (addGateAppButton != null) addGateAppButton.setOnClickListener(v -> addGateApp());
        if (addWeatherLocationButton != null) addWeatherLocationButton.setOnClickListener(v -> addWeatherLocation(false));
        if (setCurrentWeatherButton != null) setCurrentWeatherButton.setOnClickListener(v -> addWeatherLocation(true));
        if (checkUpdateButton != null) checkUpdateButton.setOnClickListener(v -> checkForUpdates(true));
        if (downloadUpdateButton != null) downloadUpdateButton.setOnClickListener(v -> downloadLatestApk());
        if (testGuidianButton != null) testGuidianButton.setOnClickListener(v -> { saveSettings(); GuidianState.showPrompt(this, true); CompanionWindowState.recordJourney(this, "打开提醒测试", "查看提醒界面"); updateUI(); });
        if (saveGuidianSettingsButton != null) saveGuidianSettingsButton.setOnClickListener(v -> { saveSettings(); Toast.makeText(this, "归电设置已保存", Toast.LENGTH_SHORT).show(); updateUI(); });
        if (chooseGuidianAvatarButton != null) chooseGuidianAvatarButton.setOnClickListener(v -> chooseGuidianAvatar());
        bindGuidianThemeButton(guidianThemeDuskButton, "粉色"); bindGuidianThemeButton(guidianThemeCloudButton, "白色"); bindGuidianThemeButton(guidianThemeBerryButton, "黑色");
        if (userNameInput != null) userNameInput.setOnFocusChangeListener((v, focused) -> { if (!focused) { saveSettings(); updateUI(); } });
        if (companionNameInput != null) companionNameInput.setOnFocusChangeListener((v, focused) -> { if (!focused) { saveSettings(); updateUI(); } });
        if (targetAppsInput != null) targetAppsInput.setOnFocusChangeListener((v, focused) -> { if (!focused) { saveSettings(); updateUI(); } });
        bindHomeModeAutoSave();
        bindConnectionAutoSave();

        bindThemeButton(themeCreamButton, "奶油绿"); bindThemeButton(themeBlueButton, "雾蓝白"); bindThemeButton(themePeachButton, "白桃粉"); bindThemeButton(themeNightButton, "夜航黑"); bindThemeButton(themeMintButton, "薄荷透明"); bindThemeButton(themePurpleButton, "星云紫");

        bindDrawer(drawerGateAddButton, drawerGateAdd, "添加可锁 App");
        topHeader.setPadding(dp(18), dp(5), dp(12), dp(5));
        headerTitle.setTextSize(21);
        headerSubtitle.setVisibility(View.GONE);
        brandText.setVisibility(View.GONE);
        tabSettings.setText("返回");
        tabSettings.setContentDescription("返回");
        tabSettings.setOnClickListener(v -> onBackPressed());
        showSettingsPage(settingsHome);
        sectionSettings.setVisibility(View.VISIBLE);
        applyVisualTheme();
    }

    private void bindViews() {
        topHeader = findViewById(R.id.topHeader); brandText = findViewById(R.id.brandText); headerTitle = findViewById(R.id.headerTitle); headerSubtitle = findViewById(R.id.headerSubtitle); statusText = findViewById(R.id.statusText); homeModeStatusText = findViewById(R.id.homeModeStatusText); gateStatusText = findViewById(R.id.gateStatusText); nowStatePermissionText = findViewById(R.id.nowStatePermissionText);
        weatherLocationsText = findViewById(R.id.weatherLocationsText); themeText = findViewById(R.id.themeText);

        guidianSettingsStatusText = findViewById(R.id.guidianSettingsStatusText); guidianAvatarText = findViewById(R.id.guidianAvatarText); versionStatusText = findViewById(R.id.versionStatusText); updateChangelogText = findViewById(R.id.updateChangelogText); licenseSummaryText = findViewById(R.id.licenseSummaryText);
        toggleButton = findViewById(R.id.toggleButton); accessibilityButton = findViewById(R.id.accessibilityButton); usageAccessButton = findViewById(R.id.usageAccessButton);
        refreshGateButton = findViewById(R.id.refreshGateButton); addGateAppButton = findViewById(R.id.addGateAppButton); addWeatherLocationButton = findViewById(R.id.addWeatherLocationButton); setCurrentWeatherButton = findViewById(R.id.setCurrentWeatherButton);
        saveGuidianSettingsButton = findViewById(R.id.saveGuidianSettingsButton); chooseGuidianAvatarButton = findViewById(R.id.chooseGuidianAvatarButton); guidianThemeDuskButton = findViewById(R.id.guidianThemeDuskButton); guidianThemeCloudButton = findViewById(R.id.guidianThemeCloudButton); guidianThemeBerryButton = findViewById(R.id.guidianThemeBerryButton);
        themeCreamButton = findViewById(R.id.themeCreamButton); themeBlueButton = findViewById(R.id.themeBlueButton); themePeachButton = findViewById(R.id.themePeachButton); themeNightButton = findViewById(R.id.themeNightButton); themeMintButton = findViewById(R.id.themeMintButton); themePurpleButton = findViewById(R.id.themePurpleButton); locationPermissionButton = findViewById(R.id.locationPermissionButton); overlayPermissionButton = findViewById(R.id.overlayPermissionButton); notificationListenerButton = findViewById(R.id.notificationListenerButton);
        drawerGateAddButton = findViewById(R.id.drawerGateAddButton); checkUpdateButton = findViewById(R.id.checkUpdateButton); downloadUpdateButton = findViewById(R.id.downloadUpdateButton);
        remindersEnabled = findViewById(R.id.remindersEnabled); batteryRuleEnabled = findViewById(R.id.batteryRuleEnabled); screenRuleEnabled = findViewById(R.id.screenRuleEnabled); waterRuleEnabled = findViewById(R.id.waterRuleEnabled); restRuleEnabled = findViewById(R.id.restRuleEnabled); cycleEnabled = findViewById(R.id.cycleEnabled); foregroundPopupEnabled = findViewById(R.id.foregroundPopupEnabled); homeModeEnabled = findViewById(R.id.homeModeEnabled); homeModeForceEnabled = findViewById(R.id.homeModeForceEnabled); appGateEnabled = findViewById(R.id.appGateEnabled);
        guidianEnabled = findViewById(R.id.guidianEnabled); guidianRemoteEnabled = findViewById(R.id.guidianRemoteEnabled); guidianFullscreenEnabled = findViewById(R.id.guidianFullscreenEnabled); guidianQuietEnabled = findViewById(R.id.guidianQuietEnabled);
        tabSettings = findViewById(R.id.tabSettings);
        sectionSettings = findViewById(R.id.sectionSettings);

        drawerTheme = findViewById(R.id.drawerTheme); drawerNowState = findViewById(R.id.drawerNowState); drawerConnection = findViewById(R.id.drawerConnection); drawerPermission = findViewById(R.id.drawerPermission); drawerHomeMode = findViewById(R.id.drawerHomeMode); drawerGateAdd = findViewById(R.id.drawerGateAdd); drawerReminder = findViewById(R.id.drawerReminder); drawerCycle = findViewById(R.id.drawerCycle); drawerAppGate = findViewById(R.id.drawerAppGate); drawerWeather = findViewById(R.id.drawerWeather); drawerVersion = findViewById(R.id.drawerVersion);
        drawerGuidianSettings = findViewById(R.id.drawerGuidianSettings);
        serverUrl = findViewById(R.id.serverUrl); tokenInput = findViewById(R.id.tokenInput); deviceInput = findViewById(R.id.deviceInput); intervalInput = findViewById(R.id.intervalInput); userNameInput = findViewById(R.id.userNameInput); companionNameInput = findViewById(R.id.companionNameInput);
        weatherAliasInput = findViewById(R.id.weatherAliasInput); weatherCityInput = findViewById(R.id.weatherCityInput); weatherNoteInput = findViewById(R.id.weatherNoteInput);
        batteryThresholdInput = findViewById(R.id.batteryThresholdInput); screenThresholdInput = findViewById(R.id.screenThresholdInput); waterIntervalInput = findViewById(R.id.waterIntervalInput); restIntervalInput = findViewById(R.id.restIntervalInput);
        lastPeriodStartInput = findViewById(R.id.lastPeriodStartInput); cycleLengthInput = findViewById(R.id.cycleLengthInput); periodLengthInput = findViewById(R.id.periodLengthInput); cycleRemindBeforeInput = findViewById(R.id.cycleRemindBeforeInput);
        targetAppsInput = findViewById(R.id.targetAppsInput); homeThresholdInput = findViewById(R.id.homeThresholdInput); homeCooldownInput = findViewById(R.id.homeCooldownInput); homeTargetInput = findViewById(R.id.homeTargetInput); gateAliasInput = findViewById(R.id.gateAliasInput); gatePackageInput = findViewById(R.id.gatePackageInput);
        guidianIntervalInput = findViewById(R.id.guidianIntervalInput); guidianCooldownInput = findViewById(R.id.guidianCooldownInput); guidianDailyMaxInput = findViewById(R.id.guidianDailyMaxInput); guidianQuietStartInput = findViewById(R.id.guidianQuietStartInput); guidianQuietEndInput = findViewById(R.id.guidianQuietEndInput); guidianTargetPackageInput = findViewById(R.id.guidianTargetPackageInput); guidianPromptInput = findViewById(R.id.guidianPromptInput); guidianReasonInput = findViewById(R.id.guidianReasonInput);
    }

    private void buildSettings() {
        LinearLayout settings = scrollColumn(sectionSettings);
        if (settings != null) {
            settings.setPadding(0, 0, 0, dp(42));
            LinearLayout privacy = cardColumn();
            privacy.addView(title("本机记录", 15));
            CheckBox journeyToggle = new CheckBox(this);
            journeyToggle.setText("记录本机今日轨迹");
            journeyToggle.setTextSize(14);
            journeyToggle.setChecked(AppPrefs.get(this).getBoolean(AppPrefs.KEY_JOURNEY_ENABLED, true));
            journeyToggle.setOnCheckedChangeListener((b, checked) -> {
                AppPrefs.get(this).edit().putBoolean(AppPrefs.KEY_JOURNEY_ENABLED, checked).apply();
            });
            privacy.addView(journeyToggle);
            privacy.addView(body("行动记录只展示脱敏摘要；今日轨迹不记录普通滑动、输入内容或屏幕文字。", 12));


            LinearLayout randomSettings = cardColumn();
            randomSettings.setTag("dynamic_casual_random");
            randomSettings.addView(title("日常随机敲敲", 15));
            CheckBox randomEnabled = new CheckBox(this);
            randomEnabled.setText("允许日常随机敲敲");
            randomEnabled.setTextSize(11);
            randomEnabled.setChecked(AppPrefs.get(this).getBoolean(AppPrefs.KEY_CASUAL_RANDOM_ENABLED, true));
            randomSettings.addView(randomEnabled);
            Button randomCount = actionButton("每日次数：" + AppPrefs.casualRandomCount(this) + " 次  ›", false);
            randomCount.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("每日次数")
                    .setSingleChoiceItems(new String[]{"1 次", "2 次", "3 次"}, AppPrefs.casualRandomCount(this) - 1,
                            (dialog, which) -> {
                                CasualRandomKnockScheduler.settingsChanged(this, randomEnabled.isChecked(), which + 1);
                                randomCount.setText("每日次数：" + (which + 1) + " 次  ›");
                                dialog.dismiss();
                            }).show());
            randomSettings.addView(randomCount);
            randomSettings.addView(body("10:30–22:30，避开午晚饭与近期重要事件；条件不适合时安静跳过。", 9));
            randomEnabled.setOnCheckedChangeListener((button, checked) -> {
                CasualRandomKnockScheduler.settingsChanged(this, checked, AppPrefs.casualRandomCount(this));
                randomCount.setEnabled(checked);
            });
            randomCount.setEnabled(randomEnabled.isChecked());
            LinearLayout contact = pageColumn();
            contact.addView(randomSettings, marginBottom(10));
            LinearLayout safety = pageColumn();
            safety.addView(take(drawerAppGate));
            Button end = actionButton("结束当前专注", false);
            end.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("结束当前专注？")
                    .setNegativeButton("取消", null).setPositiveButton("结束", (d, w) -> {
                        try {
                            FocusMode.handleCommand(this, new JSONObject().put("action", "end_focus_mode").put("reason", "manual_from_settings"));
                            updateUI();
                        } catch (Exception error) { Toast.makeText(this, "未能结束专注", Toast.LENGTH_SHORT).show(); }
                    }).show());
            endFocus = end;
            safety.addView(end);

            drawerAppGate.setVisibility(View.VISIBLE);
            settings.removeAllViews();
            boolean offline = getPackageName().endsWith(".lifetest.review");
            settingsHome = cardColumn();
            settingsHome.setPadding(0, dp(3), 0, dp(3));
            settings.addView(settingsHome);
            choice(settingsHome, "外观与主题", R.drawable.ic_eye, drawerTheme);
            if (!offline) {
                LinearLayout connection = (LinearLayout) drawerConnection;
                connectionInfo = body("", 14);
                connection.addView(connectionInfo, 0);
                Button pocket = actionButton("小口袋地址  ›", false);
                pocket.setOnClickListener(v -> { saveConnectionSettingsOnly(true); setResult(RESULT_OK); finish(); });
                connection.addView(pocket);
                Button refresh = actionButton("返回并刷新", false);
                refresh.setOnClickListener(v -> { saveConnectionSettingsOnly(true); finish(); });
                connection.addView(refresh);
                choice(settingsHome, "连接与同步", R.drawable.ic_cloud, connection);

                LinearLayout permissions = pageColumn();
                ((LinearLayout) drawerPermission).addView(take(statusText), 0);
                statusText.setVisibility(View.VISIBLE);
                drawerPermission.setVisibility(View.VISIBLE);
                permissions.addView(drawerPermission, marginBottom(10));
                LinearLayout permissionsList = cardColumn();
                permissions.addView(permissionsList);
                choice(permissionsList, "感知权限", 0, drawerNowState);
                choice(permissionsList, "联系与提醒", 0, contact);
                option(permissionsList, "系统通知", 0, v -> {
                    if (Build.VERSION.SDK_INT >= 26)
                        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                    else startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
                });
                choice(settingsHome, "通知与权限", R.drawable.ic_heart_wave, permissions);
                LinearLayout reminders = cardColumn();
                contact.addView(reminders);
                choice(reminders, "主动提醒规则", 0, drawerReminder);
                choice(reminders, "生理期提醒", 0, drawerCycle);
                choice(reminders, "天气地区", 0, drawerWeather);
                choice(reminders, "归电提醒", 0, drawerGuidianSettings);
                if (AppPrefs.get(this).getBoolean(AppPrefs.KEY_HOME_MODE_ENABLED, false))
                    choice(reminders, "回家模式", 0, drawerHomeMode);
            }
            choice(privacy, "安全与解除限制", 0, safety);
            option(privacy, "日记管理与备份", 0, v -> startActivity(new Intent(this, MainActivity.class).putExtra("life_destination", "diary")));
            choice(settingsHome, "隐私与数据", R.drawable.ic_shield, privacy);
            if (offline) {
                settings.addView(body(getString(R.string.app_name) + " · " + getIntent().getStringExtra("version") + " · 数据仅保存在本机", 13));
            } else {
                ((TextView) drawerVersion.findViewById(R.id.updateTitle)).setText(getString(R.string.app_name));
                if (getPackageName().endsWith(".lifetest")) {
                    versionStatusText.setText(getIntent().getStringExtra("version"));
                    updateChangelogText.setText("更新时请使用同一签名的生活测试安装包覆盖安装。");
                    checkUpdateButton.setVisibility(View.GONE);
                    downloadUpdateButton.setVisibility(View.GONE);
                }
                choice(settingsHome, "关于应用", R.drawable.ic_book, drawerVersion);
            }
        }
    }

    private LinearLayout settingsHome;
    private TextView connectionInfo;
    private final java.util.ArrayDeque<View> parents = new java.util.ArrayDeque<>();

    private void choice(LinearLayout list, String label, int icon, View page) {
        page.setTag(label);
        page.setVisibility(View.GONE);
        scrollColumn(sectionSettings).addView(page);
        option(list, label, icon, v -> {
            parents.push(settingsPage);
            showSettingsPage(page);
        });
    }

    private View settingsPage;
    private void showSettingsPage(View page) {
        if (settingsPage != null) settingsPage.setVisibility(View.GONE);
        settingsPage = page;
        page.setVisibility(View.VISIBLE);
        headerTitle.setText(page == settingsHome ? "设置" : page.getTag().toString());
        if (page == drawerConnection) updateConnectionInfo();
        ((ScrollView) sectionSettings).scrollTo(0, 0);
        applyVisualTheme();
    }

    private void updateConnectionInfo() {
        if (connectionInfo == null) return;
        String palm = AppPrefs.server(this);
        SharedPreferences prefs = getSharedPreferences("pocket_dashboard", MODE_PRIVATE);
        String pocket = prefs.getString("admin_url", "");
        boolean test = palm.startsWith("https://palm-life-qa.");
        boolean mismatch = !pocket.isEmpty() && (test != pocket.startsWith("https://pocket-life-qa.") ||
                !palm.equals(prefs.getString("paired_palm", palm)));
        boolean production = palm.equals("https://zhangxinchuang-server-igpm.onrender.com");
        String name = palm.isEmpty() ? "未连接" : test ? "隔离测试" :
                production ? "正式服务" : "自定义服务";
        connectionInfo.setText(name + " · " + (mismatch ? "请重新配对小口袋地址" :
                AppPrefs.token(this).isEmpty() ? "请填写对应的 Token" :
                pocket.isEmpty() && (getPackageName().endsWith(".lifetest") || !production) ? "请设置小口袋地址" : "返回后刷新验证"));
    }

    private void option(LinearLayout list, String label, int icon, View.OnClickListener click) {
        if (list.getChildCount() > 0) {
            View line = new View(this);
            line.setTag("settings_line");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 1);
            lp.setMargins(icon == 0 ? 0 : dp(58), 0, dp(12), 0);
            list.addView(line, lp);
        }
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(icon == 0 ? 50 : 62));
        row.setPadding(dp(icon == 0 ? 2 : 16), dp(8), dp(14), dp(8));
        row.setOnClickListener(click);
        row.setFocusable(true);
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        row.setTag("settings_row");
        if (icon != 0) {
            ImageView image = new ImageView(this);
            image.setImageResource(icon);
            image.setTag(icon);
            image.setPadding(dp(6),dp(6),dp(6),dp(6));
            row.addView(image, new LinearLayout.LayoutParams(dp(31),dp(31)));
        }
        TextView text = title(label, icon == 0 ? 15 : 16);
        text.setPadding(dp(icon == 0 ? 0 : 12),0,0,0);
        row.addView(text, new LinearLayout.LayoutParams(0,-2,1));
        TextView arrow = body("›", 22);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow);
        list.addView(row);
    }

    private Button endFocus;

    private void showDiaryHomePage() {
        removeDiaryDateDrawerImmediately();
        diaryPageOpen = true;
        diaryContentOpen = false;
        replaceScrollContent(sectionSee, buildDiaryHomePage());

    }

    private View buildDiaryHomePage() {
        LinearLayout root = pageColumn();
        LinearLayout top = horizontal();
        Button back = iconButton("←", "返回我们");
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        top.addView(title("日记本", 20), weightedWrap(1f, 10));
        root.addView(top, marginBottom(12));

        LinearLayout backup = horizontal();
        Button restore = actionButton("导入日记", false);
        restore.setOnClickListener(v -> chooseDiaryImport());
        Button export = actionButton("导出备份", false);
        export.setOnClickListener(v -> chooseDiaryExport());
        backup.addView(restore, weightedWrap(1f, 0));
        backup.addView(export, weightedWrap(1f, 10));
        root.addView(backup, marginBottom(14));
        JSONArray books = DiaryState.books(this);
        if (books.length() == 0) {
            LinearLayout empty = editorialCard();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(34), dp(20), dp(34));
            empty.addView(title("还没有日记本", 17));
            TextView hint = body("可以先在这里创建一本，也可以让 TA 通过 MCP 为它取名。", 10);
            hint.setGravity(Gravity.CENTER); hint.setLineSpacing(dp(4), 1f);
            empty.addView(hint, matchWrapTop(8));
            Button create = actionButton("创建一本日记", true);
            create.setOnClickListener(v -> {
                JSONObject made = DiaryState.createBook(this, AppPrefs.companionName(this) + "的日记", "把今天轻轻藏起来", DiaryState.DEFAULT_COVER);
                diaryBookId = made.optString("book_id", "");
                showDiaryHomePage();
            });
            empty.addView(create, matchWrapTop(16));
            root.addView(empty, marginBottom(12));
        } else {
            if (DiaryState.bookById(this, diaryBookId) == null) diaryBookId = books.optJSONObject(0).optString("id", "");
            if (books.length() > 1) {
                LinearLayout chooser = horizontal(); chooser.setGravity(Gravity.CENTER);
                for (int i = 0; i < books.length(); i++) {
                    JSONObject choice = books.optJSONObject(i); if (choice == null) continue;
                    TextView chip = label(choice.optString("name", "日记本"), 8);
                    chip.setPadding(dp(9), dp(5), dp(9), dp(5)); chip.setBackground(UITheme.current(this).soft(14));
                    chip.setOnClickListener(v -> { diaryBookId = choice.optString("id", ""); showDiaryHomePage(); });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); lp.rightMargin = dp(6); chooser.addView(chip, lp);
                }
                root.addView(chooser, marginBottom(10));
            }
            JSONObject book = DiaryState.bookById(this, diaryBookId);
            FrameLayout cover = buildDiaryCover(book);
            cover.setOnClickListener(v -> playDiaryOpenAnimation(cover));
            cover.setClickable(true); cover.setFocusable(true);
            cover.setRotation(-.8f);
            int coverWidth = Math.min(dp(292), getResources().getDisplayMetrics().widthPixels - dp(46));
            int coverHeight = Math.round(coverWidth * 1.44f);
            LinearLayout coverWrap = new LinearLayout(this); coverWrap.setGravity(Gravity.CENTER); coverWrap.setClipChildren(false); coverWrap.addView(cover, new LinearLayout.LayoutParams(coverWidth, coverHeight));
            int visualCenterSpace = (getResources().getDisplayMetrics().heightPixels - coverHeight - dp(265)) / 2;
            int coverTopMargin = Math.max(dp(16), Math.min(dp(88), visualCenterSpace));
            LinearLayout.LayoutParams coverWrapLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); coverWrapLp.topMargin = coverTopMargin; coverWrapLp.bottomMargin = dp(17); root.addView(coverWrap, coverWrapLp);

            LinearLayout coverActions = horizontal(); coverActions.setGravity(Gravity.CENTER);
            Button rename = actionButton("修改名字", false); rename.setOnClickListener(v -> showRenameDiaryBookDialog());
            Button change = actionButton("更换封面", false); change.setOnClickListener(v -> showDiaryCoverMenu());
            coverActions.addView(rename, new LinearLayout.LayoutParams(dp(104), dp(34)));
            LinearLayout.LayoutParams changeLp = new LinearLayout.LayoutParams(dp(104), dp(34)); changeLp.leftMargin = dp(8); coverActions.addView(change, changeLp);
            root.addView(coverActions, marginBottom(14));
        }

        return root;
    }

    private FrameLayout buildDiaryCover(JSONObject book) {
        FrameLayout cover = new FrameLayout(this);
        cover.setClipChildren(false); cover.setClipToPadding(false);

        FrameLayout pages = new FrameLayout(this);
        GradientDrawable pageStack = new GradientDrawable();
        pageStack.setColor(Color.parseColor("#FFF9EF")); pageStack.setCornerRadius(dp(20)); pageStack.setStroke(dp(1), Color.parseColor("#E7D9CC"));
        pages.setBackground(pageStack); pages.setElevation(dp(3));
        FrameLayout.LayoutParams pagesLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT); pagesLp.leftMargin = dp(9); pagesLp.topMargin = dp(7); cover.addView(pages, pagesLp);
        for (int i = 0; i < 3; i++) {
            View pageLine = new View(this); pageLine.setBackgroundColor(Color.parseColor("#E9DACD"));
            FrameLayout.LayoutParams lineLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1), Gravity.BOTTOM); lineLp.leftMargin = dp(24); lineLp.rightMargin = dp(7); lineLp.bottomMargin = dp(4 + i * 3); pages.addView(pageLine, lineLp);
            View sideLine = new View(this); sideLine.setBackgroundColor(Color.parseColor("#E9DACD"));
            FrameLayout.LayoutParams sideLp = new FrameLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END); sideLp.topMargin = dp(26); sideLp.bottomMargin = dp(19); sideLp.rightMargin = dp(4 + i * 3); pages.addView(sideLine, sideLp);
        }

        View ribbon = new View(this);
        GradientDrawable ribbonBg = new GradientDrawable(); ribbonBg.setColor(Color.parseColor("#C9879D")); ribbonBg.setCornerRadius(dp(5)); ribbon.setBackground(ribbonBg); ribbon.setAlpha(.9f);
        FrameLayout.LayoutParams ribbonLp = new FrameLayout.LayoutParams(dp(15), dp(54), Gravity.END | Gravity.BOTTOM); ribbonLp.rightMargin = dp(58); cover.addView(ribbon, ribbonLp);

        FrameLayout surface = new FrameLayout(this);
        GradientDrawable base = new GradientDrawable();
        base.setColors(new int[]{Color.parseColor("#F4CED9"), Color.parseColor("#E8BFCF")});
        base.setOrientation(GradientDrawable.Orientation.TL_BR);
        base.setCornerRadius(dp(18)); base.setStroke(dp(1), Color.parseColor("#DDAFBE"));
        surface.setBackground(base); surface.setElevation(dp(11)); surface.setClipToOutline(true);
        FrameLayout.LayoutParams surfaceLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT); surfaceLp.rightMargin = dp(9); surfaceLp.bottomMargin = dp(11); cover.addView(surface, surfaceLp);
        String coverUri = book == null ? "" : book.optString("cover_uri", "");
        if (!coverUri.isEmpty()) {
            try { ImageView image = new ImageView(this); image.setImageURI(Uri.parse(coverUri)); image.setScaleType(ImageView.ScaleType.CENTER_CROP); image.setAlpha(.82f); surface.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)); } catch (Exception ignored) { }
        }
        View tint = new View(this); tint.setBackgroundColor(Color.parseColor("#16FFF8F4")); surface.addView(tint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View spine = new View(this); spine.setBackgroundColor(Color.parseColor("#B97991")); spine.setAlpha(.3f);
        FrameLayout.LayoutParams spineLp = new FrameLayout.LayoutParams(dp(29), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START); spineLp.leftMargin = dp(8); surface.addView(spine, spineLp);
        for (int offset : new int[]{10, 35}) {
            View groove = new View(this); groove.setBackgroundColor(Color.parseColor("#8F5C70")); groove.setAlpha(.2f);
            FrameLayout.LayoutParams grooveLp = new FrameLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START); grooveLp.leftMargin = dp(offset); grooveLp.topMargin = dp(14); grooveLp.bottomMargin = dp(14); surface.addView(groove, grooveLp);
        }

        LinearLayout plate = new LinearLayout(this); plate.setOrientation(LinearLayout.VERTICAL); plate.setGravity(Gravity.CENTER); plate.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView tiny = label("PRIVATE NOTEBOOK", 8); tiny.setTextColor(Color.parseColor("#895B6C")); tiny.setLetterSpacing(.14f); tiny.setGravity(Gravity.CENTER); tiny.setShadowLayer(dp(.8f), 0, dp(.5f), Color.parseColor("#99FFF9FC")); plate.addView(tiny);
        TextView name = title(book == null ? "TA 的日记" : book.optString("name", "TA 的日记"), 21); name.setTextColor(Color.parseColor("#5E3D4A")); name.setGravity(Gravity.CENTER); name.setLineSpacing(dp(4), 1f); name.setShadowLayer(dp(1.1f), 0, dp(.7f), Color.parseColor("#B8FFF9FC")); plate.addView(name, matchWrapTop(13));
        View rule = new View(this); rule.setBackgroundColor(Color.parseColor("#C18A9E")); LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(dp(76), dp(1)); ruleLp.topMargin = dp(12); ruleLp.gravity = Gravity.CENTER; plate.addView(rule, ruleLp);
        TextView subtitle = body(book == null ? "把今天轻轻藏起来" : book.optString("subtitle", "把今天轻轻藏起来"), 9); subtitle.setTextColor(Color.parseColor("#74515F")); subtitle.setGravity(Gravity.CENTER); subtitle.setShadowLayer(dp(.8f), 0, dp(.5f), Color.parseColor("#A8FFF9FC")); plate.addView(subtitle, matchWrapTop(9));
        int entryCount = DiaryState.listEntries(this, book == null ? "" : book.optString("id", "")).length();
        String year = new SimpleDateFormat("yyyy", Locale.US).format(new Date());
        TextView volume = label(year + "  ·  VOL.01  ·  " + entryCount + " 篇", 7); volume.setTextColor(Color.parseColor("#8F6877")); volume.setGravity(Gravity.CENTER); volume.setShadowLayer(dp(.7f), 0, dp(.5f), Color.parseColor("#A8FFF9FC")); plate.addView(volume, matchWrapTop(10));
        FrameLayout.LayoutParams plateLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER); plateLp.leftMargin = dp(44); plateLp.rightMargin = dp(44); surface.addView(plate, plateLp);

        TextView open = body("轻触翻开", 8); open.setGravity(Gravity.CENTER); open.setTextColor(Color.parseColor("#8E6675"));
        FrameLayout.LayoutParams openLp = new FrameLayout.LayoutParams(dp(104), dp(30), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL); openLp.bottomMargin = dp(35); surface.addView(open, openLp);
        return cover;
    }

    private void playDiaryOpenAnimation(View cover) {
        cover.setCameraDistance(dp(1200));
        cover.animate().rotationY(-82f).alpha(.18f).scaleX(.92f).setDuration(260).withEndAction(() -> {
            diaryContentOpen = true; diarySelectedDate = ""; diaryCurrentEntryId = "";
            replaceScrollContent(sectionSee, buildDiaryContentPage(null));
            sectionSee.setRotationY(8f); sectionSee.setAlpha(.25f); sectionSee.animate().rotationY(0f).alpha(1f).setDuration(250).start();
        }).start();
    }

    private View buildDiaryContentPage(JSONArray searchResults) {
        LinearLayout root = pageColumn();
        JSONObject book = DiaryState.bookById(this, diaryBookId);
        LinearLayout top = horizontal();
        Button back = iconButton("←", "返回日记封面"); back.setOnClickListener(v -> showDiaryHomePage()); top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        top.addView(title(book == null ? "TA 的日记" : book.optString("name", "TA 的日记"), 15), weightedWrap(1f, 9));
        Button search = iconButton("⌕", "搜索日记"); search.setOnClickListener(v -> showDiarySearchDialog()); top.addView(search, new LinearLayout.LayoutParams(dp(48), dp(48)));
        Button more = iconButton("⋯", "更多"); more.setOnClickListener(v -> showDiaryMoreMenu()); LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(dp(48), dp(48)); moreLp.leftMargin = dp(5); top.addView(more, moreLp);
        root.addView(top, marginBottom(8));

        LinearLayout timelineBar = horizontal();
        Button dates = actionButton("▤  日期", false); dates.setContentDescription("从左侧打开日期栏"); dates.setOnClickListener(v -> showDiaryDateDrawer());
        timelineBar.addView(dates, new LinearLayout.LayoutParams(dp(76), dp(31)));
        TextView selected = body(diarySelectedDate.isEmpty() ? (searchResults == null ? "全部纸页" : "搜索结果") : diarySelectedDate, 9); timelineBar.addView(selected, weightedWrap(1f, 9));
        if (!diarySelectedDate.isEmpty() || searchResults != null) { TextView clear = label("查看全部", 9); clear.setOnClickListener(v -> showAllDiaryPages()); timelineBar.addView(clear); }
        root.addView(timelineBar, marginBottom(5));

        JSONArray entries = searchResults == null ? DiaryState.listEntries(this, diaryBookId) : searchResults;
        if (!diarySelectedDate.isEmpty() && searchResults == null) root.addView(buildDiaryDatePageHeader(entries), marginBottom(8));
        int shown = 0; String lastDate = "";
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i); if (entry == null) continue;
            String date = entry.optString("date", ""); if (!diarySelectedDate.isEmpty() && !diarySelectedDate.equals(date)) continue;
            if (!date.equals(lastDate) && diarySelectedDate.isEmpty()) { TextView day = label(date, 10); day.setPadding(dp(5), dp(7), 0, dp(3)); root.addView(day); lastDate = date; }
            root.addView(searchResults == null ? buildDiaryEntryPaper(entry) : buildDiarySearchResultCard(entry), marginBottom(10)); shown++;
        }
        if (shown == 0) {
            LinearLayout empty = editorialCard(); empty.setGravity(Gravity.CENTER); empty.setPadding(dp(20), dp(30), dp(20), dp(30));
            String text = searchResults != null ? "没有找到写着这些词的纸页。" : (!diarySelectedDate.isEmpty() ? "这一天还没有留下文字。" : "日记本还是空白的。\nTA 可以通过 MCP 把今天轻轻写下来。");
            TextView emptyText = body(text, 10); emptyText.setGravity(Gravity.CENTER); emptyText.setLineSpacing(dp(4), 1f); empty.addView(emptyText); root.addView(empty);
        }
        return root;
    }

    private View buildDiaryDatePageHeader(JSONArray entries) {
        LinearLayout header = new LinearLayout(this); header.setOrientation(LinearLayout.VERTICAL); header.setPadding(dp(15), dp(11), dp(15), dp(11)); header.setBackground(UITheme.current(this).soft(18));
        TextView date = title(diaryDateDisplay(diarySelectedDate), 14); date.setTypeface(Typeface.create("serif", Typeface.BOLD)); header.addView(date);
        int count = 0; for (int i = 0; i < entries.length(); i++) { JSONObject e = entries.optJSONObject(i); if (e != null && diarySelectedDate.equals(e.optString("date", ""))) count++; }
        header.addView(body(count > 0 ? ("这一天留下了 " + count + " 篇日记") : "这一天还没有留下文字。", 8), matchWrapTop(3));
        return header;
    }

    private String diaryDateDisplay(String value) {
        try { Date date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(value); return new SimpleDateFormat("M月d日 · EEEE", Locale.CHINA).format(date); }
        catch (Exception e) { return value; }
    }

    private void showAllDiaryPages() {
        diarySelectedDate = ""; diaryCurrentEntryId = "";
        replaceScrollContent(sectionSee, buildDiaryContentPage(null)); animateDiaryPageSwap();
    }

    private void showDiaryDatePage(String date) {
        showDiaryDatePage(date, "");
    }

    private void showDiaryDatePage(String date, String preferredEntryId) {
        diarySelectedDate = date == null ? "" : date;
        diaryCurrentEntryId = preferredEntryId == null ? "" : preferredEntryId;
        replaceScrollContent(sectionSee, buildDiaryContentPage(null)); animateDiaryPageSwap();
    }

    private void animateDiaryPageSwap() {
        if (sectionSee == null) return;
        sectionSee.scrollTo(0, 0); sectionSee.setAlpha(.3f); sectionSee.setTranslationX(dp(18));
        sectionSee.animate().alpha(1f).translationX(0f).setDuration(220).start();
    }

    private void showDiaryDateDrawer() {
        if (diaryDateDrawerOverlay != null) return;
        ViewGroup content = findViewById(android.R.id.content); if (content == null) return;
        FrameLayout overlay = new FrameLayout(this); diaryDateDrawerOverlay = overlay;
        overlay.setClickable(true); overlay.setFocusable(true); overlay.setBackgroundColor(Color.parseColor("#5C21151C")); overlay.setAlpha(0f);

        LinearLayout panel = new LinearLayout(this); diaryDateDrawerPanel = panel; panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(18), dp(28), dp(14), dp(22)); panel.setElevation(dp(12)); panel.setClickable(true); panel.setOnClickListener(v -> { });
        GradientDrawable paper = new GradientDrawable(); paper.setColor(Color.parseColor("#FFFFFAF7")); float radius = dp(28); paper.setCornerRadii(new float[]{0, 0, radius, radius, radius, radius, 0, 0}); paper.setStroke(dp(1), Color.parseColor("#E9D3DC")); panel.setBackground(paper);

        LinearLayout head = horizontal();
        LinearLayout copy = new LinearLayout(this); copy.setOrientation(LinearLayout.VERTICAL); copy.addView(label("DATE INDEX", 8)); copy.addView(title("日期纸签", 18), matchWrapTop(3)); copy.addView(body("选择一天，翻开当天的纸页", 8), matchWrapTop(3)); head.addView(copy, weightedWrap(1f, 0));
        Button close = iconButton("×", "收回日期侧边栏"); close.setOnClickListener(v -> closeDiaryDateDrawer(null)); head.addView(close, new LinearLayout.LayoutParams(dp(34), dp(32))); panel.addView(head);

        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(false); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout dates = new LinearLayout(this); dates.setOrientation(LinearLayout.VERTICAL); dates.setPadding(0, dp(12), dp(4), dp(24)); buildDiaryDateDrawerItems(dates); scroll.addView(dates, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); scrollLp.topMargin = dp(8); panel.addView(scroll, scrollLp);

        int drawerWidth = Math.max(dp(260), (int)(getResources().getDisplayMetrics().widthPixels * .82f));
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(drawerWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START); overlay.addView(panel, panelLp);
        overlay.setOnClickListener(v -> closeDiaryDateDrawer(null));
        content.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panel.setTranslationX(-drawerWidth); overlay.post(() -> { overlay.animate().alpha(1f).setDuration(180).start(); panel.animate().translationX(0f).setDuration(250).start(); });
    }

    private void buildDiaryDateDrawerItems(LinearLayout root) {
        JSONArray all = DiaryState.listEntries(this, diaryBookId);
        if (all.length() == 0) { LinearLayout empty = editorialCard(); TextView text = body("还没有可以翻开的日期。\n先从“更多”里添加一篇日记吧。", 9); text.setGravity(Gravity.CENTER); text.setLineSpacing(dp(4), 1f); empty.addView(text); root.addView(empty, matchWrapTop(12)); return; }
        String lastYear = "", lastMonth = "";
        int i = 0;
        while (i < all.length()) {
            JSONObject first = all.optJSONObject(i); if (first == null) { i++; continue; }
            String date = first.optString("date", ""); int count = 1; int j = i + 1;
            while (j < all.length()) { JSONObject next = all.optJSONObject(j); if (next == null || !date.equals(next.optString("date", ""))) break; count++; j++; }
            String year = date.length() >= 4 ? date.substring(0, 4) : ""; String month = date.length() >= 7 ? date.substring(5, 7) : "";
            if (!year.equals(lastYear)) { TextView yearView = label(year + "年", 9); yearView.setPadding(dp(4), dp(10), 0, dp(4)); root.addView(yearView); lastYear = year; lastMonth = ""; }
            if (!month.equals(lastMonth)) { TextView monthView = title(String.valueOf(parseDiaryNumber(month)) + "月", 13); monthView.setPadding(dp(4), dp(8), 0, dp(5)); root.addView(monthView); lastMonth = month; }
            root.addView(buildDiaryDrawerDateItem(first, date, count), marginBottom(6)); i = j;
        }
    }

    private int parseDiaryNumber(String value) { try { return Integer.parseInt(value); } catch (Exception e) { return 0; } }

    private View buildDiaryDrawerDateItem(JSONObject entry, String date, int count) {
        LinearLayout item = horizontal(); item.setPadding(dp(11), dp(9), dp(10), dp(9));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(diarySelectedDate.equals(date) ? Color.parseColor("#F7E3EB") : Color.parseColor("#FFFFFDFC")); bg.setCornerRadius(dp(17)); bg.setStroke(dp(1), diarySelectedDate.equals(date) ? Color.parseColor("#E3B9C9") : Color.parseColor("#F0E3E7")); item.setBackground(bg);
        String day = date.length() >= 10 ? date.substring(8, 10) : date; TextView dayView = title(String.valueOf(parseDiaryNumber(day)), 19); dayView.setGravity(Gravity.CENTER); dayView.setTextColor(Color.parseColor("#8E6071")); item.addView(dayView, new LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout copy = new LinearLayout(this); copy.setOrientation(LinearLayout.VERTICAL); String entryTitle = entry.optString("title", "没有标题的一页"); copy.addView(title(entryTitle, 11)); copy.addView(body((count > 1 ? count + " 篇 · " : "") + diaryDateDisplay(date), 8), matchWrapTop(2)); item.addView(copy, weightedWrap(1f, 8)); item.addView(label("›", 17));
        item.setOnClickListener(v -> closeDiaryDateDrawer(() -> showDiaryDatePage(date))); item.setClickable(true); item.setFocusable(true); return item;
    }

    private void closeDiaryDateDrawer(Runnable after) {
        FrameLayout overlay = diaryDateDrawerOverlay; LinearLayout panel = diaryDateDrawerPanel;
        if (overlay == null || panel == null) { if (after != null) after.run(); return; }
        overlay.animate().alpha(0f).setDuration(190).start();
        panel.animate().translationX(-Math.max(panel.getWidth(), dp(280))).setDuration(220).withEndAction(() -> { ViewGroup parent = (ViewGroup)overlay.getParent(); if (parent != null) parent.removeView(overlay); if (diaryDateDrawerOverlay == overlay) { diaryDateDrawerOverlay = null; diaryDateDrawerPanel = null; } if (after != null) after.run(); }).start();
    }

    private void removeDiaryDateDrawerImmediately() {
        if (diaryDateDrawerOverlay != null) { ViewGroup parent = (ViewGroup)diaryDateDrawerOverlay.getParent(); if (parent != null) parent.removeView(diaryDateDrawerOverlay); }
        diaryDateDrawerOverlay = null; diaryDateDrawerPanel = null;
    }

    private View buildDiaryEntryPaper(JSONObject entry) {
        LinearLayout paper = new LinearLayout(this); paper.setTag("diary_paper"); paper.setOrientation(LinearLayout.VERTICAL); paper.setPadding(dp(20), dp(18), dp(20), dp(20)); paper.setBackground(new DiaryPaperDrawable()); paper.setElevation(dp(2));
        String entryId = entry.optString("id", "");
        boolean current = entryId.equals(diaryCurrentEntryId);
        int annotationCount = DiaryState.annotationCount(this, entryId);
        LinearLayout meta = horizontal(); TextView time = label(entry.optString("time_label", entry.optString("created_at", "").length() >= 16 ? entry.optString("created_at").substring(11, 16) : ""), 8); time.setTextColor(Color.parseColor("#967584")); meta.addView(time, weightedWrap(1f, 0));
        String moodText = entry.optString("mood", "").trim(); TextView mood = label(moodText, 8); if (moodText.isEmpty()) mood.setVisibility(View.GONE); else { mood.setTextColor(Color.parseColor("#9B6E80")); mood.setPadding(dp(8), dp(2), dp(8), dp(2)); GradientDrawable moodBg = new GradientDrawable(); moodBg.setColor(Color.parseColor("#F7E7ED")); moodBg.setCornerRadius(dp(12)); moodBg.setStroke(dp(1), Color.parseColor("#E8CBD6")); mood.setBackground(moodBg); } meta.addView(mood); paper.addView(meta);
        TextView heading = title(entry.optString("title", "没有标题的一页"), 16); heading.setTypeface(Typeface.create("serif", Typeface.BOLD)); heading.setTextColor(Color.parseColor("#513E48")); paper.addView(heading, matchWrapTop(10));

        if (current) {
            Button edit = actionButton("编辑这一页", false);
            edit.setOnClickListener(v -> editDiaryEntry(entry));
            paper.addView(edit, matchWrapTop(8));
            paper.addView(buildDiaryAnnotationHint(annotationCount), matchWrapTop(10));
            paper.addView(buildDiaryAnnotatedContent(entry), matchWrapTop(9));
        } else {
            TextView content = body(entry.optString("content", ""), 11); content.setTypeface(Typeface.create("serif", Typeface.NORMAL)); content.setTextColor(Color.parseColor("#66535C")); content.setLineSpacing(dp(8), 1f); setDiaryEntryExpanded(content, false); paper.addView(content, matchWrapTop(10));
            if (annotationCount > 0) paper.addView(buildDiaryPaperCountRow(annotationCount), matchWrapTop(9));
        }

        String tags = diaryTagsText(entry.optJSONArray("tags")); if (!tags.isEmpty()) { TextView tagView = body(tags, 8); tagView.setTextColor(Color.parseColor("#A47788")); paper.addView(tagView, matchWrapTop(14)); }
        TextView expandHint = label(current ? "收起全文  ↑" : "点击展开全文  ↓", 8); expandHint.setTextColor(Color.parseColor("#A47788")); paper.addView(expandHint, matchWrapTop(11));
        paper.setContentDescription(current ? "点击收起这篇日记" : "点击展开这篇日记");
        paper.setOnClickListener(v -> { diaryCurrentEntryId = current ? "" : entryId; replaceScrollContent(sectionSee, buildDiaryContentPage(null)); animateDiaryPageSwap(); });
        paper.setClickable(true); paper.setFocusable(true);
        return paper;
    }

    private void editDiaryEntry(JSONObject entry) {
        LinearLayout form = cardColumn();
        EditText name = new EditText(this), body = new EditText(this);
        name.setText(entry.optString("title"));
        body.setText(entry.optString("content"));
        name.setTextColor(UITheme.current(this).text);
        body.setTextColor(UITheme.current(this).text);
        body.setMinLines(3);
        body.setMaxLines(9);
        form.addView(name);
        form.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("编辑日记").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (body.length() > 12000 || name.length() > 100 || body.getText().toString().trim().isEmpty()) {
                body.setError("标题最多 100 字，正文需为 1 至 12000 字"); return;
            }
            String id = entry.optString("id");
            try {
                JSONObject result = DiaryState.updateEntry(this, id, new JSONObject()
                        .put("title", name.getText().toString()).put("content", body.getText().toString()));
                if (!result.optBoolean("ok")) { body.setError("保存失败"); return; }
                dialog.dismiss();
                showDiaryDatePage(entry.optString("date"), id);
            } catch (Exception e) { body.setError("保存失败"); }
        });
    }

    private View buildDiaryAnnotationHint(int annotationCount) {
        LinearLayout row = horizontal(); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.parseColor("#FFFFFBFD")); bg.setCornerRadius(dp(16)); bg.setStroke(dp(1), Color.parseColor("#F0DCE4")); row.setBackground(bg);
        TextView hint = label("☞ 长按段落，留一张页边纸条", 8); hint.setTextColor(Color.parseColor("#9B6E80")); row.addView(hint, weightedWrap(1f, 0));
        if (annotationCount > 0) { TextView count = label("这篇 " + annotationCount + " 张", 8); count.setTextColor(Color.parseColor("#B17286")); row.addView(count); }
        return row;
    }

    private View buildDiaryPaperCountRow(int annotationCount) {
        TextView count = label("✎ 这篇日记有 " + annotationCount + " 张页边纸条", 8); count.setTextColor(Color.parseColor("#B17286")); count.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.parseColor("#FFF7F9")); bg.setCornerRadius(dp(13)); bg.setStroke(dp(1), Color.parseColor("#F0D2DD")); count.setBackground(bg);
        return count;
    }

    private View buildDiaryAnnotatedContent(JSONObject entry) {
        LinearLayout wrap = new LinearLayout(this); wrap.setOrientation(LinearLayout.VERTICAL);
        final String entryId = entry.optString("id", "");
        final JSONArray allNotes = DiaryState.annotationsForEntry(this, entryId);
        ArrayList<String> paragraphs = diaryParagraphs(entry.optString("content", ""));
        if (paragraphs.isEmpty()) {
            TextView empty = body("这一页还是空白的。", 10); empty.setTextColor(Color.parseColor("#8F7882")); wrap.addView(empty);
            return wrap;
        }
        for (int i = 0; i < paragraphs.size(); i++) {
            final int index = i;
            final String quote = paragraphs.get(i);
            JSONArray notes = diaryNotesForParagraph(allNotes, index);
            LinearLayout block = new LinearLayout(this); block.setOrientation(LinearLayout.VERTICAL); block.setPadding(dp(11), dp(9), dp(11), dp(9));
            if (notes.length() > 0) {
                GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.parseColor("#FFF4F7")); bg.setCornerRadius(dp(14)); bg.setStroke(dp(1), Color.parseColor("#F0CCD8")); block.setBackground(bg);
            }
            TextView paragraph = body(quote, 11); paragraph.setTypeface(Typeface.create("serif", Typeface.NORMAL)); paragraph.setTextColor(Color.parseColor("#66535C")); paragraph.setLineSpacing(dp(7), 1f); block.addView(paragraph);
            block.setOnLongClickListener(v -> { showAddDiaryAnnotationDialog(entry, index, quote); return true; });
            paragraph.setOnLongClickListener(v -> { showAddDiaryAnnotationDialog(entry, index, quote); return true; });
            block.setContentDescription("长按给这一段留下页边纸条");
            if (notes.length() > 0) {
                LinearLayout noteHead = horizontal(); noteHead.setGravity(Gravity.CENTER_VERTICAL); noteHead.setPadding(0, dp(8), 0, 0);
                TextView line = new TextView(this); line.setText("│"); line.setTextColor(Color.parseColor("#D9899F")); line.setTextSize(18); noteHead.addView(line);
                TextView chip = label(notes.length() + " 张纸条", 8); chip.setTextColor(Color.parseColor("#B17286")); chip.setPadding(dp(8), dp(3), dp(8), dp(3)); GradientDrawable chipBg = new GradientDrawable(); chipBg.setColor(Color.parseColor("#FFE8F0")); chipBg.setCornerRadius(dp(13)); chipBg.setStroke(dp(1), Color.parseColor("#E8BBC9")); chip.setBackground(chipBg); noteHead.addView(chip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView addMore = label("  长按可再贴一张", 8); addMore.setTextColor(Color.parseColor("#B8939F")); noteHead.addView(addMore, weightedWrap(1f, 0));
                block.addView(noteHead);
                for (int j = 0; j < Math.min(notes.length(), 2); j++) {
                    JSONObject note = notes.optJSONObject(j); if (note == null) continue;
                    block.addView(buildDiaryNotePreview(note), matchWrapTop(7));
                }
                if (notes.length() > 2) { TextView more = label("还有 " + (notes.length() - 2) + " 张，轻点纸条查看", 8); more.setTextColor(Color.parseColor("#B17286")); block.addView(more, matchWrapTop(5)); }
            }
            LinearLayout.LayoutParams lp = matchWrapTop(i == 0 ? 0 : 9); wrap.addView(block, lp);
        }
        return wrap;
    }

    private View buildDiaryNotePreview(JSONObject note) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.parseColor("#FFFFFBF4")); bg.setCornerRadius(dp(12)); bg.setStroke(dp(1), Color.parseColor("#F1D8C9")); card.setBackground(bg); card.setElevation(dp(1));
        TextView tape = label("━━", 8); tape.setTextColor(Color.parseColor("#E8B7C4")); tape.setGravity(Gravity.CENTER); card.addView(tape);
        TextView text = body(note.optString("annotation_text", ""), 9); text.setTextColor(Color.parseColor("#6B555D")); text.setLineSpacing(dp(3), 1f); card.addView(text, matchWrapTop(2));
        String meta = note.optString("mood", "想回应"); String time = note.optString("created_at", ""); if (time.length() >= 16) meta += " · " + time.substring(5, 16);
        TextView info = label(meta, 8); info.setTextColor(Color.parseColor("#B08D98")); card.addView(info, matchWrapTop(6));
        card.setOnClickListener(v -> showDiaryAnnotationDetailDialog(note)); card.setClickable(true); card.setFocusable(true);
        return card;
    }

    private ArrayList<String> diaryParagraphs(String content) {
        ArrayList<String> out = new ArrayList<>();
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) return out;
        String[] chunks = text.split("\\n\\s*\\n");
        for (String chunk : chunks) { String v = chunk.trim(); if (!v.isEmpty()) out.add(v); }
        if (out.isEmpty()) out.add(text);
        return out;
    }

    private JSONArray diaryNotesForParagraph(JSONArray allNotes, int paragraphIndex) {
        JSONArray out = new JSONArray();
        if (allNotes == null) return out;
        for (int i = 0; i < allNotes.length(); i++) { JSONObject note = allNotes.optJSONObject(i); if (note != null && note.optInt("paragraph_index", -1) == paragraphIndex) out.put(note); }
        return out;
    }

    private void showAddDiaryAnnotationDialog(JSONObject entry, int paragraphIndex, String quoteText) {
        LinearLayout fields = new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(8), dp(2), dp(8), dp(10));
        TextView intro = body("把此刻的感受，轻轻贴在这段文字边。", 9); intro.setTextColor(Color.parseColor("#9B6E80")); fields.addView(intro);
        TextView quote = body("“" + diaryClip(quoteText, 120) + "”", 9); quote.setPadding(dp(12), dp(10), dp(12), dp(10)); quote.setTextColor(Color.parseColor("#775E68")); GradientDrawable quoteBg = new GradientDrawable(); quoteBg.setColor(Color.parseColor("#FFFFF8F5")); quoteBg.setCornerRadius(dp(13)); quoteBg.setStroke(dp(1), Color.parseColor("#EBD9D2")); quote.setBackground(quoteBg); fields.addView(quote, matchWrapTop(10));
        final String[] pickedMood = new String[]{"喜欢这里"};
        LinearLayout chips = horizontal(); chips.setPadding(0, dp(10), 0, 0); String[] moods = new String[]{"喜欢这里", "抱抱", "记住了", "想回应"}; TextView[] chipViews = new TextView[moods.length];
        for (int i = 0; i < moods.length; i++) { final String mood = moods[i]; TextView chip = label(mood, 8); chip.setPadding(dp(10), dp(5), dp(10), dp(5)); styleDiaryMoodChip(chip, i == 0); chip.setOnClickListener(v -> { pickedMood[0] = mood; for (int k = 0; k < chipViews.length; k++) styleDiaryMoodChip(chipViews[k], moods[k].equals(pickedMood[0])); }); chipViews[i] = chip; LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); lp.rightMargin = dp(6); chips.addView(chip, lp); }
        fields.addView(chips);
        EditText noteInput = new EditText(this); noteInput.setHint("写一张页边纸条……"); noteInput.setGravity(Gravity.TOP); noteInput.setMinLines(4); noteInput.setMaxLines(8); fields.addView(noteInput, matchWrapTop(10));
        TextView counter = label("0/200", 8); counter.setGravity(Gravity.RIGHT); counter.setTextColor(Color.parseColor("#B08D98")); fields.addView(counter, matchWrapTop(4));
        noteInput.addTextChangedListener(new TextWatcher() { public void beforeTextChanged(CharSequence s, int start, int count, int after) { } public void onTextChanged(CharSequence s, int start, int before, int count) { counter.setText(Math.min(s.length(), 200) + "/200"); } public void afterTextChanged(Editable e) { if (e.length() > 200) e.delete(200, e.length()); } });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("留一张页边纸条").setView(fields).setNegativeButton("取消", null).setPositiveButton("保存纸条", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = noteInput.getText().toString().trim();
            if (text.isEmpty()) { Toast.makeText(this, "先写一点想留下的话", Toast.LENGTH_SHORT).show(); return; }
            JSONObject saved = DiaryState.addAnnotation(this, entry.optString("id", ""), paragraphIndex, quoteText, text, pickedMood[0], "margin_note", "user");
            if (!saved.optBoolean("ok", false)) { Toast.makeText(this, "保存失败：" + saved.optString("error", "请检查内容"), Toast.LENGTH_LONG).show(); return; }
            dialog.dismiss(); Toast.makeText(this, "页边纸条已贴好", Toast.LENGTH_SHORT).show(); showDiaryDatePage(entry.optString("date", ""), entry.optString("id", ""));
        }));
        dialog.show();
    }

    private void styleDiaryMoodChip(TextView chip, boolean selected) {
        if (chip == null) return;
        chip.setTextColor(selected ? Color.parseColor("#9A5268") : Color.parseColor("#9B7C87"));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(selected ? Color.parseColor("#FFE6EE") : Color.parseColor("#FFFFFBFD")); bg.setCornerRadius(dp(14)); bg.setStroke(dp(1), selected ? Color.parseColor("#E6AFC0") : Color.parseColor("#EADBE0")); chip.setBackground(bg);
    }

    private void showDiaryAnnotationDetailDialog(JSONObject note) {
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(8), dp(2), dp(8), dp(10));
        TextView mood = label(note.optString("mood", "页边纸条"), 8); mood.setTextColor(Color.parseColor("#B17286")); box.addView(mood);
        TextView quote = body("批注原文：\n“" + diaryClip(note.optString("quote_text", ""), 160) + "”", 9); quote.setTextColor(Color.parseColor("#826A73")); box.addView(quote, matchWrapTop(9));
        TextView text = body(note.optString("annotation_text", ""), 11); text.setTextColor(Color.parseColor("#5E4852")); text.setLineSpacing(dp(5), 1f); box.addView(text, matchWrapTop(10));
        new AlertDialog.Builder(this).setTitle("页边纸条").setView(box).setNegativeButton("关闭", null).setPositiveButton("删除", (d, w) -> { DiaryState.deleteAnnotation(this, note.optString("id", "")); Toast.makeText(this, "纸条已删除", Toast.LENGTH_SHORT).show(); showDiaryDatePage(diarySelectedDate, diaryCurrentEntryId); }).show();
    }

    private String diaryClip(String text, int max) { if (text == null) return ""; text = text.trim().replaceAll("\\s+", " "); return text.length() <= max ? text : text.substring(0, max) + "…"; }

    private void setDiaryEntryExpanded(TextView content, boolean expanded) {
        content.setMaxLines(expanded ? Integer.MAX_VALUE : 4);
        content.setEllipsize(expanded ? null : TextUtils.TruncateAt.END);
    }

    private View buildDiarySearchResultCard(JSONObject entry) {
        LinearLayout card = editorialCard(); card.setPadding(dp(15), dp(12), dp(15), dp(12));
        LinearLayout head = horizontal(); head.addView(title(entry.optString("title", "没有标题的一页"), 13), weightedWrap(1f, 0)); head.addView(label(entry.optString("mood", ""), 8)); card.addView(head);
        String content = entry.optString("content", ""); if (content.length() > 90) content = content.substring(0, 90) + "…";
        TextView preview = body(content, 9); preview.setMaxLines(3); preview.setLineSpacing(dp(3), 1f); card.addView(preview, matchWrapTop(6));
        String tagText = diaryTagsText(entry.optJSONArray("tags")); if (!tagText.isEmpty()) card.addView(body(tagText, 8), matchWrapTop(7));
        card.setOnClickListener(v -> showDiaryDatePage(entry.optString("date", ""), entry.optString("id", ""))); card.setClickable(true); card.setFocusable(true);
        return card;
    }

    private String diaryTagsText(JSONArray tags) { StringBuilder sb = new StringBuilder(); if (tags != null) for (int i = 0; i < tags.length(); i++) { String tag = tags.optString(i); if (!tag.isEmpty()) { if (sb.length() > 0) sb.append("   "); sb.append("#").append(tag); } } return sb.toString(); }

    private void showDiarySearchDialog() {
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(8), 0, dp(8), 0);
        EditText keyword = new EditText(this); keyword.setHint("标题、正文、标签或心情"); box.addView(keyword);
        EditText from = new EditText(this); from.setHint("开始日期 YYYY-MM-DD（可不填）"); box.addView(from);
        EditText to = new EditText(this); to.setHint("结束日期 YYYY-MM-DD（可不填）"); box.addView(to);
        EditText tags = new EditText(this); tags.setHint("标签，用逗号分隔（可不填）"); box.addView(tags);
        new AlertDialog.Builder(this).setTitle("搜索日记").setView(box).setNegativeButton("取消", null).setPositiveButton("搜索", (d, w) -> {
            JSONArray tagArray = new JSONArray(); for (String tag : tags.getText().toString().split("[,，]")) if (!tag.trim().isEmpty()) tagArray.put(tag.trim());
            JSONArray results = DiaryState.search(this, diaryBookId, keyword.getText().toString(), from.getText().toString().trim(), to.getText().toString().trim(), tagArray);
            diarySelectedDate = ""; replaceScrollContent(sectionSee, buildDiaryContentPage(results));
        }).show();
    }

    private void showDiaryMoreMenu() {
        String[] items = new String[]{"添加日记", "重命名日记本", "更换封面", "删除当前日记", "删除整个日记本"};
        new AlertDialog.Builder(this).setTitle("更多").setItems(items, (d, which) -> { if (which == 0) showAddDiaryEntryDialog(); else if (which == 1) showRenameDiaryBookDialog(); else if (which == 2) showDiaryCoverMenu(); else if (which == 3) confirmDeleteDiaryEntry(); else confirmDeleteDiaryBookFirst(); }).show();
    }

    private void showAddDiaryEntryDialog() {
        if (DiaryState.bookById(this, diaryBookId) == null) { Toast.makeText(this, "先创建一本日记本", Toast.LENGTH_SHORT).show(); return; }
        LinearLayout fields = new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(8), dp(2), dp(8), dp(10));
        EditText titleInput = new EditText(this); titleInput.setHint("标题"); titleInput.setSingleLine(true); fields.addView(titleInput);
        EditText contentInput = new EditText(this); contentInput.setHint("写下今天想留下的内容……"); contentInput.setGravity(Gravity.TOP); contentInput.setMinLines(6); fields.addView(contentInput);
        EditText moodInput = new EditText(this); moodInput.setHint("心情，例如 开心 / 想念 / 安静"); moodInput.setSingleLine(true); fields.addView(moodInput);
        EditText tagsInput = new EditText(this); tagsInput.setHint("标签，用逗号分隔"); tagsInput.setSingleLine(true); fields.addView(tagsInput);
        EditText dateInput = new EditText(this); dateInput.setHint("日期 YYYY-MM-DD"); dateInput.setSingleLine(true); dateInput.setText(diarySelectedDate.isEmpty() ? new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) : diarySelectedDate); fields.addView(dateInput);
        EditText timeInput = new EditText(this); timeInput.setHint("时间段，例如 晚上"); timeInput.setSingleLine(true); timeInput.setText(diaryDefaultTimeLabel()); fields.addView(timeInput);
        ScrollView scroll = new ScrollView(this); scroll.addView(fields, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("添加一篇日记").setView(scroll).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = titleInput.getText().toString().trim(), content = contentInput.getText().toString().trim(), date = dateInput.getText().toString().trim();
            if (title.isEmpty() || content.isEmpty()) { Toast.makeText(this, "请填写标题和正文", Toast.LENGTH_SHORT).show(); return; }
            JSONArray tags = new JSONArray(); for (String tag : tagsInput.getText().toString().split("[,，]")) if (!tag.trim().isEmpty()) tags.put(tag.trim());
            JSONObject saved = DiaryState.writeEntry(this, diaryBookId, title, content, moodInput.getText().toString(), tags, date, timeInput.getText().toString());
            if (!saved.optBoolean("ok", false)) { Toast.makeText(this, "保存失败：" + saved.optString("error", "请检查内容"), Toast.LENGTH_LONG).show(); return; }
            dialog.dismiss(); showDiaryDatePage(saved.optString("date", date), saved.optString("entry_id", "")); Toast.makeText(this, "日记已写进本机", Toast.LENGTH_SHORT).show();
        }));
        dialog.show();
    }

    private String diaryDefaultTimeLabel() { int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY); return hour < 6 ? "深夜" : (hour < 11 ? "早上" : (hour < 14 ? "中午" : (hour < 18 ? "下午" : "晚上"))); }

    private void showRenameDiaryBookDialog() {
        JSONObject book = DiaryState.bookById(this, diaryBookId); if (book == null) return;
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(8), 0, dp(8), 0);
        EditText name = new EditText(this); name.setHint("日记本名字"); name.setText(book.optString("name", "")); box.addView(name);
        EditText subtitle = new EditText(this); subtitle.setHint("封面小字"); subtitle.setText(book.optString("subtitle", "")); box.addView(subtitle);
        new AlertDialog.Builder(this).setTitle("重命名日记本").setView(box).setNegativeButton("取消", null).setPositiveButton("保存", (d, w) -> { DiaryState.renameBook(this, diaryBookId, book.optString("name", ""), name.getText().toString(), subtitle.getText().toString()); if (diaryContentOpen) replaceScrollContent(sectionSee, buildDiaryContentPage(null)); else showDiaryHomePage(); }).show();
    }

    private void showDiaryCoverMenu() {
        new AlertDialog.Builder(this).setTitle("更换封面").setItems(new String[]{"先生的小口袋柔和纸质封面", "从本机选择图片"}, (d, which) -> { if (which == 0) { DiaryState.updateCover(this, diaryBookId, DiaryState.DEFAULT_COVER, ""); showDiaryHomePage(); } else chooseDiaryCover(); }).show();
    }

    private void chooseDiaryCover() { try { Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION); startActivityForResult(i, REQ_DIARY_COVER); } catch (Exception e) { Toast.makeText(this, "系统相册没有接住封面选择", Toast.LENGTH_SHORT).show(); } }

    private void confirmDeleteDiaryEntry() {
        JSONObject entry = DiaryState.entryById(this, diaryCurrentEntryId); if (entry == null) { Toast.makeText(this, "请先轻点选中一篇日记", Toast.LENGTH_SHORT).show(); return; }
        new AlertDialog.Builder(this).setTitle("要删除这篇日记吗？").setMessage("“" + entry.optString("title", "这篇日记") + "”会从本机日记本移除。").setNegativeButton("取消", null).setPositiveButton("删除", (d, w) -> { DiaryState.deleteEntry(this, diaryCurrentEntryId); diaryCurrentEntryId = ""; replaceScrollContent(sectionSee, buildDiaryContentPage(null)); Toast.makeText(this, "日记已删除", Toast.LENGTH_SHORT).show(); }).show();
    }

    private void confirmDeleteDiaryBookFirst() {
        JSONObject book = DiaryState.bookById(this, diaryBookId); if (book == null) return;
        new AlertDialog.Builder(this).setTitle("要删除整个日记本吗？").setMessage("“" + book.optString("name", "这本日记") + "”里的全部纸页都会被移除。这项操作风险较高。").setNegativeButton("取消", null).setPositiveButton("继续确认", (d, w) -> confirmDeleteDiaryBookSecond(book)).show();
    }

    private void confirmDeleteDiaryBookSecond(JSONObject book) {
        new AlertDialog.Builder(this).setTitle("最后确认一次").setMessage("删除后无法在 App 内撤销。确定删除“" + book.optString("name", "这本日记") + "”吗？").setNegativeButton("取消", null).setPositiveButton("删除日记本", (d, w) -> { DiaryState.deleteBook(this, diaryBookId); diaryBookId = ""; showDiaryHomePage(); Toast.makeText(this, "日记本已删除", Toast.LENGTH_SHORT).show(); }).show();
    }

    private void showGuardianCalendarDetailPage() {
        guardianCalendarDetailOpen = true;

        replaceScrollContent(sectionGate, buildGuardianCalendarDetailPage());
        updateGuardianCalendarView();
    }

    private View buildGuardianCalendarDetailPage() {
        LinearLayout root = pageColumn();

        LinearLayout top = horizontal();
        top.setPadding(dp(2), 0, dp(2), 0);
        Button back = iconButton("←", "返回我们");
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        top.addView(title("纪念日历", 19), weightedWrap(1f, 10));
        Button add = iconButton("＋", "添加日子");
        add.setTextSize(16);
        add.setOnClickListener(v -> showCalendarEventDialog());
        top.addView(add, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(top, marginBottom(6));
        LinearLayout.LayoutParams calendarPageLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); calendarPageLp.topMargin = dp(22); calendarPageLp.bottomMargin = dp(12); root.addView(buildGuardianCalendarPage(), calendarPageLp);
        return root;
    }

    private View buildGuardianCalendarPage() {
        LinearLayout root = pageColumn();

        LinearLayout hero = horizontal();
        hero.setPadding(dp(11), dp(7), dp(11), dp(7));
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(UITheme.current(this).soft(18));
        calendarHeroTitle = label("最近", 8);
        calendarHeroTitle.setTextColor(UITheme.current(this).primary);
        calendarHeroDetail = body("日子正在整理。", 9);
        calendarHeroDetail.setSingleLine(true);
        calendarHeroDetail.setEllipsize(TextUtils.TruncateAt.END);
        hero.addView(calendarHeroTitle, new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        hero.addView(calendarHeroDetail, weightedWrap(1f, 6));
        root.addView(hero, marginBottom(8));

        LinearLayout card = editorialCard();
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout monthRow = horizontal();
        Button prev = iconButton("←", "上个月");
        prev.setOnClickListener(v -> { calendarVisibleMonth.add(Calendar.MONTH, -1); ensureCalendarDayValid(); updateGuardianCalendarView(); });
        Button next = iconButton("→", "下个月");
        next.setOnClickListener(v -> { calendarVisibleMonth.add(Calendar.MONTH, 1); ensureCalendarDayValid(); updateGuardianCalendarView(); });
        calendarMonthTitle = title("", 15);
        calendarMonthTitle.setGravity(Gravity.CENTER);
        monthRow.addView(prev, new LinearLayout.LayoutParams(dp(34), dp(30)));
        monthRow.addView(calendarMonthTitle, weightedWrap(1f, 8));
        monthRow.addView(next, new LinearLayout.LayoutParams(dp(34), dp(30)));
        card.addView(monthRow);

        calendarGrid = new LinearLayout(this);
        calendarGrid.setOrientation(LinearLayout.VERTICAL);
        card.addView(calendarGrid, matchWrapTop(5));

        LinearLayout legend = horizontal();
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.addView(legendPill("☾ 节日"), weightedWrap(1f, 0));
        legend.addView(legendPill("★ 我们的日子"), weightedWrap(1f, 5));
        legend.addView(legendPill("✿ 生日"), weightedWrap(1f, 5));
        card.addView(legend, matchWrapTop(7));
        root.addView(card, marginBottom(8));

        LinearLayout detail = editorialCard();
        detail.setPadding(dp(14), dp(12), dp(14), dp(12));
        calendarSelectedTitle = title("选中日期", 13);
        calendarSelectedDetail = body("点一个日子看看。", 9);
        calendarSelectedDetail.setLineSpacing(dp(3), 1f);
        detail.addView(calendarSelectedTitle);
        detail.addView(calendarSelectedDetail, matchWrapTop(5));
        calendarSelectedEventsContainer = new LinearLayout(this);
        calendarSelectedEventsContainer.setOrientation(LinearLayout.VERTICAL);
        detail.addView(calendarSelectedEventsContainer, matchWrapTop(5));
        root.addView(detail, marginBottom(12));

        updateGuardianCalendarView();
        return root;
    }

    private TextView legendPill(String text) {
        TextView tv = body(text, 8);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(6), dp(3), dp(6), dp(3));
        tv.setBackground(UITheme.current(this).soft(14));
        return tv;
    }

    private View calendarSoftDivider() {
        View v = new View(this);
        v.setBackgroundColor(Color.parseColor("#F1E4EC"));
        return v;
    }

    private void ensureCalendarDayValid() {
        Calendar c = (Calendar) calendarVisibleMonth.clone();
        c.set(Calendar.DAY_OF_MONTH, 1);
        int max = c.getActualMaximum(Calendar.DAY_OF_MONTH);
        if (calendarSelectedDay < 1) calendarSelectedDay = 1;
        if (calendarSelectedDay > max) calendarSelectedDay = max;
    }

    private void updateGuardianCalendarView() {
        if (calendarGrid == null || calendarMonthTitle == null) return;
        ensureCalendarDayValid();
        Calendar month = (Calendar) calendarVisibleMonth.clone();
        month.set(Calendar.DAY_OF_MONTH, 1);
        int year = month.get(Calendar.YEAR);
        int monthIndex = month.get(Calendar.MONTH);
        calendarMonthTitle.setText(year + "年" + (monthIndex + 1) + "月");
        calendarGrid.removeAllViews();

        try {
            JSONArray upcoming = CalendarState.upcomingOccurrences(this, 80);
            JSONArray monthEvents = CalendarState.occurrencesForMonth(this, year, monthIndex);
            JSONObject nearest = null;
            for (int i = 0; i < upcoming.length(); i++) {
                JSONObject event = upcoming.optJSONObject(i);
                if (event != null && "our_days".equals(event.optString("group"))) { nearest = event; break; }
            }
            if (calendarHeroTitle != null) calendarHeroTitle.setText("最近");
            if (calendarHeroDetail != null) {
                if (nearest != null) {
                    String lunar = nearest.optString("lunar_label", "");
                    calendarHeroDetail.setText(nearest.optString("title", "重要日子") + " · " + nearest.optString("days_text", "") + (lunar.isEmpty() ? "" : " · " + lunar));
                } else calendarHeroDetail.setText("暂时没有临近日子，可以点右上角“＋”添加。");
            }

            LinearLayout week = horizontal();
            String[] ws = new String[]{"一", "二", "三", "四", "五", "六", "日"};
            for (String w : ws) {
                TextView tv = label(w, 9);
                tv.setGravity(Gravity.CENTER);
                week.addView(tv, weightedWrap(1f, 0));
            }
            calendarGrid.addView(week, marginBottom(3));
            calendarGrid.addView(calendarSoftDivider(), fixedHeight(1, 2));

            int firstOffset = (month.get(Calendar.DAY_OF_WEEK) + 5) % 7;
            int days = month.getActualMaximum(Calendar.DAY_OF_MONTH);
            int day = 1;
            for (int r = 0; r < 6; r++) {
                LinearLayout row = horizontal();
                row.setGravity(Gravity.CENTER);
                for (int col = 0; col < 7; col++) {
                    if ((r == 0 && col < firstOffset) || day > days) {
                        SpaceCell blank = new SpaceCell(this);
                        row.addView(blank, weighted(1f, 0));
                    } else {
                        final int d = day;
                        row.addView(calendarDayCell(year, monthIndex, d, monthEvents), weighted(1f, 0));
                        day++;
                    }
                }
                calendarGrid.addView(row, fixedHeight(38, 0));
                if (r < 5) calendarGrid.addView(calendarSoftDivider(), fixedHeight(1, 1));
            }
            updateCalendarSelectedDetail(year, monthIndex, calendarSelectedDay, monthEvents);
        } catch (Exception e) {
            calendarGrid.addView(body("守护日历读取失败：" + ScreenshotService.shortMsg(e), 10));
        }
    }

    private View calendarDayCell(int year, int monthIndex, int day, JSONArray upcoming) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(1), dp(1), dp(1), dp(1));
        cell.setTag("calendar_day");
        JSONObject event = firstCalendarEventOn(year, monthIndex, day, upcoming);
        boolean hasEvent = event != null;
        boolean selected = day == calendarSelectedDay;
        Calendar today = Calendar.getInstance();
        boolean isToday = today.get(Calendar.YEAR) == year && today.get(Calendar.MONTH) == monthIndex && today.get(Calendar.DAY_OF_MONTH) == day;
        cell.setBackground(calendarDayBackground(event, selected, isToday));
        TextView num = title(String.valueOf(day), hasEvent || selected ? 11 : 10);
        num.setGravity(Gravity.CENTER);
        cell.addView(num);
        TextView mark = body(hasEvent ? calendarMark(event) : (isToday ? "•" : ""), 7);
        mark.setGravity(Gravity.CENTER);
        cell.addView(mark, matchWrapTop(1));
        cell.setOnClickListener(v -> { calendarSelectedDay = day; updateGuardianCalendarView(); });
        cell.setClickable(true);
        return cell;
    }

    private Drawable calendarDayBackground(JSONObject event, boolean selected, boolean today) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(12));
        int stroke = 0;
        int strokeColor = UITheme.current(this).line;
        if (selected) {
            g.setColor(Color.parseColor("#E8DDF5"));
            stroke = dp(1); strokeColor = UITheme.current(this).primary;
        } else if (event != null) {
            String group = event.optString("group", "");
            if ("festival".equals(group)) g.setColor(Color.parseColor("#FFF0C6"));
            else if ("our_days".equals(group)) g.setColor(Color.parseColor("#F1E8FF"));
            else if ("user".equals(group) || "companion".equals(group)) g.setColor(Color.parseColor("#FFE3EF"));
            else g.setColor(Color.parseColor("#F4EEF8"));
        } else {
            g.setColor(Color.TRANSPARENT);
            if (today) { stroke = dp(1); strokeColor = Color.parseColor("#E6B6CB"); }
        }
        if (stroke > 0) g.setStroke(stroke, strokeColor);
        return g;
    }

    private String calendarMark(JSONObject e) {
        String group = e == null ? "" : e.optString("group", "");
        if ("festival".equals(group)) return "☾";
        if ("our_days".equals(group)) return "★";
        if ("user".equals(group) || "companion".equals(group)) return "✿";
        return "•";
    }

    private JSONObject firstCalendarEventOn(int year, int monthIndex, int day, JSONArray upcoming) {
        String target = String.format(Locale.US, "%04d-%02d-%02d", year, monthIndex + 1, day);
        for (int i = 0; i < upcoming.length(); i++) {
            JSONObject e = upcoming.optJSONObject(i);
            if (e != null && target.equals(e.optString("date", ""))) return e;
        }
        return null;
    }

    private void updateCalendarSelectedDetail(int year, int monthIndex, int day, JSONArray upcoming) {
        if (calendarSelectedTitle == null || calendarSelectedDetail == null || calendarSelectedEventsContainer == null) return;
        String target = String.format(Locale.US, "%04d-%02d-%02d", year, monthIndex + 1, day);
        calendarSelectedTitle.setText((monthIndex + 1) + "月" + day + "日");
        calendarSelectedEventsContainer.removeAllViews();
        int count = 0;
        for (int i = 0; i < upcoming.length(); i++) {
            JSONObject e = upcoming.optJSONObject(i);
            if (e == null || !target.equals(e.optString("date", ""))) continue;
            if (count > 0) calendarSelectedEventsContainer.addView(divider(), matchWrapTop(8));
            count++;
            LinearLayout eventCard = new LinearLayout(this);
            eventCard.setOrientation(LinearLayout.VERTICAL);
            eventCard.setPadding(dp(2), dp(7), dp(2), dp(3));
            LinearLayout head = horizontal();
            TextView eventTitle = title(calendarMark(e) + "  " + e.optString("title", "重要日子"), 12);
            head.addView(eventTitle, weightedWrap(1f, 0));
            String group = e.optString("group_label", "");
            TextView tag = label(group.isEmpty() ? "重要日子" : group, 8);
            tag.setGravity(Gravity.CENTER);
            tag.setPadding(dp(8), dp(3), dp(8), dp(3));
            tag.setBackground(UITheme.current(this).soft(13));
            head.addView(tag);
            eventCard.addView(head);
            String lunar = e.optString("lunar_label", "");
            String days = e.optString("days_text", "");
            String note = e.optString("note", "");
            String meta = (lunar.isEmpty() ? "" : lunar + " · ") + days;
            if (!meta.isEmpty()) eventCard.addView(body(meta, 8), matchWrapTop(5));
            eventCard.addView(body(note.isEmpty() ? "没有备注。" : note, 9), matchWrapTop(4));
            if (!e.optBoolean("builtin", false)) {
                LinearLayout actions = horizontal();
                actions.setGravity(Gravity.END);
                Button edit = actionButton("编辑", false);
                edit.setTextSize(9);
                edit.setOnClickListener(v -> showCalendarEventDialog(e));
                Button delete = actionButton("删除", false);
                delete.setTextSize(9);
                delete.setTextColor(Color.parseColor("#B56F78"));
                GradientDrawable danger = new GradientDrawable();
                danger.setColor(Color.parseColor("#F8ECEE"));
                danger.setCornerRadius(dp(14));
                danger.setStroke(dp(1), Color.parseColor("#E9C9CF"));
                delete.setBackground(danger);
                delete.setOnClickListener(v -> confirmDeleteCalendarEvent(e));
                actions.addView(edit, new LinearLayout.LayoutParams(dp(60), dp(30)));
                LinearLayout.LayoutParams deleteLp = new LinearLayout.LayoutParams(dp(60), dp(30));
                deleteLp.leftMargin = dp(7);
                actions.addView(delete, deleteLp);
                eventCard.addView(actions, matchWrapTop(7));
            } else {
                eventCard.addView(body("内置节日", 8), matchWrapTop(5));
            }
            calendarSelectedEventsContainer.addView(eventCard);
        }
        calendarSelectedDetail.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        calendarSelectedDetail.setText("这一天暂时很安静。\n可以点右上角“＋”把它放进窗边。");
    }

    private static class SpaceCell extends View {
        SpaceCell(Context context) { super(context); }
    }

    private final class DiaryPaperDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas) {
            RectF bounds = new RectF(getBounds());
            paint.setShader(null); paint.setAlpha(255); paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.parseColor("#F0E3E8")); canvas.drawRoundRect(bounds, dp(17), dp(17), paint);

            RectF page = new RectF(bounds.left, bounds.top, bounds.right - dp(3), bounds.bottom - dp(3));
            paint.setShader(new LinearGradient(page.left, page.top, page.right, page.bottom,
                    new int[]{Color.parseColor("#FFFDFB"), Color.parseColor("#FFF8F7"), Color.parseColor("#FAF7FF")},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(page, dp(16), dp(16), paint); paint.setShader(null);

            paint.setStrokeWidth(dp(.6f)); paint.setColor(Color.parseColor("#E8DCE2")); paint.setAlpha(108);
            for (float y = page.top + dp(47); y < page.bottom - dp(13); y += dp(26)) canvas.drawLine(page.left + dp(24), y, page.right - dp(13), y, paint);
            paint.setStrokeWidth(dp(.8f)); paint.setColor(Color.parseColor("#E9C6D2")); paint.setAlpha(88);
            canvas.drawLine(page.left + dp(17), page.top + dp(14), page.left + dp(17), page.bottom - dp(14), paint);

            paint.setStrokeWidth(dp(.45f)); paint.setColor(Color.parseColor("#D8BDC8")); paint.setAlpha(20);
            int usableWidth = Math.max(1, (int)page.width() - dp(40)); int usableHeight = Math.max(1, (int)page.height() - dp(30));
            for (int i = 0; i < 14; i++) {
                float x = page.left + dp(23) + ((i * 53) % usableWidth); float y = page.top + dp(15) + ((i * 79) % usableHeight);
                canvas.drawLine(x, y, x + dp(2 + i % 3), y + (i % 2 == 0 ? 0 : dp(.35f)), paint);
            }
            paint.setAlpha(255); paint.setShader(null);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) { paint.setColorFilter(colorFilter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private void replaceScrollContent(View scroll, View content) {
        if (!(scroll instanceof ScrollView)) return;
        ScrollView s = (ScrollView) scroll;
        s.removeAllViews();
        s.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        s.setClipToPadding(false);
    }

    private View take(View view) {
        if (view == null) return new View(this);
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        return view;
    }

    private LinearLayout scrollColumn(View scroll) {
        if (!(scroll instanceof ScrollView) || ((ScrollView) scroll).getChildCount() == 0) return null;
        View child = ((ScrollView) scroll).getChildAt(0);
        return child instanceof LinearLayout ? (LinearLayout) child : null;
    }

    private LinearLayout pageColumn() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(0, 0, 0, dp(12)); return l; }
    private LinearLayout cardColumn() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(dp(16), dp(15), dp(16), dp(15)); l.setBackground(UITheme.current(this).card(22, .45f)); return l; }
    private LinearLayout editorialCard() { LinearLayout l = cardColumn(); l.setElevation(dp(.5f)); return l; }
    private LinearLayout horizontal() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private TextView label(String text, float size) { TextView v = new TextView(this); v.setText(text); v.setTextSize(size); v.setTextColor(UITheme.current(this).primary); v.setLetterSpacing(.05f); return v; }
    private TextView title(String text, float size) { TextView v = new TextView(this); v.setText(text); v.setTextSize(size); v.setTextColor(UITheme.current(this).text); v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); return v; }
    private TextView body(String text, float size) { TextView v = new TextView(this); v.setText(text); v.setTextSize(size); v.setTextColor(UITheme.current(this).subtext); return v; }
    private View divider() { View v = new View(this); v.setBackgroundColor(UITheme.current(this).line); v.setAlpha(.55f); v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))); return v; }
    private Button actionButton(String text, boolean primary) { Button b = new Button(this); b.setText(text); b.setTextSize(14); b.setAllCaps(false); b.setMinHeight(dp(48)); UITheme t = UITheme.current(this); b.setBackground(primary ? t.pill(true) : t.chip(false)); b.setTextColor(primary ? Color.WHITE : t.text); return b; }
    private Button iconButton(String text, String description) { Button b = actionButton(text, false); b.setContentDescription(description); b.setTextSize(16); b.setPadding(0, 0, 0, 0); return b; }
    private LinearLayout.LayoutParams marginBottom(int bottom) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); p.bottomMargin = dp(bottom); return p; }
    private LinearLayout.LayoutParams matchWrapTop(int top) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); p.topMargin = dp(top); return p; }
    private LinearLayout.LayoutParams weighted(float weight, int left) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight); p.leftMargin = dp(left); return p; }
    private LinearLayout.LayoutParams weightedWrap(float weight, int left) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight); p.leftMargin = dp(left); return p; }
    private LinearLayout.LayoutParams fixedHeight(int height, int bottom) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height)); p.bottomMargin = dp(bottom); return p; }

    private void loadSettings() {
        SharedPreferences prefs = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE);
        if (serverUrl != null) serverUrl.setText(prefs.getString(AppPrefs.KEY_SERVER, ""));
        if (tokenInput != null) tokenInput.setText(prefs.getString(AppPrefs.KEY_TOKEN, ""));
        if (deviceInput != null) deviceInput.setText(prefs.getString(AppPrefs.KEY_DEVICE, "android-phone"));
        if (intervalInput != null) intervalInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_INTERVAL, AppPrefs.DEFAULT_POLL_INTERVAL_MS)));
        if (weatherAliasInput != null) weatherAliasInput.setText(WeatherState.currentLocation(this).optString("name", "家"));
        if (weatherCityInput != null) weatherCityInput.setText(WeatherState.currentLocation(this).optString("city", ""));
        if (weatherNoteInput != null) weatherNoteInput.setText(WeatherState.currentLocation(this).optString("note", ""));
        if (foregroundPopupEnabled != null) foregroundPopupEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_FOREGROUND_POPUP, true));
        if (remindersEnabled != null) remindersEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_ACTIVE_REMINDERS, true));
        if (batteryRuleEnabled != null) batteryRuleEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_RULE_BATTERY, true));
        if (screenRuleEnabled != null) screenRuleEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_RULE_SCREEN, true));
        if (waterRuleEnabled != null) waterRuleEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_RULE_WATER, false));
        if (restRuleEnabled != null) restRuleEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_RULE_REST, true));
        if (cycleEnabled != null) cycleEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_CYCLE_ENABLED, false));
        if (homeModeEnabled != null) homeModeEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_HOME_MODE_ENABLED, false));
        if (homeModeForceEnabled != null) homeModeForceEnabled.setChecked(prefs.getBoolean(AppPrefs.KEY_HOME_MODE_FORCE, false));
        if (batteryThresholdInput != null) batteryThresholdInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_BATTERY_THRESHOLD, 20)));
        if (screenThresholdInput != null) screenThresholdInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_SCREEN_THRESHOLD_MIN, 240)));
        if (waterIntervalInput != null) waterIntervalInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_WATER_INTERVAL_MIN, 120)));
        if (restIntervalInput != null) restIntervalInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_REST_INTERVAL_MIN, 90)));
        if (lastPeriodStartInput != null) lastPeriodStartInput.setText(prefs.getString(AppPrefs.KEY_LAST_PERIOD_START, ""));
        if (cycleLengthInput != null) cycleLengthInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_CYCLE_LENGTH, 30)));
        if (periodLengthInput != null) periodLengthInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_PERIOD_LENGTH, 6)));
        if (cycleRemindBeforeInput != null) cycleRemindBeforeInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_CYCLE_REMIND_BEFORE, 3)));
        if (userNameInput != null) userNameInput.setText(AppPrefs.userName(this));
        if (companionNameInput != null) companionNameInput.setText(AppPrefs.companionName(this));
        if (targetAppsInput != null) targetAppsInput.setText(AppPrefs.targetAppsText(this));
        if (homeThresholdInput != null) homeThresholdInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_HOME_THRESHOLD_MIN, 10)));
        if (homeCooldownInput != null) homeCooldownInput.setText(String.valueOf(prefs.getInt(AppPrefs.KEY_HOME_COOLDOWN_MIN, 5)));
        if (homeTargetInput != null) homeTargetInput.setText(AppPrefs.homeTargetPackage(this));
        if (appGateEnabled != null) appGateEnabled.setChecked(prefs.getBoolean(AppGate.KEY_ENABLED, true));
        if (guidianEnabled != null) guidianEnabled.setChecked(prefs.getBoolean(GuidianState.KEY_ENABLED, true));
        if (guidianRemoteEnabled != null) guidianRemoteEnabled.setChecked(prefs.getBoolean(GuidianState.KEY_ALLOW_REMOTE, true));
        if (guidianFullscreenEnabled != null) guidianFullscreenEnabled.setChecked(prefs.getBoolean(GuidianState.KEY_FULLSCREEN, true));
        if (guidianQuietEnabled != null) guidianQuietEnabled.setChecked(prefs.getBoolean(GuidianState.KEY_QUIET_ENABLED, true));
        if (guidianIntervalInput != null) guidianIntervalInput.setText(String.valueOf(prefs.getInt(GuidianState.KEY_INTERVAL_MIN, 180)));
        if (guidianCooldownInput != null) guidianCooldownInput.setText(String.valueOf(prefs.getInt(GuidianState.KEY_COOLDOWN_MIN, 60)));
        if (guidianDailyMaxInput != null) guidianDailyMaxInput.setText(String.valueOf(prefs.getInt(GuidianState.KEY_DAILY_MAX, 3)));
        if (guidianQuietStartInput != null) guidianQuietStartInput.setText(prefs.getString(GuidianState.KEY_QUIET_START, "23:30"));
        if (guidianQuietEndInput != null) guidianQuietEndInput.setText(prefs.getString(GuidianState.KEY_QUIET_END, "08:00"));
        if (guidianTargetPackageInput != null) guidianTargetPackageInput.setText(prefs.getString(GuidianState.KEY_TARGET_PACKAGE, AppPrefs.homeTargetPackage(this)));
        if (guidianPromptInput != null) guidianPromptInput.setText(prefs.getString(GuidianState.KEY_PROMPTS, GuidianState.defaultPrompts(this)));
        if (guidianReasonInput != null) guidianReasonInput.setText(prefs.getString(GuidianState.KEY_REASONS, GuidianState.defaultReasons()));
    }

    private void bindConnectionAutoSave() {
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { saveConnectionSettingsOnly(false); updateConnectionInfo(); }
            @Override public void afterTextChanged(Editable s) { }
        };
        View.OnFocusChangeListener saveOnBlur = (v, focused) -> { if (!focused) saveConnectionSettingsOnly(true); };
        if (serverUrl != null) { serverUrl.addTextChangedListener(watcher); serverUrl.setOnFocusChangeListener(saveOnBlur); }
        if (tokenInput != null) { tokenInput.addTextChangedListener(watcher); tokenInput.setOnFocusChangeListener(saveOnBlur); }
        if (deviceInput != null) { deviceInput.addTextChangedListener(watcher); deviceInput.setOnFocusChangeListener(saveOnBlur); }
        if (intervalInput != null) { intervalInput.addTextChangedListener(watcher); intervalInput.setOnFocusChangeListener(saveOnBlur); }
    }

    private void bindHomeModeAutoSave() {
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { saveHomeModeSettingsOnly(false); }
        };
        View.OnFocusChangeListener saveOnBlur = (v, focused) -> { if (!focused) saveHomeModeSettingsOnly(true); };
        if (targetAppsInput != null) { targetAppsInput.addTextChangedListener(watcher); targetAppsInput.setOnFocusChangeListener(saveOnBlur); }
        if (homeThresholdInput != null) { homeThresholdInput.addTextChangedListener(watcher); homeThresholdInput.setOnFocusChangeListener(saveOnBlur); }
        if (homeCooldownInput != null) { homeCooldownInput.addTextChangedListener(watcher); homeCooldownInput.setOnFocusChangeListener(saveOnBlur); }
        if (homeTargetInput != null) { homeTargetInput.addTextChangedListener(watcher); homeTargetInput.setOnFocusChangeListener(saveOnBlur); }
        if (homeModeEnabled != null) homeModeEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> saveHomeModeSettingsOnly(true));
        if (homeModeForceEnabled != null) homeModeForceEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> saveHomeModeSettingsOnly(true));
    }

    private void saveHomeModeSettingsOnly(boolean blocking) {
        SharedPreferences prefs = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE);
        boolean enabled = homeModeEnabled != null && homeModeEnabled.isChecked();
        boolean force = homeModeForceEnabled != null && homeModeForceEnabled.isChecked();
        String normalizedTargets = targetAppsInput == null ? prefs.getString(AppPrefs.KEY_TARGET_APPS, "") : AppPrefs.normalizeTargetApps(targetAppsInput.getText().toString());
        String watchPackages = collectPackagesFromTargets(normalizedTargets);
        int threshold = homeThresholdInput == null ? prefs.getInt(AppPrefs.KEY_HOME_THRESHOLD_MIN, 10) : parseInt(homeThresholdInput.getText().toString().trim(), 10, 1, 240);
        int cooldown = homeCooldownInput == null ? prefs.getInt(AppPrefs.KEY_HOME_COOLDOWN_MIN, 5) : parseInt(homeCooldownInput.getText().toString().trim(), 5, 1, 240);
        String homeTarget = homeTargetInput == null ? prefs.getString(AppPrefs.KEY_HOME_TARGET_PACKAGE, "") : AppPrefs.saveHomeTarget(this, homeTargetInput.getText().toString().trim());

        boolean changed = prefs.getBoolean(AppPrefs.KEY_HOME_MODE_ENABLED, false) != enabled
                || prefs.getBoolean(AppPrefs.KEY_HOME_MODE_FORCE, false) != force
                || !prefs.getString(AppPrefs.KEY_TARGET_APPS, "").equals(normalizedTargets)
                || !prefs.getString(AppPrefs.KEY_HOME_WATCH_PACKAGES, "").equals(watchPackages)
                || prefs.getInt(AppPrefs.KEY_HOME_THRESHOLD_MIN, 10) != threshold
                || prefs.getInt(AppPrefs.KEY_HOME_COOLDOWN_MIN, 5) != cooldown
                || !prefs.getString(AppPrefs.KEY_HOME_TARGET_PACKAGE, "").equals(homeTarget);

        SharedPreferences.Editor e = prefs.edit()
                .putBoolean(AppPrefs.KEY_HOME_MODE_ENABLED, enabled)
                .putBoolean(AppPrefs.KEY_HOME_MODE_FORCE, force)
                .putString(AppPrefs.KEY_TARGET_APPS, normalizedTargets)
                .putString(AppPrefs.KEY_HOME_WATCH_PACKAGES, watchPackages)
                .putInt(AppPrefs.KEY_HOME_THRESHOLD_MIN, threshold)
                .putInt(AppPrefs.KEY_HOME_COOLDOWN_MIN, cooldown)
                .putString(AppPrefs.KEY_HOME_TARGET_PACKAGE, homeTarget);
        if (blocking) e.commit(); else e.apply();
        if (changed) HomeMode.resetTracking(this);
        if (homeModeStatusText != null) homeModeStatusText.setText(HomeMode.pretty(this));
    }

    private String collectPackagesFromTargets(String normalizedTargets) {
        StringBuilder packages = new StringBuilder();
        String source = normalizedTargets == null ? "" : normalizedTargets;
        for (String line : source.split("\n")) {
            String[] parts = line.split("\\|", 2);
            if (parts.length == 2 && AppPrefs.isPackageLike(parts[1].trim())) {
                if (packages.length() > 0) packages.append(',');
                packages.append(parts[1].trim());
            }
        }
        String normalized = AppPrefs.normalizePackageCsv(packages.toString());
        return normalized.isEmpty() ? AppPrefs.DEFAULT_HOME_WATCH_PACKAGES : normalized;
    }

    private void saveConnectionSettingsOnly(boolean blocking) {
        SharedPreferences.Editor e = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit();
        if (serverUrl != null) e.putString(AppPrefs.KEY_SERVER, serverUrl.getText().toString().trim());
        if (tokenInput != null) e.putString(AppPrefs.KEY_TOKEN, tokenInput.getText().toString().trim());
        if (deviceInput != null) {
            String device = deviceInput.getText().toString().trim();
            e.putString(AppPrefs.KEY_DEVICE, device.isEmpty() ? "android-phone" : device);
        }
        if (intervalInput != null) e.putInt(AppPrefs.KEY_INTERVAL, parseInterval(intervalInput.getText().toString().trim()));
        if (blocking) e.commit(); else e.apply();
    }

    private void saveSettings() {
        SharedPreferences.Editor e = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit();
        if (serverUrl != null) e.putString(AppPrefs.KEY_SERVER, serverUrl.getText().toString().trim());
        if (tokenInput != null) e.putString(AppPrefs.KEY_TOKEN, tokenInput.getText().toString().trim());
        if (deviceInput != null) e.putString(AppPrefs.KEY_DEVICE, deviceInput.getText().toString().trim().isEmpty() ? "android-phone" : deviceInput.getText().toString().trim());
        if (userNameInput != null) e.putString(AppPrefs.KEY_USER_NAME, userNameInput.getText().toString().trim().isEmpty() ? AppPrefs.DEFAULT_USER_NAME : userNameInput.getText().toString().trim());
        if (companionNameInput != null) e.putString(AppPrefs.KEY_COMPANION_NAME, companionNameInput.getText().toString().trim().isEmpty() ? AppPrefs.DEFAULT_COMPANION_NAME : companionNameInput.getText().toString().trim());
        if (intervalInput != null) e.putInt(AppPrefs.KEY_INTERVAL, parseInterval(intervalInput.getText().toString().trim()));
        if (foregroundPopupEnabled != null) e.putBoolean(AppPrefs.KEY_FOREGROUND_POPUP, foregroundPopupEnabled.isChecked());
        if (remindersEnabled != null) e.putBoolean(AppPrefs.KEY_ACTIVE_REMINDERS, remindersEnabled.isChecked());
        if (batteryRuleEnabled != null) e.putBoolean(AppPrefs.KEY_RULE_BATTERY, batteryRuleEnabled.isChecked());
        if (batteryThresholdInput != null) e.putInt(AppPrefs.KEY_BATTERY_THRESHOLD, parseInt(batteryThresholdInput.getText().toString().trim(), 20, 5, 80));
        if (screenRuleEnabled != null) e.putBoolean(AppPrefs.KEY_RULE_SCREEN, screenRuleEnabled.isChecked());
        if (screenThresholdInput != null) e.putInt(AppPrefs.KEY_SCREEN_THRESHOLD_MIN, parseInt(screenThresholdInput.getText().toString().trim(), 240, 30, 1440));
        if (waterRuleEnabled != null) e.putBoolean(AppPrefs.KEY_RULE_WATER, waterRuleEnabled.isChecked());
        if (waterIntervalInput != null) e.putInt(AppPrefs.KEY_WATER_INTERVAL_MIN, parseInt(waterIntervalInput.getText().toString().trim(), 120, 30, 720));
        if (restRuleEnabled != null) e.putBoolean(AppPrefs.KEY_RULE_REST, restRuleEnabled.isChecked());
        if (restIntervalInput != null) e.putInt(AppPrefs.KEY_REST_INTERVAL_MIN, parseInt(restIntervalInput.getText().toString().trim(), 90, 30, 720));
        if (cycleEnabled != null) e.putBoolean(AppPrefs.KEY_CYCLE_ENABLED, cycleEnabled.isChecked());
        if (lastPeriodStartInput != null) e.putString(AppPrefs.KEY_LAST_PERIOD_START, lastPeriodStartInput.getText().toString().trim());
        if (cycleLengthInput != null) e.putInt(AppPrefs.KEY_CYCLE_LENGTH, parseInt(cycleLengthInput.getText().toString().trim(), 30, 15, 60));
        if (periodLengthInput != null) e.putInt(AppPrefs.KEY_PERIOD_LENGTH, parseInt(periodLengthInput.getText().toString().trim(), 6, 1, 14));
        if (cycleRemindBeforeInput != null) e.putInt(AppPrefs.KEY_CYCLE_REMIND_BEFORE, parseInt(cycleRemindBeforeInput.getText().toString().trim(), 3, 0, 14));
        if (homeModeEnabled != null) e.putBoolean(AppPrefs.KEY_HOME_MODE_ENABLED, homeModeEnabled.isChecked());
        if (homeModeForceEnabled != null) e.putBoolean(AppPrefs.KEY_HOME_MODE_FORCE, homeModeForceEnabled.isChecked());
        if (targetAppsInput != null) {
            String normalizedTargets = AppPrefs.normalizeTargetApps(targetAppsInput.getText().toString());
            e.putString(AppPrefs.KEY_TARGET_APPS, normalizedTargets);
            e.putString(AppPrefs.KEY_HOME_WATCH_PACKAGES, collectPackagesFromTargets(normalizedTargets));
        }
        if (homeThresholdInput != null) e.putInt(AppPrefs.KEY_HOME_THRESHOLD_MIN, parseInt(homeThresholdInput.getText().toString().trim(), 10, 1, 240));
        if (homeCooldownInput != null) e.putInt(AppPrefs.KEY_HOME_COOLDOWN_MIN, parseInt(homeCooldownInput.getText().toString().trim(), 5, 1, 240));
        if (homeTargetInput != null) e.putString(AppPrefs.KEY_HOME_TARGET_PACKAGE, AppPrefs.saveHomeTarget(this, homeTargetInput.getText().toString().trim()));
        if (appGateEnabled != null) e.putBoolean(AppGate.KEY_ENABLED, appGateEnabled.isChecked());
        if (guidianEnabled != null) e.putBoolean(GuidianState.KEY_ENABLED, guidianEnabled.isChecked());
        if (guidianRemoteEnabled != null) e.putBoolean(GuidianState.KEY_ALLOW_REMOTE, guidianRemoteEnabled.isChecked());
        if (guidianFullscreenEnabled != null) e.putBoolean(GuidianState.KEY_FULLSCREEN, guidianFullscreenEnabled.isChecked());
        if (guidianQuietEnabled != null) e.putBoolean(GuidianState.KEY_QUIET_ENABLED, guidianQuietEnabled.isChecked());
        if (guidianIntervalInput != null) e.putInt(GuidianState.KEY_INTERVAL_MIN, parseInt(guidianIntervalInput.getText().toString().trim(), 180, 15, 10080));
        if (guidianCooldownInput != null) e.putInt(GuidianState.KEY_COOLDOWN_MIN, parseInt(guidianCooldownInput.getText().toString().trim(), 60, 0, 10080));
        if (guidianDailyMaxInput != null) e.putInt(GuidianState.KEY_DAILY_MAX, parseInt(guidianDailyMaxInput.getText().toString().trim(), 3, 0, 99));
        if (guidianQuietStartInput != null) e.putString(GuidianState.KEY_QUIET_START, guidianQuietStartInput.getText().toString().trim().isEmpty() ? "23:30" : guidianQuietStartInput.getText().toString().trim());
        if (guidianQuietEndInput != null) e.putString(GuidianState.KEY_QUIET_END, guidianQuietEndInput.getText().toString().trim().isEmpty() ? "08:00" : guidianQuietEndInput.getText().toString().trim());
        if (guidianTargetPackageInput != null) e.putString(GuidianState.KEY_TARGET_PACKAGE, AppPrefs.saveHomeTarget(this, guidianTargetPackageInput.getText().toString().trim()));
        if (guidianPromptInput != null) e.putString(GuidianState.KEY_PROMPTS, guidianPromptInput.getText().toString());
        if (guidianReasonInput != null) e.putString(GuidianState.KEY_REASONS, guidianReasonInput.getText().toString());
        e.apply();
    }

    private void bindDrawer(Button b, View drawer, String title) {
        if (b == null || drawer == null) return;
        b.setTag("drawer");
        b.setText(title + "  ›");
        b.setOnClickListener(v -> {
            boolean show = drawer.getVisibility() != View.VISIBLE;
            drawer.setVisibility(show ? View.VISIBLE : View.GONE);
            b.setText(title + (show ? "  ˄" : "  ›"));
            applyVisualTheme();
        });
    }
    private void bindThemeButton(Button b, String name) {
        if (b == null) return;
        b.setOnClickListener(v -> {
            AppPrefs.get(this).edit().putString(AppPrefs.KEY_THEME, name).apply();
            applyVisualTheme();
            updateUI();
            Toast.makeText(this, "主题已切换为 " + name, Toast.LENGTH_SHORT).show();
        });
    }

    private void bindGuidianThemeButton(Button b, String name) {
        if (b == null) return;
        b.setOnClickListener(v -> {
            AppPrefs.get(this).edit().putString(GuidianState.KEY_THEME, name).apply();
            updateUI();
            Toast.makeText(this, "归电主题已切换为 " + name, Toast.LENGTH_SHORT).show();
        });
    }

    private void applyVisualTheme() {
        UITheme t = UITheme.current(this);
        View root = ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        if (root != null) root.setBackgroundColor("白桃粉".equals(t.name) ? 0xfffaf8f2 : t.bgTop);
        getWindow().setStatusBarColor(t.bgTop);
        getWindow().setNavigationBarColor(t.bgBottom);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (t.dark) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR; else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (t.dark) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; else flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        styleTree(root, t, false);
        styleThemeButton(themeCreamButton, t, "奶油绿"); styleThemeButton(themeBlueButton, t, "雾蓝白"); styleThemeButton(themePeachButton, t, "白桃粉"); styleThemeButton(themeNightButton, t, "夜航黑"); styleThemeButton(themeMintButton, t, "薄荷透明"); styleThemeButton(themePurpleButton, t, "星云紫");
        styleGuidianThemeButton(guidianThemeDuskButton, t, "粉色"); styleGuidianThemeButton(guidianThemeCloudButton, t, "白色"); styleGuidianThemeButton(guidianThemeBerryButton, t, "黑色");
        if (statusText != null) { statusText.setBackground(t.soft(18)); statusText.setPadding(dp(12), dp(7), dp(12), dp(7)); }
        if (testGuidianButton != null) { testGuidianButton.setBackground(t.pill(true)); testGuidianButton.setTextColor(Color.WHITE); }
        if (saveGuidianSettingsButton != null) { saveGuidianSettingsButton.setBackground(t.pill(true)); saveGuidianSettingsButton.setTextColor(Color.WHITE); }
        if (toggleButton != null) { toggleButton.setBackground(serviceRunning ? dangerPill(t) : t.pill(true)); toggleButton.setTextColor(Color.WHITE); }
        if (themeText != null) themeText.setTextColor(t.subtext);
        if (statusText != null) statusText.setTextColor(serviceRunning && isAccessibilityServiceEnabled() ? t.primary : t.subtext);
    }

    private GradientDrawable dangerPill(UITheme t) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(t.danger);
        g.setCornerRadius(dp(15));
        return g;
    }

    private void styleTree(View v, UITheme t, boolean insideCard) {
        if (v == null) return;
        if ("settings_line".equals(v.getTag())) v.setBackgroundColor(t.line);
        if (v instanceof ImageView && v.getTag() instanceof Integer && settingsHome != null) {
            int icon = (Integer) v.getTag();
            int hue = icon == R.drawable.ic_cloud ? 0xff6493c4 : icon == R.drawable.ic_heart_wave ? 0xffbd6486 :
                    icon == R.drawable.ic_shield ? 0xff719880 : icon == R.drawable.ic_book ? 0xffc28a43 : t.primary;
            ((ImageView)v).setColorFilter(UITheme.blend(t.text, hue, .65f));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(11)); bg.setColor(UITheme.blend(t.card,hue,t.dark ? .28f : .16f));
            v.setBackground(bg);
        }
        if (v instanceof ImageView && "hero_side_flower_overlay".equals(v.getTag())) v.setAlpha(t.dark ? .58f : .96f);
        else if (v instanceof ImageView && "decorative_art".equals(v.getTag())) v.setAlpha(t.dark ? .52f : .92f);
        if (v instanceof ImageView && "theme_icon".equals(v.getTag())) { ((ImageView) v).setColorFilter(t.primary); v.setBackground(t.soft(18)); }
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            tv.setIncludeFontPadding(false);
            tv.setTypeface(Typeface.create(tv.getTextSize() >= dp(17) ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            if (tv instanceof Button && !(tv instanceof CheckBox)) {
                if (tv == tabSettings) {
                    tv.setBackground(t.soft(16)); tv.setTextSize(14); tv.setTextColor(t.text);
                    tv.setMinWidth(dp(62)); tv.setMinHeight(dp(48)); tv.setStateListAnimator(null); tv.setElevation(0);
                } else if ("drawer".equals(tv.getTag())) styleDrawerButton((Button) tv, t);
                else styleButton((Button) tv, t);
            } else if (tv instanceof EditText) {
                tv.setTextColor(t.text); tv.setHintTextColor(t.subtext); tv.setTextSize(Math.min(13, tv.getTextSize() / getResources().getDisplayMetrics().scaledDensity));
            } else {
                tv.setTextColor(tv.getTextSize() >= dp(16) ? t.text : t.subtext);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            boolean childInsideCard = insideCard;
            if (v instanceof LinearLayout && !"settings_row".equals(v.getTag()) && v.getBackground() != null && !"calendar_day".equals(v.getTag()) && !"diary_paper".equals(v.getTag()) && v != ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0)) {
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                boolean bottomBar = lp != null && lp.height <= dp(52) && lp.height >= dp(42);
                if (!bottomBar) {
                    if ("hero_panel".equals(v.getTag())) v.setBackground(t.hero());
                    else if ("status_strip".equals(v.getTag())) v.setBackground(t.soft(14));
                    else v.setBackground(t.card(20, 0.45f));
                    v.setElevation(v == settingsHome ? 0 : dp(1));
                    childInsideCard = true;
                }
            }
            for (int i = 0; i < g.getChildCount(); i++) styleTree(g.getChildAt(i), t, childInsideCard);
        }
    }

    private void styleButton(Button b, UITheme t) {
        if (b == null) return;
        b.setAllCaps(false);
        b.setIncludeFontPadding(false);
        b.setTextColor(t.text);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(t.chip(false));
        b.setTextSize(15);
        b.setMinHeight(dp(48));
        if (b.getLayoutParams() != null) b.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        b.setPadding(dp(10), 0, dp(10), 0);
    }

    private void styleDrawerButton(Button b, UITheme t) {
        if (b == null) return;
        b.setBackground(t.chip(false));
        b.setTextColor(t.text);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setMinHeight(dp(48));
        b.setTextSize(15);
        b.setPadding(dp(14), 0, dp(14), 0);
        ViewGroup.LayoutParams lp = b.getLayoutParams();
        if (lp != null) { lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; b.setLayoutParams(lp); }
    }

    private void styleThemeButton(Button b, UITheme t, String name) {
        if (b == null) return;
        boolean selected = name.equals(t.name);
        b.setBackground(t.chip(selected));
        b.setTextColor(selected ? t.primary : t.subtext);
        b.setMinHeight(dp(48));
        ViewGroup.LayoutParams lp = b.getLayoutParams();
        if (lp != null) { lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; b.setLayoutParams(lp); }
    }

    private void styleGuidianThemeButton(Button b, UITheme t, String name) {
        if (b == null) return;
        boolean selected = name.equals(GuidianState.themeName(this));
        b.setBackground(t.chip(selected));
        b.setTextColor(selected ? t.primary : t.subtext);
        b.setMinHeight(dp(48));
        ViewGroup.LayoutParams lp = b.getLayoutParams();
        if (lp != null) { lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; b.setLayoutParams(lp); }
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    @Override protected void onResume() { super.onResume(); if (isFinishing() || !"settings".equals(currentTab)) return; serviceRunning = CompanionService.isRunning(); updateUI(); if (recentlyOpenedAccessibilitySettings()) scheduleAccessibilityFollowupChecks(); uiHandler.removeCallbacks(refreshTick); uiHandler.post(refreshTick); }
    @Override protected void onPause() { if (topHeader != null) saveConnectionSettingsOnly(true); uiHandler.removeCallbacks(refreshTick); super.onPause(); }
    @Override protected void onStop() { if (topHeader != null) saveConnectionSettingsOnly(true); super.onStop(); }

    @Override public void onBackPressed() {
        if (diaryDateDrawerOverlay != null) { closeDiaryDateDrawer(null); return; }
        if (diaryContentOpen) { showDiaryHomePage(); return; }
        if (!parents.isEmpty()) {
            View focus = getCurrentFocus();
            if (focus != null) {
                focus.clearFocus();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
            showSettingsPage(parents.pop());
            return;
        }
        super.onBackPressed();
    }

    private JSONObject saveCalendarEventValues(String id, String title, String date, String group, String note, boolean lunar, boolean repeat, boolean banner) {
        title = title == null ? "" : title.trim();
        date = date == null ? "" : date.trim();
        group = group == null ? "" : group.trim();
        note = note == null ? "" : note.trim();
        if (group.isEmpty()) group = "our_days";
        if (title.isEmpty() || date.isEmpty()) {
            Toast.makeText(this, "先填标题和日期", Toast.LENGTH_SHORT).show();
            JSONObject out = new JSONObject();
            try { out.put("ok", false).put("error", "title_or_date_required"); } catch (Exception ignored) { }
            return out;
        }
        boolean editing = id != null && !id.trim().isEmpty();
        JSONObject saved = CalendarState.upsertEvent(this, editing ? id : "", title, lunar ? "lunar" : "solar", date, 0, 0, false, repeat ? "yearly" : "none", group, note, 3, banner, "user");
        boolean ok = saved.optBoolean("ok", false);
        if (ok) CompanionWindowState.recordJourney(this, editing ? "编辑守护日历" : "添加守护日历", (editing ? "更新" : "记下") + "「" + title + "」");
        DebugState.append(this, ok ? ("已" + (editing ? "更新" : "保存") + "守护日历：" + title + " · " + date) : ("守护日历保存失败：" + saved.toString()));
        Toast.makeText(this, ok ? (editing ? "已更新这个日子" : "已保存到守护日历") : ("保存失败：" + saved.optString("error", "请检查日期")), Toast.LENGTH_LONG).show();
        updateUI();
        return saved;
    }

    private void showCalendarEventDialog() {
        showCalendarEventDialog(null);
    }

    private void showCalendarEventDialog(JSONObject occurrence) {
        String eventId = occurrence == null ? "" : occurrence.optString("id", "");
        JSONObject original = eventId.isEmpty() ? null : CalendarState.eventById(this, eventId);
        boolean editing = original != null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(8), dp(2), dp(8), 0);
        EditText titleInput = new EditText(this);
        titleInput.setHint("标题，例如 生日 / 纪念日 / 项目节点");
        titleInput.setSingleLine(true);
        EditText dateInput = new EditText(this);
        dateInput.setHint("阳历：2026-08-23 或 08-23；农历：07-07");
        dateInput.setSingleLine(true);
        EditText groupInput = new EditText(this);
        groupInput.setHint("分组：我们的日子 / 用户 / 陪伴对象 / 节日 / 学习 / 项目 / 生活");
        groupInput.setSingleLine(true);
        groupInput.setText("我们的日子");
        EditText noteInput = new EditText(this);
        noteInput.setHint("备注，可不填");
        noteInput.setSingleLine(true);
        CheckBox lunarInput = new CheckBox(this);
        lunarInput.setText("农历日期");
        CheckBox repeatInput = new CheckBox(this);
        repeatInput.setText("每年重复"); repeatInput.setChecked(true);
        CheckBox bannerInput = new CheckBox(this);
        bannerInput.setText("提前三天横幅提醒"); bannerInput.setChecked(true);
        if (editing) {
            titleInput.setText(original.optString("title", ""));
            dateInput.setText(original.optString("date", original.optString("solar_date", "")));
            groupInput.setText(original.optString("group", "our_days"));
            noteInput.setText(original.optString("note", ""));
            lunarInput.setChecked("lunar".equals(original.optString("date_type", "solar")));
            repeatInput.setChecked("yearly".equals(original.optString("repeat_type", "yearly")));
            bannerInput.setChecked(original.optBoolean("banner_enabled", true));
        }
        box.addView(titleInput); box.addView(dateInput); box.addView(groupInput); box.addView(noteInput); box.addView(lunarInput); box.addView(repeatInput); box.addView(bannerInput);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(editing ? "编辑这个日子" : "添加一个日子")
                .setMessage((editing ? "修改" : "保存") + "后会写入本机日历。「我们的日子」分组会显示在「我们」页。")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton(editing ? "更新" : "保存", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            JSONObject saved = saveCalendarEventValues(
                    editing ? eventId : "",
                    titleInput.getText().toString(),
                    dateInput.getText().toString(),
                    groupInput.getText().toString(),
                    noteInput.getText().toString(),
                    lunarInput.isChecked(),
                    repeatInput.isChecked(),
                    bannerInput.isChecked());
            if (saved.optBoolean("ok", false)) dialog.dismiss();
        }));
        dialog.show();
    }

    private void confirmDeleteCalendarEvent(JSONObject event) {
        if (event == null || event.optBoolean("builtin", false)) return;
        String title = event.optString("title", "这个日子");
        String id = event.optString("id", "");
        new AlertDialog.Builder(this)
                .setTitle("要删除这个日子吗？")
                .setMessage("“" + title + "”会从守护日历里移除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    boolean ok = CalendarState.deleteEvent(this, id);
                    if (ok) {
                        CompanionWindowState.recordJourney(this, "删除守护日历", "移除「" + title + "」");
                        Toast.makeText(this, "已从守护日历移除", Toast.LENGTH_SHORT).show();
                        updateGuardianCalendarView();
                        updateUI();
                    } else Toast.makeText(this, "没有找到这个日子", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void addWeatherLocation(boolean makeCurrent) {
        String alias = weatherAliasInput == null ? "" : weatherAliasInput.getText().toString().trim();
        String city = weatherCityInput == null ? "" : weatherCityInput.getText().toString().trim();
        String note = weatherNoteInput == null ? "" : weatherNoteInput.getText().toString().trim();
        if (alias.isEmpty() && city.isEmpty()) { Toast.makeText(this, "先填地区名或城市", Toast.LENGTH_SHORT).show(); return; }
        WeatherState.saveLocation(this, alias, city, note, makeCurrent);
        DebugState.append(this, (makeCurrent ? "已设置当前天气地区：" : "已保存天气地区：") + (alias.isEmpty() ? city : alias));
        Toast.makeText(this, makeCurrent ? "已设为当前地区" : "已保存地区", Toast.LENGTH_SHORT).show();
        updateUI();
    }

    private void chooseGuidianAvatar() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_GUIDIAN_AVATAR);
        } catch (Exception e) { Toast.makeText(this, "系统相册没有接住选择头像", Toast.LENGTH_SHORT).show(); }
    }

    private void chooseDiaryExport() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.setType("application/json"); i.addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE, "先生的小口袋-TA的日记-" + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + ".json");
            startActivityForResult(i, REQ_DIARY_EXPORT);
        } catch (Exception e) { Toast.makeText(this, "系统文件管理器没有接住导出", Toast.LENGTH_SHORT).show(); }
    }

    private void chooseDiaryImport() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("application/json"); i.addCategory(Intent.CATEGORY_OPENABLE); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_DIARY_IMPORT);
        } catch (Exception e) { Toast.makeText(this, "系统文件管理器没有接住导入", Toast.LENGTH_SHORT).show(); }
    }

    private void exportDiaryTo(Uri uri) {
        try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) throw new IllegalStateException("output_unavailable");
            output.write(DiaryState.exportBundle(this).toString(2).getBytes(StandardCharsets.UTF_8)); output.flush();
            Toast.makeText(this, "日记备份已导出", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { Toast.makeText(this, "导出失败：" + ScreenshotService.shortMsg(e), Toast.LENGTH_LONG).show(); }
    }

    private void importDiaryFrom(Uri uri) {
        try (InputStream input = getContentResolver().openInputStream(uri); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            if (input == null) throw new IllegalStateException("input_unavailable");
            byte[] buffer = new byte[8192]; int n; while ((n = input.read(buffer)) >= 0) { bytes.write(buffer, 0, n); if (bytes.size() > 16 * 1024 * 1024) throw new IllegalStateException("backup_too_large"); }
            String raw = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            new AlertDialog.Builder(this).setTitle("导入日记备份？").setMessage("会把备份中的日记本和纸页合并到本机；相同 id 的内容不会重复导入。").setNegativeButton("取消", null).setPositiveButton("导入", (d, w) -> { JSONObject result = DiaryState.importBundle(this, raw); if (result.optBoolean("ok")) showDiaryHomePage(); Toast.makeText(this, result.optBoolean("ok") ? "日记备份已导入" : ("导入失败：" + result.optString("error")), Toast.LENGTH_LONG).show(); }).show();
        } catch (Exception e) { Toast.makeText(this, "导入失败：" + ScreenshotService.shortMsg(e), Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GUIDIAN_AVATAR && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            AppPrefs.get(this).edit().putString(GuidianState.KEY_AVATAR_URI, uri.toString()).apply();
            Toast.makeText(this, AppPrefs.companionName(this) + "的头像已换好", Toast.LENGTH_SHORT).show();
            updateUI();
        }
        if (requestCode == REQ_DIARY_COVER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            DiaryState.updateCover(this, diaryBookId, "local_image", uri.toString());
            Toast.makeText(this, "日记本封面已换好", Toast.LENGTH_SHORT).show(); showDiaryHomePage();
        } else if (requestCode == REQ_DIARY_EXPORT && resultCode == RESULT_OK && data != null && data.getData() != null) exportDiaryTo(data.getData());
        else if (requestCode == REQ_DIARY_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) importDiaryFrom(data.getData());
    }

    private void startCompanionService() {
        saveSettings();
        String url = serverUrl == null ? "" : serverUrl.getText().toString().trim(); String token = tokenInput == null ? "" : tokenInput.getText().toString().trim();
        if (url.isEmpty() || token.isEmpty()) { Toast.makeText(this, "请填写服务器地址和 Token", Toast.LENGTH_SHORT).show(); return; }
        if (ScreenshotService.getInstance() == null) { DebugState.append(this, "启动失败：无障碍服务未连接"); Toast.makeText(this, "请先开启先生的小口袋无障碍服务", Toast.LENGTH_LONG).show(); openAccessibilitySettings(); return; }
        getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit().putBoolean("user_stopped", false).apply(); requestIgnoreBatteryOptimization();
        Intent intent = new Intent(this, CompanionService.class); intent.putExtra("server_url", url); intent.putExtra("token", token);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent); else startService(intent);
        DebugState.append(this, "已请求启动前台服务：公开版 v" + AppPrefs.APP_VERSION_NAME + " 右侧 love 线稿花枝已启用"); serviceRunning = true; updateUI();
    }

    private void stopCompanionService() { getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit().putBoolean("user_stopped", true).apply(); stopService(new Intent(this, CompanionService.class)); DebugState.append(this, "已停止服务"); serviceRunning = false; updateUI(); }

    private void addGateApp() { String alias = gateAliasInput == null ? "" : gateAliasInput.getText().toString().trim(); String pkg = gatePackageInput == null ? "" : gatePackageInput.getText().toString().trim(); if (alias.isEmpty()) { Toast.makeText(this, "先填应用名/昵称", Toast.LENGTH_SHORT).show(); return; } if (!AppPrefs.isPackageLike(pkg)) { Toast.makeText(this, "包名格式不对，例如 com.xingin.xhs", Toast.LENGTH_LONG).show(); return; } AppGate.addGateApp(this, alias, pkg); DebugState.append(this, "已保存门禁应用：" + alias + " → " + pkg); Toast.makeText(this, "已添加到应用门禁", Toast.LENGTH_SHORT).show(); updateUI(); }
    private void updateVersionUi() {
        if (licenseSummaryText != null) licenseSummaryText.setText("本公开版保留原项目许可：可阅读、学习、个人自用部署和本地修改；二次分发、商业用途及移除作者说明须取得许可。详见源码包 LICENSE。");
        if (getPackageName().contains(".lifetest")) return;
        boolean hasNew = latestVersionCode > AppPrefs.APP_VERSION_CODE;
        if (versionStatusText != null) {
            versionStatusText.setText("当前版本：" + AppPrefs.APP_VERSION_NAME + "（" + AppPrefs.APP_VERSION_CODE + "）\n" +
                    (hasNew ? "发现新版本：" + latestVersionName + "（" + latestVersionCode + "）" : "已是最新版本"));
        }
        if (updateChangelogText != null) updateChangelogText.setText(latestChangelog.isEmpty() ? "点击检查更新，可查看更新日志并前往下载最新版。" : latestChangelog);
        if (downloadUpdateButton != null) downloadUpdateButton.setEnabled(hasNew && !latestApkUrl.isEmpty());
    }

    private void checkForUpdates(boolean manual) {
        if (getPackageName().contains(".lifetest")) { if (manual) Toast.makeText(this, "生活测试版请使用本轮交付的新测试包更新", Toast.LENGTH_SHORT).show(); return; }
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(DEFAULT_UPDATE_URL).openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setRequestProperty("User-Agent", "Zhangxinchuang-Public/" + AppPrefs.APP_VERSION_NAME);
                if (connection.getResponseCode() < 200 || connection.getResponseCode() >= 300) throw new IllegalStateException("HTTP " + connection.getResponseCode());
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = in.read(buffer)) >= 0) bytes.write(buffer, 0, count);
                }
                JSONObject info = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                latestVersionCode = info.optInt("latest_version_code", AppPrefs.APP_VERSION_CODE);
                latestVersionName = info.optString("latest_version_name", AppPrefs.APP_VERSION_NAME);
                latestApkUrl = info.optString("apk_url", "").trim();
                JSONArray changes = info.optJSONArray("changelog");
                StringBuilder text = new StringBuilder();
                if (changes != null) for (int i = 0; i < changes.length(); i++) text.append("• ").append(changes.optString(i)).append("\n");
                latestChangelog = text.toString().trim();
                runOnUiThread(() -> { updateVersionUi(); if (manual) Toast.makeText(this, latestVersionCode > AppPrefs.APP_VERSION_CODE ? "发现新版本 " + latestVersionName : "当前已是最新版本", Toast.LENGTH_SHORT).show(); });
            } catch (Exception error) {
                runOnUiThread(() -> { updateVersionUi(); if (manual) Toast.makeText(this, "检查更新失败，请稍后重试", Toast.LENGTH_SHORT).show(); });
            } finally { if (connection != null) connection.disconnect(); }
        }, "public-update-check").start();
    }

    private void downloadLatestApk() {
        if (getPackageName().contains(".lifetest")) return;
        if (latestApkUrl.isEmpty()) { Toast.makeText(this, "请先检查更新", Toast.LENGTH_SHORT).show(); return; }
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(latestApkUrl))); }
        catch (Exception e) { Toast.makeText(this, "无法打开下载地址", Toast.LENGTH_SHORT).show(); }
    }

    private int parseInterval(String raw) {
        try {
            int v = Integer.parseInt(raw);
            if (v < AppPrefs.MIN_POLL_INTERVAL_MS) return AppPrefs.DEFAULT_POLL_INTERVAL_MS;
            if (v > AppPrefs.MAX_POLL_INTERVAL_MS) return AppPrefs.MAX_POLL_INTERVAL_MS;
            return v;
        } catch (Exception e) { return AppPrefs.DEFAULT_POLL_INTERVAL_MS; }
    }
    private int parseInt(String raw, int def, int min, int max) { try { int v = Integer.parseInt(raw); if (v < min) return min; if (v > max) return max; return v; } catch (Exception e) { return def; } }
    private void openAccessibilitySettings() {
        try {
            getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit().putLong(PREF_A11Y_SETTINGS_OPENED_AT, System.currentTimeMillis()).apply();
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            startActivity(i);
            Toast.makeText(this, "开启“先生的小口袋服务”后返回；若返回仍未开启，请先允许受限设置", Toast.LENGTH_LONG).show();
            scheduleAccessibilityFollowupChecks();
        } catch (Exception e) {
            Toast.makeText(this, "设置 → 应用 → 先生的小口袋 → 允许受限设置；再到无障碍开启先生的小口袋服务", Toast.LENGTH_LONG).show();
        }
    }

    private void openAppDetailsSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
            Toast.makeText(this, "如有右上角菜单，请先点“允许受限设置”，再回无障碍开启先生的小口袋服务", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "设置 → 应用 → 先生的小口袋 → 右上角 → 允许受限设置", Toast.LENGTH_LONG).show();
        }
    }

    private void showAccessibilityHelpDialog() {
        try {
            new AlertDialog.Builder(this)
                    .setTitle("无障碍还没真正连上")
                    .setMessage("如果你在系统无障碍里打开后，回到先生的小口袋又变成未开启，通常是系统还没完成绑定，或 Android/部分国产系统拦截了侧载 APK 的无障碍权限。\n\n请先等 5-10 秒；如果仍未开启，到“应用信息 → 先生的小口袋 → 右上角菜单”允许受限设置，然后再回无障碍开启“先生的小口袋服务”。")
                    .setPositiveButton("去无障碍设置", (d, w) -> openAccessibilitySettings())
                    .setNegativeButton("去应用信息", (d, w) -> openAppDetailsSettings())
                    .setNeutralButton("我知道了", null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(this, "先允许受限设置，再开启先生的小口袋服务", Toast.LENGTH_LONG).show();
        }
    }

    private void scheduleAccessibilityFollowupChecks() {
        long[] delays = new long[] { 600L, 1500L, 3000L, 6000L, 12000L };
        for (long delay : delays) {
            uiHandler.postDelayed(() -> { serviceRunning = CompanionService.isRunning(); updateUI(); }, delay);
        }
    }

    private boolean recentlyOpenedAccessibilitySettings() {
        try {
            long t = getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).getLong(PREF_A11Y_SETTINGS_OPENED_AT, 0L);
            return t > 0 && System.currentTimeMillis() - t < A11Y_CONFIRM_WINDOW_MS;
        } catch (Exception ignored) { return false; }
    }

    private String accessibilityComponentLong() {
        return new ComponentName(this, ScreenshotService.class).flattenToString();
    }

    private String accessibilityComponentShort() {
        return getPackageName() + "/." + ScreenshotService.class.getSimpleName();
    }

    private boolean classMatchesAccessibilityService(String cls) {
        if (cls == null) return false;
        String c = cls.trim();
        return ScreenshotService.class.getName().equals(c)
                || c.endsWith("." + ScreenshotService.class.getSimpleName())
                || ScreenshotService.class.getSimpleName().equals(c);
    }

    private boolean matchesAccessibilityComponent(String raw) {
        if (raw == null) return false;
        String item = raw.trim();
        if (item.length() == 0) return false;
        String expectedLong = accessibilityComponentLong();
        String expectedShort = accessibilityComponentShort();
        if (expectedLong.equalsIgnoreCase(item) || expectedShort.equalsIgnoreCase(item)) return true;
        try {
            ComponentName cn = ComponentName.unflattenFromString(item);
            if (cn != null && getPackageName().equals(cn.getPackageName()) && classMatchesAccessibilityService(cn.getClassName())) return true;
        } catch (Exception ignored) { }
        String lower = item.toLowerCase(Locale.ROOT).replace(" ", "");
        String pkg = getPackageName().toLowerCase(Locale.ROOT);
        String full = ScreenshotService.class.getName().toLowerCase(Locale.ROOT);
        String simple = ScreenshotService.class.getSimpleName().toLowerCase(Locale.ROOT);
        return lower.contains(pkg + "/") && (lower.contains(full) || lower.contains("/.") && lower.contains(simple) || lower.endsWith("/" + simple));
    }

    private String rawEnabledAccessibilityServices() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return enabled == null ? "" : enabled;
        } catch (Exception ignored) { return ""; }
    }

    private boolean isAccessibilityServiceEnabledInSettings() {
        try {
            String enabled = rawEnabledAccessibilityServices();
            if (enabled.length() == 0) return false;
            TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
            splitter.setString(enabled);
            while (splitter.hasNext()) {
                if (matchesAccessibilityComponent(splitter.next())) return true;
            }
            // Some OEM ROMs store accessibility components in a slightly non-standard shape.
            // If the secure setting clearly contains this package and service class, treat it as enabled.
            if (matchesAccessibilityComponent(enabled)) return true;
        } catch (Exception ignored) { }
        return false;
    }

    private boolean isAccessibilityServiceEnabledByManager() {
        try {
            AccessibilityManager manager = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            if (manager == null) return false;
            List<AccessibilityServiceInfo> services = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (services == null) return false;
            for (AccessibilityServiceInfo info : services) {
                if (info == null || info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) continue;
                String pkg = info.getResolveInfo().serviceInfo.packageName;
                String cls = info.getResolveInfo().serviceInfo.name;
                if (getPackageName().equals(pkg) && classMatchesAccessibilityService(cls)) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private boolean isAccessibilityServiceEnabled() {
        boolean enabled = isAccessibilityServiceEnabledInSettings() || isAccessibilityServiceEnabledByManager();
        if (enabled && getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).getLong(PREF_A11Y_SETTINGS_OPENED_AT, 0L) > 0) {
            getSharedPreferences(AppPrefs.PREFS, MODE_PRIVATE).edit().remove(PREF_A11Y_SETTINGS_OPENED_AT).apply();
        }
        return enabled;
    }

    private void openUsageAccessSettings() { try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); } catch (Exception e) { Toast.makeText(this, "设置 → 应用 → 特殊权限 → 使用情况访问", Toast.LENGTH_LONG).show(); } }
    private void openNotificationListenerSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            Toast.makeText(this, "开启“先生的小口袋媒体状态”后返回；仅用于此刻卡片显示正在播放的音频", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "设置 → 应用 → 特殊权限 → 通知使用权 → 先生的小口袋媒体状态", Toast.LENGTH_LONG).show();
        }
    }
    private void requestLocationPermission() {
        if (Build.VERSION.SDK_INT >= 23 && !NowState.hasLocationPermission(this)) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 24);
        else Toast.makeText(this, "定位权限已开启", Toast.LENGTH_SHORT).show();
        updateUI();
    }
    private void openOverlayPermissionSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 23) startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            else Toast.makeText(this, "当前系统无需单独开启悬浮窗权限", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { Toast.makeText(this, "设置 → 应用 → 特殊权限 → 悬浮窗", Toast.LENGTH_LONG).show(); }
    }
    private void requestIgnoreBatteryOptimization() { if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return; try { PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE); if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) { Intent bi = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS); bi.setData(Uri.parse("package:" + getPackageName())); startActivity(bi); } } catch (Exception ignored) { } }

    private void updateUI() {
        if (guardianCalendarDetailOpen) { updateGuardianCalendarView(); return; }
        if (diaryPageOpen) return;
        boolean accessibilityEnabled = isAccessibilityServiceEnabled();
        boolean accessibilityConnected = accessibilityEnabled && ScreenshotService.getInstance() != null;
        boolean accessibilityConfirming = !accessibilityEnabled && recentlyOpenedAccessibilitySettings();
        boolean accessibilityOk = accessibilityEnabled;
        boolean usageOk = LifeState.hasUsagePermission(this);
        UITheme visualTheme = UITheme.current(this);

        if (serviceRunning) { if (statusText != null) { statusText.setText(accessibilityOk ? "●  窗已打开 · 陪伴和守护都在" : (accessibilityConfirming ? "●  生活小窗已打开 · 正在确认无障碍" : "●  生活小窗已打开 · 无障碍待开启")); statusText.setTextColor(accessibilityOk ? visualTheme.primary : 0xFFCF8A62); } if (toggleButton != null) { toggleButton.setText("停止服务"); toggleButton.setBackgroundResource(R.drawable.pill_danger); } }
        else { if (statusText != null) { statusText.setText(accessibilityOk ? "○  感官已准备 · 服务等待开启" : (accessibilityConfirming ? "○  正在确认无障碍状态" : "○  天气可用 · 无障碍待开启")); statusText.setTextColor(accessibilityConfirming ? 0xFFCF8A62 : visualTheme.subtext); } if (toggleButton != null) { toggleButton.setText("启动服务"); toggleButton.setBackgroundResource(R.drawable.pill_primary); } }
        if (accessibilityButton != null) accessibilityButton.setText(accessibilityOk ? (accessibilityConnected ? "无障碍权限：已开启" : "无障碍权限：系统已开启，等待连接") : (accessibilityConfirming ? "无障碍权限：正在确认，点此查看提示" : "打开无障碍设置"));
        if (usageAccessButton != null) usageAccessButton.setText(usageOk ? "使用情况权限：已开启" : "打开使用情况访问权限");
        if (locationPermissionButton != null) locationPermissionButton.setText(NowState.hasLocationPermission(this) ? "定位权限：已开启" : "打开定位权限");
        if (overlayPermissionButton != null) overlayPermissionButton.setText((Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) ? "悬浮窗权限：已开启" : "打开悬浮窗权限");
        if (notificationListenerButton != null) notificationListenerButton.setText(MediaState.hasNotificationListenerAccess(this) ? "媒体状态权限：已开启" : "打开媒体状态权限");
        if (nowStatePermissionText != null) nowStatePermissionText.setText("此刻状态：" + (NowState.hasLocationPermission(this) ? "定位已授权" : "定位未授权") + " · " + ((Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) ? "悬浮窗已授权" : "悬浮窗未授权") + " · " + (MediaState.hasNotificationListenerAccess(this) ? "媒体已授权" : "媒体未授权") + "\n用于状态卡片、应用门禁悬浮页和正在播放媒体显示。权限均由用户在本机开启。");
        if (weatherLocationsText != null) weatherLocationsText.setText(WeatherState.locationsText(this));
        if (homeModeStatusText != null) homeModeStatusText.setText(HomeMode.pretty(this));

        if (gateStatusText != null) gateStatusText.setText(AppGate.prettyClean(this));
        if (themeText != null) themeText.setText("当前主题：" + AppPrefs.get(this).getString(AppPrefs.KEY_THEME, "白桃粉") + "\n点击后即时切换背景、卡片、按钮和底部导航。");
        if (guidianSummaryText != null) guidianSummaryText.setText(GuidianState.summaryText(this));
        if (guidianDetailText != null) guidianDetailText.setText(GuidianState.detailText(this));
        if (guidianSettingsStatusText != null) guidianSettingsStatusText.setText(GuidianState.detailText(this));
        if (guidianAvatarText != null) {
            String avatar = AppPrefs.get(this).getString(GuidianState.KEY_AVATAR_URI, "");
            guidianAvatarText.setText(avatar == null || avatar.length() == 0 ? "当前使用默认头像。" : "已使用你选择的头像。\n" + avatar);
        }
        endFocus.setVisibility(FocusMode.config(this).optBoolean("active") ? View.VISIBLE : View.GONE);
        updateVersionUi();
        applyVisualTheme();
        updateGuardianCalendarView();
    }

}
