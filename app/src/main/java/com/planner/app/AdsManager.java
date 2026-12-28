package com.planner.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Реклама AdMob в Планере (1.7.13, дек. 2026). Решение по схеме:
 *  - маленький баннер только на экране «История» (страница сама включает и выключает его);
 *  - ролики за вознаграждение: «helper_msgs» — +5 сообщений помощнику сверх бесплатных за день,
 *    «stars» — +10 ⭐ на счёт наград;
 *  - никакой рекламы на «Сегодня», в чате помощника и на весь экран.
 *
 * Порядок по правилам Google: сначала окно согласия UMP (ЕЭЗ, Великобритания, Швейцария),
 * и только когда canRequestAds() — запуск SDK и загрузка объявлений.
 * Если реклама не пришла, на месте баннера — наш баннер Раундтрека.
 *
 * Тестовая реклама: всегда в сборке planner-test (BuildConfig.AD_TEST), в боевой — если
 * включён тестовый режим (7 нажатий на заголовок; для своих телефонов).
 */
final class AdsManager {

    /* Боевые блоки AdMob (Планер, ca-app-pub-2562509867634835~8200437419). */
    private static final String BANNER_ID = "ca-app-pub-2562509867634835/9610194762";
    private static final Map<String, String> REWARDED = new HashMap<>();
    static {
        REWARDED.put("helper_msgs", "ca-app-pub-2562509867634835/4591324885");
        REWARDED.put("stars", "ca-app-pub-2562509867634835/6328766169");
    }

    /* Официальные тестовые блоки Google. */
    private static final String TEST_BANNER = "ca-app-pub-3940256099942544/9214589741";
    private static final String TEST_REWARDED = "ca-app-pub-3940256099942544/5224354917";

    private static final String PREFS = "ads";
    private static final String K_TEST = "test_mode";

    interface Js { void call(String script); }

    private final Activity activity;
    private final FrameLayout bannerBox;
    private final Js js;
    private final AtomicBoolean started = new AtomicBoolean(false);

    private ConsentInformation consent;
    private volatile boolean ready = false;
    private AdView banner;
    private View bannerAttached;
    private boolean bannerWanted = false;
    private final Map<String, RewardedAd> rewarded = new HashMap<>();
    private final Map<String, Boolean> loading = new HashMap<>();
    /** Ролик попросили, а он ещё грузится: покажем, как только загрузится. */
    private String pendingTag = null;

    AdsManager(Activity a, FrameLayout bannerBox, Js js) {
        this.activity = a;
        this.bannerBox = bannerBox;
        this.js = js;
    }

    private SharedPreferences prefs() { return activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private Boolean ownDevice;

    /** Наш телефон (стоит тестовая сборка или хэш в списке) — всегда только тестовая реклама. */
    boolean isOwnDevice() {
        if (ownDevice == null) ownDevice = OwnDevice.is(activity);
        return ownDevice;
    }

    boolean isTestMode() { return BuildConfig.AD_TEST || isOwnDevice() || prefs().getBoolean(K_TEST, false); }

    void setTestMode(boolean on) { prefs().edit().putBoolean(K_TEST, on).apply(); }

    /* ---------- журнал для тестового режима ---------- */
    private final java.util.ArrayList<String> log = new java.util.ArrayList<>();

    private void dbg(String msg) {
        if (!isTestMode()) return;
        java.util.Calendar c = java.util.Calendar.getInstance();
        String line = String.format(java.util.Locale.US, "%02d:%02d N %s",
                c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND), msg);
        synchronized (log) {
            log.add(line);
            while (log.size() > 12) log.remove(0);
        }
    }

    String debugLog() {
        String head = "device " + OwnDevice.hash(activity) + (isOwnDevice() ? " — свой, тестовая реклама" : "") + "\n";
        synchronized (log) { return head + android.text.TextUtils.join("\n", log); }
    }

    /* ================= Согласие и запуск ================= */

    void start() {
        try {
            consent = UserMessagingPlatform.getConsentInformation(activity);
            ConsentRequestParameters params = new ConsentRequestParameters.Builder().build();
            dbg("consent: start, status=" + consent.getConsentStatus());
            consent.requestConsentInfoUpdate(activity, params,
                    () -> {
                        dbg("consent: ok, canRequestAds=" + consent.canRequestAds());
                        UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity, formError -> {
                            if (formError != null) dbg("consent form err " + formError.getErrorCode());
                            initIfAllowed();
                        });
                    },
                    requestError -> {
                        dbg("consent err " + requestError.getErrorCode() + " " + requestError.getMessage());
                        initIfAllowed();
                    });
            initIfAllowed();   // согласие с прошлых запусков — не ждём сети
        } catch (Throwable t) {
            dbg("consent crash " + t);
            consent = null;
        }
    }

    private void initIfAllowed() {
        try {
            if (consent == null || !consent.canRequestAds()) return;
        } catch (Throwable t) { return; }
        if (!started.compareAndSet(false, true)) return;
        try {
            String h = OwnDevice.hash(activity);
            dbg("device " + h + (isOwnDevice() ? " (own → test ads)" : ""));
            if (isOwnDevice() && !h.isEmpty()) {
                MobileAds.setRequestConfiguration(new com.google.android.gms.ads.RequestConfiguration.Builder()
                        .setTestDeviceIds(java.util.Collections.singletonList(h)).build());
            }
        } catch (Throwable ignored) { }
        new Thread(() -> {
            try {
                MobileAds.initialize(activity, status -> activity.runOnUiThread(() -> {
                    ready = true;
                    dbg("SDK ready" + (isTestMode() ? " (test ids)" : ""));
                    if (bannerWanted) showBannerNow();
                    for (String tag : REWARDED.keySet()) loadRewarded(tag);
                }));
            } catch (Throwable t) {
                dbg("init crash " + t);
                started.set(false);
            }
        }).start();
    }

    boolean isReady() { return ready; }

    boolean privacyOptionsRequired() {
        try {
            return consent != null && consent.getPrivacyOptionsRequirementStatus()
                    == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED;
        } catch (Throwable t) { return false; }
    }

    void showPrivacyOptions() {
        try { UserMessagingPlatform.showPrivacyOptionsForm(activity, e -> initIfAllowed()); }
        catch (Throwable ignored) { }
    }

    /* ================= Баннер ================= */

    void setBanner(boolean show) {
        dbg("setBanner " + show + " ready=" + ready);
        bannerWanted = show;
        if (!show) { hideBanner(); return; }
        if (ready) showBannerNow();
    }

    private void showBannerNow() {
        try {
            if (banner == null) {
                banner = new AdView(activity);
                banner.setAdUnitId(isTestMode() ? TEST_BANNER : BANNER_ID);
                banner.setAdSize(adaptiveSize());
                banner.setAdListener(new AdListener() {
                    @Override public void onAdLoaded() {
                        hideHouse();
                        reportLoaded("banner");
                        dbg("banner loaded");
                        notifyBanner();
                    }
                    @Override public void onAdFailedToLoad(LoadAdError e) {
                        reportFail("banner", e);
                        AdView dead = banner;
                        banner = null;
                        if (dead != null) {
                            dead.setVisibility(View.GONE);
                            try { dead.destroy(); } catch (Throwable ignored) { }
                        }
                        showHouse();
                    }
                });
                if (bannerAttached != null) bannerBox.removeView(bannerAttached);
                bannerBox.addView(banner);
                bannerAttached = banner;
                banner.loadAd(new AdRequest.Builder().build());
            }
            bannerBox.setVisibility(View.VISIBLE);
            notifyBanner();
        } catch (Throwable t) { dbg("banner crash " + t); }
    }

    private void hideBanner() {
        try { bannerBox.setVisibility(View.GONE); } catch (Throwable ignored) { }
        notifyBanner();
    }

    /** Странице: виден ли баннер — она убирает нижний отступ под системную панель. */
    private void notifyBanner() {
        bannerBox.post(() -> {
            boolean on = bannerBox.getVisibility() == View.VISIBLE;
            js.call("window.onNativeBanner&&onNativeBanner(" + on + ")");
        });
    }

    private AdSize adaptiveSize() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int widthDp = (int) (dm.widthPixels / dm.density);
        return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp);
    }

    void onPause()   { try { if (banner != null) banner.pause(); }   catch (Throwable ignored) { } }
    void onResume()  { try { if (banner != null) banner.resume(); }  catch (Throwable ignored) { } }
    void onDestroy() { try { if (banner != null) banner.destroy(); } catch (Throwable ignored) { } }

    /* ================= Свой баннер (Раундтрек) вместо рекламы ================= */

    private static final String HOUSE_PKG = "com.yuriilosiev.stopwatch";
    private String houseTitle = "RoundTrack — workout timer";
    private String houseText = "Rounds, intervals and Tabata";
    private String houseBtn = "Open";
    private View houseView;

    void setHouseTexts(String title, String text, String btn) {
        if (title != null && !title.isEmpty()) houseTitle = title;
        if (text != null && !text.isEmpty()) houseText = text;
        if (btn != null && !btn.isEmpty()) houseBtn = btn;
        if (houseView != null) {
            boolean was = houseView.getVisibility() == View.VISIBLE;
            bannerBox.removeView(houseView);
            houseView = null;
            if (was) showHouse();
        }
    }

    private int dp(int v) { return Math.round(v * activity.getResources().getDisplayMetrics().density); }

    private View buildHouse() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setBackgroundColor(0xFF161A22);
        row.setMinimumHeight(dp(56));

        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.house_roundtrack);
        row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(10), 0);
        TextView t1 = new TextView(activity);
        t1.setText(houseTitle);
        t1.setTextColor(0xFFF2F4F8);
        t1.setTextSize(14);
        t1.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t1.setSingleLine(true);
        t1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView t2 = new TextView(activity);
        t2.setText(houseText);
        t2.setTextColor(0xFF9CA3AF);
        t2.setTextSize(12);
        t2.setSingleLine(true);
        t2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t1);
        texts.addView(t2);
        row.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = new TextView(activity);
        btn.setText(houseBtn);
        btn.setTextColor(0xFF0A0A0F);
        btn.setTextSize(13);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btn.setPadding(dp(14), dp(7), dp(14), dp(7));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF3DDC97);
        bg.setCornerRadius(dp(18));
        btn.setBackground(bg);
        row.addView(btn);

        row.setOnClickListener(v -> openHouse());
        return row;
    }

    private void showHouse() {
        try {
            if (houseView == null) {
                houseView = buildHouse();
                bannerBox.addView(houseView, 0, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
            }
            houseView.setVisibility(View.VISIBLE);
            if (bannerWanted) bannerBox.setVisibility(View.VISIBLE);
            notifyBanner();
        } catch (Throwable t) { dbg("house crash " + t); }
    }

    private void hideHouse() { if (houseView != null) houseView.setVisibility(View.GONE); }

    private void openHouse() {
        js.call("window.onHouseClick&&onHouseClick('roundtrack')");
        String ref = "&referrer=utm_source%3Dplanner%26utm_medium%3Dhouse_banner";
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + HOUSE_PKG + ref));
            i.setPackage("com.android.vending");
            activity.startActivity(i);
        } catch (Throwable e) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + HOUSE_PKG + ref)));
            } catch (Throwable ignored) { }
        }
    }

    /* ================= Ролики за вознаграждение ================= */

    private void loadRewarded(final String tag) {
        if (!ready || rewarded.get(tag) != null || Boolean.TRUE.equals(loading.get(tag))) return;
        String unit = isTestMode() ? TEST_REWARDED : REWARDED.get(tag);
        if (unit == null) return;
        loading.put(tag, true);
        try {
            RewardedAd.load(activity, unit, new AdRequest.Builder().build(), new RewardedAdLoadCallback() {
                @Override public void onAdLoaded(RewardedAd ad) {
                    loading.put(tag, false);
                    rewarded.put(tag, ad);
                    reportLoaded("rewarded_" + tag);
                    dbg("rewarded loaded " + tag);
                    if (tag.equals(pendingTag)) { pendingTag = null; showRewarded(tag); }
                }
                @Override public void onAdFailedToLoad(LoadAdError e) {
                    loading.put(tag, false);
                    rewarded.remove(tag);
                    reportFail("rewarded_" + tag, e);
                    if (tag.equals(pendingTag)) { pendingTag = null; rewardFailed(tag); }
                }
            });
        } catch (Throwable t) {
            loading.put(tag, false);
            if (tag.equals(pendingTag)) { pendingTag = null; rewardFailed(tag); }
        }
    }

    /**
     * Показать ролик. Итог уходит на страницу:
     *  window.onAdReward(tag) — досмотрел, награда положена;
     *  window.onAdRewardClosed(tag) — закрыл раньше;
     *  window.onAdRewardFailed(tag) — ролика нет (нет сети, блокировщик, нет показов, нет согласия).
     */
    void showRewarded(final String tag) {
        if (!REWARDED.containsKey(tag)) return;
        if (!ready) { rewardFailed(tag); return; }
        RewardedAd ad = rewarded.get(tag);
        if (ad == null) {
            pendingTag = tag;
            if (!Boolean.TRUE.equals(loading.get(tag))) loadRewarded(tag);
            return;
        }
        rewarded.remove(tag);
        final boolean[] earned = { false };
        try {
            ad.setFullScreenContentCallback(new FullScreenContentCallback() {
                @Override public void onAdShowedFullScreenContent() {
                    js.call("window.onAdRewardShown&&onAdRewardShown(" + q(tag) + ")");
                }
                @Override public void onAdDismissedFullScreenContent() {
                    loadRewarded(tag);
                    if (!earned[0]) js.call("window.onAdRewardClosed&&onAdRewardClosed(" + q(tag) + ")");
                }
                @Override public void onAdFailedToShowFullScreenContent(AdError e) {
                    loadRewarded(tag);
                    rewardFailed(tag);
                }
            });
            ad.show(activity, item -> {
                earned[0] = true;
                js.call("window.onAdReward&&onAdReward(" + q(tag) + ")");
            });
        } catch (Throwable t) {
            loadRewarded(tag);
            rewardFailed(tag);
        }
    }

    /** Страница перестала ждать ролик (тайм-аут): не показываем его, когда он догрузится. */
    void cancelPending() { pendingTag = null; }

    private void rewardFailed(String tag) {
        js.call("window.onAdRewardFailed&&onAdRewardFailed(" + q(tag) + ")");
    }

    /* ================= Отчёты на страницу (аналитика) ================= */

    private void reportFail(String format, LoadAdError e) {
        String msg = e == null ? "" : e.getMessage();
        int code = e == null ? -1 : e.getCode();
        dbg(format + " err " + code + " " + msg);
        js.call("window.onAdLoadFailed&&onAdLoadFailed(" + q(format) + "," + code + "," + q(msg) + ")");
    }

    private void reportLoaded(String format) {
        js.call("window.onAdLoaded&&onAdLoaded(" + q(format) + ")");
    }

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("\\", "").replace("'", "").replace("\n", " ").replace("\r", " ")) + "'";
    }
}
