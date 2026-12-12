package dev.linjian.peek;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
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
        if (state != null) {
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
        connection = connectionIdentity();
        NowState.start(this);
        buildRoot();
        if (pocketOrigin().isEmpty()) { notice.setText("先在连接设置里填写你的小口袋地址"); configure(); } else load();
    }

    @Override protected void onResume() {
        super.onResume();
        if (connection != null && !connection.equals(connectionIdentity())) {
            connection = connectionIdentity(); dashboard = new JSONObject(); drafts = new JSONObject(); selected = "";
            scrollPositions.clear(); busy = false; render(); if (!pocketOrigin().isEmpty()) load();
        }
        if (theme != null && !themeName.equals(AppPrefs.get(this).getString(AppPrefs.KEY_THEME, ""))) {
            rememberPosition(); theme = UITheme.current(this); themeName = AppPrefs.get(this).getString(AppPrefs.KEY_THEME, ""); navigation.clear(); buildRoot(); restorePosition();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        rememberPosition();
        state.putBundle("scrollPositions", scrollPositions);
        state.putBoolean("showDaily", showDaily);
        state.putString("selected", selected);
        state.putString("page", page);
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

    private void buildRoot() {
        LinearLayout root = column();
        root.setPadding(dp(18), dp(22), dp(18), dp(12));
        root.setBackground(theme.background());
        getWindow().setStatusBarColor(theme.bgTop);
        getWindow().setNavigationBarColor(theme.bgBottom);
        getWindow().getDecorView().setSystemUiVisibility(theme.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(root);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("掌心窗", 14, true);
        header.addView(back, new LinearLayout.LayoutParams(dp(76), dp(44)));
        heading = text(AppPrefs.companionName(this) + "的小口袋", 22, true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);
        root.addView(text("读过的书，走过的路，偶尔冒出的念头。", 13, false), spacing(10));
        LinearLayout controls = new LinearLayout(this);
        refresh = button("刷新");
        refresh.setOnClickListener(v -> { rememberPosition(); load(); });
        controls.addView(refresh, new LinearLayout.LayoutParams(0, dp(42), 1));
        Button settings = button("设置");
        settings.setOnClickListener(v -> { if (!busy) configure(); });
        controls.addView(settings, new LinearLayout.LayoutParams(0, dp(42), 1));
        if (review == null) root.addView(controls, spacing(12));
        else root.addView(text("离线验收 · 生活纪事节选与独立旅行实验", 13, false), spacing(10));
        notice = text("", 13, false);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(notice, spacing(10));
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
            tab.setMinHeight(dp(48));
            tab.setOnClickListener(v -> { rememberPosition(); page = item[0]; selected = ""; render(); restorePosition(); });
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
        busy = true; refresh.setEnabled(false); notice.setText("正在载入生活足迹…");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject data = request("/api/palm/dashboard", null);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    dashboard = data; busy = false; refresh.setEnabled(true);
                    notice.setText(""); render(); restorePosition();
                });
            } catch (Exception error) { showError(error); }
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
            item.getValue().setBackground(theme.navItem(active));
            item.getValue().setSelected(active);
            item.getValue().setTextColor(active ? theme.primary : theme.subtext);
        }
        if (page.equals("thoughts")) { heading.setText("心事"); renderThoughts(); renderPlans(); return; }
        if (page.equals("places")) { heading.setText("去处"); renderDestinations(); renderReadingState(); return; }
        if (page.equals("together")) { heading.setText("我们"); renderTogether(); return; }
        heading.setText("生活");
        renderRecent();
        renderTimeline();
        Button older = button(showDaily ? "收起每日足迹与评价  ⌃" : "更多 · 每日足迹与评价  ﹀");
        older.setOnClickListener(v -> { showDaily = !showDaily; render(); });
        content.addView(older, spacing(18));
        if (showDaily) renderDailyRuns(runs);
    }

    private void renderRecent() {
        LinearLayout recent = card(); recent.setBackground(theme.hero());
        recent.addView(text(AppPrefs.companionName(this) + "最近", 21, true));
        JSONArray entries = lifeEntries(); JSONObject last = entries == null ? null : entries.optJSONObject(0);
        if (review != null) last = review.optJSONObject("recent");
        String note = last == null ? "" : last.optString("activity_note", "").trim();
        recent.addView(text(note.isEmpty() ? "近况还没有同步过来，可以先翻翻我们的日常。" : note, 16, false), spacing(12));
        if (last != null) recent.addView(text("上次留下足迹 · " + lifeTime(last.optString("occurred_at")), 12, false), spacing(8));
        content.addView(recent, spacing(10));
        JSONObject shelf = dashboard.optJSONObject("bookshelf");
        JSONArray books = shelf == null ? null : shelf.optJSONArray("books");
        for (int i = 0; books != null && i < books.length(); i++) {
            JSONObject book = books.optJSONObject(i);
            if (book == null || !"reading".equals(book.optString("status"))) continue;
            Button resume = button("接着上次 · " + book.optString("title"));
            resume.setOnClickListener(v -> { page = "places"; render(); });
            content.addView(resume, spacing(12)); break;
        }
    }

    private JSONArray lifeEntries() {
        JSONObject life = dashboard.optJSONObject("life");
        if (life != null && life.optJSONArray("display_episodes") != null) return life.optJSONArray("display_episodes");
        JSONObject timeline = dashboard.optJSONObject("timeline");
        return timeline == null ? null : timeline.optJSONArray("entries");
    }

    private void renderThoughts() {
        JSONObject lifeData = dashboard.optJSONObject("life");
        JSONArray threads = lifeData == null ? null : lifeData.optJSONArray("threads");
        for (int i = 0; threads != null && i < threads.length(); i++) {
            JSONObject thread = threads.optJSONObject(i); if (thread == null) continue;
            LinearLayout panel = card();
            String kind = thread.optString("kind");
            String label = kind.equals("interest") ? "兴趣" : kind.equals("belief") ? "现在的理解" : kind.equals("intention") ? "想做的事" : "一个念头";
            panel.addView(text(label + " · " + thread.optString("title"), 17, true));
            panel.addView(text(thread.optString("body"), 15, false), spacing(8));
            JSONArray sources = thread.optJSONArray("sources");
            if (sources != null && sources.length() > 0) {
                Button source = button("翻开相关纪事");
                source.setOnClickListener(v -> {
                    StringBuilder notes = new StringBuilder();
                    for (int j = 0; j < sources.length(); j++) {
                        JSONObject entry = sources.optJSONObject(j); if (entry == null) continue;
                        notes.append(lifeTime(entry.optString("occurred_at"))).append("\n").append(entry.optString("activity_note")).append("\n\n");
                    }
                    new AlertDialog.Builder(this).setTitle(thread.optString("title")).setMessage(notes.toString()).setPositiveButton("合上", null).show();
                });
                panel.addView(source, spacing(8));
            }
            Button history = button("看看它的来路");
            history.setOnClickListener(v -> loadThreadHistory(thread));
            panel.addView(history, spacing(8)); content.addView(panel, spacing(12));
        }
        Button paused = button("暂放与曾经的心事");
        paused.setOnClickListener(v -> loadThreadArchive(0));
        content.addView(paused, spacing(10));

        content.addView(text("最近在意", 20, true), spacing(10));
        JSONObject life = dashboard.optJSONObject("life");
        JSONArray interests = life == null ? null : life.optJSONArray("interest_leads");
        if (interests == null || interests.length() == 0) {
            content.addView(text("有些兴趣还在慢慢长出来，暂时不用给它们下定义。", 15, false), spacing(10));
        } else for (int i = 0; i < interests.length(); i++) {
            JSONObject interest = interests.optJSONObject(i); if (interest == null) continue;
            LinearLayout panel = card(); panel.addView(text(interest.optString("title"), 17, true));
            String question = interest.isNull("next_question") ? "" : interest.optString("next_question");
            if (!question.isEmpty()) panel.addView(text(question, 15, false), spacing(8));
            addLifeSource(panel, interest.optString("source_url")); content.addView(panel, spacing(10));
        }
        JSONArray questions = life == null ? null : life.optJSONArray("open_questions");
        if (questions != null && questions.length() > 0) {
            content.addView(text("还想琢磨", 19, true), spacing(18));
            for (int i = 0; i < questions.length(); i++) {
                JSONObject question = questions.optJSONObject(i);
                if (question != null) content.addView(text(question.optString("question"), 15, false), spacing(12));
            }
        }
    }

    private void renderTogether() {
        content.addView(text("共同留下的话，和每天的小事。", 16, false), spacing(12));
        openPalmButton("陪伴、窗语与日记", "see");
        openPalmButton("纪念日与守护", "gate");
        openPalmButton("今天的日常", "life");
        openPalmButton("陪伴与连接设置", "settings");
    }

    private void openPalmButton(String label, String tab) {
        Button open = button(label);
        open.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class).putExtra("life_destination", tab)));
        content.addView(open, spacing(12));
    }

    private void loadThreadHistory(JSONObject thread) { loadThreadHistory(thread, 0); }
    private void loadThreadHistory(JSONObject thread, int offset) {
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request("/api/palm/life-threads?offset=" + offset + "&id=" + java.net.URLEncoder.encode(thread.optString("id"), "UTF-8"), null);
                JSONArray revisions = result.optJSONArray("revisions"); StringBuilder body = new StringBuilder();
                for (int i = 0; revisions != null && i < revisions.length(); i++) {
                    JSONObject r = revisions.optJSONObject(i); if (r == null) continue;
                    body.append(lifeTime(r.optString("created_at"))).append(" · ").append(threadState(r.optString("state"))).append("\n").append(r.optString("body")).append("\n").append(r.optString("reason")).append("\n\n");
                }
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(thread.optString("title"))
                        .setMessage(body.length() == 0 ? "还没有更多记录" : body.toString()).setNegativeButton("合上", null);
                    if (review == null) dialog.setNeutralButton("整理这件心事", (d, w) -> chooseThreadState(thread));
                    if (!result.isNull("next_revision_offset")) dialog.setPositiveButton("更早的变化", (d, w) -> loadThreadHistory(thread, result.optInt("next_revision_offset")));
                    dialog.show();
                });
            } catch (Exception error) { showError(error); }
        });
    }
    private void chooseThreadState(JSONObject thread) {
        String[] states = {"active", "paused", "abandoned", "resolved"};
        new AlertDialog.Builder(this).setTitle(thread.optString("title"))
            .setItems(new String[]{"重新拾起", "先放一放", "决定放下", "已有答案"}, (d, which) -> saveThreadState(thread, states[which])).setNegativeButton("暂不改动", null).show();
    }
    private void saveThreadState(JSONObject thread, String state) {
        if (busy) return;
        JSONObject body = new JSONObject();
        try {
            for (String key : new String[]{"id", "kind", "title", "body", "source_refs", "related_thread_ids"}) body.put(key, thread.get(key));
            body.put("expected_revision", thread.getInt("revision")); body.put("state", state);
            body.put("event_key", java.util.UUID.randomUUID().toString()); body.put("reason", "在掌心窗里整理了这件心事");
        } catch (Exception error) { notice.setText("先刷新这件心事，再试一次"); return; }
        busy = true; refresh.setEnabled(false);
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                request("/api/palm/life-threads", body);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    busy = false; refresh.setEnabled(true); load();
                });
            } catch (Exception error) { showError(error); }
        });
    }

    private String threadState(String state) { return state.equals("paused") ? "暂放" : state.equals("abandoned") ? "放下了" : state.equals("resolved") ? "已有答案" : "还在心上"; }
    private void loadThreadArchive(int offset) {
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request("/api/palm/life-threads?offset=" + offset, null);
                JSONArray records = result.optJSONArray("threads");
                java.util.ArrayList<JSONObject> items = new java.util.ArrayList<>(); java.util.ArrayList<String> labels = new java.util.ArrayList<>();
                for (int i = 0; records != null && i < records.length(); i++) {
                    JSONObject item = records.optJSONObject(i); if (item == null) continue;
                    items.add(item); labels.add(threadState(item.optString("state")) + " · " + item.optString("title"));
                }
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("心事的来去").setItems(labels.toArray(new String[0]), (d, which) -> loadThreadHistory(items.get(which))).setNegativeButton("合上", null);
                    if (!result.isNull("next_offset")) dialog.setPositiveButton("更早的", (d, which) -> loadThreadArchive(result.optInt("next_offset")));
                    if (items.isEmpty()) dialog.setMessage("这里还没有留下心事。也可以在聊天时慢慢整理。");
                    dialog.show();
                });
            } catch (Exception error) { showError(error); }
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
            if (!note.isEmpty()) day.addView(text(note, 15, false), spacing(7));
            int rating = run.optInt("user_rating", 0);
            day.addView(text((rating > 0 ? "你的评价 " + rating + " 星 · " : "") + status(run), 13, false), spacing(7));
            Button open = button("查看当天与留言");
            open.setOnClickListener(v -> { rememberPosition(); selected = run.optString("id"); render(); restorePosition(); });
            day.addView(open, spacing(9)); content.addView(day, spacing(10));
        }
    }

    private void renderDestinations() {
        content.addView(text("想去哪里走走", 19, true), spacing(14));
        JSONObject life = dashboard.optJSONObject("life");
        JSONArray trips = life == null ? null : life.optJSONArray("journeys");
        for (int i = 0; trips != null && i < trips.length(); i++) {
            JSONObject trip = trips.optJSONObject(i); if (trip == null) continue;
            LinearLayout panel = card(); panel.setBackground(theme.hero());
            panel.addView(text("旅行手记 · " + lifeTime(trip.optString("occurred_at")), 14, true));
            panel.addView(text(trip.optString("activity_note"), 16, false), spacing(9));
            JSONArray actions = trip.optJSONArray("actions");
            for (int j = 0; actions != null && j < actions.length(); j++) {
                JSONObject action = actions.optJSONObject(j);
                if (action != null && "succeeded".equals(action.optString("status")))
                    panel.addView(text(action.optString("result"), 13, false), spacing(6));
            }
            content.addView(panel, spacing(12));
        }
        Button toy = button("Cedar Toy · 玩一会儿、去旅行");
        toy.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://toy.cedarstar.org/"))); }
            catch (Exception ignored) { notice.setText("没有找到可打开的浏览器"); }
        });
        content.addView(toy, spacing(10));
        content.addView(text("游戏与旅行保留各自的账号和存档，沿着上次的足迹，也可以找个新地方。", 13, false), spacing(7));
        content.addView(text("心有灵犀 · 在与先生的聊天中继续原来的游戏。", 14, false), spacing(10));
    }

    private void renderReadingState() {
        content.addView(text("书架", 19, true), spacing(14));
        JSONObject shelf = dashboard.optJSONObject("bookshelf");
        JSONArray books = shelf == null ? null : shelf.optJSONArray("books");
        if (books == null || books.length() == 0) {
            content.addView(text("书架还空着，遇到喜欢的书再放进来。", 15, false), spacing(10));
            return;
        }
        for (int i = 0; i < books.length(); i++) {
            JSONObject b = books.optJSONObject(i); if (b == null) continue;
            LinearLayout card = card();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);

            LinearLayout cover = column();
            cover.setPadding(dp(10), dp(14), dp(8), dp(8));
            cover.setBackground(theme.hero());
            TextView shape = text("◇\n△  ○", 27, true);
            shape.setTextColor(theme.text);
            cover.addView(shape);
            row.addView(cover, new LinearLayout.LayoutParams(dp(82), dp(118)));

            LinearLayout bookInfo = column();
            LinearLayout.LayoutParams bookLayout = new LinearLayout.LayoutParams(0, -2, 1);
            bookLayout.leftMargin = dp(14);
            row.addView(bookInfo, bookLayout);
            bookInfo.addView(text(b.optString("title"), 17, true));
            String author = b.optString("author", "").trim();
            if (!author.isEmpty()) bookInfo.addView(text(author, 13, false), spacing(4));
            String state = b.optString("status");
            String label = state.equals("reading") ? "在读" : state.equals("finished") ? "读完" : state.equals("paused") ? "暂放" : state.equals("abandoned") ? "弃读" : "待读";
            double progress = Math.max(0, Math.min(1, b.optDouble("progress", 0)));
            bookInfo.addView(text(label + " · 已读 " + String.format(java.util.Locale.ROOT, "%.1f%%", 100 * progress), 13, false), spacing(9));
            ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            progressBar.setIndeterminate(false);
            progressBar.setMax(1000); progressBar.setProgress((int) Math.round(progress * 1000));
            progressBar.setProgressTintList(ColorStateList.valueOf(theme.primary));
            progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(theme.line));
            bookInfo.addView(progressBar, spacing(5));
            card.addView(row);

            String note = b.optString("note", "").trim();
            if (!note.isEmpty()) card.addView(text("最近的笔记\n“" + note + "”", 14, false), spacing(12));
            if (!b.isNull("last_read_at")) card.addView(text("上次翻书 · " + lifeTime(b.optString("last_read_at")), 12, false), spacing(8));
            Button notes = button("翻翻笔记和阅读记录");
            notes.setOnClickListener(v -> loadBookNotes(b));
            card.addView(notes, spacing(12));
            addLifeSource(card, b.optString("source_url"));
            content.addView(card, spacing(10));
        }
    }

    private void renderPlans() {
        JSONObject autonomy = dashboard.optJSONObject("autonomy"); if (autonomy == null) return;
        JSONArray appointments = autonomy.optJSONArray("appointments");
        content.addView(text("接下来想做的事", 19, true), spacing(20));
        int count = 0;
        for (int i = 0; appointments != null && i < appointments.length(); i++) {
            JSONObject a = appointments.optJSONObject(i); if (a == null) continue;
            String state = a.optString("status");
            if (!state.equals("pending") && !state.equals("claimed")) continue;
            String type = a.optString("intent_type");
            String label = type.equals("reading") ? "继续读书" : type.equals("exploration") ? "再去逛逛" : type.equals("review") ? "翻翻以前的收藏" : "自由活动";
            LinearLayout card = card();
            card.addView(text("◷  " + lifeTime(a.optString("due_at")) + " · " + label, 16, true));
            String reason = a.optString("reason", "").trim();
            if (!reason.isEmpty()) card.addView(text(reason, 14, false), spacing(7));
            content.addView(card, spacing(10));
            count++;
        }
        if (count == 0) content.addView(text("还没有新的安排，想做什么时再决定。", 15, false), spacing(8));
    }

    private void loadBookNotes(JSONObject book) {
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject detail = request("/api/palm/bookshelf?book_id=" + java.net.URLEncoder.encode(book.optString("id"), "UTF-8"), null);
                StringBuilder body = new StringBuilder(); JSONArray chapters = book.optJSONArray("chapters");
                for (int i = 0; chapters != null && i < chapters.length(); i++) {
                    JSONObject chapter = chapters.optJSONObject(i); if (chapter != null) body.append(chapter.optString("title")).append(chapter.optInt("position") < book.optInt("max_position") ? " · 已读到" : " · 尚未读到").append("\n");
                }
                JSONArray sessions = detail.optJSONArray("sessions");
                for (int i = 0; sessions != null && i < sessions.length(); i++) {
                    JSONObject receipt = sessions.optJSONObject(i); if (receipt == null) continue;
                    String status = receipt.optString("status");
                    body.append("\n").append(status.equals("committed") ? "读过的片段" : status.equals("failed") ? "这次未能读到" : "取来的片段 · 尚未确认读过");
                    if (!receipt.isNull("note")) body.append("\n").append(receipt.optString("note"));
                    if (!receipt.isNull("error")) body.append("\n这次读取遇到了一点问题，没有计入阅读进度。");
                }
                runOnUiThread(() -> { if (!destroyed && requestConnection.equals(connectionIdentity())) new AlertDialog.Builder(this).setTitle(book.optString("title")).setMessage(body.toString()).setPositiveButton("关闭", null).show(); });
            } catch (Exception error) { showError(error); }
        });
    }

    private void renderTimeline() {
        JSONObject timeline = dashboard.optJSONObject("timeline");
        content.addView(text("最近的足迹", 19, true), spacing(20));
        if (timeline == null) {
            content.addView(text("这里暂时没有同步到生活时间线。", 15, false), spacing(8));
            return;
        }
        JSONArray entries = lifeEntries();
        if (entries == null || entries.length() == 0) {
            content.addView(text("还没有留下新的经历。", 15, false), spacing(8));
            return;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i); if (entry == null) continue;
            JSONObject experience = entry.optJSONObject("experience");
            JSONObject choice = experience == null ? null : experience.optJSONObject("choice");
            String activity = entry.optString("kind").equals("contact") ? "陪伴" : activityLabel(choice == null ? "" : choice.optString("activity"));
            LinearLayout panel = card();
            panel.addView(text(activity + " · " + sourceLabel(entry.optString("source")), 16, true));
            panel.addView(text(lifeTime(entry.optString("occurred_at")), 12, false), spacing(4));
            String note = entry.optString("activity_note", "").trim();
            if (!note.isEmpty()) panel.addView(text(note, 15, false), spacing(9));
            if (experience != null) {
                JSONObject interest = experience.optJSONObject("interest");
                if (interest != null && !interest.optString("topic").isEmpty()) {
                    panel.addView(text("还在琢磨 · " + interest.optString("topic"), 13, false), spacing(8));
                }
            }
            LinearLayout detail = column(); detail.setVisibility(View.GONE);
            addEpisodeDetails(detail, entry);
            JSONArray related = entry.optJSONArray("related_episodes");
            for (int j = 0; related != null && j < related.length(); j++) {
                JSONObject record = related.optJSONObject(j); if (record == null) continue;
                String extra = record.optString("activity_note", "").trim();
                if (!extra.isEmpty() && !extra.equals(note)) detail.addView(text(extra, 14, false), spacing(9));
                addEpisodeDetails(detail, record);
            }
            if (detail.getChildCount() > 0) {
                Button expand = button("翻开这段经历  ﹀");
                expand.setOnClickListener(v -> {
                    boolean open = detail.getVisibility() != View.VISIBLE;
                    detail.setVisibility(open ? View.VISIBLE : View.GONE);
                    expand.setText(open ? "收起  ⌃" : "翻开这段经历  ﹀");
                });
                panel.addView(expand, spacing(9));
                panel.addView(detail);
            }
            content.addView(panel, spacing(11));
        }
        JSONObject life = dashboard.optJSONObject("life");
        JSONObject cursor = life != null && life.has("next_display_cursor") ? life.optJSONObject("next_display_cursor") : timeline.optJSONObject("next_cursor");
        if (cursor != null) {
            Button more = button("看看更早以前");
            more.setEnabled(!busy);
            more.setOnClickListener(v -> loadOlderTimeline(cursor));
            content.addView(more, spacing(10));
        }
    }

    private void addEpisodeDetails(LinearLayout detail, JSONObject entry) {
        JSONObject experience = entry.optJSONObject("experience");
        if (experience != null && !experience.optString("next_question", "").trim().isEmpty()) {
            detail.addView(text("留下的问题 · " + experience.optString("next_question"), 14, false), spacing(7));
        }
        JSONArray actions = experience == null ? null : experience.optJSONArray("actions");
        if (actions != null) for (int j = 0; j < actions.length(); j++) {
            JSONObject action = actions.optJSONObject(j); if (action == null) continue;
            String result = action.optString("result", "").trim();
            if (!result.isEmpty() && !result.equals(entry.optString("activity_note"))) detail.addView(text(result, 14, false), spacing(8));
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
        busy = true; refresh.setEnabled(false); notice.setText("正在读取更早经历…");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                String path = "/api/palm/life-timeline?limit=20&before_time=" + java.net.URLEncoder.encode(cursor.optString("occurred_at"), "UTF-8") + "&before_ref=" + java.net.URLEncoder.encode(cursor.optString("episode_ref"), "UTF-8");
                JSONObject page = request(path, null);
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
                    busy = false; refresh.setEnabled(true); notice.setText("更早经历已载入"); render(); restorePosition();
                });
            } catch (Exception error) { showError(error); }
        });
    }

    private void addLifeSource(LinearLayout parent, String source) {
        if (!source.startsWith("https://") && !source.startsWith("http://")) return;
        Button link = button("查看实际来源");
        link.setOnClickListener(v -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(source))); } catch (Exception ignored) { notice.setText("没有找到可打开来源的浏览器"); } });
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
    private String outcomeLabel(String value) { switch (value) { case "succeeded": return "操作成功"; case "partial": return "部分成功"; case "failed": return "尝试失败"; case "no_result": return "没有成果"; case "rested": return "休息"; case "silent": return "沉默"; default: return "结果未标注"; } }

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
                    catch (Exception ignored) { notice.setText("没有找到可打开来源的浏览器"); }
                });
                card.addView(link, spacing(8));
            }
            content.addView(card, spacing(12));
        }
        if (!"completed".equals(run.optString("status"))) return;
        LinearLayout panel = card();
        panel.addView(text("给这一天留下评价", 19, true));
        JSONObject draft = drafts.optJSONObject(selected);
        if (draft == null) {
            draft = new JSONObject();
            try { draft.put("rating", run.optInt("user_rating", 0)); draft.put("comment", run.isNull("user_comment") ? "" : run.optString("user_comment")); drafts.put(selected, draft); }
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
        stars.setOnRatingBarChangeListener((bar, rating, fromUser) -> { try { edit.put("rating", (int) rating); } catch (Exception ignored) { } save.setEnabled(!busy && rating >= 1); });
        comment.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int before, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int after) { }
            public void afterTextChanged(Editable value) { try { edit.put("comment", value.toString()); } catch (Exception ignored) { } count.setText(value.length() + " / 500"); }
        });
        save.setOnClickListener(v -> save(run, edit, save, stars, comment)); panel.addView(save, spacing(12));
        content.addView(panel, spacing(12));
    }

    private void save(JSONObject run, JSONObject draft, Button button, RatingBar stars, EditText comment) {
        if (busy) return;
        final JSONObject body = new JSONObject();
        try { body.put("run_id", run.optString("id")); body.put("rating", draft.optInt("rating")); body.put("comment", draft.optString("comment")); }
        catch (Exception ignored) { return; }
        busy = true; refresh.setEnabled(false); button.setEnabled(false); stars.setEnabled(false); comment.setEnabled(false); notice.setText("正在保存评价…");
        final String requestConnection = connectionIdentity();
        network.execute(() -> {
            try {
                JSONObject result = request("/api/palm/feedback", body);
                runOnUiThread(() -> {
                    if (destroyed || !requestConnection.equals(connectionIdentity())) return;
                    try { run.put("user_rating", result.optInt("rating")); run.put("user_comment", result.optString("comment")); run.put("feedback_updated_at", result.optString("updated_at")); } catch (Exception ignored) { }
                    busy = false; refresh.setEnabled(true); button.setEnabled(true); stars.setEnabled(true); comment.setEnabled(true); notice.setText("评价已保存，之后也可以修改");
                });
            } catch (Exception error) { runOnUiThread(() -> { if (!destroyed && requestConnection.equals(connectionIdentity())) { button.setEnabled(true); stars.setEnabled(true); comment.setEnabled(true); } }); showError(error); }
        });
    }

    private JSONObject request(String path, JSONObject body) throws Exception {
        if (review != null) {
            if (body != null) throw new Exception("验收记录仅供翻阅");
            return review.getJSONObject(path.substring("/api/palm/".length()));
        }
        String token = AppPrefs.token(this), server = AppPrefs.server(this), base = pocketOrigin();
        if (token.isEmpty() || server.isEmpty()) throw new Exception("请先在掌心窗的连接设置中保存服务器地址和 Token");
        URL serverUrl = new URL(server);
        if (!"https".equals(serverUrl.getProtocol())) throw new Exception("小口袋需要使用 HTTPS 的掌心窗连接");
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
        if (code.equals("palm_token_required") || code.equals("palm_token_invalid")) return "掌心窗连接验证未通过，请检查连接设置里的 Token";
        if (code.equals("palm_server_mismatch")) return "当前掌心窗服务器与这个小口袋尚未关联";
        if (code.equals("palm_not_configured")) return "这个小口袋还没有开启掌心窗连接";
        if (code.equals("palm_auth_unavailable")) return "掌心窗服务器暂时没有响应，请稍后刷新";
        if (code.equals("revision_conflict")) return "这件心事有了新的变化，刷新后再整理吧";
        if (code.equals("run_not_completed")) return "当天活动完成后才能评价";
        if (code.equals("not_found")) return "没有找到这一天的活动，请刷新后重试";
        return "小口袋暂时无法完成请求，请稍后重试";
    }

    private void showError(Exception error) {
        String message = error.getMessage();
        if (error instanceof java.io.IOException || error instanceof org.json.JSONException) message = "暂时无法连接小口袋，请检查网络后刷新";
        final String visible = message == null ? "加载失败，请稍后刷新" : message;
        runOnUiThread(() -> { if (!destroyed) { busy = false; refresh.setEnabled(true); notice.setText(visible); } });
    }

    private SharedPreferences settings() { return getSharedPreferences("pocket_dashboard", MODE_PRIVATE); }
    private String pocketOrigin() {
        String saved = settings().getString("admin_url", "");
        // The existing personal Palm deployment is already paired with this Pocket Worker.
        // For any other self-hosted Palm server, continue using its explicitly configured Pocket URL.
        if (saved == null || saved.trim().isEmpty()) {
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
            if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null) return "";
            return "https://" + url.getHost() + (url.getPort() > 0 && url.getPort() != 443 ? ":" + url.getPort() : "");
        } catch (Exception ignored) { return ""; }
    }

    private void configure() {
        EditText input = new EditText(this); input.setSingleLine(true); input.setText(settings().getString("admin_url", "").isEmpty() ? pocketOrigin() : settings().getString("admin_url", "")); input.setHint("https://你的小口袋地址");
        LinearLayout wrapper = column(); wrapper.setPadding(dp(20), dp(8), dp(20), dp(8)); wrapper.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("连接小口袋").setMessage("第一次只需填一次小口袋网址。沿用掌心窗已保存的连接，不需要重新登录或输入关联码。").setView(wrapper).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            try { URL url = new URL(value); if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null) throw new Exception(); }
            catch (Exception error) { input.setError("请输入有效的 HTTPS 小口袋地址"); return; }
            settings().edit().putString("admin_url", value).apply(); dialog.dismiss(); selected = ""; dashboard = new JSONObject(); drafts = new JSONObject(); scrollPositions.clear(); content.removeAllViews(); load();
        }));
        dialog.show();
    }

    private String status(JSONObject run) { String value = run.optString("status"); return "completed".equals(value) ? "已收尾" : "running".equals(value) ? "记录未收尾" : "已中止"; }
    private LinearLayout column() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout card() { LinearLayout view = column(); view.setPadding(dp(16), dp(16), dp(16), dp(16)); view.setBackground(theme.card(20, 0.7f)); return view; }
    private TextView text(String value, int size, boolean bold) { TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(bold ? theme.text : theme.subtext); view.setLineSpacing(dp(4), 1f); if (bold) view.setTypeface(Typeface.DEFAULT_BOLD); return view; }
    private Button button(String label) { Button view = new Button(this); view.setText(label); view.setAllCaps(false); view.setTextSize(14); view.setMinHeight(dp(48)); view.setTextColor(theme.text); view.setBackground(theme.chip(false)); return view; }
    private LinearLayout.LayoutParams spacing(int top) { LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(top); return params; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
