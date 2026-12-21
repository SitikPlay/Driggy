/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Перехватывает голосовой поиск TikTok и заменяет его на окно распознавания
 * русской речи через серверный Gemini Audio ({@code POST /v1/voice/transcribe}).
 */
public final class VoiceSearchHook {

    private static final String TAG = "DriggyVoiceSearch";
    private static final int REQ_RECORD_AUDIO = 4812;
    private static final long MAX_RECORD_MS = 12_000L;
    private static final ExecutorService ASR_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean SHEET_OPEN = new AtomicBoolean(false);

    private VoiceSearchHook() {}

    public static Boolean forcedIsVoiceEnabled() {
        return DriggyConfig.russianVoiceSearch() ? Boolean.TRUE : null;
    }

    /**
     * Вызывается из байткод-патча {@code VoiceSearchPatch} вместо запуска штатного VoiceSearch.
     * Возвращает {@code true}, если запуск перехвачен Driggy, или {@code false} для штатного поведения.
     */
    public static boolean onStartVoiceSearch(
            final Object activityObj,
            final Object fragmentObj,
            final Object callbackObj,
            final String source
    ) {
        if (!DriggyConfig.russianVoiceSearch()) {
            return false;
        }
        final Activity host = resolveHostActivity(activityObj);
        if (host == null || host.isFinishing() || host.isDestroyed()) {
            return false;
        }
        if (!DriggyConfig.consentVoiceSearch()) {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    DriggyUiTheme.showConsentDialog(
                            host,
                            DriggyUiTheme.IconKind.MIC,
                            "Голосовой поиск на русском",
                            "Запись вашего голоса (до 12 секунд) отправляется через сервер Driggy в сервис Google для распознавания речи. На сервере Driggy запись не сохраняется",
                            new Runnable() {
                                @Override
                                public void run() {
                                    DriggyConfig.setConsent(DriggyConfig.KEY_CONSENT_VOICE_SEARCH, true);
                                    onStartVoiceSearch(activityObj, fragmentObj, callbackObj, source);
                                }
                            },
                            new Runnable() {
                                @Override
                                public void run() {
                                    DriggyConfig.setBool(DriggyConfig.KEY_RUSSIAN_VOICE_SEARCH, false);
                                    DriggyUiTheme.showSnackbar(host, "Обычный голосовой поиск включён. Нажмите значок микрофона ещё раз.");
                                }
                            }
                    );
                }
            });
            return true;
        }
        if (Build.VERSION.SDK_INT >= 23
                && host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try {
                host.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            } catch (Throwable t) {
                Log.w(TAG, "Не удалось запросить разрешение RECORD_AUDIO", t);
            }
            DriggyUiTheme.showSnackbar(
                    host,
                    "Разрешите доступ к микрофону и снова нажмите голосовой поиск"
            );
            return true;
        }

        if (!SHEET_OPEN.compareAndSet(false, true)) {
            return true;
        }

        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (host.isFinishing() || host.isDestroyed()) {
                    SHEET_OPEN.set(false);
                    return;
                }
                showVoiceSheet(host, fragmentObj, callbackObj);
            }
        });
        return true;
    }

    private static void showVoiceSheet(
            final Activity host,
            final Object fragmentObj,
            final Object callbackObj
    ) {
        final DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(host);
        final Handler ui = new Handler(Looper.getMainLooper());
        final File outFile = new File(host.getCacheDir(), "driggy_voice_query.m4a");

        final LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(0, dp(host, 4), 0, dp(host, 4));

        final View micEmblem = DriggyUiTheme.makeIconBadge(
                host,
                spec,
                DriggyUiTheme.IconKind.MIC,
                spec.primaryContainer,
                spec.onPrimaryContainer,
                spec.standard ? 56 : 76
        );
        LinearLayout.LayoutParams emLp = new LinearLayout.LayoutParams(
                dp(host, spec.standard ? 56 : 76), dp(host, spec.standard ? 56 : 76));
        emLp.bottomMargin = dp(host, 14);
        body.addView(micEmblem, emLp);

        final TextView statusTv = new TextView(host);
        statusTv.setText("Слушаю... говорите по-русски");
        statusTv.setTextColor(spec.text);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        statusTv.setGravity(Gravity.CENTER_HORIZONTAL);
        body.addView(statusTv);

        final TextView timerTv = new TextView(host);
        timerTv.setText("0.0 / 12.0 сек");
        timerTv.setTextColor(spec.mutedText);
        timerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        timerTv.setPadding(0, dp(host, 4), 0, dp(host, 12));
        body.addView(timerTv);

        final ProgressBar spinner = new ProgressBar(host);
        spinner.setVisibility(View.GONE);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(host, 28), dp(host, 28));
        spLp.bottomMargin = dp(host, 10);
        body.addView(spinner, spLp);

        final LinearLayout actions = new LinearLayout(host);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(host, 4);

        final TextView cancelBtn = DriggyUiTheme.makeTonalButton(host, spec, "Отмена", null);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.rightMargin = dp(host, 8);
        actions.addView(cancelBtn, cLp);

        final TextView searchBtn = DriggyUiTheme.makePrimaryButton(host, spec, "Найти", null);
        actions.addView(searchBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(actions, actLp);

        final Dialog dialog = DriggyUiTheme.showBottomSheet(host, spec, "Голосовой поиск Driggy", body);
        if (dialog == null) {
            SHEET_OPEN.set(false);
            return;
        }

        final MediaRecorder[] recorderRef = new MediaRecorder[1];
        final AtomicBoolean recording = new AtomicBoolean(false);
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicBoolean submitting = new AtomicBoolean(false);
        final long[] startedAtMs = new long[]{SystemClock.uptimeMillis()};
        final Runnable[] tickerHolder = new Runnable[1];

        final Runnable stopRecorderQuietly = new Runnable() {
            @Override
            public void run() {
                ui.removeCallbacks(tickerHolder[0]);
                MediaRecorder rec = recorderRef[0];
                recorderRef[0] = null;
                recording.set(false);
                if (rec != null) {
                    try {
                        rec.stop();
                    } catch (Throwable ignored) {
                    }
                    try {
                        rec.reset();
                    } catch (Throwable ignored) {
                    }
                    try {
                        rec.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        };

        final Runnable startCapture = new Runnable() {
            @Override
            public void run() {
                if (closed.get()) return;
                stopRecorderQuietly.run();
                if (outFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                }
                try {
                    MediaRecorder mr = new MediaRecorder();
                    mr.setAudioSource(MediaRecorder.AudioSource.MIC);
                    mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                    mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                    mr.setAudioSamplingRate(16_000);
                    mr.setAudioEncodingBitRate(32_000);
                    mr.setAudioChannels(1);
                    mr.setOutputFile(outFile.getAbsolutePath());
                    mr.prepare();
                    mr.start();
                    recorderRef[0] = mr;
                    recording.set(true);
                    submitting.set(false);
                    startedAtMs[0] = SystemClock.uptimeMillis();
                    spinner.setVisibility(View.GONE);
                    searchBtn.setText("Найти");
                    searchBtn.setEnabled(true);
                    statusTv.setText("Слушаю... говорите по-русски");
                    ui.postDelayed(tickerHolder[0], 90L);
                } catch (Throwable t) {
                    Log.w(TAG, "Ошибка запуска записи микрофона", t);
                    statusTv.setText("Не удалось включить микрофон");
                    micEmblem.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                    searchBtn.setText("Повторить");
                    searchBtn.setEnabled(true);
                }
            }
        };

        final Runnable submitAudio = new Runnable() {
            @Override
            public void run() {
                if (closed.get() || !submitting.compareAndSet(false, true)) return;
                stopRecorderQuietly.run();
                micEmblem.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                statusTv.setText("Gemini распознаёт речь...");
                spinner.setVisibility(View.VISIBLE);
                searchBtn.setEnabled(false);

                final byte[] audioBytes = readAndDeleteFile(outFile);
                if (audioBytes == null || audioBytes.length < 160) {
                    submitting.set(false);
                    spinner.setVisibility(View.GONE);
                    statusTv.setText("Запись слишком короткая — попробуйте снова");
                    searchBtn.setText("Повторить");
                    searchBtn.setEnabled(true);
                    return;
                }

                ASR_EXECUTOR.execute(new Runnable() {
                    @Override
                    public void run() {
                        final AdAiClient.VoiceTranscribeResult res =
                                AdAiClient.transcribeAudioSync(audioBytes, "audio/mp4", "ru-RU");
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (closed.get() || host.isFinishing() || host.isDestroyed()) return;
                                submitting.set(false);
                                spinner.setVisibility(View.GONE);
                                if (res.ok && !res.query.isEmpty()) {
                                    dialog.dismiss();
                                    deliverVoiceResult(host, fragmentObj, callbackObj, res.query);
                                    return;
                                }
                                String errMsg = !res.errorMessage.isEmpty()
                                        ? res.errorMessage
                                        : "Речь не распознана — нажмите «Повторить» и скажите громче";
                                statusTv.setText(errMsg);
                                searchBtn.setText("Повторить");
                                searchBtn.setEnabled(true);
                            }
                        });
                    }
                });
            }
        };

        tickerHolder[0] = new Runnable() {
            @Override
            public void run() {
                if (closed.get() || !recording.get()) return;
                long elapsed = Math.max(0L, SystemClock.uptimeMillis() - startedAtMs[0]);
                timerTv.setText(String.format(Locale.US, "%.1f / 12.0 с", elapsed / 1000.0));
                int amp = 0;
                MediaRecorder mr = recorderRef[0];
                if (mr != null) {
                    try {
                        amp = mr.getMaxAmplitude();
                    } catch (Throwable ignored) {
                    }
                }
                float boost = Math.min(0.24f, (amp / 18_000f) * 0.24f);
                micEmblem.animate().scaleX(1f + boost).scaleY(1f + boost).setDuration(85L).start();

                if (elapsed >= MAX_RECORD_MS) {
                    submitAudio.run();
                } else {
                    ui.postDelayed(this, 90L);
                }
            }
        };

        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (submitting.get()) return;
                if (recording.get()) {
                    submitAudio.run();
                } else {
                    startCapture.run();
                }
            }
        });

        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                invokeDismissCallback(callbackObj);
            }
        });

        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                closed.set(true);
                stopRecorderQuietly.run();
                if (outFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                }
                SHEET_OPEN.set(false);
            }
        });

        startCapture.run();
    }

    private static void deliverVoiceResult(Activity host, Object fragmentObj, Object callbackObj, String query) {
        if (query == null || query.trim().isEmpty()) return;
        String cleanQuery = query.trim();

        boolean delivered = false;
        if (callbackObj != null) {
            try {
                Method targetMethod = null;
                for (Method m : callbackObj.getClass().getMethods()) {
                    if (m.getParameterTypes().length == 1
                            && m.getReturnType() == void.class
                            && !m.getParameterTypes()[0].isPrimitive()
                            && !m.getName().equals("wait")
                            && m.getParameterTypes()[0] != Object.class) {
                        targetMethod = m;
                        break;
                    }
                }
                if (targetMethod != null) {
                    Class<?> paramCls = targetMethod.getParameterTypes()[0];
                    Constructor<?> ctor = paramCls.getConstructor(
                            String.class, String.class, int.class, String.class);
                    Object payload = ctor.newInstance(cleanQuery, "", 0, "");
                    targetMethod.invoke(callbackObj, payload);
                    delivered = true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Не удалось передать результат через LX/1Bcn", t);
            }
        }

        if (!delivered && fragmentObj != null) {
            try {
                Method editGetter = null;
                for (String name : new String[]{"jZ", "YY", "XK"}) {
                    try {
                        Method cand = fragmentObj.getClass().getMethod(name);
                        if (EditText.class.isAssignableFrom(cand.getReturnType())) {
                            editGetter = cand;
                            break;
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                if (editGetter == null) {
                    for (Method m : fragmentObj.getClass().getMethods()) {
                        if (m.getParameterTypes().length == 0
                                && EditText.class.isAssignableFrom(m.getReturnType())) {
                            editGetter = m;
                            break;
                        }
                    }
                }
                if (editGetter != null) {
                    Object editObj = editGetter.invoke(fragmentObj);
                    if (editObj instanceof EditText) {
                        EditText et = (EditText) editObj;
                        et.setText(cleanQuery);
                        Editable ed = et.getText();
                        if (ed != null) et.setSelection(ed.length());
                        delivered = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (!delivered) {
            DriggyUiTheme.showSnackbar(host, "Распознано: " + cleanQuery);
        }
    }

    private static void invokeDismissCallback(Object callbackObj) {
        if (callbackObj == null) return;
        try {
            callbackObj.getClass().getMethod("onDismiss").invoke(callbackObj);
        } catch (Throwable ignored) {
        }
    }

    private static byte[] readAndDeleteFile(File file) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16_384);
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Activity resolveHostActivity(Object candidate) {
        if (candidate instanceof Activity) {
            Activity a = (Activity) candidate;
            if (!a.isFinishing() && !a.isDestroyed()) return a;
        }
        return DriggySettingsInjector.currentTopActivity();
    }

    private static int dp(Activity act, int dp) {
        return Math.round(dp * act.getResources().getDisplayMetrics().density);
    }
}
