/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Перехват метода setSeekBarShowType основан на проекте MargyT
 * (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany и авторы MargyT,
 * GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Реализация переписана с нуля для Driggy (отдельный реестр классов/представлений и
 * независимая блокировка двойного лайка IDiggComponentAbility.handleDoubleClick).
 */
package dev.driggy.tiktok;

import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import com.ss.android.ugc.feed.platform.panel.digg.IDiggComponentAbility;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Контроллер плеера: управление отображением шкалы перемотки и защитой от случайного лайка.
 */
public final class PlayerHook {

    private static final int MODE_ALWAYS_SHOWN = 0;

    private static final Map<Object, Integer> VIEW_ORIGINAL_MODES = new WeakHashMap<Object, Integer>();
    private static final ConcurrentHashMap<Class<?>, Method> SETTER_BY_CLASS =
            new ConcurrentHashMap<Class<?>, Method>();

    private PlayerHook() {}

    /** Возвращает {@code true}, если кнопку визуального поиска при паузе нужно скрыть. */
    public static boolean shouldHidePauseSearch() {
        return DriggyConfig.hidePauseSearch();
    }

    public static void setSeekBarShowType(Object controller, int requestedMode) {
        if (controller == null) {
            return;
        }
        synchronized (VIEW_ORIGINAL_MODES) {
            VIEW_ORIGINAL_MODES.put(controller, requestedMode);
        }
        int effectiveMode = DriggyConfig.alwaysSeekbar() ? MODE_ALWAYS_SHOWN : requestedMode;
        applyModeReflective(controller, effectiveMode);
    }

    /**
     * Подавляет лайк по двойному нажатию на видео, оставляя рабочий клик по кнопке сердечка.
     */
    public static void handleDoubleClick(Object ability, MotionEvent event) {
        if (ability == null || DriggyConfig.antiAccidentalLike()) {
            return;
        }
        if (ability instanceof IDiggComponentAbility) {
            try {
                ((IDiggComponentAbility) ability).handleDoubleClick(event);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void refreshAll() {
        final Object[] targets;
        final int[] originalModes;
        synchronized (VIEW_ORIGINAL_MODES) {
            int n = VIEW_ORIGINAL_MODES.size();
            targets = new Object[n];
            originalModes = new int[n];
            int idx = 0;
            for (Map.Entry<Object, Integer> entry : VIEW_ORIGINAL_MODES.entrySet()) {
                targets[idx] = entry.getKey();
                originalModes[idx] = entry.getValue() != null ? entry.getValue() : MODE_ALWAYS_SHOWN;
                idx++;
            }
        }
        final boolean forceVisible = DriggyConfig.alwaysSeekbar();
        final Handler uiHandler = new Handler(Looper.getMainLooper());
        for (int i = 0; i < targets.length; i++) {
            final Object controller = targets[i];
            if (controller == null) continue;
            final int resolvedMode = forceVisible ? MODE_ALWAYS_SHOWN : originalModes[i];
            Runnable update = new Runnable() {
                @Override
                public void run() {
                    applyModeReflective(controller, resolvedMode);
                }
            };
            if (controller instanceof View) {
                ((View) controller).post(update);
            } else {
                uiHandler.post(update);
            }
        }
    }

    private static void applyModeReflective(Object controller, int mode) {
        try {
            Class<?> runtimeClass = controller.getClass();
            Method setter = SETTER_BY_CLASS.get(runtimeClass);
            if (setter == null) {
                setter = runtimeClass.getMethod("setSeekBarShowType", int.class);
                setter.setAccessible(true);
                SETTER_BY_CLASS.putIfAbsent(runtimeClass, setter);
            }
            setter.invoke(controller, mode);
        } catch (Throwable ignored) {
        }
    }
}
