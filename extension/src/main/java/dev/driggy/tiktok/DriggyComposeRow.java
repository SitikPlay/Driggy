/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Идея клонирования строки Compose-настроек DisplayVM и перехвата группы ManagePostsVM
 * основана на проекте MargyT (https://git.narez.xyz/narezany/MargyT), Copyright (C) @narezany
 * и авторы MargyT, GNU GPL-3.0-or-later с дополнительными условиями раздела 7.
 * Реализация адаптера переписана с нуля для Driggy.
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Properties;

/**
 * Мост между нативной строкой Compose в меню настроек TikTok и экраном {@link DriggySettingsActivity}.
 */
public final class DriggyComposeRow {

    private static final String RUNTIME_ASSET = "driggy_runtime.properties";
    private static final String PREF_LAST_CRASH_ATTEMPT = "compose_bridge_pending";
    private static final long ACTIVE_DRAW_WINDOW_MS = 3500L;
    private static final long CLICK_DEBOUNCE_MS = 650L;

    private static final class BridgeSpec {
        final String cellOwnerClass;
        final String stateClass;
        final String painterClass;
        final String cellMethodName;

        BridgeSpec(String cellOwnerClass, String stateClass, String painterClass, String cellMethodName) {
            this.cellOwnerClass = cellOwnerClass;
            this.stateClass = stateClass;
            this.painterClass = painterClass;
            this.cellMethodName = cellMethodName;
        }

        boolean isComplete() {
            return !cellOwnerClass.isEmpty() && !stateClass.isEmpty();
        }
    }

    private static final Object INIT_LOCK = new Object();
    private static volatile BridgeSpec cachedSpec;
    private static volatile Method renderCellMethod;
    private static volatile Object rowStateInstance;
    private static volatile Constructor<?> painterWrapperCtor;
    private static volatile Object kotlinUnitSingleton;

    private static volatile boolean bridgeDisabled;
    private static volatile boolean launchGuardChecked;
    private static volatile long lastRenderedUptimeMs;
    private static volatile long lastLaunchUptimeMs;

    private DriggyComposeRow() {}

    public static String title() {
        return "Driggy";
    }

    public static Object iconPainter() {
        try {
            BridgeSpec spec = ensureSpecLoaded();
            if (spec == null || spec.painterClass.isEmpty()) {
                return null;
            }
            Constructor<?> ctor = painterWrapperCtor;
            if (ctor == null) {
                Class<?> painterCls = Class.forName(spec.painterClass);
                ctor = painterCls.getDeclaredConstructor(Drawable.class);
                ctor.setAccessible(true);
                painterWrapperCtor = ctor;
            }
            return ctor.newInstance(new SettingsRowIconDrawable());
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean wasDrawnRecently() {
        long ts = lastRenderedUptimeMs;
        return ts > 0L && (SystemClock.uptimeMillis() - ts) < ACTIVE_DRAW_WINDOW_MS;
    }

    public static boolean draw(boolean isFirstInGroup, Object composer) {
        if (bridgeDisabled || composer == null) {
            return isFirstInGroup;
        }
        try {
            BridgeSpec spec = ensureSpecLoaded();
            if (spec == null || !spec.isComplete()) {
                bridgeDisabled = true;
                return isFirstInGroup;
            }
            if (!acquireRenderAllowance()) {
                bridgeDisabled = true;
                return isFirstInGroup;
            }

            Object state = ensureRowState(spec);
            Method cellMethod = ensureRenderMethod(spec);
            cellMethod.invoke(null, state, isFirstInGroup, false, composer, 0);
            markRenderSucceeded();
            lastRenderedUptimeMs = SystemClock.uptimeMillis();
            // После отрисовки нашей верхней строки следующий элемент группы больше не первый.
            return false;
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new RuntimeException(cause);
        } catch (Throwable ignored) {
            bridgeDisabled = true;
            return isFirstInGroup;
        }
    }

    public static Object again(final Object state, final boolean isFirst, final boolean isLast, final int changed) {
        try {
            final BridgeSpec spec = ensureSpecLoaded();
            if (spec == null || !spec.isComplete()) {
                return null;
            }
            Class<?> fn2 = Class.forName("kotlin.jvm.functions.Function2");
            return createFunctionalProxy(new Class<?>[]{fn2}, new FunctionAdapter() {
                @Override
                public Object onCall(Object[] args) throws Throwable {
                    if (args != null && args.length == 2) {
                        ensureRenderMethod(spec).invoke(null, state, isFirst, isLast, args[0], changed | 1);
                    }
                    return lookupKotlinUnit();
                }
            });
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------- Инициализация метаданных и адаптеров

    private static BridgeSpec ensureSpecLoaded() {
        BridgeSpec spec = cachedSpec;
        if (spec != null) {
            return spec;
        }
        synchronized (INIT_LOCK) {
            if (cachedSpec != null) {
                return cachedSpec;
            }
            String cell = "", state = "", painter = "", method = "driggyCell";
            Context ctx = AppContext.get();
            if (ctx != null) {
                try (InputStream is = ctx.getAssets().open(RUNTIME_ASSET)) {
                    Properties props = new Properties();
                    props.load(is);
                    cell = props.getProperty("compose.cell", "").trim();
                    state = props.getProperty("compose.state", "").trim();
                    painter = props.getProperty("compose.painter", "").trim();
                    String m = props.getProperty("compose.method", "driggyCell").trim();
                    if (!m.isEmpty()) method = m;
                } catch (Throwable ignored) {
                }
            }
            cachedSpec = new BridgeSpec(cell, state, painter, method);
            return cachedSpec;
        }
    }

    private static Method ensureRenderMethod(BridgeSpec spec) throws Exception {
        Method cached = renderCellMethod;
        if (cached != null) return cached;
        Class<?> owner = Class.forName(spec.cellOwnerClass);
        for (Method m : owner.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && spec.cellMethodName.equals(m.getName())) {
                m.setAccessible(true);
                renderCellMethod = m;
                return m;
            }
        }
        throw new NoSuchMethodException("Cloned Compose cell method missing: " + spec.cellMethodName);
    }

    private static Object ensureRowState(BridgeSpec spec) throws Exception {
        Object cached = rowStateInstance;
        if (cached != null) return cached;

        Class<?> stateCls = Class.forName(spec.stateClass);
        Object instance = instantiateWithDefaultArgs(stateCls);
        if (instance == null) {
            throw new IllegalStateException("Cannot instantiate Compose state " + spec.stateClass);
        }

        Class<?> fn1 = Class.forName("kotlin.jvm.functions.Function1");
        Class<?> fn2 = Class.forName("kotlin.jvm.functions.Function2");
        Object clickAdapter = createFunctionalProxy(new Class<?>[]{fn1, fn2}, new FunctionAdapter() {
            @Override
            public Object onCall(Object[] args) {
                launchDriggySettings(args);
                return lookupKotlinUnit();
            }
        });

        boolean boundFn1 = false;
        for (Field f : stateCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() == fn1) {
                f.setAccessible(true);
                f.set(instance, clickAdapter);
                boundFn1 = true;
            }
        }
        boolean boundAnyCallback = boundFn1;
        if (!boundFn1) {
            for (Field f : stateCls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == fn2) {
                    f.setAccessible(true);
                    f.set(instance, clickAdapter);
                    boundAnyCallback = true;
                }
            }
        }
        if (!boundAnyCallback) {
            throw new NoSuchFieldException("No Kotlin Function1/Function2 field found on " + spec.stateClass);
        }
        rowStateInstance = instance;
        return instance;
    }

    private static Object instantiateWithDefaultArgs(Class<?> cls) {
        Constructor<?>[] ctors = cls.getDeclaredConstructors();
        // Сначала предпочитаем конструктор с минимальным набором ссылочных параметров
        for (Constructor<?> ctor : ctors) {
            ctor.setAccessible(true);
            Class<?>[] paramTypes = ctor.getParameterTypes();
            Object[] args = new Object[paramTypes.length];
            for (int i = 0; i < paramTypes.length; i++) {
                args[i] = defaultValueFor(paramTypes[i]);
            }
            try {
                return ctor.newInstance(args);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object defaultValueFor(Class<?> t) {
        if (!t.isPrimitive()) return null;
        if (t == boolean.class) return Boolean.FALSE;
        if (t == byte.class) return (byte) 0;
        if (t == short.class) return (short) 0;
        if (t == int.class) return 0;
        if (t == long.class) return 0L;
        if (t == float.class) return 0f;
        if (t == double.class) return 0d;
        if (t == char.class) return '\0';
        return null;
    }

    private static void launchDriggySettings(Object[] invokeArgs) {
        try {
            long now = SystemClock.uptimeMillis();
            if (now - lastLaunchUptimeMs < CLICK_DEBOUNCE_MS) {
                return;
            }
            lastLaunchUptimeMs = now;

            Activity hostActivity = DriggySettingsInjector.currentSettingsActivity();
            Context target = hostActivity != null ? hostActivity : findContextFromArgs(invokeArgs);
            if (target == null) {
                target = AppContext.get();
            }
            if (target == null) {
                return;
            }
            if (target instanceof Activity) {
                try {
                    View content = ((Activity) target).getWindow().getDecorView().findViewById(android.R.id.content);
                    if (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0) {
                        DriggyThemeSkin.sampleAndSave(target, ((ViewGroup) content).getChildAt(0));
                    }
                } catch (Throwable ignored) {
                }
            }
            Intent intent = new Intent(target, DriggySettingsActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (!(target instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            target.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    private static Context findContextFromArgs(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof Context) return (Context) arg;
            if (arg == null) continue;
            for (Field f : arg.getClass().getDeclaredFields()) {
                if (!Context.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(arg);
                    if (v instanceof Context) return (Context) v;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private interface FunctionAdapter {
        Object onCall(Object[] args) throws Throwable;
    }

    private static Object createFunctionalProxy(Class<?>[] interfaces, final FunctionAdapter adapter) {
        return Proxy.newProxyInstance(
                interfaces[0].getClassLoader(),
                interfaces,
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String mName = method.getName();
                        if ("invoke".equals(mName)) {
                            return adapter.onCall(args);
                        }
                        if ("hashCode".equals(mName)) return System.identityHashCode(proxy);
                        if ("equals".equals(mName)) return args != null && args.length == 1 && proxy == args[0];
                        if ("toString".equals(mName)) return "DriggyComposeAdapter";
                        return null;
                    }
                }
        );
    }

    private static Object lookupKotlinUnit() {
        Object cached = kotlinUnitSingleton;
        if (cached != null) return cached;
        try {
            Class<?> unitCls = Class.forName("kotlin.Unit");
            Field f = unitCls.getField("INSTANCE");
            kotlinUnitSingleton = f.get(null);
            return kotlinUnitSingleton;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean acquireRenderAllowance() {
        if (launchGuardChecked) return true;
        launchGuardChecked = true;
        Context ctx = AppContext.get();
        if (ctx == null) return false;
        SharedPreferences sp = ctx.getSharedPreferences("driggy_prefs", Context.MODE_PRIVATE);
        int pending = sp.getInt(PREF_LAST_CRASH_ATTEMPT, 0);
        if (pending >= 2) {
            return false;
        }
        sp.edit().putInt(PREF_LAST_CRASH_ATTEMPT, pending + 1).apply();
        return true;
    }

    private static void markRenderSucceeded() {
        Context ctx = AppContext.get();
        if (ctx != null) {
            SharedPreferences sp = ctx.getSharedPreferences("driggy_prefs", Context.MODE_PRIVATE);
            if (sp.contains(PREF_LAST_CRASH_ATTEMPT)) {
                sp.edit().remove(PREF_LAST_CRASH_ATTEMPT).apply();
            }
        }
    }

    private static final class SettingsRowIconDrawable extends Drawable {
        private final int boundsPx;
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path glyphPath = new Path();
        private final Path playPath = new Path();
        private int alpha = 255;
        private ColorFilter filter;

        SettingsRowIconDrawable() {
            Context ctx = AppContext.get();
            float density = ctx != null ? ctx.getResources().getDisplayMetrics().density : 3f;
            this.boundsPx = Math.max(20, Math.round(18f * density));
        }

        @Override public int getIntrinsicWidth() { return boundsPx; }
        @Override public int getIntrinsicHeight() { return boundsPx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width() > 0 ? b.width() : boundsPx;
            float h = b.height() > 0 ? b.height() : boundsPx;
            float s = Math.min(w, h);
            int tone = DriggyThemeSkin.isSystemDark(AppContext.get()) ? 0xFF8E9099 : 0xFF5A5D66;

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStrokeWidth(Math.max(2f, s * 0.115f));
            strokePaint.setColor(tone);
            strokePaint.setAlpha(alpha);
            strokePaint.setColorFilter(filter);

            accentPaint.setStyle(Paint.Style.FILL);
            accentPaint.setColor(tone);
            accentPaint.setAlpha(alpha);
            accentPaint.setColorFilter(filter);

            canvas.save();
            canvas.translate(b.left + (w - s) * 0.5f, b.top + (h - s) * 0.5f);
            glyphPath.reset();
            glyphPath.moveTo(s * 0.24f, s * 0.16f);
            glyphPath.lineTo(s * 0.48f, s * 0.16f);
            glyphPath.cubicTo(s * 0.74f, s * 0.16f, s * 0.85f, s * 0.30f, s * 0.85f, s * 0.50f);
            glyphPath.cubicTo(s * 0.85f, s * 0.70f, s * 0.74f, s * 0.84f, s * 0.48f, s * 0.84f);
            glyphPath.lineTo(s * 0.24f, s * 0.84f);
            glyphPath.close();
            canvas.drawPath(glyphPath, strokePaint);

            playPath.reset();
            playPath.moveTo(s * 0.43f, s * 0.36f);
            playPath.lineTo(s * 0.63f, s * 0.50f);
            playPath.lineTo(s * 0.43f, s * 0.64f);
            playPath.close();
            canvas.drawPath(playPath, accentPaint);
            canvas.restore();
        }

        @Override public void setAlpha(int a) { alpha = Math.max(0, Math.min(255, a)); }
        @Override public void setColorFilter(ColorFilter cf) { filter = cf; }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
