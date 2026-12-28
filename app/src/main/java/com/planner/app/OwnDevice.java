package com.planner.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Защита аккаунта AdMob от «своего» трафика (дек. 2026).
 *
 * Свои телефоны (Юрий, семья) должны получать ТОЛЬКО тестовую рекламу: показы и тем более
 * нажатия по боевой рекламе со своих устройств AdMob считает недействительным трафиком.
 *
 * Своё устройство узнаём автоматически, без нажатий:
 *  1) на телефоне стоит любая наша тестовая сборка (Planner TEST, debug-сборки Dohodly / DeFi);
 *  2) хэш устройства есть в списке OWN_DEVICES (для телефонов без тестовых сборок).
 * Раз узнав своё устройство, запоминаем это навсегда (до удаления приложения).
 *
 * Хэш устройства = MD5(ANDROID_ID) заглавными — это тот же «test device ID», который
 * AdMob пишет в logcat. Его видно в журнале рекламы (7 нажатий → журнал).
 */
final class OwnDevice {

    /** Наши тестовые сборки: если хоть одна стоит на телефоне — это наш телефон. */
    static final String[] TEST_PACKAGES = {
            "com.losev.planner.test",
            "com.losev.planner.test.debug",
            "com.losiev.dohodly.debug",
            "com.losiev.defianalytics.debug",
    };

    /** Хэши своих телефонов (из журнала рекламы). Добавлять сюда при новых устройствах. */
    static final Set<String> OWN_DEVICES = new HashSet<>(Arrays.asList(
            // "0123456789ABCDEF0123456789ABCDEF",
    ));

    private static final String PREFS = "own_device";
    private static final String K_OWN = "is_own";

    private OwnDevice() { }

    static String hash(Context c) {
        try {
            String id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
            if (id == null) return "";
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(id.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02X", b));
            return sb.toString();
        } catch (Throwable t) { return ""; }
    }

    /** Какая тестовая сборка найдена на телефоне (или null). */
    static String foundTestPackage(Context c) {
        PackageManager pm = c.getPackageManager();
        for (String p : TEST_PACKAGES) {
            if (p.equals(c.getPackageName())) continue;
            try { pm.getPackageInfo(p, 0); return p; } catch (Throwable ignored) { }
        }
        return null;
    }

    /** Наш ли это телефон. Результат «да» запоминается. */
    static boolean is(Context c) {
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.getBoolean(K_OWN, false)) return true;
        boolean own = OWN_DEVICES.contains(hash(c)) || foundTestPackage(c) != null;
        if (own) sp.edit().putBoolean(K_OWN, true).apply();
        return own;
    }
}
