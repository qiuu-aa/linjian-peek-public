package dev.linjian.peek;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/** Unified, bounded activity event store. Local writes never depend on network availability. */
public final class ActivityEventStore {
    private static final String KEY_EVENTS = "activity_events_v1";
    private static final String KEY_LAST_OBSERVED_PACKAGE = "activity_last_observed_package_v2";
    private static final String KEY_LAST_GLOBAL_EMIT = "event_last_global_emit_at_v2";
    private static final String KEY_LAST_TYPE_PREFIX = "event_last_type_emit_at_v2_";
    private static final String KEY_LAST_CORRELATION_PREFIX = "event_last_correlation_at_v2_";
    private static final int MAX_EVENTS = 500;

    private ActivityEventStore() { }

    public static synchronized JSONObject add(Context ctx, JSONObject input, boolean upload) {
        JSONObject event = normalize(ctx, input);
        try {
            SharedPreferences p = AppPrefs.get(ctx);
            JSONArray old = new JSONArray(p.getString(KEY_EVENTS, "[]"));
            JSONArray kept = new JSONArray();
            kept.put(event);
            for (int i = 0; i < old.length() && kept.length() < MAX_EVENTS; i++) {
                JSONObject item = old.optJSONObject(i);
                if (item != null && !event.optString("id").equals(item.optString("id"))) kept.put(item);
            }
            p.edit().putString(KEY_EVENTS, kept.toString()).apply();
        } catch (Exception ignored) { }
        if (upload) uploadAsync(ctx.getApplicationContext(), event);
        return event;
    }

    public static void recordForegroundChange(Context ctx, String packageName) {
        ForegroundEventCoordinator.onForegroundPackage(ctx, packageName);
    }

    /** Raw package trajectory is local-only, including system/helper surfaces. */
    public static void recordForegroundTrace(Context ctx, String packageName, PackageClassifier.Category category) {
        if (!AppPrefs.get(ctx).getBoolean(AppPrefs.KEY_JOURNEY_ENABLED, true)) return;
        String pkg = packageName == null ? "" : packageName.trim();
        if (pkg.isEmpty()) return;
        SharedPreferences p = AppPrefs.get(ctx);
        String previous = p.getString(KEY_LAST_OBSERVED_PACKAGE, "");
        if (pkg.equals(previous)) return;
        p.edit().putString(KEY_LAST_OBSERVED_PACKAGE, pkg).apply();
        String app = appLabel(ctx, pkg);
        String previousLabel = previous.isEmpty() ? "" : appLabel(ctx, previous);
        String subtitle = previousLabel.isEmpty() ? "" : "离开 " + previousLabel;
        try {
            add(ctx, new JSONObject().put("source", "phone").put("type", "app_open")
                    .put("title", titleForPackage(ctx, pkg, app)).put("subtitle", subtitle)
                    .put("app_name", app).put("package_name", pkg).put("action", "foreground_observed_local")
                    .put("status", "completed").put("metadata_json", new JSONObject()
                            .put("previous_package", previous).put("package_category", category.name().toLowerCase(Locale.US))
                            .put("local_only", true)), false);
        } catch (Exception ignored) { }
    }

    public static void recordPhone(Context ctx, String type, String title, String subtitle) {
        String value = type == null ? "" : type.trim();
        String action = "phone_activity".equals(value) ? "" : value;
        recordPhoneAction(ctx, value, title, subtitle, action, action, "", isHighPriorityType(value));
    }

    public static void recordPhoneAction(Context ctx, String type, String title, String subtitle,
                                         String subtype, String action, String correlationId, boolean bypassCooldown) {
        if (!AppPrefs.get(ctx).getBoolean(AppPrefs.KEY_JOURNEY_ENABLED, true)) return;
        try {
            if (correlationId != null && !correlationId.trim().isEmpty()
                    && wasCorrelationEmitted(ctx, type, correlationId, System.currentTimeMillis())) {
                logRule(ctx, "merged_repeat_switches", type, "correlation=" + clean(correlationId, 100));
                return;
            }
            JSONObject metadata = new JSONObject();
            if (subtype != null && !subtype.trim().isEmpty()) metadata.put("subtype", clean(subtype, 80));
            if (correlationId != null && !correlationId.trim().isEmpty()) metadata.put("correlation_id", clean(correlationId, 100));
            JSONObject event = new JSONObject().put("source", "phone").put("type", type)
                    .put("title", title).put("subtitle", subtitle).put("action", action)
                    .put("status", "completed").put("metadata_json", metadata);
            if ("phone_activity".equals(type) && (subtype == null || subtype.trim().isEmpty())
                    && (action == null || action.trim().isEmpty())) {
                add(ctx, event, false);
                logRule(ctx, "suppressed_unknown_phone_activity", type, "");
                return;
            }
            if (!emitCandidate(ctx, event, bypassCooldown)) add(ctx, event, false);
        } catch (Exception ignored) { }
    }

    /** Upload boundary: only candidate events reach /api/activity/events. */
    public static synchronized boolean emitCandidate(Context ctx, JSONObject input, boolean bypassCooldown) {
        long now = System.currentTimeMillis();
        String type = clean(input.optString("type", "activity"), 40);
        JSONObject metadata = input.optJSONObject("metadata_json");
        if (metadata == null) metadata = new JSONObject();
        String correlation = clean(metadata.optString("correlation_id", ""), 100);
        SharedPreferences p = AppPrefs.get(ctx);
        if (!correlation.isEmpty()) {
            String key = KEY_LAST_CORRELATION_PREFIX + safeKey(correlation);
            long last = p.getLong(key, 0);
            long dedupeMs = type.startsWith("guidian_") ? EventPolicyConfig.GUIDIAN_DEDUPE_MS : EventPolicyConfig.EDIT_DEDUPE_MS;
            if (now - last < dedupeMs) {
                logRule(ctx, "merged_repeat_switches", type, "correlation=" + correlation);
                return false;
            }
        }
        long typeCooldown = typeCooldownMs(type);
        boolean longSession = "long_app_session_candidate".equals(type);
        String typeKey = KEY_LAST_TYPE_PREFIX + safeKey(type);
        if (longSession) typeKey += ":" + safeKey(input.optString("package_name", ""));
        long lastType = p.getLong(typeKey, 0);
        if (!bypassCooldown && now - lastType < typeCooldown) {
            logRule(ctx, "suppressed_cooldown", type, "type");
            return false;
        }
        boolean sharedCooldown = !bypassCooldown && !longSession && !"app_open".equals(type)
                && !"morning_return_candidate".equals(type);
        long lastGlobal = p.getLong(KEY_LAST_GLOBAL_EMIT, 0);
        if (sharedCooldown && now - lastGlobal < AppPrefs.globalCandidateCooldownMs(ctx)) {
            logRule(ctx, "suppressed_cooldown", type, "global");
            return false;
        }
        try {
            metadata.put("candidate", true).put("timezone", EventPolicyConfig.TIME_ZONE);
            input.put("metadata_json", metadata);
        } catch (Exception ignored) { }
        add(ctx, input, true);
        SharedPreferences.Editor edit = p.edit().putLong(typeKey, now);
        if (sharedCooldown) edit.putLong(KEY_LAST_GLOBAL_EMIT, now);
        if (!correlation.isEmpty()) edit.putLong(KEY_LAST_CORRELATION_PREFIX + safeKey(correlation), now);
        edit.apply();
        logRule(ctx, "emitted_candidate", type, input.optString("package_name", ""));
        return true;
    }

    public static void recordThresholdMetric(Context ctx, String metric, double previous, double current, double[] thresholds) {
        if (thresholds == null) return;
        for (double threshold : thresholds) {
            if ((previous < threshold && current >= threshold) || (previous > threshold && current <= threshold)) {
                try {
                    emitCandidate(ctx, new JSONObject().put("source", "phone").put("type", "metric_threshold_candidate")
                            .put("title", "数值跨越阈值").put("action", clean(metric, 80))
                            .put("status", "completed").put("metadata_json", new JSONObject()
                                    .put("metric", clean(metric, 80)).put("threshold", threshold)
                                    .put("direction", current >= threshold ? "up" : "down")), false);
                } catch (Exception ignored) { }
                return;
            }
        }
    }

    public static JSONArray list(Context ctx, String source, int limit, boolean todayOnly) {
        JSONArray out = new JSONArray();
        String today = formatShanghai("yyyy-MM-dd", new Date());
        try {
            JSONArray all = new JSONArray(AppPrefs.get(ctx).getString(KEY_EVENTS, "[]"));
            for (int i = 0; i < all.length() && out.length() < Math.max(1, limit); i++) {
                JSONObject e = all.optJSONObject(i);
                if (e == null) continue;
                if (source != null && !source.isEmpty() && !source.equals(e.optString("source"))) continue;
                if (todayOnly && !e.optString("local_date", "").equals(today)) continue;
                out.put(e);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static JSONArray todayJourney(Context ctx, int limit) {
        return listCategory(ctx, Math.max(1, limit), true, true);
    }

    public static JSONArray companionActions(Context ctx, int limit) {
        return listCategory(ctx, Math.max(1, limit), false, false);
    }

    private static JSONArray listCategory(Context ctx, int limit, boolean todayOnly, boolean phoneCategory) {
        JSONArray out = new JSONArray();
        String today = formatShanghai("yyyy-MM-dd", new Date());
        try {
            JSONArray all = new JSONArray(AppPrefs.get(ctx).getString(KEY_EVENTS, "[]"));
            for (int i = 0; i < all.length() && out.length() < limit; i++) {
                JSONObject e = all.optJSONObject(i); if (e == null) continue;
                if (todayOnly && !today.equals(e.optString("local_date", ""))) continue;
                String source = e.optString("source", ""), type = e.optString("type", "");
                boolean matches = phoneCategory
                        ? ("phone".equals(source) || "app_open".equals(type) || "guidian_return".equals(type) || "screen_break_trigger".equals(type))
                        : ("companion".equals(source) || "assistant".equals(source) || "command".equals(type) || "notification".equals(type) || "weather".equals(type) || "calendar".equals(type) || "status_check".equals(type));
                if (matches) out.put(e);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static synchronized void mergeRemote(Context ctx, JSONArray remote) {
        if (remote == null) return;
        try {
            JSONArray local = new JSONArray(AppPrefs.get(ctx).getString(KEY_EVENTS, "[]"));
            java.util.ArrayList<JSONObject> items = new java.util.ArrayList<>();
            java.util.HashSet<String> ids = new java.util.HashSet<>();
            for (int source = 0; source < 2; source++) {
                // Server copies are authoritative for command status updates; unsynced local phone events are appended afterwards.
                JSONArray arr = source == 0 ? remote : local;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i); if (e == null) continue;
                    hydrateLocalTime(e);
                    String id = e.optString("id", ""); if (id.isEmpty() || ids.add(id)) items.add(e);
                }
            }
            java.util.Collections.sort(items, (a, b) -> Long.compare(timeOf(b), timeOf(a)));
            JSONArray kept = new JSONArray();
            for (int i = 0; i < items.size() && i < MAX_EVENTS; i++) kept.put(items.get(i));
            AppPrefs.get(ctx).edit().putString(KEY_EVENTS, kept.toString()).apply();
        } catch (Exception ignored) { }
    }

    private static JSONObject normalize(Context ctx, JSONObject input) {
        JSONObject e = new JSONObject();
        long now = System.currentTimeMillis();
        try {
            e.put("id", clean(input.optString("id", ""), 100).isEmpty() ? UUID.randomUUID().toString() : clean(input.optString("id"), 100));
            e.put("device_id", clean(input.optString("device_id", AppPrefs.device(ctx)), 80));
            e.put("created_at", clean(input.optString("created_at", isoNow()), 40));
            e.put("created_at_ms", input.optLong("created_at_ms", now));
            e.put("local_date", formatShanghai("yyyy-MM-dd", new Date(now)));
            e.put("local_time", formatShanghai("HH:mm", new Date(now)));
            for (String key : new String[]{"source", "type", "title", "subtitle", "app_name", "package_name", "action", "status"})
                e.put(key, clean(input.optString(key, key.equals("source") ? "phone" : (key.equals("status") ? "completed" : "")), key.equals("subtitle") ? 220 : 120));
            Object metadata = input.opt("metadata_json");
            e.put("metadata_json", metadata == null ? new JSONObject() : metadata);
        } catch (Exception ignored) { }
        return e;
    }

    private static void uploadAsync(Context ctx, JSONObject event) {
        final String base = AppPrefs.server(ctx), token = AppPrefs.token(ctx);
        final String type = event.optString("type");
        if (base == null || base.trim().isEmpty() || token == null || token.trim().isEmpty()) {
            logRule(ctx, "upload_not_configured", type, "");
            return;
        }
        final byte[] payload = event.toString().getBytes(StandardCharsets.UTF_8);
        final long started = android.os.SystemClock.elapsedRealtime();
        final JSONObject meta = event.optJSONObject("metadata_json");
        final long expires = meta == null ? 0 : meta.optLong("expires_at_ms", 0);
        new Thread(() -> {
            final boolean retryable = CandidateUploadPolicy.isRetryableType(type)
                    && (meta == null || meta.optString("correlation_id").isEmpty());
            int response = 0;
            for (int attempt = 0; attempt < (retryable ? 2 : 1); attempt++) {
                if (!base.equals(AppPrefs.server(ctx)) || !token.equals(AppPrefs.token(ctx))) {
                    logRule(ctx, "upload_connection_changed", type, "");
                    return;
                }
                if (expires > 0 && System.currentTimeMillis() >= expires) {
                    logRule(ctx, "upload_expired", type, "");
                    return;
                }
                HttpURLConnection c = null;
                response = 0;
                try {
                    c = (HttpURLConnection) new URL(base.replaceAll("/+$", "") + "/api/activity/events").openConnection();
                    c.setInstanceFollowRedirects(false);
                    c.setRequestMethod("POST"); c.setConnectTimeout(7000); c.setReadTimeout(7000); c.setDoOutput(true);
                    c.setRequestProperty("X-Auth-Token", token); c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    try (OutputStream out = c.getOutputStream()) { out.write(payload); }
                    response = c.getResponseCode();
                    if (response >= 200 && response < 300) {
                        logRule(ctx, response == 202 ? "upload_filtered" : "upload_received", type, "");
                        return;
                    }
                } catch (javax.net.ssl.SSLException | java.net.ProtocolException invalidConnection) {
                    logRule(ctx, "upload_configuration_failed", type, "");
                    return;
                } catch (java.io.IOException transientFailure) {
                    // Same serialized event and ID on retry; no new candidate or notification.
                } catch (RuntimeException failure) {
                    logRule(ctx, "upload_configuration_failed", type, "");
                    return;
                } finally {
                    if (c != null) c.disconnect();
                }
                if (!CandidateUploadPolicy.mayRetry(retryable, attempt, response,
                        android.os.SystemClock.elapsedRealtime() - started, System.currentTimeMillis(), expires)) break;
                logRule(ctx, "upload_retry", type, "");
                try { Thread.sleep(1250); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
            }
            logRule(ctx, "upload_failed", type, response == 0 ? "network" : Integer.toString(response));
        }, "activity-event-upload").start();
    }

    private static String appLabel(Context ctx, String pkg) {
        try { ApplicationInfo info = ctx.getPackageManager().getApplicationInfo(pkg, 0); return String.valueOf(ctx.getPackageManager().getApplicationLabel(info)); }
        catch (Exception ignored) { return pkg; }
    }
    private static String titleForPackage(Context ctx, String pkg, String app) {
        if (pkg.equals(ctx.getPackageName())) return "打开先生的小口袋";
        return "打开" + (app == null || app.isEmpty() ? "应用" : app);
    }
    private static void hydrateLocalTime(JSONObject e) {
        if (e == null || e.has("local_date")) return;
        long ms = timeOf(e); if (ms <= 0) return;
        try { e.put("created_at_ms", ms); e.put("local_date", formatShanghai("yyyy-MM-dd", new Date(ms))); e.put("local_time", formatShanghai("HH:mm", new Date(ms))); }
        catch (Exception ignored) { }
    }
    private static long timeOf(JSONObject event) {
        long ms = event.optLong("created_at_ms", 0);
        if (ms > 0) return ms;
        String stamp = event.optString("created_at", "").replaceFirst("Z$", "+0000")
                .replaceFirst("([+-][0-9]{2}):([0-9]{2})$", "$1$2")
                .replaceFirst("[.][0-9]+(?=[+-])", "");
        try {
            SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
            parser.setLenient(false);
            Date parsed = parser.parse(stamp);
            return parsed == null ? 0 : parsed.getTime();
        } catch (java.text.ParseException invalid) {
            return 0;
        }
    }
    private static String isoNow() { SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US); f.setTimeZone(java.util.TimeZone.getTimeZone("UTC")); return f.format(new Date()); }
    private static String clean(String s, int max) { String v = s == null ? "" : s.trim(); return v.length() <= max ? v : v.substring(0, max); }
    private static String formatShanghai(String pattern, Date date) { SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.CHINA); f.setTimeZone(TimeZone.getTimeZone(EventPolicyConfig.TIME_ZONE)); return f.format(date); }
    private static String safeKey(String value) { return value == null ? "" : value.replaceAll("[^A-Za-z0-9_.-]", "_"); }
    private static boolean isHighPriorityType(String type) { return "guidian_reject".equals(type) || "screen_break_trigger".equals(type) || "user_request".equals(type) || "user_message".equals(type) || "action_error".equals(type); }
    private static boolean wasCorrelationEmitted(Context ctx, String type, String correlation, long now) {
        long last = AppPrefs.get(ctx).getLong(KEY_LAST_CORRELATION_PREFIX + safeKey(clean(correlation, 100)), 0);
        long dedupeMs = type != null && type.startsWith("guidian_") ? EventPolicyConfig.GUIDIAN_DEDUPE_MS : EventPolicyConfig.EDIT_DEDUPE_MS;
        return last > 0 && now - last < dedupeMs;
    }
    private static long typeCooldownMs(String type) {
        if ("late_night_active_candidate".equals(type)) return EventPolicyConfig.LATE_NIGHT_TYPE_COOLDOWN_MS;
        if ("long_app_session_candidate".equals(type)) return EventPolicyConfig.LONG_SESSION_TYPE_COOLDOWN_MS;
        if ("shopping_or_takeout_candidate".equals(type)) return EventPolicyConfig.SHOPPING_TYPE_COOLDOWN_MS;
        if ("morning_return_candidate".equals(type) || "afternoon_return_candidate".equals(type)) return EventPolicyConfig.RETURN_TYPE_COOLDOWN_MS;
        if ("meal_window_candidate".equals(type)) return EventPolicyConfig.MEAL_TYPE_COOLDOWN_MS;
        if ("app_open".equals(type)) return EventPolicyConfig.FOREGROUND_TYPE_COOLDOWN_MS;
        if ("whisper_update".equals(type) || "calendar_edit".equals(type)) return EventPolicyConfig.EDIT_DEDUPE_MS;
        return EventPolicyConfig.FOREGROUND_TYPE_COOLDOWN_MS;
    }
    static void logRule(Context ctx, String rule, String type, String detail) {
        String safeDetail = clean(detail, 100);
        DebugState.append(ctx, "event_policy rule=" + rule + " type=" + clean(type, 60) + (safeDetail.isEmpty() ? "" : " detail=" + safeDetail));
    }
}
