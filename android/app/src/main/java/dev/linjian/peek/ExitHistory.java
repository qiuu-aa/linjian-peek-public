package dev.linjian.peek;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.ApplicationExitInfo;
import android.os.Build;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Read only this app's system history on demand. Never collect traces or screen content. */
final class ExitHistory {
    static void show(Activity activity) {
        new Thread(() -> {
            String result;
            try {
                result = Build.VERSION.SDK_INT >= 30 ? read(activity) : "Android 11 及以上版本支持查看退出记录。";
            } catch (RuntimeException unavailable) {
                result = "暂时无法读取系统退出记录。";
            }
            final String message = result;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity).setTitle("最近退出记录")
                    .setMessage(message).setPositiveButton("知道了", null).show();
            });
        }, "pocket-exit-history").start();
    }

    @android.annotation.TargetApi(30)
    private static String read(Activity activity) {
        ActivityManager manager = activity.getSystemService(ActivityManager.class);
        String name = activity.getPackageName();
        SimpleDateFormat time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        StringBuilder rows = new StringBuilder();
        int count = 0;
        for (ApplicationExitInfo info : manager.getHistoricalProcessExitReasons(name, 0, 12)) {
            if (!name.equals(info.getProcessName())) continue;
            rows.append(time.format(new Date(info.getTimestamp()))).append("  ")
                .append(reason(info.getReason())).append("\n");
            if (++count == 5) break;
        }
        if (rows.length() == 0) return "系统暂无小口袋的进程退出记录。";
        return rows + "\n仅显示本机系统记录的进程退出。单独的无障碍断连可能没有记录。";
    }

    @android.annotation.TargetApi(30)
    private static String reason(int code) {
        switch (code) {
            case ApplicationExitInfo.REASON_CRASH: return "应用崩溃";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "原生代码崩溃";
            case ApplicationExitInfo.REASON_ANR: return "应用无响应";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "系统内存不足";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "资源占用过高";
            case ApplicationExitInfo.REASON_SIGNALED: return "收到终止信号";
            case ApplicationExitInfo.REASON_EXIT_SELF: return "应用自行退出";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "用户请求或系统管理操作";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "系统用户已停止";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "权限变更";
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED: return "应用更新";
            case ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE: return "应用状态变更";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "初始化失败";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "依赖进程退出";
            default: return "其他或未知原因（" + code + "）";
        }
    }
}
