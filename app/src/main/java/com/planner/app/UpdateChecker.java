package com.planner.app;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.UpdateAvailability;

/**
 * Новая версия в Google Play — единичка на иконке (23.12.2026).
 *
 * На Android цифра или точка на иконке бывает только вместе с уведомлением, поэтому:
 *  - раз в сутки фоновая задача спрашивает у Play, есть ли обновление (Play In-App Updates);
 *  - если есть — тихое уведомление «Доступна новая версия», один раз на каждую версию;
 *  - нажатие открывает обновление прямо в приложении, без перехода в магазин;
 *  - после обновления (или если версия уже свежая) уведомление снимается.
 * Внутри приложения то же самое показывает плашка «Доступно обновление» на странице.
 */
final class UpdateChecker {

    static final String ACTION_UPDATE = "com.planner.app.UPDATE";
    static final int REQ_UPDATE = 7301;

    private static final String CHANNEL_ID = "updates";
    private static final int NOTIF_ID = 7300;
    private static final int JOB_ID = 7302;
    private static final String PREFS = "app_update";
    private static final String K_NOTIFIED = "notified_code";

    interface Result { void onResult(boolean available, int versionCode); }

    private UpdateChecker() { }

    /** Ежедневная проверка в фоне. Повторный вызов ничего не дублирует. */
    static void schedule(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && js.getPendingJob(JOB_ID) != null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, UpdateJob.class))
                    .setPeriodic(24L * 60 * 60 * 1000)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build();
            js.schedule(job);
        } catch (Throwable ignored) { }
    }

    /** Спросить Play про обновление; уведомление ставится или снимается само. */
    static void check(Context ctx, final Result cb) {
        final Context app = ctx.getApplicationContext();
        try {
            AppUpdateManager m = AppUpdateManagerFactory.create(app);
            m.getAppUpdateInfo()
                    .addOnSuccessListener(info -> {
                        boolean available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                                && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE);
                        int code = info.availableVersionCode();
                        if (available) notifyOnce(app, code);
                        else if (info.updateAvailability() == UpdateAvailability.UPDATE_NOT_AVAILABLE) clear(app);
                        if (cb != null) cb.onResult(available, code);
                    })
                    .addOnFailureListener(e -> { if (cb != null) cb.onResult(false, 0); });
        } catch (Throwable t) {
            if (cb != null) cb.onResult(false, 0);
        }
    }

    /** Запустить обновление внутри приложения (полноэкранное окно Google Play). */
    static void start(final Activity a) {
        try {
            final AppUpdateManager m = AppUpdateManagerFactory.create(a);
            m.getAppUpdateInfo().addOnSuccessListener(info -> {
                int av = info.updateAvailability();
                if ((av == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE))
                        || av == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    launch(m, info, a);
                } else {
                    openStore(a);
                }
            }).addOnFailureListener(e -> openStore(a));
        } catch (Throwable t) {
            openStore(a);
        }
    }

    /** Обновление прервали (свернули приложение) — продолжить при возврате. */
    static void resumeIfInProgress(final Activity a) {
        try {
            final AppUpdateManager m = AppUpdateManagerFactory.create(a);
            m.getAppUpdateInfo().addOnSuccessListener(info -> {
                if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    launch(m, info, a);
                }
            });
        } catch (Throwable ignored) { }
    }

    @SuppressWarnings("deprecation")
    private static void launch(AppUpdateManager m, AppUpdateInfo info, Activity a) {
        try {
            m.startUpdateFlowForResult(info, a,
                    AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(), REQ_UPDATE);
        } catch (Throwable t) {
            openStore(a);
        }
    }

    private static void openStore(Activity a) {
        String id = a.getPackageName();
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=" + id));
            i.setPackage("com.android.vending");
            a.startActivity(i);
        } catch (Throwable e) {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://play.google.com/store/apps/details?id=" + id)));
            } catch (Throwable ignored) { }
        }
    }

    /** Разрешено ли приложению показывать уведомления (Android 13+ спрашивает отдельно). */
    static boolean canNotify(Context ctx) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** После разрешения уведомлений: показать уведомление про уже найденную версию. */
    static void notifyNow(Context ctx, int code) { notifyOnce(ctx.getApplicationContext(), code); }

    private static void notifyOnce(Context ctx, int code) {
        if (!canNotify(ctx)) return;    // спросим разрешение в приложении, когда покажем плашку
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getInt(K_NOTIFIED, 0) == code) return;   // про эту версию уже сказали
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(ctx.getString(R.string.ch_updates_desc));
            ch.setShowBadge(true);          // ради этой единички всё и затевается
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(ctx, MainActivity.class)
                .setAction(ACTION_UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
        b.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(ctx.getString(R.string.upd_title))
                .setContentText(ctx.getString(R.string.upd_text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setNumber(1);
        try {
            nm.notify(NOTIF_ID, b.build());
            p.edit().putInt(K_NOTIFIED, code).apply();
        } catch (Throwable ignored) { }   // уведомления запрещены — останется плашка в приложении
    }

    static void clear(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) { }
    }
}
