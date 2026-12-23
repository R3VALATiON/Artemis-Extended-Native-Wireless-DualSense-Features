package com.limelight.dualsense;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records operations that deliberately failed closed (for example a microphone
 * route that could not be verified). A retry action is only callable while the
 * owning component is alive; otherwise the menu explains that no retry is
 * currently available.
 */
public final class FailClosedCenter {
    public static final int REPEATED_FAILURE_THRESHOLD = 3;
    public static final int MAX_DUMP_BYTES = 128 * 1024;
    private static final String PREFS = "dualsense_fail_closed_diagnostics";
    private static final String IDS = "ids";
    private static final Object LOCK = new Object();
    private static final ConcurrentHashMap<String, RetryAction> RETRY_ACTIONS = new ConcurrentHashMap<>();

    public interface RetryAction {
        boolean retry(Context context);
    }

    public static final class Failure {
        public final String id;
        public final String title;
        public final String detail;
        public final int count;
        public final long lastFailureAtMs;

        Failure(String id, String title, String detail, int count, long lastFailureAtMs) {
            this.id = id;
            this.title = title;
            this.detail = detail;
            this.count = count;
            this.lastFailureAtMs = lastFailureAtMs;
        }
    }

    private FailClosedCenter() {}

    public static void registerRetry(String id, RetryAction action) {
        if (id == null || action == null) return;
        RETRY_ACTIONS.put(id, action);
    }

    public static void unregisterRetry(String id, RetryAction action) {
        if (id == null || action == null) return;
        RETRY_ACTIONS.remove(id, action);
    }

    public static boolean canRetry(String id) {
        return RETRY_ACTIONS.containsKey(id);
    }

    public static boolean retry(Context context, String id) {
        RetryAction action = RETRY_ACTIONS.get(id);
        if (action == null) return false;
        try {
            return action.retry(context);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void recordFailure(Context context, String id, String title, String detail) {
        if (context == null || id == null) return;
        synchronized (LOCK) {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            Set<String> ids = new HashSet<>(prefs.getStringSet(IDS, Collections.emptySet()));
            int count = prefs.getInt(key(id, "count"), 0) + 1;
            ids.add(id);
            prefs.edit()
                    .putStringSet(IDS, ids)
                    .putString(key(id, "title"), safe(title, id))
                    .putString(key(id, "detail"), safe(detail, "Operation failed closed"))
                    .putInt(key(id, "count"), count)
                    .putLong(key(id, "lastAt"), System.currentTimeMillis())
                    .commit();
        }
    }

    public static void recordSuccess(Context context, String id) {
        if (context == null || id == null) return;
        synchronized (LOCK) {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            Set<String> ids = new HashSet<>(prefs.getStringSet(IDS, Collections.emptySet()));
            ids.remove(id);
            SharedPreferences.Editor editor = prefs.edit().putStringSet(IDS, ids)
                    .remove(key(id, "title")).remove(key(id, "detail"))
                    .remove(key(id, "count")).remove(key(id, "lastAt"));
            editor.commit();
        }
    }

    public static List<Failure> failures(Context context) {
        if (context == null) return Collections.emptyList();
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<Failure> result = new ArrayList<>();
        for (String id : prefs.getStringSet(IDS, Collections.emptySet())) {
            int count = prefs.getInt(key(id, "count"), 0);
            if (count <= 0) continue;
            result.add(new Failure(id, prefs.getString(key(id, "title"), id),
                    prefs.getString(key(id, "detail"), "Operation failed closed"), count,
                    prefs.getLong(key(id, "lastAt"), 0L)));
        }
        result.sort((a, b) -> Long.compare(b.lastFailureAtMs, a.lastFailureAtMs));
        return result;
    }

    public static boolean hasRepeatedFailures(Context context) {
        for (Failure f : failures(context)) {
            if (f.count >= REPEATED_FAILURE_THRESHOLD) return true;
        }
        return false;
    }

    private static String key(String id, String field) { return id + "." + field; }
    private static String safe(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    public static String buildDiagnosticDump(Context context) {
        StringBuilder out = new StringBuilder();
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US);
        out.append("Artemis DualSense diagnostics\n");
        out.append("Generated: ").append(format.format(new Date())).append('\n');
        out.append("App: ").append(com.limelight.BuildConfig.VERSION_NAME)
                .append(" (").append(com.limelight.BuildConfig.VERSION_CODE).append(")\n");
        out.append("Android: ").append(Build.VERSION.RELEASE).append(" / SDK ")
                .append(Build.VERSION.SDK_INT).append('\n');
        out.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        out.append("Dump limit: ").append(MAX_DUMP_BYTES).append(" bytes; plain UTF-8 text\n\n");
        out.append("== Fail-closed operations ==\n");
        List<Failure> failures = failures(context);
        if (failures.isEmpty()) out.append("No recorded fail-closed operations.\n");
        for (Failure f : failures) {
            out.append('[').append(f.id).append("] ").append(f.title).append('\n');
            out.append("  failures: ").append(f.count).append("  last: ")
                    .append(format.format(new Date(f.lastFailureAtMs))).append('\n');
            out.append("  reason: ").append(f.detail).append('\n');
            out.append("  retry action available: ").append(canRetry(f.id)).append('\n');
        }
        out.append("\n== Microphone status ==\n");
        try {
            out.append(DualSenseMicrophoneBridge.diagnostics()).append('\n');
        } catch (Throwable t) {
            out.append("unavailable: ").append(t.getClass().getSimpleName()).append('\n');
        }
        out.append("\n== DualSense bridge log (redacted, tail) ==\n");
        String log = "";
        try {
            log = DualSenseBridge.getLog();
            log = log.replaceAll("(?i)([0-9a-f]{2}[:-]){5}[0-9a-f]{2}", "[redacted-address]");
        } catch (Throwable t) {
            log = "Bridge log unavailable: " + t.getClass().getSimpleName();
        }
        appendTailWithinLimit(out, log, MAX_DUMP_BYTES);
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_DUMP_BYTES) return out.toString();
        int maxChars = MAX_DUMP_BYTES - 160;
        String text = out.substring(0, Math.min(out.length(), maxChars));
        return text + "\n[diagnostic dump truncated to stay within the e-mail-friendly limit]\n";
    }

    private static void appendTailWithinLimit(StringBuilder out, String log, int limit) {
        int budget = Math.max(0, limit - out.length() - 128);
        if (log.length() <= budget) {
            out.append(log);
        } else {
            out.append("[log truncated; showing newest ").append(budget).append(" characters]\n");
            out.append(log.substring(Math.max(0, log.length() - budget)));
        }
    }
}
