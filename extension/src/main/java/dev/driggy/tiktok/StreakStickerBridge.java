/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Мост к штатному хранилищу и отправке стикеров TikTok ({@code IMStickerApi}).
 * Использует только внутренние методы самого TikTok, без подмены токенов и сетевых API.
 */
final class StreakStickerBridge {

    private static final String TAG = "DriggyStreakStickers";
    private static final String CLS_IM_STICKER_API = "com.ss.android.ugc.aweme.im.sticker.api.IMStickerApi";
    private static final String CLS_STICKER_ITEM = "com.ss.android.ugc.aweme.im.common.model.StickerItem";
    private static final String CLS_SET_STICKER = "com.ss.android.ugc.aweme.im.common.model.SetSticker";
    private static final String ENTER_METHOD_VALUE = "quick_reply_sticker_panel";

    private static final ExecutorService THUMB_EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> MEM_THUMBS = new LruCache<String, Bitmap>(96);

    static final class StickerSetEntry {
        final long setId;
        final String name;
        final List<StickerCandidate> stickers;

        StickerSetEntry(long setId, String name, List<StickerCandidate> stickers) {
            this.setId = setId;
            this.name = name != null && !name.isEmpty() ? name : ("Набор #" + setId);
            this.stickers = stickers != null ? stickers : Collections.<StickerCandidate>emptyList();
        }
    }

    static final class StickerCandidate {
        final StreakStore.SavedSticker saved;
        final Object rawStickerObject;
        final String sourceSection; // "fav", "recent", "set"

        StickerCandidate(StreakStore.SavedSticker saved, Object rawStickerObject, String sourceSection) {
            this.saved = saved;
            this.rawStickerObject = rawStickerObject;
            this.sourceSection = sourceSection;
        }
    }

    static final class StickerCatalog {
        final boolean ok;
        final String error;
        final List<StickerCandidate> favorites;
        final List<StickerCandidate> recents;
        final List<StickerSetEntry> sets;

        StickerCatalog(
                boolean ok,
                String error,
                List<StickerCandidate> favorites,
                List<StickerCandidate> recents,
                List<StickerSetEntry> sets
        ) {
            this.ok = ok;
            this.error = error != null ? error : "";
            this.favorites = favorites != null ? favorites : Collections.<StickerCandidate>emptyList();
            this.recents = recents != null ? recents : Collections.<StickerCandidate>emptyList();
            this.sets = sets != null ? sets : Collections.<StickerSetEntry>emptyList();
        }

        boolean isEmpty() {
            if (!favorites.isEmpty() || !recents.isEmpty()) return false;
            for (StickerSetEntry s : sets) {
                if (!s.stickers.isEmpty()) return false;
            }
            return true;
        }
    }

    enum ResolveStatus {
        AVAILABLE,
        DELETED_FROM_CATALOG,
        UNAVAILABLE_RUNTIME
    }

    static final class ResolvedSticker {
        final ResolveStatus status;
        final Object rawStickerObject;
        final String detail;

        private ResolvedSticker(ResolveStatus status, Object rawStickerObject, String detail) {
            this.status = status;
            this.rawStickerObject = rawStickerObject;
            this.detail = detail != null ? detail : "";
        }

        static ResolvedSticker available(Object raw) {
            return new ResolvedSticker(ResolveStatus.AVAILABLE, raw, "");
        }

        static ResolvedSticker deleted(String detail) {
            return new ResolvedSticker(ResolveStatus.DELETED_FROM_CATALOG, null, detail);
        }

        static ResolvedSticker runtimeUnavailable(String detail) {
            return new ResolvedSticker(ResolveStatus.UNAVAILABLE_RUNTIME, null, detail);
        }
    }

    static final int SEND_CANCELLED = -8;

    interface SendGuard {
        boolean canSend();
    }

    static final class SendResult {
        final boolean success;
        final int errorCode;
        final String errorMessage;

        SendResult(boolean success, int errorCode, String errorMessage) {
            this.success = success;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage != null ? errorMessage : "";
        }

        static SendResult ok() {
            return new SendResult(true, 0, "");
        }

        static SendResult fail(int code, String msg) {
            return new SendResult(false, code, msg);
        }
    }

    interface ThumbCallback {
        void onBitmapLoaded(Bitmap bitmap);
    }

    private StreakStickerBridge() {}

    static StickerCatalog loadCatalog(Context context, boolean forceRefresh) {
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.isReadyForStickerSending()) {
            return new StickerCatalog(
                    false,
                    meta.reason,
                    Collections.<StickerCandidate>emptyList(),
                    Collections.<StickerCandidate>emptyList(),
                    Collections.<StickerSetEntry>emptyList()
            );
        }

        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : StreakStickerBridge.class.getClassLoader();
            ApiHandle handle = resolveStickerApi(cl, meta);
            if (handle == null || handle.repo == null) {
                return new StickerCatalog(
                        false,
                        "Репозиторий стикеров TikTok пока не готов. Откройте любой чат один раз и повторите.",
                        Collections.<StickerCandidate>emptyList(),
                        Collections.<StickerCandidate>emptyList(),
                        Collections.<StickerSetEntry>emptyList()
                );
            }

            if (forceRefresh) {
                invokeMethod3(handle.repo, "refreshFavouriteStickers", boolean.class, true, boolean.class, true, String.class, ENTER_METHOD_VALUE);
                invokeMethod3(handle.repo, "refreshAddedStickerSets", boolean.class, true, boolean.class, true, String.class, ENTER_METHOD_VALUE);
            }

            // Читаем избранное и добавленные наборы из StateFlow с коротким ожиданием завершения refresh.
            Object favFlow = invokeZeroArg(handle.repo, "getFavouriteStickersFlow");
            Object setsFlow = invokeZeroArg(handle.repo, "getAddedStickerSetsFlow");

            FlowResult favRes = awaitListFlow(favFlow, meta.stickerResourceUnwrapMethod, 4200L);
            FlowResult setsRes = awaitListFlow(setsFlow, meta.stickerResourceUnwrapMethod, 4200L);

            List<StickerCandidate> favorites = new ArrayList<StickerCandidate>();
            if (favRes.list != null) {
                for (Object item : favRes.list) {
                    StickerCandidate c = toStickerItemCandidate(item, "fav");
                    if (c != null) favorites.add(c);
                }
            }

            List<StickerCandidate> recents = readRecentStickers(handle.repo, meta);

            List<StickerSetEntry> setEntries = new ArrayList<StickerSetEntry>();
            if (setsRes.list != null && !setsRes.list.isEmpty()) {
                List<Long> setIdsToRefresh = new ArrayList<Long>();
                Map<Long, String> setNames = new LinkedHashMap<Long, String>();
                for (Object setInfo : setsRes.list) {
                    if (setInfo == null) continue;
                    long sid = readLongField(setInfo, "setId", 0L);
                    String name = readStringField(setInfo, "name");
                    if (sid > 0L) {
                        setIdsToRefresh.add(Long.valueOf(sid));
                        setNames.put(Long.valueOf(sid), name);
                    }
                }
                if (forceRefresh && !setIdsToRefresh.isEmpty()) {
                    invokeMethod2(handle.repo, "refreshSetStickers", List.class, setIdsToRefresh, String.class, ENTER_METHOD_VALUE);
                }
                for (Map.Entry<Long, String> e : setNames.entrySet()) {
                    long setId = e.getKey().longValue();
                    Object setFlow = invokeMethod1(handle.repo, "getSetStickersFlow", long.class, Long.valueOf(setId));
                    FlowResult setStickersRes = awaitListFlow(setFlow, meta.stickerResourceUnwrapMethod, 3200L);
                    List<StickerCandidate> items = new ArrayList<StickerCandidate>();
                    if (setStickersRes.list != null) {
                        for (Object ss : setStickersRes.list) {
                            StickerCandidate sc = toSetStickerCandidate(ss);
                            if (sc != null) items.add(sc);
                        }
                    }
                    if (!items.isEmpty()) {
                        setEntries.add(new StickerSetEntry(setId, e.getValue(), items));
                    }
                }
            }

            if (!favRes.loaded && !setsRes.loaded && favorites.isEmpty() && recents.isEmpty() && setEntries.isEmpty()) {
                return new StickerCatalog(
                        false,
                        "Не удалось получить список стикеров (проверьте вход в аккаунт и сеть).",
                        Collections.<StickerCandidate>emptyList(),
                        Collections.<StickerCandidate>emptyList(),
                        Collections.<StickerSetEntry>emptyList()
                );
            }

            return new StickerCatalog(true, "", favorites, recents, setEntries);
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка загрузки каталога стикеров", t);
            return new StickerCatalog(
                    false,
                    "Ошибка чтения стикеров TikTok: " + safeMsg(t),
                    Collections.<StickerCandidate>emptyList(),
                    Collections.<StickerCandidate>emptyList(),
                    Collections.<StickerSetEntry>emptyList()
            );
        }
    }

    /**
     * Проверяет наличие выбранного стикера в актуальном списке избранного или добавленных наборов.
     * Если каталог загрузился штатно и стикера в нём больше нет, возвращает {@link ResolveStatus#DELETED_FROM_CATALOG}.
     */
    static ResolvedSticker resolveLiveStickerForSending(Context context, StreakStore.SavedSticker saved) {
        if (saved == null || saved.stickerId <= 0L) {
            return ResolvedSticker.deleted("Стикер не выбран.");
        }
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.isReadyForStickerSending()) {
            return ResolvedSticker.runtimeUnavailable(meta.reason);
        }

        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : StreakStickerBridge.class.getClassLoader();
            ApiHandle handle = resolveStickerApi(cl, meta);
            if (handle == null || handle.repo == null || handle.msgService == null) {
                return ResolvedSticker.runtimeUnavailable("Сервис стикеров TikTok не инициализирован в этом процессе.");
            }

            if ("item".equals(saved.kind)) {
                invokeMethod3(handle.repo, "refreshFavouriteStickers", boolean.class, true, boolean.class, true, String.class, ENTER_METHOD_VALUE);
                Object favFlow = invokeZeroArg(handle.repo, "getFavouriteStickersFlow");
                FlowResult favRes = awaitListFlow(favFlow, meta.stickerResourceUnwrapMethod, 4200L);

                if (favRes.loaded) {
                    if (favRes.list != null) {
                        for (Object item : favRes.list) {
                            if (matchesStickerItemId(item, saved.stickerId)) {
                                return ResolvedSticker.available(item);
                            }
                        }
                    }
                    // Штатный каталог избранного загрузился без ошибок, но сохранённого стикера больше нет.
                    return ResolvedSticker.deleted("Стикер «" + saved.displayTitle() + "» удалён из избранного.");
                }
                return ResolvedSticker.runtimeUnavailable("Не удалось загрузить избранные стикеры для проверки (сеть/сессия).");
            }

            // Стикер из набора (kind == "set")
            invokeMethod3(handle.repo, "refreshAddedStickerSets", boolean.class, true, boolean.class, true, String.class, ENTER_METHOD_VALUE);
            Object setsFlow = invokeZeroArg(handle.repo, "getAddedStickerSetsFlow");
            FlowResult setsRes = awaitListFlow(setsFlow, meta.stickerResourceUnwrapMethod, 4000L);

            if (!setsRes.loaded) {
                return ResolvedSticker.runtimeUnavailable("Не удалось проверить добавленные наборы стикеров (сеть/сессия).");
            }

            boolean setStillAdded = false;
            if (setsRes.list != null) {
                for (Object info : setsRes.list) {
                    if (readLongField(info, "setId", 0L) == saved.setId) {
                        setStillAdded = true;
                        break;
                    }
                }
            }
            if (!setStillAdded) {
                return ResolvedSticker.deleted("Набор стикеров для «" + saved.displayTitle() + "» был удалён.");
            }

            List<Long> singleSet = Collections.singletonList(Long.valueOf(saved.setId));
            invokeMethod2(handle.repo, "refreshSetStickers", List.class, singleSet, String.class, ENTER_METHOD_VALUE);
            Object setFlow = invokeMethod1(handle.repo, "getSetStickersFlow", long.class, Long.valueOf(saved.setId));
            FlowResult setStickersRes = awaitListFlow(setFlow, meta.stickerResourceUnwrapMethod, 4000L);

            if (!setStickersRes.loaded) {
                return ResolvedSticker.runtimeUnavailable("Не удалось загрузить содержимое набора #" + saved.setId + ".");
            }
            if (setStickersRes.list != null) {
                for (Object ss : setStickersRes.list) {
                    if (readLongField(ss, "stickerId", 0L) == saved.stickerId) {
                        return ResolvedSticker.available(ss);
                    }
                }
            }
            return ResolvedSticker.deleted("Стикер «" + saved.displayTitle() + "» удалён из набора.");
        } catch (Throwable t) {
            Log.w(TAG, "Ошибка проверки доступности стикера", t);
            return ResolvedSticker.runtimeUnavailable("Ошибка проверки стикера: " + safeMsg(t));
        }
    }

    /**
     * Отправляет уже проверенный объект стикера ({@code StickerItem} или {@code SetSticker}) через
     * внутренний {@code IMStickerMessageService} TikTok и дожидается штатного коллбэка.
     */
    static SendResult sendResolvedSticker(Context context, String convId, Object rawSticker, SendGuard guard) {
        if (convId == null || convId.trim().isEmpty() || rawSticker == null) {
            return SendResult.fail(-1, "Пустой идентификатор чата или стикер.");
        }
        Context ctx = context != null ? context.getApplicationContext() : AppContext.get();
        StreakRuntimeMeta meta = StreakRuntimeMeta.load(ctx);
        if (!meta.isReadyForStickerSending()) {
            return SendResult.fail(-2, meta.reason);
        }

        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : StreakStickerBridge.class.getClassLoader();
            ApiHandle handle = resolveStickerApi(cl, meta);
            if (handle == null || handle.msgService == null) {
                return SendResult.fail(-3, "Сервис отправки стикеров TikTok недоступен.");
            }

            Class<?> cbIface = cl.loadClass(meta.stickerCallbackInterface);
            Class<?> enterIface = cl.loadClass(meta.stickerEnterMethodInterface);

            final CountDownLatch latch = new CountDownLatch(1);
            final SendResult[] resultHolder = new SendResult[1];

            Object callbackProxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{cbIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String mName = method.getName();
                            if ("equals".equals(mName)) return Boolean.valueOf(proxy == (args != null && args.length > 0 ? args[0] : null));
                            if ("hashCode".equals(mName)) return Integer.valueOf(System.identityHashCode(proxy));
                            if ("toString".equals(mName)) return "DriggyStickerSendCallback";
                            if (meta.stickerCbSuccessMethod.equals(mName)) {
                                resultHolder[0] = SendResult.ok();
                                latch.countDown();
                            } else if (meta.stickerCbFailMethod.equals(mName)) {
                                Object errObj = (args != null && args.length >= 3) ? args[2] : null;
                                resultHolder[0] = parseImError(errObj);
                                latch.countDown();
                            }
                            return null;
                        }
                    }
            );

            Object enterMethodProxy = Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{enterIface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String mName = method.getName();
                            if ("getValue".equals(mName)) return ENTER_METHOD_VALUE;
                            if ("equals".equals(mName)) return Boolean.valueOf(proxy == (args != null && args.length > 0 ? args[0] : null));
                            if ("hashCode".equals(mName)) return Integer.valueOf(System.identityHashCode(proxy));
                            if ("toString".equals(mName)) return ENTER_METHOD_VALUE;
                            return null;
                        }
                    }
            );

            String rawClsName = rawSticker.getClass().getName();
            final boolean isSetSticker = CLS_SET_STICKER.equals(rawClsName);
            final String targetMethodName = isSetSticker ? meta.stickerSendSetMethod : meta.stickerSendItemMethod;
            final int expectedCount = isSetSticker ? meta.stickerSendSetParamCount : meta.stickerSendItemParamCount;
            final Method sendMethod = findSendMethod(
                    handle.msgService.getClass(),
                    targetMethodName,
                    isSetSticker ? CLS_SET_STICKER : CLS_STICKER_ITEM,
                    expectedCount
            );
            if (sendMethod == null) {
                return SendResult.fail(-4, "Метод отправки стикера " + targetMethodName + " не найден.");
            }

            final Object[] callArgs = buildSendArgs(
                    sendMethod,
                    ctx,
                    callbackProxy,
                    enterMethodProxy,
                    rawSticker,
                    convId
            );

            final Object msgSvcRef = handle.msgService;
            final Throwable[] invokeErr = new Throwable[1];
            // Вызов делаем на главном потоке: часть внутренних SDK-обработчиков TikTok ожидает MainLooper.
            Runnable dispatch = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!guard.canSend()) {
                            resultHolder[0] = SendResult.fail(SEND_CANCELLED, "Отправка отменена");
                            latch.countDown();
                            return;
                        }
                        sendMethod.invoke(msgSvcRef, callArgs);
                    } catch (Throwable t) {
                        invokeErr[0] = t;
                        latch.countDown();
                    }
                }
            };
            MAIN_HANDLER.post(dispatch);
            boolean completed;
            try {
                completed = latch.await(18_000L, TimeUnit.MILLISECONDS);
            } finally {
                MAIN_HANDLER.removeCallbacks(dispatch);
            }
            if (invokeErr[0] != null) {
                return SendResult.fail(-5, "Исключение отправки: " + safeMsg(invokeErr[0]));
            }
            if (!completed) {
                return SendResult.fail(-6, "Истекло время ожидания ответа TikTok при отправке (18с).");
            }
            return resultHolder[0] != null
                    ? resultHolder[0]
                    : SendResult.fail(-7, "Пустой результат коллбэка отправки.");
        } catch (Throwable t) {
            Log.e(TAG, "Сбой sendResolvedSticker для " + convId, t);
            return SendResult.fail(-8, safeMsg(t));
        }
    }

    /**
     * Загружает миниатюру стикера по URL, уже прикреплённому к модели стикера TikTok, и кэширует локально.
     */
    static void loadThumbnailAsync(Context context, final String url, final ThumbCallback callback) {
        if (callback == null) return;
        if (url == null || url.trim().isEmpty()) {
            MAIN_HANDLER.post(new Runnable() {
                @Override
                public void run() {
                    callback.onBitmapLoaded(null);
                }
            });
            return;
        }
        final Bitmap cached = MEM_THUMBS.get(url);
        if (cached != null && !cached.isRecycled()) {
            MAIN_HANDLER.post(new Runnable() {
                @Override
                public void run() {
                    callback.onBitmapLoaded(cached);
                }
            });
            return;
        }
        final Context appCtx = context != null ? context.getApplicationContext() : AppContext.get();
        THUMB_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap loaded = null;
                try {
                    File cacheFile = thumbCacheFile(appCtx, url);
                    if (cacheFile != null && cacheFile.isFile() && cacheFile.length() > 64) {
                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                        loaded = BitmapFactory.decodeFile(cacheFile.getAbsolutePath(), opts);
                    }
                    if (loaded == null) {
                        byte[] raw = BadgeSyncClient.downloadBytesDirect(appCtx, url, 2 * 1024 * 1024);
                        if (raw != null && raw.length > 32) {
                            Bitmap decoded = decodeScaledBitmap(raw, 144);
                            if (decoded != null) {
                                loaded = decoded;
                                if (cacheFile != null) {
                                    savePngQuietly(cacheFile, decoded);
                                }
                            }
                        }
                    }
                    if (loaded != null) {
                        MEM_THUMBS.put(url, loaded);
                    }
                } catch (Throwable ignored) {
                }
                final Bitmap out = loaded;
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onBitmapLoaded(out);
                    }
                });
            }
        });
    }

    private static final class ApiHandle {
        final Object api;
        final Object storeService;
        final Object repo;
        final Object msgService;

        ApiHandle(Object api, Object storeService, Object repo, Object msgService) {
            this.api = api;
            this.storeService = storeService;
            this.repo = repo;
            this.msgService = msgService;
        }
    }

    private static ApiHandle resolveStickerApi(ClassLoader cl, StreakRuntimeMeta meta) {
        Object api = StreakInspector.resolveCompanionSingleton(
                cl, CLS_IM_STICKER_API, meta.stickerCompanionField, meta.stickerCompanionGetter
        );
        ApiHandle h = inspectApiHandle(cl, api, meta);
        if (!isRealHandle(h) && !meta.stickerCompanionAltGetter.isEmpty()) {
            Object alt = StreakInspector.resolveCompanionSingleton(
                    cl, CLS_IM_STICKER_API, meta.stickerCompanionField, meta.stickerCompanionAltGetter
            );
            ApiHandle altH = inspectApiHandle(cl, alt, meta);
            if (isRealHandle(altH)) {
                return altH;
            }
        }
        if (!isRealHandle(h)) {
            try {
                Class<?> basicCls = cl.loadClass("com.ss.android.ugc.aweme.im.sticker.basic.provider.BasicIMStickerImpl");
                Object direct = basicCls.getDeclaredConstructor().newInstance();
                ApiHandle directH = inspectApiHandle(cl, direct, meta);
                if (isRealHandle(directH)) {
                    return directH;
                }
            } catch (Throwable ignored) {
            }
        }
        return h;
    }

    private static boolean isRealHandle(ApiHandle h) {
        return h != null && h.repo != null && h.msgService != null
                && invokeZeroArg(h.repo, "getFavouriteStickersFlow") != null;
    }

    private static ApiHandle inspectApiHandle(ClassLoader cl, Object api, StreakRuntimeMeta meta) {
        if (api == null) return null;
        Object storeSvc = invokeZeroArg(api, "getImStickerStoreService");
        Object msgSvc = invokeZeroArg(api, "getImStickerMessageService");
        Object repo = storeSvc != null ? invokeZeroArg(storeSvc, meta.stickerStoreToRepoMethod) : null;
        // Если IStickerApiProviderService ещё не инициализирован, repo может быть заглушкой с null StateFlow.
        if (repo == null || invokeZeroArg(repo, "getFavouriteStickersFlow") == null) {
            try {
                Class<?> provCls = cl.loadClass("com.ss.android.ugc.aweme.im.sticker.basic.provider.BasicStickerApiProviderService");
                Object prov = provCls.getDeclaredConstructor().newInstance();
                Object realRepo = invokeZeroArg(prov, "getStickerRepository");
                if (realRepo != null && invokeZeroArg(realRepo, "getFavouriteStickersFlow") != null) {
                    repo = realRepo;
                }
            } catch (Throwable ignored) {
            }
        }
        return new ApiHandle(api, storeSvc, repo, msgSvc);
    }

    private static final class FlowResult {
        final boolean loaded;
        final List<?> list;

        FlowResult(boolean loaded, List<?> list) {
            this.loaded = loaded;
            this.list = list;
        }
    }

    private static FlowResult awaitListFlow(Object stateFlow, String unwrapMethod, long timeoutMs) {
        if (stateFlow == null || unwrapMethod == null || unwrapMethod.isEmpty()) {
            return new FlowResult(false, null);
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            Object resource = invokeZeroArg(stateFlow, "getValue");
            if (resource != null) {
                if (isErrorResource(resource)) {
                    return new FlowResult(false, null);
                }
                Object unwrapped = invokeZeroArg(resource, unwrapMethod);
                if (unwrapped instanceof List) {
                    return new FlowResult(true, (List<?>) unwrapped);
                }
                if (unwrapped != null) {
                    return new FlowResult(true, Collections.emptyList());
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                return new FlowResult(false, null);
            }
            try {
                Thread.sleep(120L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return new FlowResult(false, null);
            }
        }
    }

    private static boolean isErrorResource(Object resource) {
        try {
            for (Field f : resource.getClass().getDeclaredFields()) {
                if (Throwable.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    if (f.get(resource) != null) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        String s = String.valueOf(resource);
        return s.startsWith("Error(") || s.contains("exception=");
    }

    private static List<StickerCandidate> readRecentStickers(Object repo, StreakRuntimeMeta meta) {
        if (repo == null || meta.stickerRecentHolderField.isEmpty() || meta.stickerRecentFlowField.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            Object holder = StreakInspector.readFieldValue(repo, meta.stickerRecentHolderField);
            Object flow = holder != null ? StreakInspector.readFieldValue(holder, meta.stickerRecentFlowField) : null;
            Object val = flow != null ? invokeZeroArg(flow, "getValue") : null;
            if (!(val instanceof List)) return Collections.emptyList();
            List<StickerCandidate> out = new ArrayList<StickerCandidate>();
            for (Object item : (List<?>) val) {
                StickerCandidate c = toStickerItemCandidate(item, "recent");
                if (c != null) out.add(c);
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static StickerCandidate toStickerItemCandidate(Object stickerItem, String section) {
        if (stickerItem == null) return null;
        Object base = StreakInspector.readFieldValue(stickerItem, "stickerBase");
        if (base == null) return null;
        long sid = readLongField(base, "id", 0L);
        if (sid <= 0L) return null;
        long setId = readLongField(stickerItem, "setId", 0L);
        int sType = readIntField(base, "stickerType", 1);
        String title = readStringField(base, "title");
        Object thumb = StreakInspector.readFieldValue(base, "thumbnail");
        Object img = StreakInspector.readFieldValue(base, "image");
        Object chosen = thumb != null ? thumb : img;
        String uri = chosen != null ? readStringField(chosen, "uri") : "";
        String url = firstHttpUrl(chosen != null ? StreakInspector.readFieldValue(chosen, "urlList") : null);
        if (url.isEmpty() && img != null && img != thumb) {
            url = firstHttpUrl(StreakInspector.readFieldValue(img, "urlList"));
        }
        int w = chosen != null ? readIntField(chosen, "width", 0) : 0;
        int h = chosen != null ? readIntField(chosen, "height", 0) : 0;
        String imgType = chosen != null ? readStringField(chosen, "imageType") : "";
        StreakStore.SavedSticker saved = new StreakStore.SavedSticker(
                "item", sid, setId, sType, title, uri, url, w, h, imgType
        );
        return new StickerCandidate(saved, stickerItem, section);
    }

    private static StickerCandidate toSetStickerCandidate(Object setSticker) {
        if (setSticker == null) return null;
        long sid = readLongField(setSticker, "stickerId", 0L);
        long setId = readLongField(setSticker, "setId", 0L);
        if (sid <= 0L) return null;
        int sType = readIntField(setSticker, "stickerType", 1);
        String name = readStringField(setSticker, "name");
        Object staticStruct = StreakInspector.readFieldValue(setSticker, "staticUrl");
        Object animStruct = StreakInspector.readFieldValue(setSticker, "animateUrl");
        Object struct = staticStruct != null ? staticStruct : animStruct;
        String uri = struct != null ? readStringField(struct, "uri") : "";
        String url = extractUrlFromStickerUrlStruct(staticStruct);
        if (url.isEmpty() && animStruct != null) {
            url = extractUrlFromStickerUrlStruct(animStruct);
        }
        StreakStore.SavedSticker saved = new StreakStore.SavedSticker(
                "set", sid, setId, sType, name, uri, url, 0, 0, ""
        );
        return new StickerCandidate(saved, setSticker, "set");
    }

    private static String extractUrlFromStickerUrlStruct(Object struct) {
        if (struct == null) return "";
        String[] fields = {"midResolutionUrl", "lowResolutionUrl", "highResolutionUrl"};
        for (String f : fields) {
            Object urlModel = StreakInspector.readFieldValue(struct, f);
            if (urlModel == null) continue;
            Object urls = invokeZeroArg(urlModel, "getUrlList");
            if (urls == null) urls = StreakInspector.readFieldValue(urlModel, "urlList");
            String found = firstHttpUrl(urls);
            if (!found.isEmpty()) return found;
        }
        return "";
    }

    private static String firstHttpUrl(Object urlListObj) {
        if (!(urlListObj instanceof List)) return "";
        for (Object item : (List<?>) urlListObj) {
            if (item instanceof String) {
                String s = ((String) item).trim();
                if (s.startsWith("https://") || s.startsWith("http://")) {
                    return s;
                }
            }
        }
        return "";
    }

    private static boolean matchesStickerItemId(Object stickerItem, long targetId) {
        if (stickerItem == null || targetId <= 0L) return false;
        Object base = StreakInspector.readFieldValue(stickerItem, "stickerBase");
        return base != null && readLongField(base, "id", 0L) == targetId;
    }

    private static Method findSendMethod(
            Class<?> cls,
            String methodName,
            String stickerParamClassName,
            int preferredParamCount
    ) {
        Method fallback = null;
        for (Method m : cls.getMethods()) {
            if (!methodName.equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length < 10) continue;
            if (!Context.class.isAssignableFrom(pt[0])) continue;
            if (pt.length == preferredParamCount) {
                for (Class<?> c : pt) {
                    if (stickerParamClassName.equals(c.getName())) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            }
            if (fallback == null) fallback = m;
        }
        if (fallback != null) fallback.setAccessible(true);
        return fallback;
    }

    private static Object[] buildSendArgs(
            Method sendMethod,
            Context ctx,
            Object callbackProxy,
            Object enterMethodProxy,
            Object rawSticker,
            String convId
    ) {
        Class<?>[] pt = sendMethod.getParameterTypes();
        Object[] args = new Object[pt.length];
        for (int i = 0; i < pt.length; i++) {
            Class<?> p = pt[i];
            if (i == 0) {
                args[i] = ctx;
            } else if (i == 1) {
                args[i] = callbackProxy;
            } else if (i == 3) {
                args[i] = enterMethodProxy;
            } else if (i == 4) {
                args[i] = rawSticker;
            } else if (p == String.class) {
                args[i] = convId;
            } else if (p == boolean.class) {
                args[i] = Boolean.FALSE;
            } else if (p == int.class) {
                args[i] = Integer.valueOf(0);
            } else if (p == long.class) {
                args[i] = Long.valueOf(0L);
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    private static SendResult parseImError(Object errObj) {
        if (errObj == null) return SendResult.fail(-10, "Ошибка отправки без деталей.");
        int code = -10;
        String statusMsg = "";
        String checkMsg = "";
        try {
            Object c = invokeZeroArg(errObj, "getCode");
            if (c instanceof Number) code = ((Number) c).intValue();
            Object sm = invokeZeroArg(errObj, "getStatusMsg");
            if (sm instanceof String) statusMsg = ((String) sm).trim();
            Object cm = invokeZeroArg(errObj, "getCheckMsg");
            if (cm instanceof String) checkMsg = ((String) cm).trim();
        } catch (Throwable ignored) {
        }
        StringBuilder sb = new StringBuilder();
        if (!checkMsg.isEmpty()) sb.append(checkMsg);
        if (!statusMsg.isEmpty()) {
            if (sb.length() > 0) sb.append(" — ");
            sb.append(statusMsg);
        }
        if (sb.length() == 0) {
            sb.append("код ").append(code);
        } else {
            sb.append(" (код ").append(code).append(")");
        }
        return SendResult.fail(code, sb.toString());
    }

    private static File thumbCacheFile(Context ctx, String url) {
        if (ctx == null || url == null) return null;
        try {
            File dir = new File(ctx.getCacheDir(), "driggy_sticker_thumbs");
            if (!dir.exists() && !dir.mkdirs()) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(url.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(24);
            for (int i = 0; i < Math.min(12, dig.length); i++) {
                hex.append(String.format(Locale.US, "%02x", Integer.valueOf(dig[i] & 0xff)));
            }
            return new File(dir, hex + ".png");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeScaledBitmap(byte[] raw, int maxDim) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while ((bounds.outWidth / sample) > maxDim * 2 || (bounds.outHeight / sample) > maxDim * 2) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
    }

    private static void savePngQuietly(File target, Bitmap bmp) {
        try (FileOutputStream fos = new FileOutputStream(target)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 92, fos);
        } catch (Throwable ignored) {
        }
    }

    private static Object invokeZeroArg(Object target, String name) {
        if (target == null || name == null || name.isEmpty()) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeMethod1(Object target, String name, Class<?> p0, Object a0) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name, p0);
            m.setAccessible(true);
            return m.invoke(target, a0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeMethod2(Object target, String name, Class<?> p0, Object a0, Class<?> p1, Object a1) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name, p0, p1);
            m.setAccessible(true);
            return m.invoke(target, a0, a1);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeMethod3(
            Object target,
            String name,
            Class<?> p0,
            Object a0,
            Class<?> p1,
            Object a1,
            Class<?> p2,
            Object a2
    ) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name, p0, p1, p2);
            m.setAccessible(true);
            return m.invoke(target, a0, a1, a2);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readStringField(Object obj, String field) {
        Object v = StreakInspector.readFieldValue(obj, field);
        return v instanceof String ? (String) v : "";
    }

    private static long readLongField(Object obj, String field, long def) {
        Object v = StreakInspector.readFieldValue(obj, field);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static int readIntField(Object obj, String field, int def) {
        Object v = StreakInspector.readFieldValue(obj, field);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private static String safeMsg(Throwable t) {
        String m = t != null ? t.getMessage() : null;
        return m != null && !m.trim().isEmpty() ? m.trim() : (t != null ? t.getClass().getSimpleName() : "unknown");
    }
}
