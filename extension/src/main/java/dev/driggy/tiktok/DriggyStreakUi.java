/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Экран «Огоньки» и его диалоги, целиком построенные через слой тем {@link DriggyUiTheme}.
 */
final class DriggyStreakUi {

    private static final ExecutorService UI_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String CONSENT_TEXT =
            "Driggy будет сам отправлять выбранный стикер во все личные чаты, где сейчас есть огонёк (кроме тех, что вы отключите), один раз в сутки.";

    private DriggyStreakUi() {}

    static void buildPage(
            final Activity activity,
            final LinearLayout content,
            final Runnable rebuildHostPage
    ) {
        final DriggyUiTheme.Spec spec = DriggyUiTheme.resolve(activity);
        final StreakRuntimeMeta meta = StreakRuntimeMeta.load(activity);

        if (!meta.supported) {
            content.addView(DriggyUiTheme.makeBanner(
                    activity,
                    spec,
                    DriggyUiTheme.BannerKind.DANGER,
                    "Функция «Огоньки» недоступна на этой версии TikTok",
                    meta.reason
            ));
            return;
        }

        LinearLayout loadingCard = DriggyUiTheme.makeCard(activity, spec, 16, 16);
        LinearLayout loadingRow = new LinearLayout(activity);
        loadingRow.setOrientation(LinearLayout.HORIZONTAL);
        loadingRow.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar spinner = new ProgressBar(activity);
        spinner.setIndeterminate(true);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(activity, 22), dp(activity, 22));
        spLp.rightMargin = dp(activity, 12);
        loadingRow.addView(spinner, spLp);

        TextView loadingText = new TextView(activity);
        loadingText.setText("Загрузка активных огоньков…");
        loadingText.setTextColor(spec.text);
        loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        loadingRow.addView(loadingText);
        loadingCard.addView(loadingRow);
        content.addView(loadingCard);

        UI_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                final StreakInspector.Snapshot snap = StreakInspector.inspect(activity);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        content.removeAllViews();
                        renderSnapshot(activity, spec, content, snap, rebuildHostPage);
                    }
                });
            }
        });
    }

    private static void renderSnapshot(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final LinearLayout content,
            final StreakInspector.Snapshot snap,
            final Runnable rebuildHostPage
    ) {
        if (!snap.supported) {
            content.addView(DriggyUiTheme.makeBanner(
                    activity,
                    spec,
                    DriggyUiTheme.BannerKind.DANGER,
                    "Огоньки отключены",
                    snap.unsupportedReason
            ));
            return;
        }

        final boolean autoEnabled = StreakStore.isAutoEnabled(activity);
        final StreakStore.SavedSticker globalSticker = StreakStore.getGlobalSticker(activity);
        final boolean globalUnavailable = StreakStore.isStickerMarkedUnavailable(activity, globalSticker);

        if (!StreakNotifier.canPostNotifications(activity)) {
            LinearLayout permBanner = DriggyUiTheme.makeBanner(
                    activity,
                    spec,
                    DriggyUiTheme.BannerKind.WARNING,
                    "Уведомления выключены",
                    "Разрешите уведомления в настройках Android для гарантийного напоминания «Огонёк скоро погаснет»."
            );
            TextView openPermBtn = DriggyUiTheme.makeTonalButton(activity, spec, "Настройки уведомлений", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        Intent intent;
                        if (Build.VERSION.SDK_INT >= 26) {
                            intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                            intent.putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                        } else {
                            intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", activity.getPackageName(), null));
                        }
                        activity.startActivity(intent);
                    } catch (Throwable ignored) {
                        DriggyUiTheme.showSnackbar(activity, "Откройте настройки уведомлений в системе.");
                    }
                }
            });
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            btnLp.topMargin = dp(activity, 8);
            permBanner.addView(openPermBtn, btnLp);
            content.addView(permBanner);
        }

        if (globalSticker != null && globalUnavailable) {
            content.addView(DriggyUiTheme.makeBanner(
                    activity,
                    spec,
                    DriggyUiTheme.BannerKind.DANGER,
                    "Выбранный стикер удалён",
                    "«" + globalSticker.displayTitle() + "» больше недоступен — выберите новый стикер, отправка остановлена."
            ));
        }

        // 1. Чистая сгруппированная секция управления: Автопродление, Время (внутренние часы Android), Стикер
        buildControlGroup(activity, spec, content, snap, autoEnabled, globalSticker, globalUnavailable, rebuildHostPage);

        // 2. Панель быстрых действий
        buildActionButtonsRow(activity, spec, content, snap, autoEnabled, globalSticker, rebuildHostPage);

        // 3. Основная гарантия + честное предупреждение простыми словами
        TextView noteTv = new TextView(activity);
        noteTv.setText("Если телефон усыпил приложение, мы пришлём напоминание «Огонёк скоро погаснет».\n"
                + "TikTok может считать автоматическую отправку нарушением правил. Вы используете эту функцию на свой риск.");
        noteTv.setTextColor(spec.mutedText);
        noteTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        noteTv.setLineSpacing(dp(activity, 2), 1.0f);
        noteTv.setPadding(dp(activity, 4), dp(activity, 2), dp(activity, 4), dp(activity, 10));
        content.addView(noteTv);

        // 4. Личные чаты с огоньком (включены по умолчанию)
        buildDirectChatsSection(activity, spec, content, snap, rebuildHostPage);

        // 5. Групповые чаты с огоньком (выключены по умолчанию, новые группы сами не включаются)
        buildGroupChatsSection(activity, spec, content, snap, rebuildHostPage);
    }

    private static void buildControlGroup(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            LinearLayout parent,
            final StreakInspector.Snapshot snap,
            final boolean autoEnabled,
            final StreakStore.SavedSticker globalSticker,
            final boolean globalUnavailable,
            final Runnable rebuildHostPage
    ) {
        final int totalRows = 3;

        // Строка 0: Главный переключатель «Автопродление»
        LinearLayout masterRow = new LinearLayout(activity);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        masterRow.setGravity(Gravity.CENTER_VERTICAL);
        masterRow.setPadding(dp(activity, 14), dp(activity, 14), dp(activity, 14), dp(activity, 14));
        masterRow.setBackground(DriggyUiTheme.makeGroupedRowBackground(activity, spec, 0, totalRows, false));

        View flameIcon = DriggyUiTheme.makeIconBadge(
                activity,
                spec,
                DriggyUiTheme.IconKind.FLAME,
                autoEnabled ? spec.primaryContainer : spec.cardAlt,
                autoEnabled ? spec.accent : spec.mutedText,
                40
        );
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40));
        icLp.rightMargin = dp(activity, 12);
        masterRow.addView(flameIcon, icLp);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(activity);
        titleTv.setText("Автопродление");
        titleTv.setTextColor(spec.text);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleCol.addView(titleTv);

        int needToday = 0;
        for (StreakInspector.StreakChatInfo c : snap.directChats) {
            if (!c.extendedByAnyRuleToday && c.enabled) needToday++;
        }
        TextView subTv = new TextView(activity);
        if (!autoEnabled) {
            subTv.setText("Выключено • чатов с огоньком: " + snap.directChats.size());
        } else {
            subTv.setText("Включено • ожидают сегодня: " + needToday + " из " + snap.directChats.size());
        }
        subTv.setTextColor(spec.mutedText);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        subTv.setPadding(0, dp(activity, 2), 0, 0);
        titleCol.addView(subTv);
        masterRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final boolean[] suppressSwitch = new boolean[]{false};
        final View[] switchHolder = new View[1];
        View sw = DriggyUiTheme.makeToggle(activity, spec, autoEnabled, new DriggyUiTheme.ToggleListener() {
            @Override
            public void onChanged(boolean checked) {
                if (suppressSwitch[0]) return;
                if (!checked) {
                    if (StreakStore.isAutoEnabled(activity)) {
                        StreakStore.setAutoEnabled(activity, false);
                        StreakScheduler.cancelAll(activity);
                        DriggyUiTheme.showSnackbar(activity, "Автопродление выключено.");
                        rebuildHostPage.run();
                    }
                    return;
                }
                if (!StreakStore.isConsentGiven(activity)) {
                    suppressSwitch[0] = true;
                    DriggyUiTheme.setToggleChecked(switchHolder[0], false, true);
                    suppressSwitch[0] = false;
                    showFirstConsentDialog(activity, spec, rebuildHostPage);
                } else {
                    StreakStore.setAutoEnabled(activity, true);
                    StreakScheduler.rescheduleAll(activity);
                    DriggyUiTheme.showSnackbar(activity, "Автопродление включено.");
                    rebuildHostPage.run();
                }
            }
        });
        switchHolder[0] = sw;
        masterRow.addView(sw);

        LinearLayout.LayoutParams r0Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r0Lp.bottomMargin = dp(activity, 2);
        parent.addView(masterRow, r0Lp);

        // Строка 1: Время отправки через встроенные часы Android
        final int hour = StreakStore.getScheduleHour(activity);
        final int minute = StreakStore.getScheduleMinute(activity);
        int jitter = StreakStore.getTodayJitterMinutes(activity);
        TextView timeChip = DriggyUiTheme.makeTagPill(
                activity,
                spec,
                String.format(Locale.US, "%02d:%02d", hour, minute),
                spec.primaryContainer,
                spec.onPrimaryContainer
        );
        timeChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        timeChip.setPadding(dp(activity, 14), dp(activity, 7), dp(activity, 14), dp(activity, 7));

        LinearLayout timeRow = buildInteractiveCardRow(
                activity,
                spec,
                1,
                totalRows,
                false,
                DriggyUiTheme.makeIconBadge(activity, spec, DriggyUiTheme.IconKind.CLOCK,
                        spec.secondaryContainer, spec.onSecondaryContainer, 40),
                "Время отправки",
                "Отправка пройдёт в течение 12 минут после выбранного времени (сегодня +" + jitter + " мин.)",
                null,
                timeChip,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        DriggyUiTheme.showNativeTimePicker(
                                activity,
                                spec,
                                StreakStore.getScheduleHour(activity),
                                StreakStore.getScheduleMinute(activity),
                                new DriggyUiTheme.TimePickedListener() {
                                    @Override
                                    public void onTimePicked(int h, int m) {
                                        StreakStore.setScheduleTime(activity, h, m);
                                        StreakScheduler.rescheduleAll(activity);
                                        DriggyUiTheme.showSnackbar(activity,
                                                String.format(Locale.US, "Время отправки: %02d:%02d (в течение 12 минут)", h, m));
                                        rebuildHostPage.run();
                                    }
                                }
                        );
                    }
                }
        );
        parent.addView(timeRow);

        // Строка 2: Стикер (Избранные / Сохранённые и Стикеры TikTok)
        String stickerTitle = globalSticker != null ? globalSticker.displayTitle() : "Выбрать стикер";
        String stickerSub = globalSticker == null
                ? "Нажмите, чтобы выбрать из сохранённых или наборов TikTok"
                : (globalUnavailable
                ? "Стикер удалён — выберите заново"
                : ("set".equals(globalSticker.kind) ? "Набор TikTok" : "Сохранённый стикер"));

        LinearLayout stickerRow = buildInteractiveCardRow(
                activity,
                spec,
                2,
                totalRows,
                globalUnavailable,
                makeStickerThumbView(activity, spec, globalSticker, 40),
                "Стикер: " + stickerTitle,
                stickerSub,
                globalSticker == null ? "Выбрать" : "Сменить",
                null,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openStickerPickerSheet(activity, spec, snap.selfUid, null, null, rebuildHostPage);
                    }
                }
        );
        parent.addView(stickerRow);
    }

    private static void buildActionButtonsRow(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            LinearLayout parent,
            final StreakInspector.Snapshot snap,
            boolean autoEnabled,
            final StreakStore.SavedSticker globalSticker,
            final Runnable rebuildHostPage
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(activity, 2);
        rLp.bottomMargin = autoEnabled ? dp(activity, 4) : dp(activity, 8);

        TextView refreshBtn = DriggyUiTheme.makeTonalButton(activity, spec, "Обновить", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rebuildHostPage.run();
            }
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = dp(activity, 8);
        row.addView(refreshBtn, b1Lp);

        TextView testBtn = DriggyUiTheme.makePrimaryButton(activity, spec, "Тестовая отправка", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openTestSendDialog(activity, spec, snap, globalSticker, rebuildHostPage);
            }
        });
        row.addView(testBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        parent.addView(row, rLp);

        if (autoEnabled) {
            TextView disableBtn = DriggyUiTheme.makeTextButton(activity, spec, "Выключить всё автопродление", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StreakSender.requestStop();
                    StreakStore.disableAll(activity);
                    StreakScheduler.cancelAll(activity);
                    DriggyUiTheme.showSnackbar(activity, "Автопродление полностью выключено.");
                    rebuildHostPage.run();
                }
            });
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.gravity = Gravity.CENTER_HORIZONTAL;
            dLp.bottomMargin = dp(activity, 4);
            parent.addView(disableBtn, dLp);
        }
    }

    private static void buildDirectChatsSection(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            LinearLayout parent,
            final StreakInspector.Snapshot snap,
            final Runnable rebuildHostPage
    ) {
        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);
        hdrRow.setPadding(0, dp(activity, 8), 0, dp(activity, 4));

        TextView hdr = DriggyUiTheme.makeSectionHeader(activity, spec, "Чаты с огоньком (" + snap.directChats.size() + ")");
        hdr.setPadding(dp(activity, 4), 0, 0, 0);
        hdrRow.addView(hdr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!snap.directChats.isEmpty()) {
            TextView allOn = DriggyUiTheme.makeTextButton(activity, spec, "Все", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StreakStore.setAllChatsEnabled(activity, snap.selfUid, snap.directChats, true);
                    rebuildHostPage.run();
                }
            });
            allOn.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));
            hdrRow.addView(allOn);

            TextView allOff = DriggyUiTheme.makeTextButton(activity, spec, "Снять", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    StreakStore.setAllChatsEnabled(activity, snap.selfUid, snap.directChats, false);
                    rebuildHostPage.run();
                }
            });
            allOff.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 6), dp(activity, 6));
            hdrRow.addView(allOff);
        }
        parent.addView(hdrRow);

        if (snap.directChats.isEmpty()) {
            LinearLayout empty = DriggyUiTheme.makeCard(activity, spec, 16, 14);
            TextView msg = new TextView(activity);
            msg.setText("Активных личных огоньков в сообщениях TikTok пока нет. Откройте чаты и нажмите «Обновить».");
            msg.setTextColor(spec.mutedText);
            msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            empty.addView(msg);
            parent.addView(empty);
            return;
        }

        int count = snap.directChats.size();
        for (int i = 0; i < count; i++) {
            parent.addView(buildStreakChatRow(activity, spec, snap.selfUid, snap.directChats.get(i), i, count, rebuildHostPage));
        }
    }

    private static void buildGroupChatsSection(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            LinearLayout parent,
            final StreakInspector.Snapshot snap,
            final Runnable rebuildHostPage
    ) {
        if (snap.groupChats.isEmpty()) return;

        LinearLayout hdrRow = new LinearLayout(activity);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);
        hdrRow.setPadding(0, dp(activity, 10), 0, dp(activity, 4));

        TextView hdr = DriggyUiTheme.makeSectionHeader(activity, spec, "Групповые чаты (" + snap.groupChats.size() + ")");
        hdr.setPadding(dp(activity, 4), 0, 0, 0);
        hdrRow.addView(hdr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView note = new TextView(activity);
        note.setText("Выключены по умолчанию");
        note.setTextColor(spec.mutedText);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        hdrRow.addView(note);
        parent.addView(hdrRow);

        int count = snap.groupChats.size();
        for (int i = 0; i < count; i++) {
            parent.addView(buildStreakChatRow(activity, spec, snap.selfUid, snap.groupChats.get(i), i, count, rebuildHostPage));
        }
    }

    private static View buildStreakChatRow(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final String selfUid,
            final StreakInspector.StreakChatInfo info,
            int index,
            int count,
            final Runnable rebuildHostPage
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 10));
        row.setBackground(DriggyUiTheme.makeGroupedRowBackground(
                activity,
                spec,
                index,
                count,
                !info.extendedByAnyRuleToday && info.remainingToLoseMs <= 6L * 3600_000L
        ));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        View badge = DriggyUiTheme.makeIconBadge(
                activity,
                spec,
                DriggyUiTheme.IconKind.FLAME,
                info.enabled ? spec.primaryContainer : spec.cardAlt,
                info.enabled ? spec.accent : spec.mutedText,
                40
        );
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40));
        icLp.rightMargin = dp(activity, 12);
        top.addView(badge, icLp);

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView nameTv = new TextView(activity);
        nameTv.setText(info.displayName);
        nameTv.setTextColor(spec.text);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(nameTv);

        TextView statsTv = new TextView(activity);
        statsTv.setText(info.streakDays + " дн. • осталось "
                + StreakInspector.formatDurationShort(info.remainingToLoseMs));
        statsTv.setTextColor(spec.mutedText);
        statsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        statsTv.setPadding(0, dp(activity, 2), 0, 0);
        col.addView(statsTv);

        top.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View toggle = DriggyUiTheme.makeToggle(activity, spec, info.enabled, new DriggyUiTheme.ToggleListener() {
            @Override
            public void onChanged(boolean checked) {
                StreakStore.setChatEnabled(activity, selfUid, info.convId, checked);
            }
        });
        top.addView(toggle);
        row.addView(top);

        LinearLayout metaRow = new LinearLayout(activity);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = dp(activity, 6);

        String statusLabel;
        int pillBg;
        int pillFg;
        if (info.extendedByBothToday) {
            statusLabel = "Продлён обоими сегодня";
            pillBg = spec.okBg;
            pillFg = spec.okFg;
        } else if (info.extendedBySelfToday) {
            statusLabel = "Вы уже писали сегодня";
            pillBg = spec.okBg;
            pillFg = spec.okFg;
        } else if (info.remainingToLoseMs <= 6L * 3600_000L) {
            statusLabel = "Скоро погаснет!";
            pillBg = spec.dangerBg;
            pillFg = spec.dangerFg;
        } else {
            statusLabel = "Ждёт отправки";
            pillBg = spec.secondaryContainer;
            pillFg = spec.onSecondaryContainer;
        }
        metaRow.addView(DriggyUiTheme.makeTagPill(activity, spec, statusLabel, pillBg, pillFg));
        metaRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        String perChatBtnLbl = info.overrideSticker != null
                ? ("Стикер: " + shortText(info.overrideSticker.displayTitle(), 16))
                : "Свой стикер";
        TextView pickChatStickerBtn = DriggyUiTheme.makeTextButton(activity, spec, perChatBtnLbl, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openStickerPickerSheet(activity, spec, selfUid, info.convId, info.displayName, rebuildHostPage);
            }
        });
        metaRow.addView(pickChatStickerBtn);
        row.addView(metaRow, mrLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = index < count - 1 ? dp(activity, 2) : dp(activity, 8);
        row.setLayoutParams(lp);
        return row;
    }

    private static void showFirstConsentDialog(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final Runnable rebuildHostPage
    ) {
        View header = DriggyUiTheme.makeIconBadge(
                activity,
                spec,
                DriggyUiTheme.IconKind.FLAME,
                spec.primaryContainer,
                spec.accent,
                46
        );
        DriggyUiTheme.showDialog(
                activity,
                spec,
                header,
                "Включить автопродление?",
                CONSENT_TEXT + "\n\nTikTok может считать автоматическую отправку нарушением правил. Вы используете эту функцию на свой риск. Если телефон усыпил приложение, мы пришлём напоминание «Огонёк скоро погаснет».",
                null,
                "Включить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        StreakStore.setConsentGiven(activity, true);
                        StreakStore.setAutoEnabled(activity, true);
                        StreakScheduler.rescheduleAll(activity);
                        DriggyUiTheme.showSnackbar(activity, "Автопродление включено.");
                        rebuildHostPage.run();
                        return true;
                    }
                },
                "Отмена",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        return true;
                    }
                }
        );
    }

    private static void openStickerPickerSheet(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final String selfUid,
            final String targetConvId,
            final String targetChatName,
            final Runnable rebuildHostPage
    ) {
        final LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        final StreakStore.SavedSticker existing = targetConvId == null
                ? StreakStore.getGlobalSticker(activity)
                : StreakStore.getPerChatSticker(activity, selfUid, targetConvId);

        LinearLayout loadingRow = new LinearLayout(activity);
        loadingRow.setOrientation(LinearLayout.HORIZONTAL);
        loadingRow.setGravity(Gravity.CENTER_VERTICAL);
        loadingRow.setPadding(dp(activity, 4), dp(activity, 12), dp(activity, 4), dp(activity, 12));
        ProgressBar pb = new ProgressBar(activity);
        pb.setIndeterminate(true);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(activity, 22), dp(activity, 22));
        pbLp.rightMargin = dp(activity, 12);
        loadingRow.addView(pb, pbLp);
        TextView tv = new TextView(activity);
        tv.setText("Загружаем сохранённые стикеры и наборы TikTok…");
        tv.setTextColor(spec.text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        loadingRow.addView(tv);
        body.addView(loadingRow);

        String sheetTitle = targetConvId == null ? "Выбор стикера" : ("Стикер: " + targetChatName);
        final Dialog sheet = DriggyUiTheme.showBottomSheet(activity, spec, sheetTitle, body);

        UI_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                final StreakStickerBridge.StickerCatalog catalog = StreakStickerBridge.loadCatalog(activity, true);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (sheet == null || !sheet.isShowing()) return;
                        renderStickerPickerContent(
                                activity, spec, sheet, body, catalog,
                                existing, selfUid, targetConvId, targetChatName, rebuildHostPage
                        );
                    }
                });
            }
        });
    }

    private static void renderStickerPickerContent(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final Dialog sheet,
            final LinearLayout body,
            final StreakStickerBridge.StickerCatalog catalog,
            final StreakStore.SavedSticker existing,
            final String selfUid,
            final String targetConvId,
            final String targetChatName,
            final Runnable rebuildHostPage
    ) {
        body.removeAllViews();

        if (targetConvId != null && existing != null) {
            TextView resetBtn = DriggyUiTheme.makeTonalButton(
                    activity, spec, "Сбросить на общий стикер", new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            StreakStore.setPerChatSticker(activity, selfUid, targetConvId, null);
                            sheet.dismiss();
                            DriggyUiTheme.showSnackbar(activity, "Для чата снова используется общий стикер.");
                            rebuildHostPage.run();
                        }
                    });
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(activity, 10);
            body.addView(resetBtn, rLp);
        }

        boolean noSavedOrSets = !catalog.ok || (catalog.favorites.isEmpty() && catalog.sets.isEmpty());
        if (noSavedOrSets) {
            body.addView(DriggyUiTheme.makeBanner(
                    activity,
                    spec,
                    DriggyUiTheme.BannerKind.WARNING,
                    "Сохранённые стикеры не найдены",
                    (!catalog.error.isEmpty() ? catalog.error
                            : "Добавьте стикеры в Избранное (Сохранённые) или скачайте набор стикеров в любом чате TikTok.")
            ));
            body.addView(DriggyUiTheme.makePrimaryButton(activity, spec, "Повторить", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    sheet.dismiss();
                    openStickerPickerSheet(activity, spec, selfUid, targetConvId, targetChatName, rebuildHostPage);
                }
            }));
            return;
        }

        // Вкладки: «Сохранённые» (по умолчанию, если не пусто) и «Стикеры TikTok»
        boolean showSavedDefault = !catalog.favorites.isEmpty();
        LinearLayout tabBar = new LinearLayout(activity);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(activity, 10);

        FrameLayout gridHost = new FrameLayout(activity);
        int setsTotal = countSetStickers(catalog.sets);
        renderTabsAndContent(
                activity, spec, sheet, tabBar, gridHost, catalog, setsTotal,
                showSavedDefault, existing, selfUid, targetConvId, targetChatName, rebuildHostPage
        );
        body.addView(tabBar, tbLp);
        body.addView(gridHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void renderTabsAndContent(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final Dialog sheet,
            final LinearLayout tabBar,
            final FrameLayout gridHost,
            final StreakStickerBridge.StickerCatalog catalog,
            final int setsTotal,
            final boolean showSaved,
            final StreakStore.SavedSticker existing,
            final String selfUid,
            final String targetConvId,
            final String targetChatName,
            final Runnable rebuildHostPage
    ) {
        tabBar.removeAllViews();
        String savedLbl = "Сохранённые (" + catalog.favorites.size() + ")";
        String setsLbl = "Стикеры TikTok (" + setsTotal + ")";

        View.OnClickListener toSaved = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderTabsAndContent(activity, spec, sheet, tabBar, gridHost, catalog, setsTotal,
                        true, existing, selfUid, targetConvId, targetChatName, rebuildHostPage);
            }
        };
        View.OnClickListener toSets = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderTabsAndContent(activity, spec, sheet, tabBar, gridHost, catalog, setsTotal,
                        false, existing, selfUid, targetConvId, targetChatName, rebuildHostPage);
            }
        };

        TextView btnSaved = showSaved
                ? DriggyUiTheme.makePrimaryButton(activity, spec, savedLbl, null)
                : DriggyUiTheme.makeTonalButton(activity, spec, savedLbl, toSaved);
        btnSaved.setSingleLine(true);
        btnSaved.setEllipsize(TextUtils.TruncateAt.END);
        btnSaved.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnSaved.setPadding(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 10));
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p1.rightMargin = dp(activity, 8);
        tabBar.addView(btnSaved, p1);

        TextView btnSets = !showSaved
                ? DriggyUiTheme.makePrimaryButton(activity, spec, setsLbl, null)
                : DriggyUiTheme.makeTonalButton(activity, spec, setsLbl, toSets);
        btnSets.setSingleLine(true);
        btnSets.setEllipsize(TextUtils.TruncateAt.END);
        btnSets.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnSets.setPadding(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 10));
        tabBar.addView(btnSets, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        gridHost.removeAllViews();
        LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);

        StickerSelectCallback onPick = new StickerSelectCallback() {
            @Override
            public void onSelect(StreakStore.SavedSticker picked) {
                applyPickedSticker(activity, selfUid, targetConvId, targetChatName, picked);
                sheet.dismiss();
                rebuildHostPage.run();
            }
        };

        if (showSaved) {
            if (catalog.favorites.isEmpty()) {
                inner.addView(DriggyUiTheme.makeBanner(
                        activity,
                        spec,
                        DriggyUiTheme.BannerKind.INFO,
                        "Список сохранённых пуст",
                        "Добавьте любой стикер в Избранное в чате TikTok или выберите стикер из вкладки «Стикеры TikTok»."
                ));
            } else {
                addStickerGrid(activity, spec, inner, catalog.favorites, existing, onPick);
            }
        } else {
            if (catalog.sets.isEmpty()) {
                inner.addView(DriggyUiTheme.makeBanner(
                        activity,
                        spec,
                        DriggyUiTheme.BannerKind.INFO,
                        "Нет добавленных наборов",
                        "Добавьте любой набор стикеров в магазине стикеров TikTok."
                ));
            } else {
                for (StreakStickerBridge.StickerSetEntry setEntry : catalog.sets) {
                    inner.addView(DriggyUiTheme.makeSectionHeader(activity, spec, setEntry.name));
                    addStickerGrid(activity, spec, inner, setEntry.stickers, existing, onPick);
                }
            }
        }
        gridHost.addView(inner);
    }

    private static int countSetStickers(List<StreakStickerBridge.StickerSetEntry> sets) {
        int total = 0;
        for (StreakStickerBridge.StickerSetEntry s : sets) total += s.stickers.size();
        return total;
    }

    private interface StickerSelectCallback {
        void onSelect(StreakStore.SavedSticker picked);
    }

    private static void applyPickedSticker(
            Context ctx,
            String selfUid,
            String targetConvId,
            String targetChatName,
            StreakStore.SavedSticker picked
    ) {
        if (targetConvId == null) {
            StreakStore.setGlobalSticker(ctx, picked);
            DriggyUiTheme.showSnackbar(ctx, "Стикер выбран: " + picked.displayTitle());
        } else {
            StreakStore.setPerChatSticker(ctx, selfUid, targetConvId, picked);
            DriggyUiTheme.showSnackbar(ctx, "Стикер для «" + targetChatName + "» выбран.");
        }
    }

    private static void addStickerGrid(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            LinearLayout parent,
            List<StreakStickerBridge.StickerCandidate> list,
            StreakStore.SavedSticker current,
            final StickerSelectCallback callback
    ) {
        final int cols = 4;
        String currentKey = current != null ? current.stableKey() : "";
        LinearLayout curRow = null;

        for (int i = 0; i < list.size(); i++) {
            if (i % cols == 0) {
                curRow = new LinearLayout(activity);
                curRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = dp(activity, 8);
                parent.addView(curRow, rLp);
            }
            final StreakStickerBridge.StickerCandidate item = list.get(i);
            boolean selected = currentKey.equals(item.saved.stableKey());

            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setMinimumHeight(dp(activity, 74));
            cell.setPadding(dp(activity, 6), dp(activity, 8), dp(activity, 6), dp(activity, 8));

            GradientDrawable gd = new GradientDrawable();
            gd.setColor(selected ? spec.primaryContainer : spec.card);
            gd.setCornerRadius(dp(activity, spec.smallRadiusDp));
            gd.setStroke(dp(activity, selected ? 2 : 1), selected ? spec.accent : spec.stroke);
            cell.setBackground(gd);

            LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48));
            thumbLp.gravity = Gravity.CENTER_HORIZONTAL;
            cell.addView(makeStickerThumbView(activity, spec, item.saved, 48), thumbLp);

            TextView lbl = new TextView(activity);
            lbl.setText(item.saved.displayTitle());
            lbl.setTextColor(selected ? spec.onPrimaryContainer : spec.mutedText);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            lbl.setGravity(Gravity.CENTER);
            lbl.setPadding(0, dp(activity, 4), 0, 0);
            cell.addView(lbl);

            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    callback.onSelect(item.saved);
                }
            });

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if ((i % cols) < cols - 1) cLp.rightMargin = dp(activity, 6);
            curRow.addView(cell, cLp);
        }

        int rem = list.size() % cols;
        if (rem != 0 && curRow != null) {
            for (int k = rem; k < cols; k++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < cols - 1) spLp.rightMargin = dp(activity, 6);
                curRow.addView(new View(activity), spLp);
            }
        }
    }

    private static void openTestSendDialog(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final StreakInspector.Snapshot snap,
            final StreakStore.SavedSticker globalSticker,
            final Runnable rebuildHostPage
    ) {
        if (StreakSender.isBusy()) {
            DriggyUiTheme.showSnackbar(activity, "Очередь отправки уже выполняется.");
            return;
        }
        final List<StreakInspector.StreakChatInfo> allChats = new ArrayList<StreakInspector.StreakChatInfo>();
        allChats.addAll(snap.directChats);
        allChats.addAll(snap.groupChats);

        if (allChats.isEmpty()) {
            DriggyUiTheme.showSnackbar(activity, "Нет чатов с активным огоньком.");
            return;
        }

        final boolean[] checkedFlags = new boolean[allChats.size()];
        for (int i = 0; i < allChats.size(); i++) {
            checkedFlags[i] = allChats.get(i).enabled;
        }

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout listHolder = new LinearLayout(activity);
        listHolder.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < allChats.size(); i++) {
            final int idx = i;
            final StreakInspector.StreakChatInfo c = allChats.get(i);

            LinearLayout itemRow = new LinearLayout(activity);
            itemRow.setOrientation(LinearLayout.HORIZONTAL);
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            itemRow.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
            itemRow.setBackground(DriggyUiTheme.makeGroupedRowBackground(
                    activity, spec, i, allChats.size(), false));

            itemRow.addView(DriggyUiTheme.makeCheckBox(activity, spec, checkedFlags[idx], new DriggyUiTheme.ToggleListener() {
                @Override
                public void onChanged(boolean checked) {
                    checkedFlags[idx] = checked;
                }
            }));

            LinearLayout txtCol = new LinearLayout(activity);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(activity);
            name.setText((c.isGroupChat ? "Группа: " : "") + c.displayName);
            name.setTextColor(spec.text);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            txtCol.addView(name);

            TextView detail = new TextView(activity);
            String extStr = c.extendedByAnyRuleToday ? "Уже продлён сегодня (пропустится)" : "Не продлён сегодня";
            String stkStr = c.effectiveSticker != null ? c.effectiveSticker.displayTitle() : "стикер не выбран";
            detail.setText(c.streakDays + " дн. • " + extStr + "\n" + stkStr);
            detail.setTextColor(c.effectiveSticker == null ? spec.dangerFg : spec.mutedText);
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
            txtCol.addView(detail);

            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tLp.leftMargin = dp(activity, 6);
            itemRow.addView(txtCol, tLp);

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(activity, 4);
            listHolder.addView(itemRow, rLp);
        }

        ScrollView listScroll = new ScrollView(activity);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.addView(listHolder);
        int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.44f);
        body.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                allChats.size() > 4 ? maxH : ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        DriggyUiTheme.showDialog(
                activity,
                spec,
                DriggyUiTheme.makeIconBadge(activity, spec, DriggyUiTheme.IconKind.STICKER,
                        spec.primaryContainer, spec.accent, 42),
                "Тестовая отправка",
                "Уже продлённые сегодня чаты будут пропущены автоматически.",
                body,
                "Далее",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        List<StreakInspector.StreakChatInfo> chosen = new ArrayList<StreakInspector.StreakChatInfo>();
                        List<StreakInspector.StreakChatInfo> willSend = new ArrayList<StreakInspector.StreakChatInfo>();
                        int skippedToday = 0;
                        int missingSticker = 0;

                        for (int i = 0; i < allChats.size(); i++) {
                            if (!checkedFlags[i]) continue;
                            StreakInspector.StreakChatInfo c = allChats.get(i);
                            chosen.add(c);
                            if (c.extendedByAnyRuleToday) {
                                skippedToday++;
                            } else {
                                willSend.add(c);
                                if (StreakStore.resolveEffectiveSticker(activity, snap.selfUid, c.convId) == null) {
                                    missingSticker++;
                                }
                            }
                        }

                        if (chosen.isEmpty()) {
                            DriggyUiTheme.showSnackbar(activity, "Отметьте хотя бы один чат.");
                            return false;
                        }
                        if (missingSticker > 0 && globalSticker == null) {
                            DriggyUiTheme.showSnackbar(activity, "Сначала выберите стикер.");
                            return false;
                        }

                        confirmAndStartTestSend(activity, spec, chosen, willSend, skippedToday, rebuildHostPage);
                        return true;
                    }
                },
                "Отмена",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        return true;
                    }
                }
        );
    }

    private static void confirmAndStartTestSend(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            final List<StreakInspector.StreakChatInfo> chosenAll,
            final List<StreakInspector.StreakChatInfo> toSendNow,
            int skippedToday,
            final Runnable rebuildHostPage
    ) {
        StringBuilder sb = new StringBuilder();
        if (!toSendNow.isEmpty()) {
            sb.append("Получатели (").append(toSendNow.size()).append("):\n");
            for (StreakInspector.StreakChatInfo c : toSendNow) {
                sb.append("• ").append(c.displayName).append(" (").append(c.streakDays).append(" дн.)\n");
            }
        }
        if (skippedToday > 0) {
            sb.append("\nПропущено (уже продлены сегодня): ").append(skippedToday);
        }

        String title = toSendNow.isEmpty()
                ? ("Все отмеченные чаты (" + skippedToday + ") уже продлены сегодня")
                : ("Отправить стикер в " + toSendNow.size() + " чатов?");

        DriggyUiTheme.showDialog(
                activity,
                spec,
                DriggyUiTheme.makeIconBadge(activity, spec, DriggyUiTheme.IconKind.FLAME,
                        spec.primaryContainer, spec.accent, 42),
                title,
                sb.toString().trim(),
                null,
                "Отправить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        launchProgressDialogAndSend(activity, spec, chosenAll, rebuildHostPage);
                        return true;
                    }
                },
                "Отмена",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        return true;
                    }
                }
        );
    }

    private static void launchProgressDialogAndSend(
            final Activity activity,
            final DriggyUiTheme.Spec spec,
            List<StreakInspector.StreakChatInfo> targets,
            final Runnable rebuildHostPage
    ) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        final FrameLayout barHolder = new FrameLayout(activity);
        barHolder.addView(DriggyUiTheme.makeProgressBar(activity, spec, 0, Math.max(1, targets.size()), "Подготовка очереди…"));
        box.addView(barHolder);

        final TextView detailsTv = new TextView(activity);
        detailsTv.setText("Пауза 3–5 секунд между чатами.");
        detailsTv.setTextColor(spec.mutedText);
        detailsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        detailsTv.setPadding(0, dp(activity, 10), 0, 0);
        box.addView(detailsTv);

        final boolean[] isDone = new boolean[]{false};

        final Dialog progDialog = DriggyUiTheme.showDialog(
                activity,
                spec,
                DriggyUiTheme.makeIconBadge(activity, spec, DriggyUiTheme.IconKind.REFRESH,
                        spec.primaryContainer, spec.accent, 42),
                "Тестовая отправка",
                null,
                box,
                "Закрыть",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        if (!isDone[0]) {
                            StreakSender.requestStop();
                            detailsTv.setText("Останавливаем очередь…");
                            return false;
                        }
                        rebuildHostPage.run();
                        return true;
                    }
                },
                "Остановить",
                new DriggyUiTheme.DialogAction() {
                    @Override
                    public boolean onClick(Dialog dialog) {
                        StreakSender.requestStop();
                        if (isDone[0]) {
                            rebuildHostPage.run();
                            return true;
                        }
                        detailsTv.setText("Останавливаем отправку…");
                        return false;
                    }
                }
        );
        if (progDialog != null) progDialog.setCancelable(false);

        StreakSender.startTestSend(activity, targets, new StreakSender.ProgressListener() {
            @Override
            public void onProgress(StreakSender.TestSendProgress p) {
                if (progDialog == null || !progDialog.isShowing()) return;
                barHolder.removeAllViews();
                int total = Math.max(1, p.totalToSend);
                int cur = p.finished ? total : p.currentIndex;
                barHolder.addView(DriggyUiTheme.makeProgressBar(activity, spec, cur, total, p.statusMessage));

                detailsTv.setText("Отправлено: " + p.sentCount
                        + " • пропущено: " + p.skippedAlreadyExtended
                        + " • ошибок: " + p.failedCount);

                if (p.finished) {
                    isDone[0] = true;
                    progDialog.setCancelable(true);
                }
            }
        });
    }

    private static LinearLayout buildInteractiveCardRow(
            Activity activity,
            DriggyUiTheme.Spec spec,
            int index,
            int count,
            boolean dangerHighlight,
            View leadingView,
            String title,
            String subtitle,
            String trailingBtnLabel,
            View customTrailing,
            View.OnClickListener listener
    ) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(activity, 56));
        row.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));
        if (dangerHighlight) {
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(spec.dangerBg);
            gd.setCornerRadius(dp(activity, spec.cardRadiusDp));
            gd.setStroke(Math.max(1, dp(activity, 1)), spec.dangerStroke);
            row.setBackground(gd);
        } else {
            row.setBackground(DriggyUiTheme.makeGroupedRowBackground(activity, spec, index, count, false));
        }

        if (leadingView != null) {
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40));
            lLp.rightMargin = dp(activity, 12);
            row.addView(leadingView, lLp);
        }

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(activity);
        t.setText(title);
        t.setTextColor(dangerHighlight ? spec.dangerFg : spec.text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(t);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(activity);
            s.setText(subtitle);
            s.setTextColor(dangerHighlight ? spec.dangerFg : spec.mutedText);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            s.setPadding(0, dp(activity, 2), 0, 0);
            textCol.addView(s);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (customTrailing != null) {
            row.addView(customTrailing);
        } else if (trailingBtnLabel != null) {
            row.addView(DriggyUiTheme.makeTextButton(activity, spec, trailingBtnLabel, listener));
        }
        if (listener != null) {
            row.setOnClickListener(listener);
        }

        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = index < count - 1 ? dp(activity, 2) : dp(activity, 8);
        row.setLayoutParams(rLp);
        return row;
    }

    private static View makeStickerThumbView(
            final Activity activity,
            DriggyUiTheme.Spec spec,
            StreakStore.SavedSticker sticker,
            int sizeDp
    ) {
        FrameLayout wrap = new FrameLayout(activity);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(spec.cardAlt);
        gd.setCornerRadius(dp(activity, spec.smallRadiusDp));
        gd.setStroke(Math.max(1, dp(activity, 1)), spec.stroke);
        wrap.setBackground(gd);

        final View fallbackIcon = DriggyUiTheme.makeIconBadge(
                activity,
                spec,
                DriggyUiTheme.IconKind.STICKER,
                spec.cardAlt,
                spec.accent,
                sizeDp
        );
        wrap.addView(fallbackIcon, new FrameLayout.LayoutParams(dp(activity, sizeDp), dp(activity, sizeDp), Gravity.CENTER));

        if (sticker != null && sticker.url != null && !sticker.url.isEmpty()) {
            final ImageView img = new ImageView(activity);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int pad = dp(activity, 3);
            img.setPadding(pad, pad, pad, pad);
            img.setVisibility(View.GONE);
            wrap.addView(img, new FrameLayout.LayoutParams(dp(activity, sizeDp), dp(activity, sizeDp), Gravity.CENTER));

            StreakStickerBridge.loadThumbnailAsync(activity, sticker.url, new StreakStickerBridge.ThumbCallback() {
                @Override
                public void onBitmapLoaded(Bitmap bitmap) {
                    if (bitmap != null && !bitmap.isRecycled()) {
                        img.setImageBitmap(bitmap);
                        img.setVisibility(View.VISIBLE);
                        fallbackIcon.setVisibility(View.GONE);
                    }
                }
            });
        }
        return wrap;
    }

    private static int dp(Context ctx, int value) {
        return DriggyUiTheme.dp(ctx, value);
    }

    private static String shortText(String s, int maxLen) {
        if (s == null) return "";
        if (s.length() <= maxLen) return s;
        return s.substring(0, Math.max(1, maxLen - 1)) + "…";
    }
}
