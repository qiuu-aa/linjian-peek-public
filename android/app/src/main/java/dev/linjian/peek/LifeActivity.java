package dev.linjian.peek;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import java.util.HashSet;
import java.util.Set;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RatingBar;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native shared life timeline, daily activity reader and feedback editor, using the saved Palm connection. */
public class LifeActivity extends Activity {
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private UITheme theme;
    private JSONObject review;
    private String themeName, connection;
    private LinearLayout content;
    private ScrollView scroll;
    private Bundle scrollPositions = new Bundle();
    private TextView notice, heading;
    private Button refresh;
    private JSONObject dashboard = new JSONObject(), drafts = new JSONObject();
    private String selected = "", page = "life";
    private final java.util.Map<String, Button> navigation = new java.util.LinkedHashMap<>();
    private boolean busy = false, destroyed = false, showDaily = false;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        theme = UITheme.current(this); themeName = AppPrefs.get(this).getString(AppPrefs.KEY_THEME, "");
        if (state != null && (CompanionWindowState.cacheKey(this) + pocketOrigin()).equals(state.getString("identity"))) {
            selected = state.getString("selected", "");
            page = state.getString("page", "life");
            showDaily = state.getBoolean("showDaily", false);
            Bundle positions = state.getBundle("scrollPositions");
            if (positions != null) scrollPositions = positions;
            try { drafts = new JSONObject(state.getString("drafts", "{}")); } catch (Exception ignored) { }
        }
        if (getPackageName().endsWith(".lifetest.review")) {
            try (InputStream stream = getAssets().open("review.json")) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096]; int count;
                while ((count = stream.read(buffer)) != -1) bytes.write(buffer, 0, count);
                review = new JSONObject(bytes.toString("UTF-8"));
                dashboard = review.getJSONObject("dashboard");
            } catch (Exception invalid) { finish(); return; }
            buildRoot(); restorePosition(); return;
        }
        if (settings().getString("paired_palm", "").isEmpty() && !settings().getString("admin_url", "").isEmpty()
                && !AppPrefs.server(this).isEmpty()) {
            settings().edit().putString("paired_palm", AppPrefs.server(this)).apply();
        }
        connection = connectionIdentity();
        buildRoot();
        if (pocketOrigin().isEmpty()) showNotice("可在设置中连接小口袋");
    }

    @Override protected void onStart() {
        super.onStart();
        if (review == null) NowState.setActivityVisible(this, true);
    }

    @Override protected void onStop() {
        if (review == null) NowState.setActivityVisible(this, false);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (review == null && !isFinishing()) RecoveryJob.onOpen(this);
        resetConnectionIfChanged();
        if (theme != null && !themeName.equals(AppPrefs.get(this).getString(AppPrefs.KEY_THEME, ""))) {
            rememberPosition(); theme = UITheme.current(this); themeName = AppPrefs.get(this).getString(AppPrefs.KEY_THEME, ""); navigation.clear(); buildRoot(); restorePosition();
        }
        if (page.equals("together")) { refreshTogether(); syncWhisper(); }
        else if (review == null && !pocketOrigin().isEmpty()) { rememberPosition(); load(); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 1 && result == RESULT_OK && review == null) configure();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        rememberPosition();
        state.putBundle("scrollPositions", scrollPositions);
        state.putBoolean("showDaily", showDaily);
        state.putString("selected", selected);
        state.putString("page", page);
        state.putString("identity", CompanionWindowState.cacheKey(this) + pocketOrigin());
        state.putString("drafts", drafts.toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        destroyed = true;
        network.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (!selected.isEmpty()) { rememberPosition(); selected = ""; render(); restorePosition(); } else super.onBackPressed();
    }

    private static final int BOOK = R.drawable.ic_book, TRIP = R.drawable.ic_trip,
            GAME = R.drawable.ic_game, INTEREST = R.drawable.ic_eye, STORY = R.drawable.ic_clock,
            US = R.drawable.ic_heart_wave, IDEA = R.drawable.ic_cloud;

    private int tint(int icon) {
        if (icon == BOOK) return 0xff6493c4;
        if (icon == TRIP || icon == R.drawable.ic_shield) return 0xffdb9b39;
        if (icon == INTEREST || icon == R.drawable.ic_home) return 0xff659e72;
        if (icon == GAME || icon == IDEA) return 0xffa17bc5;
        if (icon == STORY) return 0xffde819e;
        return icon == US ? 0xffbd6486 : theme.primary;
    }

    private Drawable icon(int id) {
        return icon(id, tint(id));
    }

    private Drawable icon(int id, int hue) {
        GradientDrawable wash = theme.card(9, 0);
        wash.setColor(UITheme.blend(theme.card, hue, theme.dark ? .40f : .30f));
        Drawable line = getDrawable(id).mutate();
        line.setTint(UITheme.blend(theme.text, hue, theme.dark ? .34f : .52f));
        LayerDrawable pair = new LayerDrawable(new Drawable[]{wash, line});
        pair.setLayerInset(0, dp(1), dp(6), dp(7), dp(2));
        pair.setLayerInset(1, dp(2), dp(1), dp(1), dp(2));
        pair.setBounds(0,0,dp(26),dp(26));
        return pair;
    }

    private TextView title(int id, String value) {
        TextView v = text(value, 16, true);
        v.setCompoundDrawablesRelative(icon(id), null, null, null);
        v.setCompoundDrawablePadding(dp(10));
        return v;
    }

    // Immediate native state feedback, including when animator duration is zero.
    private void pressFeedback(View view, int radius) {
        GradientDrawable overlay = theme.card(radius, 0);
        overlay.setColor(theme.text);
        overlay.setAlpha(theme.dark ? 30 : 20);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed}, overlay);
        view.setForeground(states);
    }

    private LinearLayout paper(int id) {
        LinearLayout v = card();
        GradientDrawable bg = theme.card(19, 0);
        bg.setColor(UITheme.blend(theme.card, tint(id), theme.dark ? .19f : .18f));
        v.setBackground(bg);
        pressFeedback(v, 19);
        return v;
    }

    // One small, opaque tile per theme. No drawing work in the scroll listener.
    private Drawable paperTexture(int base) {
        int side = 128;
        android.graphics.Bitmap tile = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888);
        java.util.Random grain = new java.util.Random(87);
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) {
            int delta = grain.nextInt(7) - 3;
            tile.setPixel(x, y, android.graphics.Color.rgb(
                    Math.min(255, Math.max(0, android.graphics.Color.red(base) + delta)),
                    Math.min(255, Math.max(0, android.graphics.Color.green(base) + delta)),
                    Math.min(255, Math.max(0, android.graphics.Color.blue(base) + delta))));
        }
        android.graphics.drawable.BitmapDrawable paper = new android.graphics.drawable.BitmapDrawable(getResources(), tile);
        paper.setTileModeXY(android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT);
        return paper;
    }

    private void section(String name, int symbol) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(text(name, 20, true));
        int motif = page.equals("thoughts") ? R.drawable.note_marks :
                page.equals("together") ? R.drawable.keepsake :
                symbol == TRIP ? R.drawable.postmark : R.drawable.chapter_rule;
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(motif);
        mark.setColorFilter(UITheme.blend(theme.text, tint(symbol), .78f));
        mark.setImageAlpha(theme.dark ? 155 : 132);
        mark.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, dp(27));
        space.setMarginStart(dp(12));
        line.addView(mark, space);
        content.addView(line, spacing(content.getChildCount()==0 ? 6 : 26));
    }

    private TextView summary(String value, int lines) {
        TextView v = text(value, 15, false);
        v.setMaxLines(lines); v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    private Button link(String label) {
        Button v = button(label);
        v.setBackground(null); pressFeedback(v, 12); v.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        v.setPadding(dp(4),0,dp(4),0);
        return v;
    }

    private void changePage(String name) {
        if (name.equals(page) && selected.isEmpty()) return;
        rememberPosition();
        if (busy) showNotice("");
        page = name; selected = ""; render(); restorePosition();
        if (page.equals("together")) syncWhisper();
        else if (review == null && dashboard.length() == 0 && !pocketOrigin().isEmpty()) load();
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) { return ""; }
    }

    private void buildRoot() {
        LinearLayout root = column();
        root.setPadding(dp(18), dp(12), dp(18), dp(10));
        int background = theme.name.equals("白桃粉") ? 0xfffaf8f2 : theme.bgTop;
        root.setBackground(paperTexture(background));
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(theme.bgBottom);
        getWindow().getDecorView().setSystemUiVisibility(theme.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(root);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        heading = text("", 27, true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = link("刷新");
        refresh.setOnClickListener(v -> { if (page.equals("together")) { refreshTogether(); syncWhisper(); } else { rememberPosition(); load(); } });
        refresh.setEnabled(!busy);
        if (review == null) header.addView(refresh);
        Button settings = link("");
        settings.setContentDescription("设置");
        settings.setGravity(Gravity.CENTER);
        settings.setCompoundDrawablesRelative(icon(R.drawable.ic_settings),null,null,null);
        settings.setPadding(dp(11),0,dp(11),0);
        settings.setOnClickListener(v -> startActivityForResult(new Intent(this, MainActivity.class)
                .putExtra("life_destination", "settings").putExtra("version", versionName()), 1));
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), -2));
        root.addView(header);
        notice = text("", 13, false);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        notice.setVisibility(View.GONE);
        root.addView(notice);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column();
        content.setPadding(0, dp(6), 0, dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        nav.setBackground(theme.navBar());
        String[][] pages = {{"life", "生活"}, {"thoughts", "心事"}, {"places", "去处"}, {"together", "我们"}};
        for (String[] item : pages) {
            Button tab = button(item[1]);
            tab.setPadding(0,dp(5),0,dp(5));
            tab.setTextSize(13);
            int symbol = item[0].equals("life") ? STORY : item[0].equals("thoughts") ? INTEREST : item[0].equals("places") ? TRIP : US;
            tab.setTag(symbol);
            pressFeedback(tab, 14);
            tab.setMinHeight(dp(52));
            tab.setOnClickListener(v -> changePage(item[0]));
            navigation.put(item[0], tab);
            nav.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(nav, spacing(8));
        render();
    }

    private String positionKey() { return selected.isEmpty() ? page : "day:" + selected; }
    private void rememberPosition() { if (scroll != null) scrollPositions.putInt(positionKey(), scroll.getScrollY()); }
    private void restorePosition() {
        String key = positionKey();
        int y = scrollPositions.getInt(key, 0);
        scroll.post(() -> { if (!destroyed && key.equals(positionKey())) scroll.scrollTo(0, y); });
    }

    private String connectionIdentity() { return pocketOrigin() + "\n" + AppPrefs.server(this) + "\n" + AppPrefs.token(this); }

    private void load() {
        if (busy) return;
        busy = true; refresh.setEnabled(false);
        showNotice(dashboard.length() == 0 && !page.equals("together") ? "正在载入生活足迹…" : "");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject data = request(requestConnection, "/api/palm/dashboard", null);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    dashboard = data; busy = false; refresh.setEnabled(true);
                    showNotice(""); render(); restorePosition();
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }

    private void render() {
        content.removeAllViews();
        JSONArray runs = dashboard.optJSONArray("recent");
        if (!selected.isEmpty() && runs != null) {
            for (int i = 0; i < runs.length(); i++) {
                JSONObject run = runs.optJSONObject(i);
                if (run != null && selected.equals(run.optString("id"))) { renderDay(run); return; }
            }
            selected = "";
        }
        for (java.util.Map.Entry<String, Button> item : navigation.entrySet()) {
            boolean active = page.equals(item.getKey());
            Button tab = item.getValue();
            int symbol = (int) tab.getTag();
            int hue = active ? tint(symbol) : theme.subtext;
            tab.setBackground(active ? theme.navItem(hue) : null);
            tab.setSelected(active);
            tab.setCompoundDrawablesRelative(null, icon(symbol, hue), null, null);
            tab.setTextColor(UITheme.blend(theme.text, hue, active ? .23f : .48f));
            tab.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (page.equals("thoughts")) { heading.setText("心事"); renderThoughts(); return; }
        if (page.equals("places")) { heading.setText("去处"); renderDestinations(); return; }
        if (page.equals("together")) { heading.setText("我们"); renderTogether(); return; }
        heading.setText("生活");
        renderRecent();
        renderTimeline();
        Button older = link(showDaily ? "收起每日足迹与评价  ⌃" : "更多 · 每日足迹与评价  ﹀");
        older.setOnClickListener(v -> { showDaily = !showDaily; render(); });
        content.addView(older, spacing(18));
        if (showDaily) renderDailyRuns(runs);
    }

    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this, theme.dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert);
    }

    private void showNotice(String value) {
        notice.setText(value);
        notice.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private String readable(String note) {
        String value = note.trim();
        if (review != null) value = value.replace("（游客联调）", "").replaceFirst("^生产读写验收时，", "");
        return value.replaceFirst("^阅读《[^》]+》正文\\s*[\\d,]+[–—-][\\d,]+\\s*/\\s*[\\d,]+\\s*字符。?", "");
    }

    private JSONObject recentEntry() {
        JSONArray entries = lifeEntries();
        if (review != null) return review.optJSONObject("recent");
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            // Keep the top card about something the reader can actually read.
            if (isVisibleExperience(entry) && (!isContact(entry) || !contactBody(entry).isEmpty())) return entry;
        }
        return null;
    }

    private static boolean isContact(JSONObject entry) {
        return "contact".equals(entry.optString("kind")) || "companionship".equals(entry.optString("source"));
    }

    private boolean isVisibleExperience(JSONObject entry) {
        if (entry == null) return false;
        if (isContact(entry)) return true;
        JSONObject experience = entry.optJSONObject("experience");
        String outcome = experience == null ? "" : experience.optString("outcome");
        if ("failed".equals(outcome) || "no_result".equals(outcome) || "silent".equals(outcome)
                || "rested".equals(outcome)) return false;
        return !readable(entry.optString("activity_note", "")).isEmpty();
    }

    private static String contactLabel(JSONObject entry) {
        String reason = entry.optString("verified_contact_reason");
        if ("morning".equals(reason) || entry.optString("activity_note").startsWith("留下了一声早安")) return "早安";
        return "陪伴";
    }

    private static String contactBody(JSONObject entry) {
        // Only the authenticated Palm view can supply a confirmed message.
        String body = entry.isNull("verified_contact_message") ? "" : entry.optString("verified_contact_message", "");
        return body.trim().isEmpty() ? "" : body;
    }

    private String episodeText(JSONObject entry) {
        if (!isContact(entry)) return readable(entry.optString("activity_note", ""));
        String body = contactBody(entry);
        if (!body.isEmpty()) return body;
        return "早安".equals(contactLabel(entry)) ? "一声早安。" : "一条留言。";
    }

    private void renderRecent() {
        LinearLayout recent = paper(INTEREST);
        JSONObject last = recentEntry();
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = title(STORY, "最近");
        label.setTextSize(20);
        header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        if (last != null) header.addView(text(lifeTime(last.optString("occurred_at")), 12, false));
        recent.addView(header);
        String note = last == null ? "" : episodeText(last);
        recent.addView(summary(note.isEmpty() ? "这会儿还没有新的经历。" : note, 3), spacing(9));
        if (last != null) {
            recent.setOnClickListener(v -> showEpisode(last));
        }
        content.addView(recent, spacing(8));
    }

    private void continuation() {
        JSONObject shelf = dashboard.optJSONObject("bookshelf");
        JSONArray books = shelf == null ? null : shelf.optJSONArray("books");
        JSONObject latest = null;
        for (int i = 0; books != null && i < books.length(); i++) {
            JSONObject book = books.optJSONObject(i);
            if (book == null || !"reading".equals(book.optString("status"))) continue;
            if (latest == null || book.optString("last_read_at","").compareTo(latest.optString("last_read_at","")) > 0) latest = book;
        }
        if (latest == null) return;
        JSONObject book = latest;
        Button resume = link("接着上次  ·  " + book.optString("title").split("[:：]", 2)[0] + "   ›");
        resume.setCompoundDrawablesRelative(icon(BOOK), null, null, null);
        resume.setCompoundDrawablePadding(dp(10));
        resume.setOnClickListener(v -> loadBookNotes(book));
        content.addView(resume, spacing(10));
    }

    private JSONArray lifeEntries() {
        JSONObject life = dashboard.optJSONObject("life");
        if (life != null && life.optJSONArray("display_episodes") != null) return life.optJSONArray("display_episodes");
        JSONObject timeline = dashboard.optJSONObject("timeline");
        return timeline == null ? null : timeline.optJSONArray("entries");
    }

    private void renderThoughts() {
        JSONObject life = dashboard.optJSONObject("life");
        JSONArray threads = life == null ? null : life.optJSONArray("threads");
        JSONArray leads = life == null ? null : life.optJSONArray("interest_leads");
        JSONArray questions = life == null ? null : life.optJSONArray("open_questions");
        Set<String> seen = new HashSet<>();
        Set<String> prompts = new HashSet<>();
        for (int group : new int[]{INTEREST, IDEA, TRIP}) {
            section(group == INTEREST ? "近期兴趣" : group == IDEA ? "现在的理解" : "以后想做", group);
            int start = content.getChildCount();
            for (int i = 0; threads != null && i < threads.length(); i++) {
                JSONObject thread = threads.optJSONObject(i); if (thread == null) continue;
                String kind = thread.optString("kind");
                int category = kind.equals("interest") ? INTEREST : kind.equals("intention") ? TRIP : IDEA;
                if (category != group) continue;
                LinearLayout panel = paper(group);
                panel.addView(title(group == TRIP ? STORY : group, thread.optString("title")));
                String preview = readable(thread.optString("body"));
                if (group == INTEREST) {
                    JSONArray refs = thread.optJSONArray("source_refs");
                    for (int j = 0; refs != null && j < refs.length(); j++) seen.add(refs.optString(j));
                    for (int j = 0; questions != null && j < questions.length(); j++) {
                        JSONObject q = questions.optJSONObject(j);
                        if (q != null && containsRef(refs, q.optString("episode_ref"))) {
                            preview = q.optString("question");
                            prompts.add(preview);
                            break;
                        }
                    }
                }
                panel.addView(summary(preview, 3), spacing(8));
                panel.setOnClickListener(v -> loadThreadHistory(thread));
                content.addView(panel, spacing(10));
            }
            if (group == INTEREST) for (int i = 0; leads != null && i < leads.length(); i++) {
                JSONObject lead = leads.optJSONObject(i);
                if (lead == null || seen.contains(lead.optString("episode_ref", lead.optString("id")))) continue;
                LinearLayout panel = paper(INTEREST);
                panel.addView(title(INTEREST, lead.optString("title")));
                String question = lead.optString("next_question", "");
                if (!question.isEmpty() && prompts.add(question)) panel.addView(text(question, 15, false), spacing(8));
                addLifeSource(panel, lead.optString("source_url"));
                content.addView(panel, spacing(10));
            }
            if (group == TRIP) {
                for (int i = 0; questions != null && i < questions.length(); i++) {
                    JSONObject q = questions.optJSONObject(i);
                    if (q == null || !prompts.add(q.optString("question"))) continue;
                    LinearLayout panel = paper(group);
                    panel.addView(text(q.optString("question"), 15, false));
                    content.addView(panel, spacing(10));
                }
                renderPlans();
            }
            if (start == content.getChildCount()) content.addView(text("还没有留下记录。", 15, false), spacing(10));
        }
        Button paused = link("暂放与曾经的心事  ›");
        paused.setOnClickListener(v -> loadThreadArchive(0));
        content.addView(paused, spacing(16));
    }

    private boolean containsRef(JSONArray refs, String ref) {
        for (int i = 0; refs != null && i < refs.length(); i++) if (!ref.isEmpty() && ref.equals(refs.optString(i))) return true;
        return false;
    }

    private boolean whisperBusy;
    private String whisperStatus = "";

    private void refreshTogether() {
        if (destroyed || !page.equals("together")) return;
        rememberPosition();
        render();
        restorePosition();
    }

    private void renderTogether() {
        section("我们的日子", US);
        LinearLayout days = paper(US);
        long start = AppPrefs.get(this).getLong(AppPrefs.KEY_COMPANION_FIRST_DAY, 0);

        if (start > 0) {
            java.util.TimeZone zone = java.util.TimeZone.getDefault();
            long now = System.currentTimeMillis();
            long count = (now + zone.getOffset(now)) / 86400000L - (start + zone.getOffset(start)) / 86400000L + 1;
            String since = "相伴第 " + Math.max(1, count) + " 天";
            days.addView(title(US, since));
            days.addView(text(new java.text.SimpleDateFormat("yyyy 年 M 月 d 日起", java.util.Locale.CHINA)
                    .format(new java.util.Date(start)) + "  ·  调整日期  ›", 13, false), spacing(6));
        } else days.addView(title(US, "选一个相伴的起点  ›"));
        days.setOnClickListener(v -> chooseFirstDay(start));
        content.addView(days, spacing(10));

        JSONArray events = CalendarState.events(this);
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null || !"our_days".equals(event.optString("group"))) continue;
            String date = "lunar".equals(event.optString("date_type"))
                    ? "农历" + (event.optBoolean("lunar_is_leap") ? "闰" : "") + event.optInt("lunar_month") + "月" + event.optInt("lunar_day") + "日"
                    : event.optString("solar_date", "");
            content.addView(text(event.optString("title") + "  ·  " + date, 15, false), spacing(12));
        }
        Button calendar = link("管理纪念日  ›");
        calendar.setOnClickListener(v -> openPage("calendar"));
        content.addView(calendar, spacing(4));

        section("共同回忆", US);
        JSONArray notes = DiaryState.annotations(this);
        JSONArray entries = DiaryState.entries(this);
        java.util.Map<String, JSONObject> pages = new java.util.HashMap<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry != null) pages.put(entry.optString("id"), entry);
        }
        int before = content.getChildCount();
        for (int i = notes.length()-1; i >= 0; i--) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null || !"user".equals(note.optString("created_by")) || !note.optBoolean("seen_by_companion")) continue;
            JSONObject entry = pages.get(note.optString("entry_id"));
            if (entry == null || !entry.optString("book_id").equals(note.optString("book_id"))) continue;
            LinearLayout memory = paper(IDEA);
            memory.addView(title(IDEA, entry.optString("title")));
            memory.addView(summary(note.optString("annotation_text"), 2), spacing(6));
            memory.addView(text(entry.optString("date") + "  ·  一起读过的纸条", 12, false), spacing(6));
            memory.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)
                    .putExtra("life_destination", "diary").putExtra("entry", entry.optString("id"))));
            content.addView(memory, spacing(10));
        }
        if (content.getChildCount() == before) content.addView(text("还没有一起读过的纸条。", 14, false), spacing(8));

        LinearLayout diary = paper(BOOK);
        diary.addView(title(BOOK, "日记本  ›"));
        int books = DiaryState.books(this).length();
        diary.addView(text(books == 0 ? "翻开本子，或导入已有日记" : books + " 本  ·  " + entries.length() + " 篇", 14, false), spacing(6));
        diary.setOnClickListener(v -> openPage("diary"));
        content.addView(diary, spacing(22));

        JSONObject note = CompanionWindowState.whisper(this);
        String at = note.optString("updated_at", "");
        LinearLayout whisper = card();
        pressFeedback(whisper, 19);
        whisper.addView(title(US, "窗边留言  ›"));
        if (!at.isEmpty()) {
            whisper.addView(summary(note.optString("content"), 3), spacing(6));
            whisper.addView(text(note.optString("author") + "  ·  " + lifeTime(at.replaceFirst("(\\d\\d:\\d\\d:\\d\\d)Z$", "$1.000Z")), 12, false), spacing(6));
        } else whisper.addView(text("留一句话", 14, false), spacing(5));
        String status = connected() ? whisperStatus : "仅保存在这台设备";
        if (!status.isEmpty()) whisper.addView(text(status, 12, false), spacing(4));
        whisper.setOnClickListener(v -> editWhisper(at.isEmpty() ? "" : note.optString("content")));
        content.addView(whisper, spacing(12));
    }

    private void openPage(String page) {
        startActivity(new Intent(this, MainActivity.class).putExtra("life_destination", page));
    }

    private void chooseFirstDay(long start) {
        java.util.Calendar day = java.util.Calendar.getInstance();
        if (start > 0) day.setTimeInMillis(start);
        android.app.DatePickerDialog picker = new android.app.DatePickerDialog(this, (view, y, m, d) -> {
            day.clear();
            day.set(y, m, d);
            AppPrefs.get(this).edit().putLong(AppPrefs.KEY_COMPANION_FIRST_DAY, day.getTimeInMillis()).apply();
            refreshTogether();
        }, day.get(java.util.Calendar.YEAR), day.get(java.util.Calendar.MONTH), day.get(java.util.Calendar.DAY_OF_MONTH));
        picker.getDatePicker().setMaxDate(System.currentTimeMillis());
        picker.show();
    }

    private boolean connected() {
        return review == null && !AppPrefs.server(this).isEmpty() && !AppPrefs.token(this).isEmpty();
    }

    private void syncWhisper() {
        if (!connected() || whisperBusy) return;
        final String identity = connectionIdentity();
        whisperBusy = true;
        CompanionWindowState.sync(this, 1, (state, error) -> runOnUiThread(() -> {
            if (destroyed || !identity.equals(connectionIdentity())) return;
            whisperBusy = false;
            whisperStatus = error.isEmpty() ? "" : "暂时无法同步，点刷新重试";
            refreshTogether();
        }));
    }

    private void editWhisper(String content) {
        JSONObject original = CompanionWindowState.whisper(this);
        int version = original.optString("updated_at").isEmpty() ? 0 : original.optInt("version");
        EditText input = new EditText(this);
        input.setTextColor(theme.text);
        input.setText(content);
        input.setSelection(input.length());
        input.setMinLines(2);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(240)});
        AlertDialog dialog = dialogBuilder().setTitle("窗边留言").setView(input)
                .setNegativeButton("取消", null).setPositiveButton(connected() ? "保存" : "保存到本机", null).show();
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) { input.setError("先写一点想留下的话"); return; }
            if (!content.equals(CompanionWindowState.whisper(this).optString("content", "")) &&
                    !CompanionWindowState.whisper(this).optString("updated_at", "").isEmpty()) {
                input.setError("留言已更新，请重新打开再编辑"); return;
            }
            if (whisperBusy) { input.setError("正在刷新，请稍后再保存"); return; }
            final String identity = connectionIdentity();
            whisperBusy = true;
            save.setEnabled(false);
            CompanionWindowState.updateWhisper(this, value, "用户", version, (state, error) -> runOnUiThread(() -> {
                if (destroyed || !identity.equals(connectionIdentity())) return;
                whisperBusy = false;
                save.setEnabled(true);
                if (error.isEmpty()) { whisperStatus = ""; dialog.dismiss(); }
                else if (error.contains("revision_conflict")) {
                    input.setError("对方刚刚更新了窗语，请先复制想保留的文字，再重新打开");
                    syncWhisper();
                } else input.setError("保存失败，请检查连接后重试");
                refreshTogether();
            }));
        });
    }

    private void loadThreadHistory(JSONObject thread) { loadThreadHistory(thread, 0); }
    private void loadThreadHistory(JSONObject original, int offset) {
        if (busy) return;
        busy = true; refresh.setEnabled(false);
        final String openedOn = page;
        final String requestConnection = connectionIdentity();
        JSONObject life = dashboard.optJSONObject("life");
        JSONArray questions = life == null ? null : life.optJSONArray("open_questions");
        network.execute(() -> {
            try {
                JSONObject result = request(requestConnection, "/api/palm/life-threads?offset=" + offset + "&id=" + java.net.URLEncoder.encode(original.optString("id"), "UTF-8"), null);
                JSONArray revisions = result.optJSONArray("revisions");
                JSONObject thread = review == null ? result.getJSONArray("threads").getJSONObject(0) : original;
                StringBuilder body = new StringBuilder();
                if (offset == 0) {
                    body.append(readable(thread.optString("body")));
                    for (int i = 0; questions != null && i < questions.length(); i++) {
                        JSONObject q = questions.optJSONObject(i);
                        if (q != null && containsRef(thread.optJSONArray("source_refs"), q.optString("episode_ref")))
                            body.append("\n\n").append(q.optString("question"));
                    }
                    body.append("\n\n相关经历\n");
                    JSONArray sources = thread.optJSONArray("sources");
                    boolean linked = false;
                    for (int i = 0; sources != null && i < sources.length(); i++) {
                        JSONObject entry = sources.optJSONObject(i); if (entry == null) continue;
                        body.append(lifeTime(entry.optString("occurred_at"))).append(" · ").append(activityLabel(entry.optString("activity"))).append("\n");
                        String note = readable(entry.optString("activity_note"));
                        if (!note.equals(readable(thread.optString("body")))) body.append(note).append("\n");
                        linked = true;
                    }
                    if (!linked) body.append("暂无相关经历\n");
                }
                body.append("\n想法的变化\n");
                boolean unchanged = revisions == null || revisions.length() == 0 ||
                    (offset == 0 && revisions.length() == 1 && thread.optInt("revision") == 1);
                if (unchanged) body.append("暂无变化记录");
                String previousRefs = offset == 0 ? thread.optString("source_refs") : "";
                for (int i = 0; !unchanged && i < revisions.length(); i++) {
                    JSONObject r = revisions.optJSONObject(i); if (r == null) continue;
                    body.append(lifeTime(r.optString("created_at"))).append(" · ").append(threadState(r.optString("state"))).append("\n").append(r.optString("body")).append("\n").append(r.optString("reason")).append("\n");
                    String refs = r.optString("source_refs");
                    if (refs.equals(previousRefs)) continue;
                    previousRefs = refs;
                    JSONArray links = r.optJSONArray("sources");
                    for (int k = 0; links != null && k < links.length(); k++) {
                        JSONObject source = links.getJSONObject(k);
                        body.append("来自 ").append(lifeTime(source.optString("occurred_at"))).append(" · ")
                            .append(readable(source.optString("activity_note"))).append("\n");
                    }
                    body.append("\n");
                }
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true);
                    if (!openedOn.equals(page)) { if (review == null) load(); return; }
                    AlertDialog.Builder dialog = dialogBuilder().setTitle(thread.optString("title"))
                        .setMessage(body.toString()).setNegativeButton("合上", null);
                    if (review == null) dialog.setNeutralButton("整理这件心事", (d, w) -> chooseThreadState(thread));
                    if (!result.isNull("next_revision_offset")) dialog.setPositiveButton("更早的变化", (d, w) -> loadThreadHistory(thread, result.optInt("next_revision_offset")));
                    dialog.show();
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }
    private void chooseThreadState(JSONObject thread) {
        String[] states = {"active", "paused", "abandoned", "resolved"};
        dialogBuilder().setTitle(thread.optString("title"))
            .setItems(new String[]{"重新拾起", "先放一放", "决定放下", "已有答案", "改一改想法"}, (d, which) -> {
                if (which < states.length) {
                    if (!states[which].equals(thread.optString("state"))) saveThreadState(thread, states[which], thread.optString("body"));
                    return;
                }
                EditText edit = new EditText(this);
                edit.setTextColor(theme.text); edit.setMinLines(3);
                edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
                edit.setText(thread.optString("body"));
                dialogBuilder().setTitle(thread.optString("title")).setView(edit).setNegativeButton("取消", null)
                    .setPositiveButton("保存", (dialog, button) -> {
                        String value = edit.getText().toString().trim();
                        if (!value.isEmpty() && !value.equals(thread.optString("body")))
                            saveThreadState(thread, thread.optString("state"), value);
                    }).show();
            }).setNegativeButton("暂不改动", null).show();
    }
    private void saveThreadState(JSONObject thread, String state, String value) {
        if (busy) return;
        JSONObject body = new JSONObject();
        try {
            for (String key : new String[]{"id", "kind", "title", "source_refs", "related_thread_ids"}) body.put(key, thread.get(key));
            body.put("body", value); body.put("expected_revision", thread.getInt("revision")); body.put("state", state);
            body.put("event_key", java.util.UUID.randomUUID().toString()); body.put("reason", "在先生的小口袋里整理了这件心事");
        } catch (Exception error) { showNotice("先刷新这件心事，再试一次"); return; }
        busy = true; refresh.setEnabled(false);
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                request(requestConnection, "/api/palm/life-threads", body);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true); load();
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }

    private String threadState(String state) { return state.equals("paused") ? "暂放" : state.equals("abandoned") ? "放下了" : state.equals("resolved") ? "已有答案" : "还在心上"; }
    private void loadThreadArchive(int offset) {
        if (busy) return;
        busy = true; refresh.setEnabled(false);
        final String openedOn = page;
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request(requestConnection, "/api/palm/life-threads?offset=" + offset, null);
                JSONArray records = result.optJSONArray("threads");
                java.util.ArrayList<JSONObject> items = new java.util.ArrayList<>(); java.util.ArrayList<String> labels = new java.util.ArrayList<>();
                for (int i = 0; records != null && i < records.length(); i++) {
                    JSONObject item = records.optJSONObject(i); if (item == null) continue;
                    items.add(item); labels.add(threadState(item.optString("state")) + " · " + item.optString("title"));
                }
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true);
                    if (!openedOn.equals(page)) { if (review == null) load(); return; }
                    AlertDialog.Builder dialog = dialogBuilder().setTitle("心事的来去").setItems(labels.toArray(new String[0]), (d, which) -> loadThreadHistory(items.get(which))).setNegativeButton("合上", null);
                    if (!result.isNull("next_offset")) dialog.setPositiveButton("更早的", (d, which) -> loadThreadArchive(result.optInt("next_offset")));
                    if (items.isEmpty()) dialog.setMessage("这里还没有留下心事。也可以在聊天时慢慢整理。");
                    dialog.show();
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }

    private void renderDailyRuns(JSONArray runs) {
        content.addView(text("每日放风 · 近30天", 19, true), spacing(16));
        if (runs == null || runs.length() == 0) {
            content.addView(text("最近还没有正式放风记录。", 15, false), spacing(10));
            return;
        }
        for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i); if (run == null) continue;
            LinearLayout day = card();
            day.addView(text(run.optString("local_date"), 17, true));
            String note = run.optString("activity_note", "").trim();
            if (!note.isEmpty()) day.addView(summary(readable(note), 2), spacing(7));
            int rating = run.optInt("user_rating", 0);
            day.addView(text((rating > 0 ? "你的评价 " + rating + " 星 · " : "") + status(run), 13, false), spacing(7));
            Button open = link("查看当天与留言  ›");
            open.setOnClickListener(v -> { rememberPosition(); selected = run.optString("id"); render(); restorePosition(); });
            day.addView(open, spacing(9)); content.addView(day, spacing(10));
        }
    }

    private void renderDestinations() {
        continuation();
        JSONObject life = dashboard.optJSONObject("life");
        JSONArray trips = life == null ? null : life.optJSONArray("journeys");
        boolean firstTrip = true;
        for (int i = 0; trips != null && i < trips.length(); i++) {
            JSONObject trip = trips.optJSONObject(i); if (trip == null) continue;
            String origin = "";
            JSONArray actions = trip.optJSONArray("actions");
            for (int k = 0; actions != null && k < actions.length(); k++) {
                JSONObject action = actions.optJSONObject(k);
                if (action == null || !"succeeded".equals(action.optString("status")) || !action.has("source_url")) continue;
                String identity = action.optString("world_identity");
                if (identity.equals("account")) origin = " · 账号旅程";
                if (identity.equals("local")) origin = " · 本地实验";
            }
            if (review == null && origin.isEmpty()) continue;
            if (firstTrip) {
                section("旅行手记", TRIP);
                firstTrip = false;
            }
            LinearLayout panel = paper(TRIP);
            String[] note = readable(trip.optString("activity_note")).split("\n", 3);
            panel.addView(title(TRIP, note.length > 1 ? note[0] : "旅途中"));
            panel.addView(summary(note.length > 1 ? note[1] : note[0], 3), spacing(9));
            panel.addView(text(lifeTime(trip.optString("occurred_at")) + origin, 12, false), spacing(8));
            panel.setOnClickListener(v -> showEpisode(trip));
            content.addView(panel, spacing(10));
        }
        renderReadingState();
        section("游戏与探索", GAME);
        Button toy = link("Cedar Toy · 玩一会儿、去旅行  ›");
        toy.setCompoundDrawablesRelative(icon(GAME),null,null,null);
        toy.setCompoundDrawablePadding(dp(10));
        toy.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://toy.cedarstar.org/"))); }
            catch (Exception ignored) { showNotice("没有找到可打开的浏览器"); }
        });
        content.addView(toy, spacing(10));
    }

    private void renderReadingState() {
        section("书架", BOOK);
        JSONObject shelf = dashboard.optJSONObject("bookshelf");
        JSONArray books = shelf == null ? null : shelf.optJSONArray("books");
        if (books == null || books.length() == 0) {
            content.addView(text("书架还空着，遇到喜欢的书再放进来。", 15, false), spacing(10));
            return;
        }
        for (int i = 0; i < books.length(); i++) {
            JSONObject b = books.optJSONObject(i); if (b == null) continue;
            LinearLayout bookInfo = paper(BOOK);
            bookInfo.addView(title(BOOK, b.optString("title")));
            String author = b.optString("author", "").trim();
            if (!author.isEmpty()) bookInfo.addView(text(author, 13, false), spacing(4));
            String state = b.optString("status");
            String label = state.equals("reading") ? "在读" : state.equals("finished") ? "读完" : state.equals("paused") ? "暂放" : state.equals("abandoned") ? "弃读" : "待读";
            double progress = Math.max(0, Math.min(1, b.optDouble("progress", 0)));
            bookInfo.addView(text(label + " · 已读 " + String.format(java.util.Locale.ROOT, "%.1f%%", 100 * progress), 13, false), spacing(9));
            ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            progressBar.setIndeterminate(false);
            progressBar.setMax(1000); progressBar.setProgress((int) Math.round(progress * 1000));
            progressBar.setProgressTintList(ColorStateList.valueOf(tint(BOOK)));
            progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(theme.line));
            bookInfo.addView(progressBar, spacing(5));
            bookInfo.setOnClickListener(v -> loadBookNotes(b));
            content.addView(bookInfo, spacing(10));
        }
        if (!shelf.isNull("next_offset")) {
            Button more = link("再翻一页书架");
            more.setOnClickListener(v -> loadMoreBooks(shelf));
            content.addView(more);
        }
    }

    private void loadMoreBooks(JSONObject shelf) {
        if (busy) return;
        rememberPosition();
        busy = true; refresh.setEnabled(false);
        String expected = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject next = request(expected, "/api/palm/bookshelf?offset=" + shelf.getInt("next_offset"), null);
                JSONArray incoming = next.getJSONArray("books");
                JSONArray books = shelf.getJSONArray("books");
                runOnUiThread(() -> {
                    if (destroyed || !expected.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true);
                    java.util.HashSet<String> ids = new java.util.HashSet<>();
                    for (int i = 0; i < books.length(); i++) ids.add(books.optJSONObject(i).optString("id"));
                    for (int i = 0; i < incoming.length(); i++) {
                        JSONObject book = incoming.optJSONObject(i);
                        if (book != null && ids.add(book.optString("id"))) books.put(book);
                    }
                    try { shelf.put("next_offset", next.opt("next_offset")); }
                    catch (org.json.JSONException error) { showError(expected, error); return; }
                    render(); restorePosition();
                });
            } catch (Exception error) { showError(expected, error); }
        });
    }

    private void renderPlans() {
        JSONObject autonomy = dashboard.optJSONObject("autonomy"); if (autonomy == null) return;
        JSONArray appointments = autonomy.optJSONArray("appointments");
        for (int i = 0; appointments != null && i < appointments.length(); i++) {
            JSONObject a = appointments.optJSONObject(i); if (a == null) continue;
            String state = a.optString("status");
            if (!state.equals("pending") && !state.equals("claimed")) continue;
            String type = a.optString("intent_type");
            String label = type.equals("reading") ? "继续读书" : type.equals("exploration") ? "再去逛逛" : type.equals("review") ? "翻翻以前的收藏" : "自由活动";
            LinearLayout card = paper(TRIP);
            card.addView(title(STORY, lifeTime(a.optString("due_at")) + " · " + label));
            String reason = a.optString("reason", "").trim();
            if (!reason.isEmpty()) card.addView(text(reason, 14, false), spacing(7));
            content.addView(card, spacing(10));
        }
    }

    private void loadBookNotes(JSONObject book) { loadBookNotes(book, 0); }
    private void loadBookNotes(JSONObject original, int offset) {
        if (busy) return;
        busy = true; refresh.setEnabled(false);
        final String openedOn = page;
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request(requestConnection, "/api/palm/bookshelf?book_id=" + java.net.URLEncoder.encode(original.optString("id"), "UTF-8") + (offset == 0 ? "" : "&offset=" + offset), null);
                JSONObject book = review == null ? result.getJSONArray("books").getJSONObject(0) : original;
                StringBuilder body = new StringBuilder();
                body.append("书签 · ").append(book.optInt("position")).append(" / ").append(book.optInt("total_chars")).append(" 字符\n");
                if (!book.isNull("last_read_at")) body.append("上次翻书 · ").append(lifeTime(book.optString("last_read_at"))).append("\n");
                JSONArray chapters = book.optJSONArray("chapters");
                for (int i = 0; chapters != null && i < chapters.length(); i++) {
                    JSONObject chapter = chapters.optJSONObject(i); if (chapter != null) body.append(chapter.optString("title")).append(chapter.optInt("position") < book.optInt("max_position") ? " · 已读到" : " · 尚未读到").append("\n");
                }
                JSONArray sessions = result.optJSONArray("sessions");
                for (int i = 0; sessions != null && i < sessions.length(); i++) {
                    JSONObject receipt = sessions.optJSONObject(i); if (receipt == null) continue;
                    String note = readable(receipt.optString("note", ""));
                    String status = receipt.optString("status");
                    body.append("\n").append(status.equals("committed") ? "读过的片段" : status.equals("failed") ? "这次未能读到" : "取来的片段 · 尚未确认读过");
                    body.append("\n").append(lifeTime(receipt.optString(status.equals("committed") ? "committed_at" : "created_at")))
                        .append(" · ").append(receipt.optInt("start_position")).append("–").append(receipt.optInt("end_position"));
                    if (!receipt.isNull("next_question")) body.append("\n").append(receipt.optString("next_question"));
                    if (!receipt.isNull("note")) body.append("\n").append(note);
                    if (!receipt.isNull("error")) body.append("\n这次读取遇到了一点问题，没有计入阅读进度。");
                }
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true);
                    if (!openedOn.equals(page)) { if (review == null) load(); return; }
                    LinearLayout detail = column();
                    detail.addView(text(body.toString(), 15, false));
                    addLifeSource(detail, book.optString("source_url"));
                    AlertDialog dialog = showDetail(book.optString("title"), detail);
                    if (!result.isNull("next_offset")) {
                        Button more = link("更早的阅读");
                        more.setOnClickListener(v -> { dialog.dismiss(); loadBookNotes(book, result.optInt("next_offset")); });
                        detail.addView(more);
                    }
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }

    private void renderTimeline() {
        JSONObject timeline = dashboard.optJSONObject("timeline");
        section("最近的足迹", STORY);
        if (timeline == null) {
            content.addView(text("这里暂时没有同步到生活时间线。", 15, false), spacing(8));
            return;
        }
        JSONArray entries = lifeEntries();
        if (entries == null || entries.length() == 0) {
            content.addView(text("还没有留下新的经历。", 15, false), spacing(8));
            return;
        }
        JSONObject recent = recentEntry();
        boolean hasVisibleEntry = false;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i); if (!isVisibleExperience(entry)) continue;
            hasVisibleEntry = true;
            JSONObject experience = entry.optJSONObject("experience");
            JSONObject choice = experience == null ? null : experience.optJSONObject("choice");
            String activity = choice == null ? "" : choice.optString("activity");
            boolean contact = isContact(entry);
            int symbol = contact ? US : activity.equals("read") ? BOOK : activity.equals("travel") ? TRIP :
                activity.equals("play") ? GAME : activity.equals("continue") ? INTEREST : activity.equals("think") ? IDEA : STORY;
            String label = contact ? contactLabel(entry) : activityLabel(activity);
            LinearLayout row = column();
            row.setPadding(dp(3), dp(12), dp(3), dp(10));
            TextView activityTitle = title(symbol, label);
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(activityTitle, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(text(lifeTime(entry.optString("occurred_at")), 12, false));
            row.addView(line);
            String raw = entry.optString("activity_note", "");
            String note = episodeText(entry);
            if (!contact && recent != null && !raw.isEmpty() && raw.equals(recent.optString("activity_note")))
                note = raw.startsWith("阅读《") && raw.contains("》") ? raw.substring(0, raw.indexOf("》")+1) : sourceLabel(entry.optString("source"));
            if (!note.isEmpty()) {
                TextView excerpt = summary(note, 2);
                GradientDrawable rule = new GradientDrawable();
                rule.setColor(UITheme.blend(theme.bgTop, tint(symbol), .45f));
                LayerDrawable margin = new LayerDrawable(new Drawable[]{rule});
                margin.setLayerWidth(0, dp(1));
                margin.setLayerGravity(0, Gravity.START | Gravity.FILL_VERTICAL);
                margin.setLayerInsetRelative(0, dp(13), dp(2), 0, dp(2));
                excerpt.setBackground(margin);
                excerpt.setPadding(dp(36), 0, 0, 0);
                row.addView(excerpt, spacing(6));
            }
            pressFeedback(row, 12);
            row.setOnClickListener(v -> showEpisode(entry));
            content.addView(row, spacing(4));
        }
        if (!hasVisibleEntry) content.addView(text("还没有留下新的经历。", 15, false), spacing(8));
        JSONObject life = dashboard.optJSONObject("life");
        JSONObject cursor = life != null && life.has("next_display_cursor") ? life.optJSONObject("next_display_cursor") : timeline.optJSONObject("next_cursor");
        if (cursor != null) {
            Button more = button("看看更早以前");
            more.setEnabled(!busy);
            more.setOnClickListener(v -> loadOlderTimeline(cursor));
            content.addView(more, spacing(10));
        }
    }

    private AlertDialog showDetail(String label, LinearLayout detail) {
        ScrollView view = new ScrollView(this);
        detail.setPadding(dp(22),dp(14),dp(22),dp(14));
        view.addView(detail);
        return dialogBuilder().setTitle(label).setView(view).setPositiveButton("合上", null).show();
    }

    private void showEpisode(JSONObject entry) {
        LinearLayout detail = column();
        String note = episodeText(entry);
        detail.addView(text(note, 16, false));
        if (!isContact(entry)) addEpisodeDetails(detail, entry);
        JSONArray related = entry.optJSONArray("related_episodes");
        for (int j = 0; related != null && j < related.length(); j++) {
            JSONObject record = related.optJSONObject(j); if (record == null) continue;
            String extra = episodeText(record);
            if (!extra.isEmpty() && !extra.equals(note)) detail.addView(text(extra, 14, false), spacing(9));
            if (!isContact(record)) addEpisodeDetails(detail, record);
        }
        String label = isContact(entry) ? contactLabel(entry) : entry.has("source") ? sourceLabel(entry.optString("source")) : "";
        showDetail(lifeTime(entry.optString("occurred_at")) + (label.isEmpty() ? "" : " · " + label), detail);
    }

    private void addEpisodeDetails(LinearLayout detail, JSONObject entry) {
        JSONObject experience = entry.optJSONObject("experience");
        if (experience != null && !experience.optString("next_question", "").trim().isEmpty()) {
            detail.addView(text("留下的问题 · " + experience.optString("next_question"), 14, false), spacing(7));
        }
        JSONArray actions = experience == null ? entry.optJSONArray("actions") : experience.optJSONArray("actions");
        if (actions != null) for (int j = 0; j < actions.length(); j++) {
            JSONObject action = actions.optJSONObject(j); if (action == null) continue;
            String result = readable(action.optString("result", ""));
            if (!result.isEmpty() && !result.equals(readable(entry.optString("activity_note")))) detail.addView(text(result, 14, false), spacing(8));
            addLifeSource(detail, action.optString("source_url"));
        }
        JSONArray items = entry.optJSONArray("items");
        if (items != null) for (int j = 0; j < items.length(); j++) {
            JSONObject item = items.optJSONObject(j); if (item == null) continue;
            detail.addView(text(item.optString("title") + " · " + item.optString("summary"), 14, false), spacing(8));
            addLifeSource(detail, item.optString("source_url"));
        }
    }

    private void loadOlderTimeline(JSONObject cursor) {
        if (busy) return;
        rememberPosition();
        busy = true; refresh.setEnabled(false); showNotice("正在读取更早经历…");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                String path = "/api/palm/life-timeline?limit=20&before_time=" + java.net.URLEncoder.encode(cursor.optString("occurred_at"), "UTF-8") + "&before_ref=" + java.net.URLEncoder.encode(cursor.optString("episode_ref"), "UTF-8");
                JSONObject page = request(requestConnection, path, null);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    JSONObject timeline = dashboard.optJSONObject("timeline");
                    if (timeline != null) try {
                        JSONArray entries = timeline.optJSONArray("entries"), older = page.optJSONArray("recent_episodes");
                        if (entries != null && older != null) for (int i = 0; i < older.length(); i++) entries.put(older.opt(i));
                        timeline.put("next_cursor", page.opt("next_cursor"));
                    } catch (Exception ignored) { }
                    JSONObject life = dashboard.optJSONObject("life");
                    if (life != null) try {
                        java.util.LinkedHashMap<String, JSONObject> unique = new java.util.LinkedHashMap<>();
                        JSONArray current = life.optJSONArray("display_episodes"), olderDisplay = page.optJSONArray("display_episodes");
                        if (olderDisplay == null) olderDisplay = page.optJSONArray("recent_episodes");
                        for (JSONArray batch : new JSONArray[]{current, olderDisplay}) {
                            for (int i = 0; batch != null && i < batch.length(); i++) {
                                JSONObject entry = batch.optJSONObject(i); if (entry == null) continue;
                                String key = entry.optString("occurrence_ref", entry.optString("episode_ref"));
                                if (!unique.containsKey(key)) unique.put(key, entry);
                            }
                        }
                        life.put("display_episodes", new JSONArray(unique.values()));
                        if (page.has("next_display_cursor")) life.put("next_display_cursor", page.opt("next_display_cursor"));
                    } catch (Exception ignored) { }
                    busy = false; refresh.setEnabled(true); showNotice(""); render(); restorePosition();
                });
            } catch (Exception error) { showError(requestConnection, error); }
        });
    }

    private void addLifeSource(LinearLayout parent, String source) {
        if (!source.startsWith("https://") && !source.startsWith("http://")) return;
        Button link = link("查看来源  ›");
        link.setOnClickListener(v -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(source))); } catch (Exception ignored) { showNotice("没有找到可打开来源的浏览器"); } });
        parent.addView(link, spacing(8));
    }
    private String lifeTime(String value) {
        try {
            java.text.SimpleDateFormat input = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
            input.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            java.text.SimpleDateFormat output = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.SIMPLIFIED_CHINESE);
            output.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai")); return output.format(input.parse(value));
        } catch (Exception ignored) { return value; }
    }
    private String sourceLabel(String value) { switch (value) { case "companionship": return "我们"; case "daily": return "每日放风"; case "after_hours": return "闲逛时光"; case "doorbell": return "偶然来信"; case "spontaneous": return "随手探索"; default: return "生活经历"; } }
    private String activityLabel(String value) { switch (value) { case "continue": return "延续兴趣"; case "read": return "阅读"; case "browse": return "浏览"; case "community": return "逛社区"; case "play": return "玩一会儿"; case "travel": return "旅行"; case "create": return "创作"; case "think": return "思考"; case "journal": return "短日记"; case "rest": return "休息"; case "silent": return "安静结束"; default: return "活动记录"; } }

    private void renderDay(JSONObject run) {
        heading.setText(run.optString("local_date"));
        LinearLayout activity = card();
        activity.addView(text("这一天逛了什么", 19, true));
        activity.addView(text(run.optString("activity_note", "这天没有留下活动笔记。"), 16, false), spacing(12));
        activity.addView(text("保存 " + run.optInt("items_saved") + " 张话题卡 · " + status(run), 13, false), spacing(10));
        content.addView(activity, spacing(12));
        JSONArray cards = dashboard.optJSONArray("activityCards");
        if (cards != null) for (int i = 0; i < cards.length(); i++) {
            JSONObject topic = cards.optJSONObject(i);
            if (topic == null || !run.optString("id").equals(topic.optString("run_id"))) continue;
            LinearLayout card = card();
            card.addView(text(topic.optString("title"), 18, true));
            card.addView(text(topic.optString("summary"), 15, false), spacing(8));
            String source = topic.optString("source_url");
            if (source.startsWith("https://") || source.startsWith("http://")) {
                Button link = button("查看来源");
                link.setOnClickListener(v -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(source))); }
                    catch (Exception ignored) { showNotice("没有找到可打开来源的浏览器"); }
                });
                card.addView(link, spacing(8));
            }
            content.addView(card, spacing(12));
        }
        if (!"completed".equals(run.optString("status"))) return;
        LinearLayout panel = card();
        panel.addView(text("给这一天留下评价", 19, true));
        String runId = run.optString("id");
        JSONObject draft = drafts.optJSONObject(runId);
        if (draft == null) {
            draft = new JSONObject();
            try { draft.put("rating", run.optInt("user_rating", 0)); draft.put("comment", run.isNull("user_comment") ? "" : run.optString("user_comment")); }
            catch (Exception ignored) { }
        }
        final JSONObject edit = draft;
        RatingBar stars = new RatingBar(this);
        stars.setNumStars(5); stars.setStepSize(1); stars.setRating(edit.optInt("rating", 0));
        panel.addView(stars, new LinearLayout.LayoutParams(-2, -2));
        EditText comment = new EditText(this);
        comment.setTextColor(theme.text); comment.setHintTextColor(theme.subtext); comment.setTextSize(16);
        comment.setHint("给" + AppPrefs.companionName(this) + "留一句评语（可不填）");
        comment.setMinLines(3); comment.setMaxLines(7); comment.setGravity(Gravity.TOP);
        comment.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        comment.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        comment.setText(edit.optString("comment")); panel.addView(comment, spacing(6));
        TextView count = text(comment.length() + " / 500", 12, false); panel.addView(count);
        Button save = button("保存评价"); save.setEnabled(!busy && stars.getRating() >= 1);
        stars.setOnRatingBarChangeListener((bar, rating, fromUser) -> { try { edit.put("rating", (int) rating); drafts.put(runId, edit); } catch (Exception ignored) { } save.setEnabled(!busy && rating >= 1); });
        comment.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int before, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int after) { }
            public void afterTextChanged(Editable value) { try { edit.put("comment", value.toString()); drafts.put(runId, edit); } catch (Exception ignored) { } count.setText(value.length() + " / 500"); }
        });
        save.setOnClickListener(v -> save(run, edit, save, stars, comment)); panel.addView(save, spacing(12));
        content.addView(panel, spacing(12));
    }

    private void save(JSONObject run, JSONObject draft, Button button, RatingBar stars, EditText comment) {
        if (busy) return;
        final JSONObject body = new JSONObject();
        try { body.put("run_id", run.optString("id")); body.put("rating", draft.optInt("rating")); body.put("comment", draft.optString("comment")); }
        catch (Exception ignored) { return; }
        busy = true; refresh.setEnabled(false); button.setEnabled(false); stars.setEnabled(false); comment.setEnabled(false); showNotice("正在保存评价…");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request(requestConnection, "/api/palm/feedback", body);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    String runId = body.optString("run_id");
                    if (draft == drafts.optJSONObject(runId) && draft.optInt("rating") == body.optInt("rating")
                            && draft.optString("comment").equals(body.optString("comment"))) {
                        drafts.remove(runId);
                    }
                    try { run.put("user_rating", result.optInt("rating")); run.put("user_comment", result.optString("comment")); run.put("feedback_updated_at", result.optString("updated_at")); } catch (Exception ignored) { }
                    busy = false; refresh.setEnabled(true); button.setEnabled(true); stars.setEnabled(true); comment.setEnabled(true); showNotice("评价已保存，之后也可以修改");
                });
            } catch (Exception error) { runOnUiThread(() -> { if (!destroyed && requestConnection.equals(connectionIdentity())) { button.setEnabled(true); stars.setEnabled(true); comment.setEnabled(true); } }); showError(requestConnection, error); }
        });
    }

    private JSONObject request(String expected, String path, JSONObject body) throws Exception {
        if (review != null) {
            if (body != null) throw new Exception("验收记录仅供翻阅");
            return review.getJSONObject(path.substring("/api/palm/".length()));
        }
        String token = AppPrefs.token(this), server = AppPrefs.server(this), base = pocketOrigin();
        if (!expected.equals(base + "\n" + server + "\n" + token)) throw new java.io.IOException();
        if (base.isEmpty()) throw new Exception("请先在设置中连接小口袋");
        if (token.isEmpty() || server.isEmpty()) throw new Exception("请先在连接与同步中保存服务器地址和 Token");
        URL serverUrl = new URL(server);
        if (!"https".equals(serverUrl.getProtocol()) || serverUrl.getUserInfo() != null || serverUrl.getQuery() != null || serverUrl.getRef() != null) throw new Exception("小口袋需要使用 HTTPS 的感知服务连接");
        String palmOrigin = serverUrl.getProtocol() + "://" + serverUrl.getHost() + (serverUrl.getPort() > 0 && serverUrl.getPort() != 443 ? ":" + serverUrl.getPort() : "");
        HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(18000); connection.setReadTimeout(30000);
            connection.setRequestProperty("X-Auth-Token", token); connection.setRequestProperty("X-Palm-Server", palmOrigin);
            if (body != null) {
                connection.setRequestMethod("POST"); connection.setDoOutput(true); connection.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream output = connection.getOutputStream()) { output.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            int status = connection.getResponseCode();
            if (status == 404 || status == 405) throw new Exception("这里还没有这项服务，请检查小口袋地址和版本");
            if (status == 401) throw new SecurityException(errorMessage("palm_token_invalid"));
            if (status == 403) throw new SecurityException(errorMessage("palm_server_mismatch"));
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) throw new Exception("小口袋暂时没有响应，请稍后刷新");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = stream) {
                byte[] buffer = new byte[4096]; int n;
                while ((n = input.read(buffer)) != -1) { if (bytes.size() + n > 2 * 1024 * 1024) throw new Exception("活动内容过大，请稍后重试"); bytes.write(buffer, 0, n); }
            }
            JSONObject result = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (status < 200 || status >= 300) throw new Exception(errorMessage(result.optString("error")));
            return result;
        } finally { connection.disconnect(); }
    }

    private String errorMessage(String code) {
        if (code.equals("palm_token_required") || code.equals("palm_token_invalid")) return "感知服务连接验证未通过，请检查连接设置里的 Token";
        if (code.equals("palm_server_mismatch")) return "当前感知服务器与这个小口袋尚未关联";
        if (code.equals("palm_not_configured")) return "这个小口袋还没有开启感知服务连接";
        if (code.equals("palm_auth_unavailable")) return "感知服务器暂时没有响应，请稍后刷新";
        if (code.equals("revision_conflict")) return "这件心事有了新的变化，刷新后再整理吧";
        if (code.equals("run_not_completed")) return "当天活动完成后才能评价";
        if (code.equals("not_found")) return "没有找到这一天的活动，请刷新后重试";
        return "小口袋暂时无法完成请求，请稍后重试";
    }

    private void showError(String expected, Exception error) {
        runOnUiThread(() -> {
            if (destroyed || !expected.equals(connectionIdentity())) return;
            busy = false; refresh.setEnabled(true);
            if (error instanceof SecurityException) {
                dashboard = new JSONObject(); drafts = new JSONObject(); selected = "";
                scrollPositions.clear(); render();
            }
            boolean known = error.getClass() == Exception.class || error instanceof SecurityException;
            showNotice(known ? error.getMessage() : "暂时无法连接小口袋，请检查网络后刷新");
        });
    }

    private SharedPreferences settings() { return getSharedPreferences("pocket_dashboard", MODE_PRIVATE); }
    private String pocketOrigin() {
        String saved = settings().getString("admin_url", "");
        // A new Palm server must never send its credentials to the previous server's Pocket.
        String paired = settings().getString("paired_palm", "");
        if (!paired.isEmpty() && !paired.equals(AppPrefs.server(this))) return "";
        // The existing personal Palm deployment is already paired with this Pocket Worker.
        // For any other self-hosted Palm server, continue using its explicitly configured Pocket URL.
        if (saved == null || saved.trim().isEmpty()) {
            if (getPackageName().endsWith(".lifetest")) return "";
            try {
                URL palm = new URL(AppPrefs.server(this));
                if ("https".equals(palm.getProtocol()) && "zhangxinchuang-server-igpm.onrender.com".equalsIgnoreCase(palm.getHost())) {
                    return "https://pocket-remote-mcp.peng-reading.workers.dev";
                }
            } catch (Exception ignored) { }
            return "";
        }
        try {
            URL url = new URL(saved.trim());
            if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) return "";
            return "https://" + url.getHost() + (url.getPort() > 0 && url.getPort() != 443 ? ":" + url.getPort() : "");
        } catch (Exception ignored) { return ""; }
    }

    private boolean resetConnectionIfChanged() {
        if (review != null || connection == null) return false;
        String next = connectionIdentity();
        if (connection.equals(next)) return false;
        connection = next;
        dashboard = new JSONObject(); drafts = new JSONObject(); selected = "";
        scrollPositions.clear(); refresh.setEnabled(true); busy = false;
        whisperBusy = false; whisperStatus = "";
        render();
        showNotice(pocketOrigin().isEmpty() ? "请在连接设置中确认小口袋地址" : "");
        return true;
    }

    private void configure() {
        EditText input = new EditText(this); input.setSingleLine(true); input.setTextColor(theme.text); input.setHintTextColor(theme.subtext); input.setText(settings().getString("admin_url", "").isEmpty() ? pocketOrigin() : settings().getString("admin_url", "")); input.setHint("https://你的小口袋地址");
        LinearLayout wrapper = column(); wrapper.setPadding(dp(20), dp(8), dp(20), dp(8)); wrapper.addView(input);
        AlertDialog dialog = dialogBuilder().setTitle("连接小口袋").setMessage("第一次只需填一次小口袋网址。沿用已保存的感知服务连接，不需要重新登录或输入关联码。").setView(wrapper).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            try { URL url = new URL(value); if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) throw new Exception(); }
            catch (Exception error) { input.setError("请输入有效的 HTTPS 小口袋地址"); return; }
            settings().edit().putString("admin_url", value).putString("paired_palm", AppPrefs.server(this)).apply();
            dialog.dismiss();
            if (resetConnectionIfChanged()) {
                if (page.equals("together")) syncWhisper();
                else load();
            }
        }));
        dialog.show();
    }

    private String status(JSONObject run) { String value = run.optString("status"); return "completed".equals(value) ? "已收尾" : "running".equals(value) ? "记录未收尾" : "已中止"; }
    private LinearLayout column() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout card() { LinearLayout view = column(); view.setPadding(dp(16), dp(16), dp(16), dp(16)); view.setBackground(theme.card(19, 0)); return view; }
    private TextView text(String value, int size, boolean bold) { TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(bold ? theme.text : UITheme.blend(theme.text, theme.subtext, .34f)); view.setLineSpacing(dp(4), 1f); if (bold) view.setTypeface(Typeface.DEFAULT_BOLD); return view; }
    private Button button(String label) { Button view = new Button(this); view.setStateListAnimator(null); view.setText(label); view.setAllCaps(false); view.setTextSize(14); view.setMinHeight(dp(48)); view.setTextColor(theme.text); view.setBackground(theme.chip(false)); return view; }
    private LinearLayout.LayoutParams spacing(int top) { LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(top); return params; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
