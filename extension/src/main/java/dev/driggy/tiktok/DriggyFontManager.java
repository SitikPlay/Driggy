/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.tiktok;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Управление шрифтами интерфейса Driggy (встроенные варианты и выбор файла .ttf / .otf).
 *
 * Шрифт применяется только к окнам и диалогам самого Driggy и никогда не меняет
 * интерфейс и видео TikTok. При повреждении или удалении файла автоматически
 * возвращается стандартный шрифт без сбоев.
 */
public final class DriggyFontManager {

    static final int MIN_FONT_BYTES = 128;
    static final int MAX_FONT_BYTES = 16 * 1024 * 1024;
    static final int TAG_FONT_ROLE = 0x44524652; // "DRFR"
    static final String ROLE_REGULAR = "regular";
    static final String ROLE_MEDIUM = "medium";
    static final String ROLE_KEEP = "keep";

    private static final String FONTS_DIR = "driggy_fonts";
    private static final String CUSTOM_FONT_FILE = "custom_ui_font.bin";
    private static final String PREVIEW_FONT_FILE = "preview_ui_font.tmp";
    private static final String UNDO_FONT_FILE = "undo_ui_font.bin";

    static final class PresetInfo {
        final String id;
        final String title;
        final String subtitle;

        PresetInfo(String id, String title, String subtitle) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    static final PresetInfo[] BUILTIN_PRESETS = new PresetInfo[]{
            new PresetInfo(DriggyConfig.FONT_STANDARD, "Стандартный", "Привычный системный шрифт Android"),
            new PresetInfo(DriggyConfig.FONT_SERIF, "С засечками", "Книжный и выразительный стиль текста"),
            new PresetInfo(DriggyConfig.FONT_CONDENSED, "Узкий", "Компактные буквы, помещается больше текста"),
            new PresetInfo(DriggyConfig.FONT_MONO, "Печатный", "Все буквы и цифры одинаковой ширины")
    };

    static final class FontPair {
        final Typeface regular;
        final Typeface medium;

        FontPair(Typeface regular, Typeface medium) {
            this.regular = regular;
            this.medium = medium;
        }
    }

    static final class ValidationResult {
        final boolean ok;
        final String extractedName;
        final String errorMessage;

        ValidationResult(boolean ok, String extractedName, String errorMessage) {
            this.ok = ok;
            this.extractedName = extractedName == null ? "" : extractedName;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }
    }

    static final class PreviewStageResult {
        final boolean ok;
        final File tempFile;
        final String displayName;
        final Typeface typeface;
        final String errorMessage;

        PreviewStageResult(boolean ok, File tempFile, String displayName, Typeface typeface, String errorMessage) {
            this.ok = ok;
            this.tempFile = tempFile;
            this.displayName = displayName == null ? "" : displayName;
            this.typeface = typeface;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }
    }

    interface FontRuntimeVerifier {
        Typeface loadAndVerify(File file);
    }

    interface FontRuntimeChecker {
        boolean isLoadable(File file);
    }

    private static final FontRuntimeVerifier ANDROID_VERIFIER = new FontRuntimeVerifier() {
        @Override
        public Typeface loadAndVerify(File file) {
            return loadAndroidTypefaceChecked(file);
        }
    };

    private static final FontRuntimeChecker ANDROID_CHECKER = new FontRuntimeChecker() {
        @Override
        public boolean isLoadable(File file) {
            return loadAndroidTypefaceChecked(file) != null;
        }
    };

    private static volatile String cachedKey = "";
    private static volatile FontPair cachedPair;
    private static volatile String pendingFallbackNotice = "";

    private DriggyFontManager() {}

    public static void invalidateCache() {
        cachedKey = "";
        cachedPair = null;
    }

    static String consumeFallbackNotice() {
        String msg = pendingFallbackNotice;
        pendingFallbackNotice = "";
        return msg == null ? "" : msg;
    }

    static String currentFontLabel() {
        String preset = DriggyConfig.fontPreset();
        if (DriggyConfig.FONT_CUSTOM.equals(preset)) {
            String name = DriggyConfig.customFontName();
            return name.isEmpty() ? "Свой шрифт" : name;
        }
        return presetTitle(preset);
    }

    static String presetTitle(String preset) {
        for (PresetInfo p : BUILTIN_PRESETS) {
            if (p.id.equals(preset)) return p.title;
        }
        if (DriggyConfig.FONT_CUSTOM.equals(preset)) {
            String n = DriggyConfig.customFontName();
            return n.isEmpty() ? "Свой шрифт" : n;
        }
        return "Стандартный";
    }

    /**
     * Быстрая и строгая проверка SFNT (.ttf / .otf / .ttc) на чистой Java.
     * Работает и в приложении, и в локальных JVM-тестах.
     */
    public static ValidationResult validateFontBytes(byte[] data, String fallbackFileName) {
        if (data == null || data.length < MIN_FONT_BYTES) {
            return new ValidationResult(false, "", "Файл слишком маленький или пуст.");
        }
        if (data.length > MAX_FONT_BYTES) {
            return new ValidationResult(false, "", "Файл шрифта больше 16 МБ.");
        }

        int magic = readU32(data, 0);
        int sfntOffset = 0;
        if (magic == 0x74746366) { // "ttcf" TrueType Collection
            if (data.length < 16) {
                return new ValidationResult(false, "", "Файл коллекции шрифтов повреждён.");
            }
            int numFonts = readS32(data, 8);
            if (numFonts < 1 || numFonts > 256 || 12 + 4 > data.length) {
                return new ValidationResult(false, "", "Файл коллекции шрифтов повреждён.");
            }
            int firstOffset = readS32(data, 12);
            if (firstOffset < 12 || firstOffset + 12 > data.length) {
                return new ValidationResult(false, "", "Таблица коллекции шрифтов повреждена.");
            }
            sfntOffset = firstOffset;
            magic = readU32(data, sfntOffset);
        }

        boolean validSfntTag = (magic == 0x00010000)
                || (magic == 0x4F54544F) // "OTTO"
                || (magic == 0x74727565) // "true"
                || (magic == 0x74797031); // "typ1"
        if (!validSfntTag) {
            return new ValidationResult(false, "", "Файл не похож на шрифт формата .ttf или .otf.");
        }

        if (sfntOffset + 12 > data.length) {
            return new ValidationResult(false, "", "Заголовок шрифта обрезан.");
        }
        int numTables = readU16(data, sfntOffset + 4);
        if (numTables < 4 || numTables > 256) {
            return new ValidationResult(false, "", "В файле шрифта некорректный заголовок таблиц.");
        }
        int directoryEnd = sfntOffset + 12 + numTables * 16;
        if (directoryEnd > data.length) {
            return new ValidationResult(false, "", "Файл шрифта повреждён или скачан не полностью.");
        }

        Set<String> tableNames = new HashSet<String>();
        int nameOffset = -1;
        int nameLength = 0;

        for (int i = 0; i < numTables; i++) {
            int entry = sfntOffset + 12 + i * 16;
            for (int c = 0; c < 4; c++) {
                int ch = data[entry + c] & 0xFF;
                if (ch < 0x20 || ch > 0x7E) {
                    return new ValidationResult(false, "", "Таблица шрифта содержит повреждённую запись.");
                }
            }
            String tag = new String(data, entry, 4, StandardCharsets.US_ASCII);
            long offset = readU32Unsigned(data, entry + 8);
            long length = readU32Unsigned(data, entry + 12);
            if (length <= 0 || offset < directoryEnd || offset + length > data.length) {
                return new ValidationResult(false, "", "Файл шрифта обрезан или повреждён.");
            }
            tableNames.add(tag);
            if ("name".equals(tag)) {
                nameOffset = (int) offset;
                nameLength = (int) length;
            }
        }

        if (!tableNames.contains("head")
                || !tableNames.contains("maxp")
                || !tableNames.contains("name")
                || !tableNames.contains("cmap")) {
            return new ValidationResult(false, "", "Шрифт не содержит нужных таблиц отображения.");
        }

        String displayName = extractNameFromNameTable(data, nameOffset, nameLength);
        if (displayName.isEmpty()) {
            displayName = cleanFallbackName(fallbackFileName);
        }
        return new ValidationResult(true, displayName, "");
    }

    public static ValidationResult validateFontFile(File file, String fallbackFileName) {
        if (file == null || !file.isFile() || !file.canRead()) {
            return new ValidationResult(false, "", "Файл шрифта не найден.");
        }
        long len = file.length();
        if (len < MIN_FONT_BYTES) {
            return new ValidationResult(false, "", "Файл шрифта пуст или повреждён.");
        }
        if (len > MAX_FONT_BYTES) {
            return new ValidationResult(false, "", "Файл шрифта больше 16 МБ.");
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] bytes = readBytesLimited(fis, MAX_FONT_BYTES);
            return validateFontBytes(bytes, fallbackFileName != null ? fallbackFileName : file.getName());
        } catch (Throwable t) {
            return new ValidationResult(false, "", "Не удалось прочитать файл шрифта.");
        }
    }

    static PreviewStageResult prepareCustomFontPreview(
            Context ctx,
            InputStream stream,
            String suggestedFileName
    ) {
        return prepareCustomFontPreview(ctx, stream, suggestedFileName, ANDROID_VERIFIER);
    }

    static PreviewStageResult prepareCustomFontPreview(
            Context ctx,
            InputStream stream,
            String suggestedFileName,
            FontRuntimeVerifier verifier
    ) {
        if (ctx == null || stream == null) {
            return new PreviewStageResult(false, null, "", null, "Не удалось открыть выбранный файл.");
        }
        try {
            byte[] data = readBytesLimited(stream, MAX_FONT_BYTES);
            if (data == null) {
                return new PreviewStageResult(false, null, "", null, "Файл шрифта больше 16 МБ.");
            }
            ValidationResult val = validateFontBytes(data, suggestedFileName);
            if (!val.ok) {
                return new PreviewStageResult(false, null, "", null, val.errorMessage);
            }
            File dir = fontsDir(ctx);
            if (dir == null) {
                return new PreviewStageResult(false, null, "", null, "Не удалось подготовить папку шрифта.");
            }
            File tmp = new File(dir, PREVIEW_FONT_FILE);
            writeBytesAtomic(tmp, data);

            Typeface loaded = verifier != null ? verifier.loadAndVerify(tmp) : null;
            if (verifier != null && loaded == null) {
                try {
                    tmp.delete();
                } catch (Throwable ignored) {
                }
                return new PreviewStageResult(false, null, "", null,
                        "Система не смогла открыть этот шрифт. Выберите другой файл .ttf или .otf.");
            }
            String name = val.extractedName.isEmpty() ? "Мой шрифт" : val.extractedName;
            return new PreviewStageResult(true, tmp, name, loaded, "");
        } catch (Throwable t) {
            return new PreviewStageResult(false, null, "", null, "Не удалось проверить файл шрифта.");
        }
    }

    static boolean applyPreparedCustomFont(Context ctx, PreviewStageResult staged) {
        if (ctx == null || staged == null || !staged.ok || staged.tempFile == null || !staged.tempFile.isFile()) {
            return false;
        }
        File dir = fontsDir(ctx);
        if (dir == null) return false;
        File dst = new File(dir, CUSTOM_FONT_FILE);
        try {
            byte[] data = readFileBytes(staged.tempFile);
            if (data == null) return false;
            ValidationResult val = validateFontBytes(data, staged.displayName);
            if (!val.ok) return false;
            writeBytesAtomic(dst, data);
            if (!staged.tempFile.equals(dst)) {
                try {
                    staged.tempFile.delete();
                } catch (Throwable ignored) {
                }
            }
            DriggyConfig.setCustomFont(dst.getAbsolutePath(), staged.displayName);
            invalidateCache();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void discardPreparedPreview(PreviewStageResult staged) {
        if (staged != null && staged.tempFile != null && PREVIEW_FONT_FILE.equals(staged.tempFile.getName())) {
            try {
                staged.tempFile.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Сохраняет резервную копию пользовательского файла шрифта для быстрого «Отменить». */
    static boolean snapshotCustomFontForUndo(Context ctx) {
        if (ctx == null) return false;
        File dir = fontsDir(ctx);
        if (dir == null) return false;
        File undoFile = new File(dir, UNDO_FONT_FILE);
        try {
            if (undoFile.exists()) undoFile.delete();
            String path = DriggyConfig.customFontPath();
            if (path.isEmpty()) return true;
            File src = new File(path);
            if (!src.isFile()) return true;
            byte[] data = readFileBytes(src);
            if (data == null) return false;
            writeBytesAtomic(undoFile, data);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void restoreCustomFontFromUndo(Context ctx, String targetPath, String targetName) {
        if (ctx == null) return;
        File dir = fontsDir(ctx);
        File undoFile = dir != null ? new File(dir, UNDO_FONT_FILE) : null;
        if (targetPath == null || targetPath.trim().isEmpty() || undoFile == null || !undoFile.isFile()) {
            DriggyConfig.clearCustomFont();
            if (undoFile != null && undoFile.exists()) {
                try {
                    undoFile.delete();
                } catch (Throwable ignored) {
                }
            }
            invalidateCache();
            return;
        }
        try {
            byte[] data = readFileBytes(undoFile);
            ValidationResult val = validateFontBytes(data, targetName);
            if (!val.ok || dir == null) {
                DriggyConfig.clearCustomFont();
                invalidateCache();
                return;
            }
            File dst = new File(dir, CUSTOM_FONT_FILE);
            writeBytesAtomic(dst, data);
            DriggyConfig.setCustomFont(dst.getAbsolutePath(), targetName);
            invalidateCache();
        } catch (Throwable t) {
            DriggyConfig.clearCustomFont();
            invalidateCache();
        }
    }

    static boolean ensureStoredCustomFontHealthy(Context ctx, FontRuntimeChecker checker) {
        if (!DriggyConfig.FONT_CUSTOM.equals(DriggyConfig.fontPreset())) return true;
        String customPath = DriggyConfig.customFontPath();
        File f = customPath.isEmpty() ? null : new File(customPath);
        ValidationResult val = validateFontFile(f, DriggyConfig.customFontName());
        boolean loadOk = val.ok && (checker == null || checker.isLoadable(f));
        if (!loadOk) {
            DriggyConfig.clearCustomFont();
            DriggyConfig.setFontPreset(DriggyConfig.FONT_STANDARD);
            pendingFallbackNotice = "Файл выбранного шрифта недоступен — возвращён стандартный шрифт";
            invalidateCache();
            return false;
        }
        return true;
    }

    static FontPair resolveFontPair(Context ctx) {
        return resolveFontPair(ctx, ANDROID_VERIFIER);
    }

    static FontPair resolveFontPair(Context ctx, final FontRuntimeVerifier verifier) {
        String preset = DriggyConfig.fontPreset();
        String customPath = DriggyConfig.customFontPath();
        long mtime = 0L;
        if (DriggyConfig.FONT_CUSTOM.equals(preset) && !customPath.isEmpty()) {
            File f = new File(customPath);
            mtime = f.isFile() ? f.lastModified() : -1L;
        }
        String key = preset + "|" + customPath + "|" + mtime;
        FontPair known = cachedPair;
        if (known != null && key.equals(cachedKey)) {
            return known;
        }

        if (DriggyConfig.FONT_CUSTOM.equals(preset)) {
            File f = customPath.isEmpty() ? null : new File(customPath);
            final Typeface[] loadedRef = new Typeface[1];
            boolean healthy = ensureStoredCustomFontHealthy(ctx, new FontRuntimeChecker() {
                @Override
                public boolean isLoadable(File file) {
                    if (verifier == null) return false;
                    loadedRef[0] = verifier.loadAndVerify(file);
                    return loadedRef[0] != null;
                }
            });
            if (!healthy || loadedRef[0] == null) {
                preset = DriggyConfig.FONT_STANDARD;
            } else {
                Typeface med = makeMediumVariant(loadedRef[0]);
                FontPair out = new FontPair(loadedRef[0], med);
                cachedKey = key;
                cachedPair = out;
                return out;
            }
        }

        FontPair out = builtinFontPair(preset);
        cachedKey = preset + "||0";
        cachedPair = out;
        return out;
    }

    static FontPair builtinFontPair(String preset) {
        if (DriggyConfig.FONT_SERIF.equals(preset)) {
            return new FontPair(Typeface.SERIF, Typeface.create(Typeface.SERIF, Typeface.BOLD));
        }
        if (DriggyConfig.FONT_CONDENSED.equals(preset)) {
            Typeface reg = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
            Typeface med = Build.VERSION.SDK_INT >= 28
                    ? Typeface.create(reg, 600, false)
                    : Typeface.create("sans-serif-condensed", Typeface.BOLD);
            return new FontPair(reg, med);
        }
        if (DriggyConfig.FONT_MONO.equals(preset)) {
            return new FontPair(Typeface.MONOSPACE, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        }
        return new FontPair(
                Typeface.create("sans-serif", Typeface.NORMAL),
                Typeface.create("sans-serif-medium", Typeface.NORMAL)
        );
    }

    static void applyToViewTree(View root, FontPair pair) {
        if (root == null || pair == null) return;
        if (DriggyConfig.FONT_STANDARD.equals(DriggyConfig.fontPreset())) {
            // При стандартном шрифте сохраняем точные системные начертания интерфейса.
            return;
        }
        applyTreeRecursive(root, pair);
    }

    private static void applyTreeRecursive(View view, FontPair pair) {
        if (view == null) return;
        Object roleObj = view.getTag(TAG_FONT_ROLE);
        if (ROLE_KEEP.equals(roleObj)) return;
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            Typeface existing = tv.getTypeface();
            boolean useMedium = ROLE_MEDIUM.equals(roleObj)
                    || (existing != null && (existing.isBold() || isKnownMediumRef(existing)));
            Typeface target = useMedium ? pair.medium : pair.regular;
            if (target != null && tv.getTypeface() != target) {
                tv.setTypeface(target);
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyTreeRecursive(vg.getChildAt(i), pair);
            }
        }
    }

    private static boolean isKnownMediumRef(Typeface tf) {
        if (tf == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                return tf.getWeight() >= 500;
            }
        } catch (Throwable ignored) {
        }
        return tf.isBold();
    }

    private static Typeface makeMediumVariant(Typeface base) {
        if (base == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                return Typeface.create(base, 600, false);
            }
        } catch (Throwable ignored) {
        }
        return Typeface.create(base, Typeface.BOLD);
    }

    private static Typeface loadAndroidTypefaceChecked(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            Typeface tf = Typeface.createFromFile(file);
            if (tf == null) return null;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(24f);
            p.setTypeface(tf);
            float w = p.measureText("Привет Aa 123");
            if (w <= 0f || Float.isNaN(w)) return null;
            return tf;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File fontsDir(Context ctx) {
        if (ctx == null) return null;
        File base = ctx.getFilesDir();
        if (base == null) return null;
        File dir = new File(base, FONTS_DIR);
        if (!dir.exists() && !dir.mkdirs()) return null;
        return dir;
    }

    private static void writeBytesAtomic(File target, byte[] data) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".part");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.flush();
        }
        if (target.exists() && !target.delete()) {
            // fallback rewrite
            try (FileOutputStream fos = new FileOutputStream(target, false)) {
                fos.write(data);
                fos.flush();
            }
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target, false)) {
                fos.write(data);
                fos.flush();
            }
            tmp.delete();
        }
    }

    private static byte[] readFileBytes(File file) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(file)) {
            return readBytesLimited(fis, MAX_FONT_BYTES);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readBytesLimited(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String extractNameFromNameTable(byte[] data, int tableOffset, int tableLen) {
        if (tableOffset < 0 || tableOffset + 6 > data.length || tableLen < 6) return "";
        int count = readU16(data, tableOffset + 2);
        int stringOffset = readU16(data, tableOffset + 4);
        int storageStart = tableOffset + stringOffset;
        if (storageStart > data.length || count > 512) return "";

        String family = "";
        String full = "";
        for (int i = 0; i < count; i++) {
            int rec = tableOffset + 6 + i * 12;
            if (rec + 12 > data.length) break;
            int platformId = readU16(data, rec);
            int nameId = readU16(data, rec + 6);
            int len = readU16(data, rec + 8);
            int off = readU16(data, rec + 10);
            if (nameId != 1 && nameId != 4) continue;
            if (len <= 0 || len > 160) continue;
            int pos = storageStart + off;
            if (pos < storageStart || pos + len > data.length) continue;

            String decoded;
            if (platformId == 3 || platformId == 0) {
                if ((len & 1) != 0) continue;
                decoded = new String(data, pos, len, StandardCharsets.UTF_16BE).trim();
            } else {
                decoded = new String(data, pos, len, StandardCharsets.US_ASCII).trim();
            }
            decoded = sanitizeDisplayName(decoded);
            if (decoded.isEmpty()) continue;
            if (nameId == 4 && (platformId == 3 || full.isEmpty())) {
                full = decoded;
            } else if (nameId == 1 && (platformId == 3 || family.isEmpty())) {
                family = decoded;
            }
        }
        return !full.isEmpty() ? full : family;
    }

    private static String sanitizeDisplayName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= 0x20 && ch != '\u007F') sb.append(ch);
        }
        String clean = sb.toString().trim();
        if (clean.length() > 36) clean = clean.substring(0, 36).trim();
        return clean;
    }

    private static String cleanFallbackName(String raw) {
        if (raw == null) return "Мой шрифт";
        String clean = raw.trim();
        int dot = clean.lastIndexOf('.');
        if (dot > 0) clean = clean.substring(0, dot);
        clean = sanitizeDisplayName(clean.replace('_', ' '));
        return clean.isEmpty() ? "Мой шрифт" : clean;
    }

    private static int readU16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int readS32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static int readU32(byte[] b, int off) {
        return readS32(b, off);
    }

    private static long readU32Unsigned(byte[] b, int off) {
        return readS32(b, off) & 0xFFFFFFFFL;
    }
}
