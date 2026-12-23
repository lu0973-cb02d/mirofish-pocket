package io.mirofish.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import org.json.JSONArray;
import org.json.JSONObject;

/** Wording and delivery of notifications. */
final class Notices {
    static final String RUNNING = "simulation", RESULTS = "results";
    static final int PROGRESS_ID = 1, RESULT_ID = 2;

    /** Why a job stopped. */
    enum Stop { DONE, ERROR, REVIEW, ROUND, SYSTEM, KILLED, UNSAVED, USER }

    /** Null means that nothing should be posted. */
    static String result(Stop reason, String title, String error) {
        String name = "《" + (title == null || title.isEmpty() ? "未命名项目" : title) + "》";
        switch (reason) {
            case DONE: return name + "推演完成";
            case ERROR:
                String text = error == null ? "" : error;
                int end = Math.min(80, text.length());
                if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
                return name + "已停下：" + text.substring(0, end);
            case REVIEW: return name + "的角色和日程已生成，等你确认";
            case SYSTEM: return "系统时限到了，推演已暂停。打开 App 点「继续」即可接着跑";
            case KILLED: return name + "被系统中断了，已完成的部分都保存了。" + error;
            case UNSAVED: return name + "还没建好就被系统中断了。" + error;
            default: return null;
        }
    }

    /** Which part of the work the ongoing notification should name. */
    static String stage(JSONObject project) {
        JSONArray events = project.optJSONArray("events");
        int size = project.optInt("size"), rounds = project.optInt("rounds"), done = events == null ? 0 : events.length();
        if (size > 0 && done >= size * rounds) return "正在撰写报告";
        if (size > 0 && done > 0) return "第 " + (done / size + 1) + "/" + rounds + " 轮";
        return "正在准备角色和资料";
    }

    static PendingIntent open(Context context) {
        return PendingIntent.getActivity(context, 0,
                new Intent(context, Pocket.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
    }

    /** With "again", the notice gets a button that goes on without opening the app. */
    static void post(Context context, Stop reason, String title, String error, PendingIntent again) {
        String text = result(reason, title, error);
        if (text == null || Pocket.foreground) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(RESULTS, "推演结果", NotificationManager.IMPORTANCE_DEFAULT));
        Notification.Builder notice = new Notification.Builder(context, RESULTS).setSmallIcon(R.drawable.fish)
                .setContentTitle("MiroFish Pocket").setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open(context)).setAutoCancel(true);
        if (again != null) notice.addAction(new Notification.Action.Builder(null, "接着跑", again).build());
        manager.notify(RESULT_ID, notice.build());
    }
}
