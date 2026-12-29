package dev.linjian.peek;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;

// One serial queue per transport. Screen changes replace the pending tick.
final class ScreenPoll extends BroadcastReceiver implements Runnable {
    private final Context context;
    private final Handler handler;
    private final Runnable work;
    private final boolean backup;
    private volatile boolean closed;
    private long offSince = -1;

    ScreenPoll(Context context, Handler handler, Runnable work, boolean backup) {
        this.context = context;
        this.handler = handler;
        this.work = work;
        this.backup = backup;
    }

    void start(long initialDelay) {
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(this, filter);
        handler.postDelayed(this, initialDelay);
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        boolean on = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
        long at = SystemClock.elapsedRealtime();
        handler.post(() -> {
            if (closed) return;
            offSince = on ? -1 : at;
            handler.removeCallbacks(this);
            run();
        });
    }

    @Override public void run() {
        if (closed) return;
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (power != null && !power.isInteractive()) {
            if (offSince < 0) offSince = SystemClock.elapsedRealtime();
        } else offSince = -1;
        work.run();
        long delay = AppPrefs.interval(context);
        if (backup && CompanionService.isRunning()) delay = AppPrefs.ACCESSIBILITY_FALLBACK_INTERVAL_MS;
        if (offSince >= 0) delay = SystemClock.elapsedRealtime() - offSince < 300_000L ? 30_000L : 120_000L;
        if (!closed) handler.postDelayed(this, delay);
    }

    void close() {
        closed = true;
        context.unregisterReceiver(this);
        handler.removeCallbacks(this);
    }
}
