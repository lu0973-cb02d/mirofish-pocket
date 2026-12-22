package io.mirofish.pocket;

import android.app.*;
import android.content.*;
import android.os.IBinder;
import android.webkit.JavascriptInterface;
import org.json.JSONObject;

/** One user-approved job per process. Never serialize credentials into an Intent. */
public final class SimulationService extends Service {
    private static final String CHANNEL = "simulation";
    private static volatile Job latest;
    private Thread worker;

    private static final class Job {
        JSONObject input;
        String key;
        volatile boolean pause;
        volatile boolean active = true;
        volatile String snapshot = "{\"starting\":true}";
        volatile int revision;
    }

    static final class Control {
        private final Context context;
        Control(Context context) { this.context = context.getApplicationContext(); }

        @JavascriptInterface public boolean start(String json, String key) {
            if (!Studio.busy.compareAndSet(false, true)) return false;
            Job job = new Job();
            try {
                job.input = new JSONObject(json);
                String action = job.input.getString("action");
                if (!"create".equals(action) && !"step".equals(action)) throw new IllegalArgumentException();
                job.key = key;
                latest = job;
                context.startForegroundService(new Intent(context, SimulationService.class));
                return true;
            } catch (Exception e) {
                latest = null;
                Studio.busy.set(false);
                return false;
            }
        }

        @JavascriptInterface public void notifications() {
            context.startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @JavascriptInterface public void pause() {
            Job job = latest;
            if (job != null) job.pause = true;
        }

        @JavascriptInterface public int revision() {
            Job job = latest;
            return job == null ? -1 : job.revision;
        }

        @JavascriptInterface public String snapshot() {
            Job job = latest;
            return job == null ? "{}" : job.snapshot;
        }

        @JavascriptInterface public void clear() {
            Job job = latest;
            if (job != null && !job.active) job.snapshot = "{}";
        }
    }

    static boolean running() { return latest != null && latest.active; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        Job job = latest;
        if (job == null || !job.active) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        if ("pause".equals(intent.getAction())) {
            job.pause = true;
            return START_NOT_STICKY;
        }
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "本机推演", NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(this, 0,
                    new Intent(this, Pocket.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
            PendingIntent pause = PendingIntent.getService(this, 1,
                    new Intent(this, SimulationService.class).setAction("pause"), PendingIntent.FLAG_IMMUTABLE);
            startForeground(1, new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.fish).setContentTitle("正在运行本机推演")
                    .setContentText("点击查看进度，完成当前请求后可暂停").setOngoing(true)
                    .setContentIntent(open).addAction(new Notification.Action.Builder(null, "暂停", pause).build()).build());
            worker = new Thread(() -> runJob(job), "pocket-simulation");
            worker.start();
        } catch (RuntimeException e) {
            finish(job, null, "无法启动前台服务，请回到应用重试。");
        }
        return START_NOT_STICKY;
    }

    private void runJob(Job job) {
        JSONObject project = null;
        String error = null;
        try (Studio studio = new Studio(this)) {
            JSONObject input = job.input;
            do {
                project = studio.execute(input, job.key);
                if (project.optBoolean("review")
                        && project.getJSONArray("events").length() == 0 && !project.has("draft")
                        && (!project.optBoolean("advanced") || project.optInt("indexed") == Schema.windows(project))
                        && (!project.optBoolean("scheduledMode") || project.optInt("configured") == project.getInt("size"))) {
                    job.pause = true;
                }
                input = new JSONObject().put("id", project.getLong("id")).put("action", "step")
                        .put("url", project.getString("url")).put("model", project.getString("model"));
                job.snapshot = "{\"project\":" + project + "}";
                job.revision++;
            } while (!job.pause && !project.has("report"));
        } catch (Exception e) {
            error = e instanceof java.io.IOException ? e.getMessage() :
                    e instanceof org.json.JSONException ? "模型返回格式有误，请重试或更换模型。" : "本机推演中断，请检查存储空间。";
        } finally {
            finish(job, project, error);
        }
    }

    private void finish(Job job, JSONObject project, String error) {
        job.key = null;
        job.input = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        job.snapshot = "{\"done\":true,\"project\":" + project + ",\"error\":" + JSONObject.quote(error == null ? "" : error) + "}";
        job.active = false;
        Studio.busy.set(false);
        job.revision++;
    }

    @Override public void onTimeout(int startId, int type) {
        if (latest != null) latest.pause = true;
        if (worker != null) worker.interrupt();
        stopSelf();
    }
}
