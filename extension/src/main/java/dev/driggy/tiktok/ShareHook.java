/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.ss.android.ugc.aweme.base.model.UrlModel;
import com.ss.android.ugc.aweme.feed.model.Aweme;
import com.ss.android.ugc.aweme.feed.model.Video;
import com.ss.android.ugc.aweme.feed.model.VideoUrlModel;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Перехватывает меню «Поделиться» и добавляет в самое начало кнопку «Сообщить о рекламе».
 * По нажатию открывает визуальный редактор DriggyAdEditorActivity (предпросмотр видео, лента
 * раскадровки с выбором «От ... до ... сек», нарезка MP4 и отправка на сервер разметки).
 */
public final class ShareHook {

    private static final String TAG = "DriggyShare";
    private static final String RUNTIME_ASSET = "driggy_runtime.properties";
    private static final String ACTION_KEY = "driggy_report_ad";
    private static final String ACTION_LABEL = "Сообщить о рекламе";
    private static final String ACTION_CHAPTERS_KEY = "driggy_video_chapters";
    private static final String ACTION_CHAPTERS_LABEL = "Разбить на части";
    static final String SHARE_BADGE_VIEW_TAG = "DRIGGY_SHARE_ACTION_ICON";

    private static volatile boolean metaLoaded;
    private static volatile Properties runtimeProps = new Properties();
    private static final AtomicLong LAST_CLICK_MS = new AtomicLong(0L);

    private ShareHook() {}

    // ------------------- Вызовы из байткод-патча ShareAdPatch

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void onShareConfigCreated(Object config) {
        if (config == null || !hasAnyShareActionEnabled()) {
            return;
        }
        try {
            Context appCtx = AppContext.get();
            if (appCtx != null) ensureMetaLoaded(appCtx);

            String pkgField = runtimeProps.getProperty(
                    "share.kts.pkgField",
                    runtimeProps.getProperty("share.builder.pkgField", "LJJIIJ")
            );
            Object sharePkg = readField(config, pkgField);
            final Aweme aweme = extractAweme(sharePkg);
            if (aweme == null) {
                return;
            }

            String actionsField = runtimeProps.getProperty(
                    "share.kts.actionsField",
                    runtimeProps.getProperty("share.builder.actionsField", "LJFF")
            );
            Object actionsObj = readField(config, actionsField);
            List driggyActions = buildDriggyActions(config.getClass().getClassLoader(), aweme);
            if (driggyActions.isEmpty()) {
                return;
            }

            List updated = new ArrayList();
            updated.addAll(driggyActions);
            if (actionsObj instanceof List) {
                List existing = (List) actionsObj;
                for (Object item : existing) {
                    if (item != null && !isDriggyReportAction(item)) {
                        updated.add(item);
                    }
                }
            }
            if (!writeField(config, actionsField, updated) && actionsObj instanceof List) {
                List list = (List) actionsObj;
                removeExistingReportActions(list);
                for (int i = driggyActions.size() - 1; i >= 0; i--) {
                    list.add(0, driggyActions.get(i));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось добавить действия Driggy в конфигурацию Поделиться", t);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void onSheetBuilt(Object builder) {
        if (builder == null || !hasAnyShareActionEnabled()) {
            return;
        }
        try {
            Context appCtx = AppContext.get();
            if (appCtx != null) ensureMetaLoaded(appCtx);

            Object sharePkg = readField(builder, runtimeProps.getProperty("share.builder.pkgField", "LJJIIJ"));
            final Aweme aweme = extractAweme(sharePkg);
            if (aweme == null) {
                return;
            }

            Object actionsObj = readField(builder, runtimeProps.getProperty("share.builder.actionsField", "LJFF"));
            if (!(actionsObj instanceof List)) {
                return;
            }
            List list = (List) actionsObj;
            removeExistingReportActions(list);

            List driggyActions = buildDriggyActions(builder.getClass().getClassLoader(), aweme);
            for (int i = driggyActions.size() - 1; i >= 0; i--) {
                list.add(0, driggyActions.get(i));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Не удалось добавить действия Driggy в Поделиться", t);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List moveReportActionFirst(List items) {
        if (items == null || items.size() <= 1 || !hasAnyShareActionEnabled()) {
            return items;
        }
        try {
            Object reportAction = null;
            Object chaptersAction = null;
            for (int i = 0; i < items.size(); i++) {
                String k = extractActionKey(items.get(i));
                if (ACTION_KEY.equals(k) && reportAction == null) {
                    reportAction = items.get(i);
                } else if (ACTION_CHAPTERS_KEY.equals(k) && chaptersAction == null) {
                    chaptersAction = items.get(i);
                }
            }
            if (reportAction == null && chaptersAction == null) {
                return items;
            }
            List reordered = new ArrayList(items.size());
            if (reportAction != null) reordered.add(reportAction);
            if (chaptersAction != null) reordered.add(chaptersAction);
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                if (!isDriggyReportAction(item)) {
                    reordered.add(item);
                }
            }
            return reordered;
        } catch (Throwable ignored) {
            return items;
        }
    }

    private static boolean hasAnyShareActionEnabled() {
        return DriggyConfig.reportAdShare() || DriggyConfig.videoChaptersEnabled();
    }

    static boolean isSupported(Context ctx) {
        if (ctx != null) ensureMetaLoaded(ctx);
        String ifaceName = runtimeProps.getProperty("share.sheetAction.iface", "");
        return !ifaceName.isEmpty();
    }

    private static List<Object> buildDriggyActions(ClassLoader cl, Aweme aweme) {
        List<Object> actions = new ArrayList<Object>(2);
        if (DriggyConfig.reportAdShare()) {
            Object a = createDriggySheetAction(cl, aweme, ACTION_KEY, ACTION_LABEL, DriggyUiTheme.IconKind.SHIELD);
            if (a != null) actions.add(a);
        }
        if (DriggyConfig.videoChaptersEnabled()) {
            try {
                if (aweme != null && aweme.getVideo() != null) {
                    Object b = createDriggySheetAction(
                            cl, aweme, ACTION_CHAPTERS_KEY, ACTION_CHAPTERS_LABEL, DriggyUiTheme.IconKind.CHAPTERS);
                    if (b != null) actions.add(b);
                }
            } catch (Throwable ignored) {
            }
        }
        return actions;
    }

    // ------------------- Прокси реализации интерфейса SheetAction TikTok

    private static Object createDriggySheetAction(
            ClassLoader cl,
            final Aweme aweme,
            final String actionKey,
            final String actionLabel,
            final DriggyUiTheme.IconKind glyphKind
    ) {
        try {
            String ifaceName = runtimeProps.getProperty("share.sheetAction.iface", "");
            if (ifaceName.isEmpty()) return null;
            ClassLoader loader = cl != null ? cl : ShareHook.class.getClassLoader();
            final Class<?> iface = Class.forName(ifaceName, false, loader);

            final String labelMethod = runtimeProps.getProperty("share.method.label", "");
            final String visibleMethod = runtimeProps.getProperty("share.method.visible", "");
            final String tintMethod = runtimeProps.getProperty("share.method.tintRes", "");
            final String kindMethod = runtimeProps.getProperty("share.method.sheetKind", "");
            final String styleMethod = runtimeProps.getProperty("share.method.normalStyle", "");
            final String iconMethod1 = runtimeProps.getProperty("share.method.icon1", "");
            final String iconMethod2 = runtimeProps.getProperty("share.method.icon2", "");
            final String clickNamesRaw = runtimeProps.getProperty("share.method.clickNames", "");
            final Set<String> clickMethods = new HashSet<String>();
            if (!clickNamesRaw.isEmpty()) {
                for (String token : clickNamesRaw.split(",")) {
                    String clean = token.trim();
                    if (!clean.isEmpty()) clickMethods.add(clean);
                }
            }
            final int iconRes1 = parseIntProp("share.report.icon1", 0);
            final int iconRes2 = parseIntProp("share.report.icon2", iconRes1);
            final int tintColorRes = parseIntProp("share.report.tintColorRes", 0);
            final String shareButtonEnum = runtimeProps.getProperty("share.enum.shareButton", "");
            final String normalStyleEnum = runtimeProps.getProperty("share.enum.normalStyle", "");

            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    Class<?>[] pts = method.getParameterTypes();
                    Class<?> ret = method.getReturnType();

                    if ("equals".equals(name) && pts.length == 1) {
                        return args != null && args[0] == proxy;
                    }
                    if ("hashCode".equals(name) && pts.length == 0) {
                        return actionKey.hashCode();
                    }
                    if ("toString".equals(name) && pts.length == 0) {
                        return "DriggySheetAction(" + actionKey + ")";
                    }

                    if ("key".equals(name) && pts.length == 0 && ret == String.class) {
                        return actionKey;
                    }
                    if ("enable".equals(name) && pts.length == 0 && ret == boolean.class) {
                        return Boolean.TRUE;
                    }
                    if (!visibleMethod.isEmpty() && visibleMethod.equals(name) && pts.length == 0 && ret == boolean.class) {
                        return Boolean.TRUE;
                    }
                    if (!labelMethod.isEmpty() && labelMethod.equals(name) && pts.length == 0 && ret == String.class) {
                        return actionLabel;
                    }
                    if (pts.length == 1 && TextView.class.isAssignableFrom(pts[0]) && ret == void.class) {
                        if (args != null && args[0] instanceof TextView) {
                            ((TextView) args[0]).setText(actionLabel);
                        }
                        return null;
                    }
                    if (pts.length == 3 && ImageView.class.isAssignableFrom(pts[0]) && ret == void.class) {
                        if (args != null && args[0] instanceof ImageView) {
                            applyActionBadgeIcon((ImageView) args[0], glyphKind);
                        }
                        return null;
                    }
                    if (pts.length == 2 && ret == void.class && (pts[0] == View.class || pts[1] == Context.class)) {
                        // Перехватываем только реальные click-методы (исключая коллбэки видимости).
                        if (clickMethods.contains(name)) {
                            Context ctx = findContextFromArgs(args);
                            triggerActionDebounced(ctx, aweme, actionKey);
                        }
                        return null;
                    }

                    if (!iconMethod1.isEmpty() && iconMethod1.equals(name) && pts.length == 0 && ret == int.class) {
                        return iconRes1;
                    }
                    if (!iconMethod2.isEmpty() && iconMethod2.equals(name) && pts.length == 0 && ret == int.class) {
                        return iconRes2;
                    }
                    if (!tintMethod.isEmpty() && tintMethod.equals(name) && ret == int.class) {
                        return tintColorRes;
                    }
                    if (!kindMethod.isEmpty() && kindMethod.equals(name) && pts.length == 0 && Enum.class.isAssignableFrom(ret)) {
                        return resolveEnumConstant(loader, shareButtonEnum, ret, "ShareButton");
                    }
                    if (!styleMethod.isEmpty() && styleMethod.equals(name) && pts.length == 0 && Enum.class.isAssignableFrom(ret)) {
                        return resolveEnumConstant(loader, normalStyleEnum, ret, "NORMAL");
                    }

                    if (ret == boolean.class) return Boolean.FALSE;
                    if (ret == int.class) {
                        return 0;
                    }
                    if (ret == float.class) return -1.0f;
                    if (ret == long.class) return 0L;
                    if (ret == double.class) return 0.0d;
                    if (ret == String.class) return "";
                    return null;
                }
            };
            return Proxy.newProxyInstance(loader, new Class<?>[]{iface}, handler);
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка создания Proxy SheetAction для " + actionKey, t);
            return null;
        }
    }

    private static void applyActionBadgeIcon(ImageView iv, DriggyUiTheme.IconKind glyph) {
        if (iv == null) return;
        try {
            Context ctx = iv.getContext();
            if (ctx == null) return;
            iv.setTag(SHARE_BADGE_VIEW_TAG);
            iv.clearColorFilter();
            DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            int sizePx = Math.max(Math.round(48f * d), iv.getWidth() > 0 ? iv.getWidth() : Math.round(48f * d));
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(spec.accent);
            c.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, p);
            Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            DriggyUiTheme.drawIconGlyph(
                    c,
                    glyph != null ? glyph : DriggyUiTheme.IconKind.SHIELD,
                    sizePx / 2f,
                    sizePx / 2f,
                    sizePx * 0.27f,
                    spec.onAccent,
                    glyphPaint
            );
            Drawable bd = new BitmapDrawable(ctx.getResources(), bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(bd);
        } catch (Throwable ignored) {
        }
    }

    // ------------------- Выполнение действий меню «Поделиться»

    private static void triggerActionDebounced(final Context rawCtx, final Aweme aweme, final String actionKey) {
        long now = SystemClock.uptimeMillis();
        long prev = LAST_CLICK_MS.get();
        if (now - prev < 650L || !LAST_CLICK_MS.compareAndSet(prev, now)) {
            return;
        }
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (ACTION_CHAPTERS_KEY.equals(actionKey)) {
                        Activity host = resolveHostActivity(rawCtx);
                        if (host != null && aweme != null) {
                            VideoChaptersHelper.openFromShareSheet(
                                    host, aweme, extractAid(aweme), resolveDurationMs(aweme));
                        }
                    } else {
                        openReportSheet(rawCtx, aweme);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "Ошибка выполнения действия Поделиться: " + actionKey, t);
                    Activity act = resolveHostActivity(rawCtx);
                    if (act != null) {
                        DriggyUiTheme.showSnackbar(act, "Не удалось открыть окно");
                    }
                }
            }
        });
    }

    private static void openReportSheet(Context rawCtx, final Aweme aweme) {
        final Activity host = resolveHostActivity(rawCtx);
        if (host == null || aweme == null) return;

        final Runnable launchEditor = new Runnable() {
            @Override
            public void run() {
                final String aid = extractAid(aweme);
                final long totalMs = resolveDurationMs(aweme);
                final ArrayList<String> videoUrls = new ArrayList<String>(collectVideoUrls(aweme));

                Intent intent = new Intent(host, DriggyAdEditorActivity.class);
                intent.putExtra(DriggyAdEditorActivity.EXTRA_AID, aid);
                intent.putExtra(DriggyAdEditorActivity.EXTRA_AUTHOR_UID, "");
                intent.putExtra(DriggyAdEditorActivity.EXTRA_DURATION_MS, totalMs);
                intent.putStringArrayListExtra(DriggyAdEditorActivity.EXTRA_VIDEO_URLS, videoUrls);
                host.startActivity(intent);
                host.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            }
        };

        if (!DriggyConfig.consentAdReport()) {
            DriggyUiTheme.showConsentDialog(
                    host,
                    DriggyUiTheme.IconKind.SHIELD,
                    "Отправка фрагмента на проверку",
                    "Отмеченный фрагмент ролика будет отправлен на сервер Driggy и в сервис Google только для однократной проверки рекламы и нигде не сохраняется.\n\nЧтобы дополнительно сохранять обезличенные отметки времени для улучшения фильтра, включите «Помогать улучшать фильтр рекламы» в настройках.",
                    new Runnable() {
                        @Override
                        public void run() {
                            DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_AD_REPORT, true);
                            launchEditor.run();
                        }
                    },
                    null
            );
            return;
        }
        launchEditor.run();
    }

    // ------------------- Вспомогательные методы reflection / Aweme

    private static void ensureMetaLoaded(Context context) {
        if (metaLoaded || context == null) return;
        Properties loaded = new Properties();
        try (InputStream is = context.getAssets().open(RUNTIME_ASSET)) {
            loaded.load(is);
            runtimeProps = loaded;
        } catch (Throwable ignored) {
        }
        metaLoaded = true;
    }

    private static Aweme extractAweme(Object sharePkg) {
        if (sharePkg == null) return null;
        try {
            String getterName = runtimeProps.getProperty("share.awemePkg.awemeMethod", "");
            if (!getterName.isEmpty()) {
                Method m = sharePkg.getClass().getMethod(getterName);
                Object res = m.invoke(sharePkg);
                if (res instanceof Aweme) return (Aweme) res;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object fieldVal = readField(sharePkg, "aweme");
            if (fieldVal instanceof Aweme) return (Aweme) fieldVal;
        } catch (Throwable ignored) {
        }
        return null;
    }

    static String extractAid(Aweme aweme) {
        if (aweme == null) return "";
        try {
            return safeString(aweme.getAid());
        } catch (Throwable ignored) {
        }
        try {
            Object val = aweme.getClass().getMethod("getAid").invoke(aweme);
            if (val instanceof String) return safeString((String) val);
        } catch (Throwable ignored) {
        }
        Object raw = readField(aweme, "aid");
        return raw instanceof String ? safeString((String) raw) : "";
    }

    static String extractAuthorUid(Aweme aweme) {
        if (aweme == null) return "";
        try {
            Object val = aweme.getClass().getMethod("getAuthorUid").invoke(aweme);
            if (val instanceof String && !((String) val).trim().isEmpty()) {
                return safeString((String) val);
            }
        } catch (Throwable ignored) {
        }
        try {
            Object author = aweme.getClass().getMethod("getAuthor").invoke(aweme);
            if (author != null) {
                try {
                    Object uidVal = author.getClass().getMethod("getUid").invoke(author);
                    if (uidVal instanceof String && !((String) uidVal).trim().isEmpty()) {
                        return safeString((String) uidVal);
                    }
                } catch (Throwable ignored2) {
                }
                Object uidField = readField(author, "uid");
                if (uidField instanceof String && !((String) uidField).trim().isEmpty()) {
                    return safeString((String) uidField);
                }
            }
        } catch (Throwable ignored) {
        }
        Object rawUid = readField(aweme, "authorUid");
        if (rawUid instanceof String && !((String) rawUid).trim().isEmpty()) {
            return safeString((String) rawUid);
        }
        Object authorField = readField(aweme, "author");
        if (authorField != null) {
            Object uidField = readField(authorField, "uid");
            if (uidField instanceof String) return safeString((String) uidField);
        }
        return "";
    }

    static long resolveDurationMs(Aweme aweme) {
        try {
            Video video = aweme.getVideo();
            if (video != null) {
                try {
                    int dur = video.getDuration();
                    if (dur > 0) {
                        // В моделях TikTok Video.getDuration() обычно возвращает миллисекунды (> 1000) или секунды
                        return dur < 600 ? dur * 1000L : dur;
                    }
                } catch (Throwable ignored) {
                }
                int vidLen = invokeOptionalInt(video, "getVideoLength");
                if (vidLen > 0) {
                    return vidLen < 600 ? vidLen * 1000L : vidLen;
                }
                try {
                    VideoUrlModel play = video.getPlayAddr();
                    if (play != null) {
                        double d = play.getDuration();
                        if (d > 0) return d < 600.0 ? Math.round(d * 1000.0) : Math.round(d);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return 15_000L;
    }

    static List<String> collectVideoUrls(Aweme aweme) {
        Set<String> urls = new LinkedHashSet<String>();
        try {
            Video video = aweme.getVideo();
            if (video != null) {
                try {
                    addUrlModel(urls, video.getDownloadNoWatermarkAddr());
                } catch (Throwable ignored) {
                }
                try {
                    addUrlModel(urls, video.getDownloadAddr());
                } catch (Throwable ignored) {
                }
                addUrlModel(urls, invokeOptionalUrlModel(video, "getProperPlayAddr"));
                addUrlModel(urls, invokeOptionalUrlModel(video, "getH264PlayAddr"));
                addUrlModel(urls, invokeOptionalUrlModel(video, "getPlayAddrH264"));
                addUrlModel(urls, invokeOptionalUrlModel(video, "getPlayAddrBytevc1"));
                try {
                    addUrlModel(urls, video.getPlayAddr());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<String>(urls);
    }

    private static int invokeOptionalInt(Video video, String name) {
        try {
            Object res = video.getClass().getMethod(name).invoke(video);
            if (res instanceof Number) return ((Number) res).intValue();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static UrlModel invokeOptionalUrlModel(Video video, String name) {
        try {
            Object res = video.getClass().getMethod(name).invoke(video);
            return res instanceof UrlModel ? (UrlModel) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("rawtypes")
    private static void addUrlModel(Set<String> out, UrlModel model) {
        if (model == null) return;
        try {
            List raw = model.getUrlList();
            if (raw == null) return;
            for (Object item : raw) {
                if (item instanceof String && ((String) item).startsWith("http")) {
                    out.add((String) item);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void removeExistingReportActions(List<?> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (isDriggyReportAction(list.get(i))) {
                list.remove(i);
            }
        }
    }

    private static String extractActionKey(Object obj) {
        if (obj == null) return "";
        try {
            Method km = obj.getClass().getMethod("key");
            Object res = km.invoke(obj);
            return res instanceof String ? (String) res : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isDriggyReportAction(Object obj) {
        String key = extractActionKey(obj);
        return ACTION_KEY.equals(key) || ACTION_CHAPTERS_KEY.equals(key);
    }

    private static Object readField(Object target, String name) {
        if (target == null || name == null || name.isEmpty()) return null;
        Class<?> cls = target.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static boolean writeField(Object target, String name, Object value) {
        if (target == null || name == null || name.isEmpty()) return false;
        Class<?> cls = target.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return true;
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    private static int parseIntProp(String key, int fallback) {
        try {
            String v = runtimeProps.getProperty(key, "").trim();
            return v.isEmpty() ? fallback : Integer.parseInt(v);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object resolveEnumConstant(ClassLoader loader, String className, Class<?> fallbackType, String name) {
        try {
            Class<?> enumCls = (className != null && !className.isEmpty())
                    ? Class.forName(className, false, loader)
                    : fallbackType;
            if (enumCls != null && enumCls.isEnum()) {
                return Enum.valueOf((Class<Enum>) enumCls, name);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Context findContextFromArgs(Object[] args) {
        if (args == null) return AppContext.get();
        for (Object arg : args) {
            if (arg instanceof Context) return (Context) arg;
            if (arg instanceof View) return ((View) arg).getContext();
        }
        return AppContext.get();
    }

    private static Activity resolveHostActivity(Context candidate) {
        Activity act = DriggyUiTheme.findActivity(candidate);
        if (act != null && !act.isFinishing() && !act.isDestroyed()) return act;
        act = DriggyUiTheme.findActivity(AppContext.get());
        return (act != null && !act.isFinishing() && !act.isDestroyed()) ? act : null;
    }

    private static String safeString(String s) {
        return s == null ? "" : s.trim();
    }
}
