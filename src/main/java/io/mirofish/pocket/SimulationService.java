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
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** One user-approved job per process. Never serialize credentials into an Intent. */
public final class SimulationService extends Service {
    private static final long UPDATE_MS = 2000;
    private static final String TIME_LIMIT = "安卓限制这类后台任务每天最多运行 6 小时，时间用完后推演已暂停。"
            + "已完成的步骤都保存了，打开 App 点「继续」即可接着跑。";
    private static final String PAUSE = "pause", RESUME = "resume";
    /** How often in a row a job may be ended by the system without getting anything done. */
    private static final int TRIES = 3;
    private static volatile Job latest;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long shown;
    private boolean queued;

    private static final class Job {
        JSONObject input;
        String key, title = "";
        final Runner runner = new Runner();
        volatile boolean active = true, cleared;
        boolean started, noted;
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
                JSONObject again = new JSONObject(json);
                // The first save stores the event. Starting over must not add it a second time.
                again.remove("injection");
                unfinished(context).edit().clear().apply();
                note(context, again);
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
                unfinished(context).edit().clear().apply();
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
            if (job != null) SimulationService.pause(context, job);
        }

        @JavascriptInterface public void pauseAfterRound(boolean on) {
            Job job = latest;
            if (job == null) return;
            job.runner.roundPause = on;
            unfinished(context).edit().putBoolean("roundPause", on).apply();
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

    static SharedPreferences unfinished(Context context) { return context.getSharedPreferences("unfinished", MODE_PRIVATE); }

    /** Notes what to start again if Android ends the process. The key is not part of it. */
    private static void note(Context context, JSONObject input) {
        unfinished(context).edit().putString("input", input.toString()).putInt("tries", 0).apply();
    }

    private static void pause(Context context, Job job) {
        job.runner.pause = true;
        // Written at once: a paused job must not go on by itself, whatever happens to the process now.
        unfinished(context).edit().clear().commit();
    }

    private static boolean spent(RuntimeException e) { return String.valueOf(e.getMessage()).contains("Time limit"); }

    static String refusal(RuntimeException e) {
        if (spent(e))
            return "今天的后台运行时间（6 小时）已经用完。请让 App 停留在屏幕上，再点「继续」。";
        return "系统没有允许启动后台任务。请让 App 停留在屏幕上再点一次「继续」；"
                + "仍然不行的话，到系统设置里把本应用的电池用量改为「不受限制」。";
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        Trust.load(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        Job job = latest;
        boolean running = job != null && job.active;
        // After ending the process Android starts the service again, without an intent.
        String action = intent == null ? RESUME : intent.getAction();
        if (running && PAUSE.equals(action)) {
            pause(this, job);
            return START_NOT_STICKY;
        }
        if (!running && !RESUME.equals(action)) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        try {
            manager.createNotificationChannel(
                    new NotificationChannel(Notices.RUNNING, "本机推演", NotificationManager.IMPORTANCE_LOW));
            startForeground(Notices.PROGRESS_ID, ongoing("点击查看进度，完成当前请求后可暂停"));
        } catch (RuntimeException e) {
            if (running) finish(job, refusal(e));
            else {
                interrupted(spent(e) ? refusal(e) : "点「接着跑」继续。", !spent(e));
                stopSelf(id);
            }
            return START_NOT_STICKY;
        }
        if (!running) job = revive();
        if (job == null) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(id);
            return START_NOT_STICKY;
        }
        if (!job.started) {
            job.started = true;
            manager.cancel(Notices.RESULT_ID);
            Job next = job;
            new Thread(() -> runJob(next), "pocket-simulation").start();
        }
        return START_STICKY;
    }

    /** The job that Android ended together with the process, ready to go on; null when it cannot without the user. */
    private Job revive() {
        SharedPreferences saved = unfinished(this);
        JSONObject input = input();
        if (input == null) return null;
        String url = input.optString("url"), key = new Vault(this).load(url);
        int tries = saved.getInt("tries", 0);
        if (tries >= TRIES) interrupted("接着跑了几次都没有进展，打开 App 点「继续」再试。", false);
        else if (key.isEmpty() && !url.startsWith("http://"))
            interrupted("密钥没有保存在本机，打开 App 填好后点「继续」即可接着跑。", false);
        else if (Studio.busy.compareAndSet(false, true)) {
            saved.edit().putInt("tries", tries + 1).commit();
            Job job = new Job();
            job.input = input;
            job.key = key;
            job.runner.roundPause = saved.getBoolean("roundPause", false);
            return latest = job;
        } else interrupted("App 正在做别的事，等它做完再点「接着跑」。", true);
        return null;
    }

    private JSONObject input() {
        try {
            return new JSONObject(unfinished(this).getString("input", ""));
        } catch (JSONException nothing) {
            return null;
        }
    }

    private void interrupted(String advice, boolean again) {
        JSONObject input = input();
        if (input == null) return;
        // Until the first save there is no project to go on with, only the form the user filled in.
        boolean saved = !"create".equals(input.optString("action"));
        if (!saved && !again) advice = "打开 App 再点一次「开始多角色推演」，填好的内容还在。";
        Notices.post(this, saved ? Notices.Stop.KILLED : Notices.Stop.UNSAVED, input.optString("title").trim(), advice, !again ? null
                : PendingIntent.getForegroundService(this, 2, new Intent(this, SimulationService.class).setAction(RESUME),
                        PendingIntent.FLAG_IMMUTABLE));
        if (!again) unfinished(this).edit().clear().apply();
    }

    private Notification ongoing(String text) {
        PendingIntent pause = PendingIntent.getService(this, 1,
                new Intent(this, SimulationService.class).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE);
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
            JSONObject project = runner.project;
            job.title = project.optString("title", job.title);
            // There is progress now, and a project to go on with.
            if (!job.noted && !runner.pause) {
                job.noted = true;
                note(this, new JSONObject(Map.of("action", "step", "id", runner.id, "title", job.title,
                        "url", project.optString("url"), "model", project.optString("model"))));
            }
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
            if (!runner.timedOut) Notices.post(this, reason, job.title, error, null);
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
        // Written before the service stops, because the process may end at any moment after that.
        unfinished(this).edit().clear().commit();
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
            Notices.post(this, Notices.Stop.SYSTEM, job.title, null, null);
            // The system allows only seconds; the worker records the result when its request ends.
            remove(job);
        } else stopSelf();
    }
}
