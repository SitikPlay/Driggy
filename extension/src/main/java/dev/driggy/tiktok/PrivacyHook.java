/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Точки перехвата буфера обмена (ClipboardManager.setPrimaryClip) и ячеек комментариев
 * (BaseCommentCell) вдохновлены проектом MargyT (https://git.narez.xyz/narezany/MargyT),
 * Copyright (C) @narezany и авторы MargyT, GNU GPL-3.0-or-later с дополнительными условиями
 * раздела 7. Локальный разбор URI через android.net.Uri и диалог копирования написаны заново.
 */
package dev.driggy.tiktok;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальная очистка параметров слежения в ссылках TikTok и быстрое копирование комментариев
 * без обращения к внешним серверам и без HTTP-запросов.
 */
public final class PrivacyHook {

    private static final Pattern HTTP_LINK_SCANNER = Pattern.compile("https?://\\S+");
    private static final Pattern LEGACY_HTML_PATH = Pattern.compile("^/v/(\\d+)\\.html$");

    private PrivacyHook() {}

    public static void setPrimaryClip(ClipboardManager clipboard, ClipData originalClip) {
        if (clipboard == null) {
            return;
        }
        if (originalClip == null || !DriggyConfig.cleanShareLinks()) {
            clipboard.setPrimaryClip(originalClip);
            return;
        }
        try {
            ClipData sanitized = sanitizeClip(originalClip);
            clipboard.setPrimaryClip(sanitized != null ? sanitized : originalClip);
            return;
        } catch (Throwable ignored) {
        }
        clipboard.setPrimaryClip(originalClip);
    }

    private static ClipData sanitizeClip(ClipData clip) {
        if (clip.getItemCount() != 1) {
            return null;
        }
        CharSequence seq = clip.getItemAt(0).getText();
        if (seq == null) {
            return null;
        }
        String src = seq.toString();
        String cleaned = stripTikTokTrackingParams(src);
        if (cleaned.equals(src)) {
            return null;
        }
        CharSequence label = clip.getDescription() != null ? clip.getDescription().getLabel() : "text";
        return ClipData.newPlainText(label, cleaned);
    }

    /**
     * Удаляет query- и fragment-параметры слежения только для длинных ссылок {@code *.tiktok.com}
     * локально в памяти устройства.
     */
    public static String stripTikTokTrackingParams(String inputText) {
        if (inputText == null || !inputText.contains("tiktok.com")) {
            return inputText;
        }
        StringBuilder out = new StringBuilder(inputText.length());
        Matcher matcher = HTTP_LINK_SCANNER.matcher(inputText);
        int cursor = 0;
        while (matcher.find()) {
            out.append(inputText, cursor, matcher.start());
            String token = matcher.group();
            int splitPos = findTrailingPunctuationBoundary(token);
            String candidateUrl = token.substring(0, splitPos);
            String trailingChars = token.substring(splitPos);
            out.append(canonicalizeTikTokUri(candidateUrl)).append(trailingChars);
            cursor = matcher.end();
        }
        out.append(inputText, cursor, inputText.length());
        return out.toString();
    }

    private static int findTrailingPunctuationBoundary(String token) {
        int end = token.length();
        while (end > 0 && !isUriTerminatorAllowed(token.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static boolean isUriTerminatorAllowed(char ch) {
        switch (ch) {
            case '.':
            case ',':
            case '!':
            case '?':
            case ')':
            case ']':
            case '}':
            case '\u00BB': // '»'
            case '"':
            case '\'':
                return false;
            default:
                return true;
        }
    }

    private static String canonicalizeTikTokUri(String rawUri) {
        try {
            Uri uri = Uri.parse(rawUri);
            String rawHost = uri.getHost();
            if (rawHost == null) {
                return rawUri;
            }
            String host = rawHost.toLowerCase(Locale.ROOT);
            if (!"tiktok.com".equals(host) && !host.endsWith(".tiktok.com")) {
                return rawUri;
            }
            if (host.startsWith("vm.") || host.startsWith("vt.")) {
                // Короткие редирект-ссылки работают офлайн только при сохранении токена целиком.
                return rawUri;
            }
            String canonicalHost = ("tiktok.com".equals(host) || "m.tiktok.com".equals(host))
                    ? "www.tiktok.com"
                    : host;
            String rawPath = uri.getEncodedPath();
            String canonicalPath = rawPath != null ? rawPath : "";
            Matcher legacy = LEGACY_HTML_PATH.matcher(canonicalPath);
            if (legacy.find()) {
                canonicalPath = "/@_/video/" + legacy.group(1);
            }
            return "https://" + canonicalHost + canonicalPath;
        } catch (Throwable ignored) {
            return rawUri;
        }
    }

    // ------------------- Контекстное копирование текста комментария

    public static void setCommentLongClickListener(final View rowView, final View.OnLongClickListener fallback) {
        if (rowView == null) {
            return;
        }
        rowView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                if (DriggyConfig.copyComments()) {
                    String extracted = extractPrimaryText(view);
                    if (extracted != null && !extracted.isEmpty()) {
                        presentCopyOptions(view.getContext(), extracted, fallback, view);
                        return true;
                    }
                }
                return fallback != null && fallback.onLongClick(view);
            }
        });
    }

    private static String extractPrimaryText(View root) {
        if (root == null) return null;
        if (root instanceof TextView) {
            CharSequence seq = ((TextView) root).getText();
            if (seq == null) return null;
            String trimmed = seq.toString().trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        if (!(root instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) root;
        String longest = null;
        for (int i = 0; i < group.getChildCount(); i++) {
            String candidate = extractPrimaryText(group.getChildAt(i));
            if (candidate != null && (longest == null || candidate.length() > longest.length())) {
                longest = candidate;
            }
        }
        return longest;
    }

    private static void presentCopyOptions(
            final Context context,
            final String text,
            final View.OnLongClickListener fallback,
            final View anchorView
    ) {
        if (context == null) return;
        try {
            final DriggyMd3.Palette m3 = DriggyMd3.currentPalette(context);
            final float d = context.getResources().getDisplayMetrics().density;
            LinearLayout container = new LinearLayout(context);
            container.setOrientation(LinearLayout.VERTICAL);

            TextView bodyView = new TextView(context);
            bodyView.setText(text);
            bodyView.setTextColor(m3.onSurfaceVariant);
            bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            bodyView.setLineSpacing(0f, 1.25f);
            bodyView.setTextIsSelectable(true);
            container.addView(bodyView);

            final Dialog[] holder = new Dialog[1];
            if (DriggyConfig.commentRepost()) {
                LinearLayout repostRow = new LinearLayout(context);
                repostRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rrLp.topMargin = Math.round(14f * d);

                if (fallback != null) {
                    TextView nativeRepostBtn = DriggyMd3.makeTonalButton(context, m3, "Репост в TikTok",
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    if (holder[0] != null) holder[0].dismiss();
                                    fallback.onLongClick(anchorView);
                                }
                            });
                    LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    nLp.rightMargin = Math.round(8f * d);
                    repostRow.addView(nativeRepostBtn, nLp);
                }

                TextView shareTextBtn = DriggyMd3.makeOutlinedButton(context, m3, "Поделиться",
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (holder[0] != null) holder[0].dismiss();
                                shareCommentText(context, text);
                            }
                        });
                repostRow.addView(shareTextBtn, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                container.addView(repostRow, rrLp);
            }

            holder[0] = DriggyMd3.showM3Dialog(
                    context,
                    m3,
                    null,
                    "Комментарий",
                    null,
                    container,
                    "Копировать",
                    new DriggyMd3.OnDialogClickListener() {
                        @Override
                        public boolean onClick(Dialog dialog) {
                            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("comment", text));
                                DriggyMd3.showOverlaySnackbar(context, "Комментарий скопирован", null, null);
                            }
                            return true;
                        }
                    },
                    fallback != null ? "Меню TikTok" : null,
                    fallback != null ? new DriggyMd3.OnDialogClickListener() {
                        @Override
                        public boolean onClick(Dialog dialog) {
                            fallback.onLongClick(anchorView);
                            return true;
                        }
                    } : null
            );
        } catch (Throwable ignored) {
            if (fallback != null) fallback.onLongClick(anchorView);
        }
    }

    private static void shareCommentText(Context context, String text) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            Intent chooser = Intent.createChooser(send, "Поделиться комментарием");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(chooser);
        } catch (Throwable ignored) {
        }
    }
}
