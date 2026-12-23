package io.mirofish.pocket;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import org.json.JSONObject;

/** One user-approved job per process. Never serialize credentials into an Intent. */
public final class SimulationService extends Service {
    private static final long UPDATE_MS = 2000;
    private static final String TIME_LIMIT = "安卓限制这类后台任务每天最多运行 6 小时，时间用完后推演已暂停。"
            + "已完成的步骤都保存了，打开 App 点「继续」即可接着跑。";
    private static volatile Job latest;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long shown;
    private boolean queued;

    private static final class Job {
        JSONObject input;
        String key, title = "";
        final Runner runner = new Runner();
        volatile boolean active = true, cleared;
        // Guarded by the job: no progress update may follow the removal of the notification.
        boolean removed;
        volatile String error = "", code = "";
        volatile int revision;
        private String snapshot = "";
        private int built = -1;

        /** Serialised only when read: a large project is megabytes of text. */
        synchronized String snapshot() {
            if (cleared) return "{}";
            int now = revision;
            if (now == built) return snapshot;
            boolean done = !active;
            runner.lock.lock();
            try {
                JSONObject project = runner.project;
                if (done) snapshot = "{\"done\":true,\"project\":" + project + ",\"error\":" + JSONObject.quote(error)
                        + (code.isEmpty() ? "" : ",\"code\":" + JSONObject.quote(code)) + "}";
                else snapshot = project == null ? "{\"starting\":true}" : "{\"project\":" + project + "}";
            } finally {
                runner.lock.unlock();
            }
            built = now;
            return snapshot;
        }
    }

    static final class Control {
        private final Context context;
        private final Activity activity;
        Control(Context context) {
            this.context = context.getApplicationContext();
            activity = context instanceof Activity ? (Activity) context : null;
        }

        @JavascriptInterface public boolean start(String json, String key) {
            if (!Studio.busy.compareAndSet(false, true)) return false;
            Job job = new Job();
            try {
                job.input = new JSONObject(json);
                String action = job.input.getString("action");
                if (!"create".equals(action) && !"step".equals(action)) throw new IllegalArgumentException();
                job.key = key;
                latest = job;
            } catch (Exception e) {
                Studio.busy.set(false);
                return false;
            }
            try {
                context.startForegroundService(new Intent(context, SimulationService.class));
            } catch (RuntimeException e) {
                // Reported through the snapshot, because a plain false cannot say why.
                end(job, refusal(e));
            }
            return true;
        }

        @JavascriptInterface public String permission() {
            boolean enabled = context.getSystemService(NotificationManager.class).areNotificationsEnabled();
            if (Build.VERSION.SDK_INT < 33) return enabled ? "granted" : "denied";
            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED) return enabled ? "granted" : "denied";
            // Android gives no direct answer to "may I still ask": never asked, or a rationale is due.
            boolean asked = context.getSharedPreferences("notices", MODE_PRIVATE).getBoolean("asked", false);
            return !asked || activity != null
                    && activity.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
                    ? "ask" : "denied";
        }

        @JavascriptInterface public void requestPermission() {
            String state = permission();
            if ("granted".equals(state)) return;
            if (Build.VERSION.SDK_INT >= 33 && "ask".equals(state) && activity != null) {
                context.getSharedPreferences("notices", MODE_PRIVATE).edit().putBoolean("asked", true).apply();
                activity.runOnUiThread(() -> activity.requestPermissions(
                        new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 103));
            } else notifications();
        }

        @JavascriptInterface public void notifications() {
            context.startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @JavascriptInterface public void pause() {
            Job job = latest;
            if (job != null) job.runner.pause = true;
        }

        @JavascriptInterface public void pauseAfterRound(boolean on) {
            Job job = latest;
            if (job != null) job.runner.roundPause = on;
        }

        @JavascriptInterface public String status() {
            Job job = latest;
            return job == null || !job.active ? "{}" : job.runner.status();
        }

        @JavascriptInterface public int revision() {
            Job job = latest;
            return job == null ? -1 : job.revision;
        }

        @JavascriptInterface public String snapshot() {
            Job job = latest;
            return job == null ? "{}" : job.snapshot();
        }

        @JavascriptInterface public void clear() {
            Job job = latest;
            if (job != null && !job.active) job.cleared = true;
        }
    }

    static boolean running() { return latest != null && latest.active; }

    /** The project of the running job, or 0. */
    static long runningId() {
        Job job = latest;
        return job != null && job.active ? job.runner.id : 0;
    }

    static String refusal(RuntimeException e) {
        if (String.valueOf(e.getMessage()).contains("Time limit"))
            return "今天的后台运行时间（6 小时）已经用完。请让 App 停留在屏幕上，再点「继续」。";
        return "系统没有允许启动后台任务。请让 App 停留在屏幕上再点一次「继续」；"
                + "仍然不行的话，到系统设置里把本应用的电池用量改为「不受限制」。";
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        Job job = latest;
        if (job == null || !job.active) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        if ("pause".equals(intent.getAction())) {
            job.runner.pause = true;
            return START_NOT_STICKY;
        }
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(Notices.RUNNING, "本机推演", NotificationManager.IMPORTANCE_LOW));
            startForeground(Notices.PROGRESS_ID, ongoing("点击查看进度，完成当前请求后可暂停"));
            new Thread(() -> runJob(job), "pocket-simulation").start();
        } catch (RuntimeException e) {
            finish(job, refusal(e));
        }
        return START_NOT_STICKY;
    }

    private Notification ongoing(String text) {
        PendingIntent pause = PendingIntent.getService(this, 1,
                new Intent(this, SimulationService.class).setAction("pause"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, Notices.RUNNING)
                .setSmallIcon(R.drawable.fish).setContentTitle("正在运行本机推演").setContentText(text)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(Notices.open(this))
                .addAction(new Notification.Action.Builder(null, "暂停", pause).build()).build();
    }

    /** Callable from any thread; updates are spaced so that the system does not drop them. */
    private void update(Job job) {
        main.post(() -> {
            if (queued) return;
            queued = true;
            main.postDelayed(() -> {
                queued = false;
                shown = SystemClock.uptimeMillis();
                synchronized (job) {
                    if (!job.removed) getSystemService(NotificationManager.class).notify(Notices.PROGRESS_ID,
                            ongoing(job.runner.stage + " · 已请求 " + job.runner.calls() + " 次"));
                }
            }, Math.max(0, shown + UPDATE_MS - SystemClock.uptimeMillis()));
        });
    }

    private void runJob(Job job) {
        Runner runner = job.runner;
        String error = null;
        Notices.Stop reason = Notices.Stop.USER;
        runner.session.onRequest = () -> update(job);
        runner.changed = () -> {
            job.title = runner.project.optString("title", job.title);
            job.revision++;
            update(job);
        };
        try (Studio studio = new Studio(this)) {
            try {
                JSONObject input = job.input;
                job.title = "step".equals(input.optString("action"))
                        ? studio.store.title(input.optLong("id")) : input.optString("title").trim();
                reason = runner.run(studio, input, job.key);
            } catch (Exception e) {
                if (e instanceof Studio.ModelChanged) job.code = "model_changed";
                // A pause that cut a retry wait short is not a failure, once something was saved.
                boolean paused = e instanceof ModelError && ((ModelError) e).kind == ModelError.Kind.CANCELLED
                        && runner.pause && runner.id != 0;
                if (!paused) {
                    error = e instanceof java.io.IOException || e instanceof Store.Newer ? e.getMessage()
                            : e instanceof org.json.JSONException ? "模型返回格式有误，请重试或更换模型。" : "本机推演中断，请检查存储空间。";
                    reason = Notices.Stop.ERROR;
                }
                // A refused command changed nothing, so there is nothing to record.
                if (!(e instanceof Studio.ModelChanged)) runner.stopped(studio, runner.timedOut && error != null ? TIME_LIMIT : error);
            }
        } finally {
            if (runner.timedOut) {
                if (reason != Notices.Stop.DONE) reason = Notices.Stop.SYSTEM;
                error = reason == Notices.Stop.DONE ? null : TIME_LIMIT;
            }
            // The time limit posts its own notice at once, without waiting for this thread.
            if (!runner.timedOut) Notices.post(this, reason, job.title, error);
            finish(job, error);
        }
    }

    private void remove(Job job) {
        synchronized (job) {
            job.removed = true;
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        stopSelf();
    }

    private void finish(Job job, String error) {
        remove(job);
        end(job, error);
    }

    private static void end(Job job, String error) {
        job.key = null;
        job.input = null;
        job.error = error == null ? "" : error;
        job.active = false;
        Studio.busy.set(false);
        job.revision++;
    }

    @Override public void onTimeout(int startId, int type) {
        Job job = latest;
        if (job != null && job.active) {
            job.runner.timedOut = true;
            job.runner.pause = true;
            job.runner.session.abort();
            Notices.post(this, Notices.Stop.SYSTEM, job.title, null);
            // The system allows only seconds; the worker records the result when its request ends.
            remove(job);
        } else stopSelf();
    }
}
