/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Реализация на Kotlin/dexlib2; перехват базового цвета (#FE2C55) основан на идее
 * MargyT (https://git.narez.xyz/narezany/MargyT, @narezany), а патчи палитры Compose,
 * TuxIconDrawable, TuxAlertBadgeLayout и Lottie добавлены независимо для Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.patches

import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.FastDexMethodScanner
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import dev.driggy.core.BytecodePatch
import dev.driggy.core.Fingerprint
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Комплексно перекрашивает акценты TikTok (#FE2C55 / #FF4C3A и сине-бирюзовые #0075FA / #20D5EC):
 * константы, Android UI/Resources/Drawable/TuxView, TuxIconDrawable, TuxAlertBadgeLayout,
 * обфусцированный резолвер атрибутов Tux (LX/02vA), Compose ColorKt/TuxComposeTheme и Lottie-иконки.
 */
object AccentColorPatch : BytecodePatch {

    private const val TIKTOK_PINK = 0xFFFE2C55.toInt()
    private const val HOOK = "Ldev/driggy/tiktok/AccentHook;"

    private val ACCENT_CONST_INTS = intArrayOf(
        TIKTOK_PINK,
        0xFF20D5EC.toInt(),
        0xFF25F4EE.toInt(),
        0xFF10A2C5.toInt(),
        0xFF00A2C9.toInt(),
        0xFF0075FA.toInt(),
        0xFF0075FF.toInt(),
        0xFF0094FF.toInt(),
        0xFF00FFA3.toInt(),
        0xFFFF3B5C.toInt(),
        0xFFFF4C3A.toInt(),
        0xFFF1204A.toInt(),
        0xFFDC2750.toInt(),
        0xFF3D6AF2.toInt(),
        0xFFE10543.toInt(),
        0xFFEA284E.toInt(),
        0xFFFACE15.toInt(),
        0xFFB50030.toInt(),
        0xFF008192.toInt(),
        0xFF00BAD0.toInt(),
        0xFF008568.toInt(),
        0xFF008388.toInt(),
        0xFF21C1C8.toInt(),
        0xFF006674.toInt(),
        0xFF006951.toInt(),
    )

    private const val RES = "Landroid/content/res/Resources;"
    private const val RES_THEME = "Landroid/content/res/Resources\$Theme;"
    private const val TYPED_ARRAY = "Landroid/content/res/TypedArray;"
    private const val CTX = "Landroid/content/Context;"
    private const val CTX_COMPAT = "Landroidx/core/content/ContextCompat;"
    private const val CSL = "Landroid/content/res/ColorStateList;"
    private const val PAINT = "Landroid/graphics/Paint;"
    private const val TEXT_PAINT = "Landroid/text/TextPaint;"
    private const val GRADIENT = "Landroid/graphics/drawable/GradientDrawable;"
    private const val DRAWABLE = "Landroid/graphics/drawable/Drawable;"
    private const val BITMAP = "Landroid/graphics/Bitmap;"
    private const val TEXT_VIEW = "Landroid/widget/TextView;"
    private const val APPCOMPAT_TEXT = "Landroidx/appcompat/widget/AppCompatTextView;"
    private const val TUX_TEXT = "Lcom/bytedance/tux/input/TuxTextView;"
    private const val TUX_ICON = "Lcom/bytedance/tux/icon/TuxIconView;"
    private const val TUX_ICON_DRAWABLE = "Lcom/bytedance/tux/drawable/TuxIconDrawable;"
    private const val TUX_BADGE = "Lcom/bytedance/tux/badge/TuxAlertBadgeLayout;"
    private const val IMAGE_VIEW = "Landroid/widget/ImageView;"
    private const val APPCOMPAT_IMAGE = "Landroidx/appcompat/widget/AppCompatImageView;"
    private const val DRAWABLE_COMPAT = "Landroidx/core/graphics/drawable/DrawableCompat;"
    private const val COMPOUND_BTN = "Landroid/widget/CompoundButton;"
    private const val SWITCH_WIDGET = "Landroid/widget/Switch;"
    private const val VIEW = "Landroid/view/View;"
    private const val WINDOW = "Landroid/view/Window;"
    private const val PORTER_MODE = "Landroid/graphics/PorterDuff\$Mode;"
    private const val JAVA_INT = "Ljava/lang/Integer;"

    private const val ANCHOR_COMPOSE_COLOR = "Color only works with ColorSpaces with 3 components"
    private const val ANCHOR_LOTTIE_IMAGES = "You must set an images folder before loading an image."
    private const val COMPOSE_DARK_MINT_CONST = 0x00000000FF00F1C8L

    private val redirects = listOf(
        PatchHelpers.CallRedirect(PAINT, "setColor", listOf("I"), "V", HOOK, "setColor", listOf(PAINT, "I")),
        PatchHelpers.CallRedirect(TEXT_PAINT, "setColor", listOf("I"), "V", HOOK, "setColor", listOf(PAINT, "I")),
        PatchHelpers.CallRedirect(GRADIENT, "setColor", listOf("I"), "V", HOOK, "setColor", listOf(GRADIENT, "I")),
        PatchHelpers.CallRedirect(GRADIENT, "setColors", listOf("[I"), "V", HOOK, "setColors", listOf(GRADIENT, "[I")),
        PatchHelpers.CallRedirect(DRAWABLE, "setTint", listOf("I"), "V", HOOK, "setTint", listOf(DRAWABLE, "I")),
        PatchHelpers.CallRedirect(DRAWABLE, "setTintList", listOf(CSL), "V", HOOK, "setTintList", listOf(DRAWABLE, CSL)),
        PatchHelpers.CallRedirect(DRAWABLE_COMPAT, "setTint", listOf(DRAWABLE, "I"), "V", HOOK, "setTint", listOf(DRAWABLE, "I"), isStatic = true),
        PatchHelpers.CallRedirect(DRAWABLE_COMPAT, "setTintList", listOf(DRAWABLE, CSL), "V", HOOK, "setTintList", listOf(DRAWABLE, CSL), isStatic = true),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setTextColor", listOf("I"), "V", HOOK, "setTextColor", listOf(TEXT_VIEW, "I")),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setTextColor", listOf(CSL), "V", HOOK, "setTextColor", listOf(TEXT_VIEW, CSL)),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setHintTextColor", listOf("I"), "V", HOOK, "setHintTextColor", listOf(TEXT_VIEW, "I")),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setHintTextColor", listOf(CSL), "V", HOOK, "setHintTextColor", listOf(TEXT_VIEW, CSL)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setTextColor", listOf("I"), "V", HOOK, "setTextColor", listOf(TEXT_VIEW, "I")),
        PatchHelpers.CallRedirect(TUX_TEXT, "setTextColor", listOf(CSL), "V", HOOK, "setTextColor", listOf(TEXT_VIEW, CSL)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setHintTextColor", listOf("I"), "V", HOOK, "setHintTextColor", listOf(TEXT_VIEW, "I")),
        PatchHelpers.CallRedirect(TUX_TEXT, "setHintTextColor", listOf(CSL), "V", HOOK, "setHintTextColor", listOf(TEXT_VIEW, CSL)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setTextColorRes", listOf("I"), "V", HOOK, "setTextColorRes", listOf(TEXT_VIEW, "I")),
        PatchHelpers.CallRedirect(TUX_ICON, "setTintColor", listOf("I"), "V", HOOK, "setTintColor", listOf(TUX_ICON, "I")),
        PatchHelpers.CallRedirect(TUX_ICON, "setTintColorRes", listOf("I"), "V", HOOK, "setTintColorRes", listOf(TUX_ICON, "I")),
        PatchHelpers.CallRedirect(TUX_ICON, "setColor", listOf("I"), "V", HOOK, "setColor", listOf(TUX_ICON, "I")),
        PatchHelpers.CallRedirect(TUX_ICON_DRAWABLE, "LJFF", listOf("I"), "V", HOOK, "setTuxIconColor", listOf(TUX_ICON_DRAWABLE, "I")),
        PatchHelpers.CallRedirect(TUX_ICON_DRAWABLE, "LJIIIIZZ", listOf(DRAWABLE, "I"), "V", HOOK, "setTuxIconColorFilter", listOf(DRAWABLE, "I"), isStatic = true),
        PatchHelpers.CallRedirect(TUX_BADGE, "setBadgeBackgroundColor", listOf("I"), "V", HOOK, "setBadgeBackgroundColor", listOf(TUX_BADGE, "I")),
        PatchHelpers.CallRedirect(IMAGE_VIEW, "setColorFilter", listOf("I"), "V", HOOK, "setColorFilter", listOf(IMAGE_VIEW, "I")),
        PatchHelpers.CallRedirect(IMAGE_VIEW, "setColorFilter", listOf("I", PORTER_MODE), "V", HOOK, "setColorFilter", listOf(IMAGE_VIEW, "I", PORTER_MODE)),
        PatchHelpers.CallRedirect(IMAGE_VIEW, "setImageTintList", listOf(CSL), "V", HOOK, "setImageTintList", listOf(IMAGE_VIEW, CSL)),
        PatchHelpers.CallRedirect(VIEW, "setBackgroundColor", listOf("I"), "V", HOOK, "setBackgroundColor", listOf(VIEW, "I")),
        PatchHelpers.CallRedirect(VIEW, "setBackground", listOf(DRAWABLE), "V", HOOK, "setBackground", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(VIEW, "setBackgroundDrawable", listOf(DRAWABLE), "V", HOOK, "setBackgroundDrawable", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(VIEW, "setBackgroundResource", listOf("I"), "V", HOOK, "setBackgroundResource", listOf(VIEW, "I")),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setBackground", listOf(DRAWABLE), "V", HOOK, "setBackground", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(TEXT_VIEW, "setBackgroundResource", listOf("I"), "V", HOOK, "setBackgroundResource", listOf(VIEW, "I")),
        PatchHelpers.CallRedirect(APPCOMPAT_TEXT, "setBackgroundDrawable", listOf(DRAWABLE), "V", HOOK, "setBackgroundDrawable", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(APPCOMPAT_TEXT, "setBackgroundResource", listOf("I"), "V", HOOK, "setBackgroundResource", listOf(VIEW, "I")),
        PatchHelpers.CallRedirect(TUX_TEXT, "setBackground", listOf(DRAWABLE), "V", HOOK, "setBackground", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(TUX_TEXT, "setBackgroundResource", listOf("I"), "V", HOOK, "setBackgroundResource", listOf(VIEW, "I")),
        PatchHelpers.CallRedirect(IMAGE_VIEW, "setBackground", listOf(DRAWABLE), "V", HOOK, "setBackground", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(IMAGE_VIEW, "setBackgroundDrawable", listOf(DRAWABLE), "V", HOOK, "setBackgroundDrawable", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(APPCOMPAT_IMAGE, "setBackgroundDrawable", listOf(DRAWABLE), "V", HOOK, "setBackgroundDrawable", listOf(VIEW, DRAWABLE)),
        PatchHelpers.CallRedirect(VIEW, "setBackgroundTintList", listOf(CSL), "V", HOOK, "setBackgroundTintList", listOf(VIEW, CSL)),
        PatchHelpers.CallRedirect(COMPOUND_BTN, "setButtonTintList", listOf(CSL), "V", HOOK, "setButtonTintList", listOf(COMPOUND_BTN, CSL)),
        PatchHelpers.CallRedirect(SWITCH_WIDGET, "setTrackTintList", listOf(CSL), "V", HOOK, "setTrackTintList", listOf(SWITCH_WIDGET, CSL)),
        PatchHelpers.CallRedirect(SWITCH_WIDGET, "setThumbTintList", listOf(CSL), "V", HOOK, "setThumbTintList", listOf(SWITCH_WIDGET, CSL)),
        PatchHelpers.CallRedirect(WINDOW, "setStatusBarColor", listOf("I"), "V", HOOK, "setStatusBarColor", listOf(WINDOW, "I")),
        PatchHelpers.CallRedirect(WINDOW, "setNavigationBarColor", listOf("I"), "V", HOOK, "setNavigationBarColor", listOf(WINDOW, "I")),
        PatchHelpers.CallRedirect(CSL, "valueOf", listOf("I"), CSL, HOOK, "valueOf", listOf("I"), isStatic = true),
        PatchHelpers.CallRedirect(CTX, "getColor", listOf("I"), "I", HOOK, "getColor", listOf(CTX, "I")),
        PatchHelpers.CallRedirect(CTX, "getColorStateList", listOf("I"), CSL, HOOK, "getColorStateList", listOf(CTX, "I")),
        PatchHelpers.CallRedirect(CTX, "getDrawable", listOf("I"), DRAWABLE, HOOK, "getDrawable", listOf(CTX, "I")),
        PatchHelpers.CallRedirect(RES, "getColor", listOf("I"), "I", HOOK, "getColor", listOf(RES, "I")),
        PatchHelpers.CallRedirect(RES, "getColor", listOf("I", RES_THEME), "I", HOOK, "getColor", listOf(RES, "I", RES_THEME)),
        PatchHelpers.CallRedirect(RES, "getColorStateList", listOf("I"), CSL, HOOK, "getColorStateList", listOf(RES, "I")),
        PatchHelpers.CallRedirect(RES, "getColorStateList", listOf("I", RES_THEME), CSL, HOOK, "getColorStateList", listOf(RES, "I", RES_THEME)),
        PatchHelpers.CallRedirect(RES, "getDrawable", listOf("I"), DRAWABLE, HOOK, "getDrawable", listOf(RES, "I")),
        PatchHelpers.CallRedirect(RES, "getDrawable", listOf("I", RES_THEME), DRAWABLE, HOOK, "getDrawable", listOf(RES, "I", RES_THEME)),
        PatchHelpers.CallRedirect(TYPED_ARRAY, "getColor", listOf("II"), "I", HOOK, "getColor", listOf(TYPED_ARRAY, "I", "I")),
        PatchHelpers.CallRedirect(TYPED_ARRAY, "getColorStateList", listOf("I"), CSL, HOOK, "getColorStateList", listOf(TYPED_ARRAY, "I")),
        PatchHelpers.CallRedirect(CTX_COMPAT, "getColor", listOf(CTX, "I"), "I", HOOK, "getCompatColor", listOf(CTX, "I"), isStatic = true),
        PatchHelpers.CallRedirect(CTX_COMPAT, "getColorStateList", listOf(CTX, "I"), CSL, HOOK, "getCompatColorStateList", listOf(CTX, "I"), isStatic = true),
        PatchHelpers.CallRedirect(CTX_COMPAT, "getDrawable", listOf(CTX, "I"), DRAWABLE, HOOK, "getCompatDrawable", listOf(CTX, "I"), isStatic = true),
    )

    private val targetOwners = setOf(
        PAINT, TEXT_PAINT, GRADIENT, DRAWABLE, DRAWABLE_COMPAT, TEXT_VIEW, APPCOMPAT_TEXT,
        TUX_TEXT, TUX_ICON, TUX_ICON_DRAWABLE, TUX_BADGE, IMAGE_VIEW, APPCOMPAT_IMAGE,
        COMPOUND_BTN, SWITCH_WIDGET, VIEW, WINDOW, CSL, CTX, CTX_COMPAT, RES, TYPED_ARRAY,
    )

    private val accentConstRef = ImmutableMethodReference(HOOK, "accent", emptyList(), "I")
    private val swapConstRef = ImmutableMethodReference(HOOK, "swapConst", listOf("I"), "I")
    private val swapAttrColorRef = ImmutableMethodReference(HOOK, "swapAttrColor", listOf(JAVA_INT), JAVA_INT)
    private val onTuxIconCreatedRef = ImmutableMethodReference(HOOK, "onTuxIconCreated", listOf(TUX_ICON_DRAWABLE, CTX, "I"), "V")
    private val onLottieBitmapRef = ImmutableMethodReference(HOOK, "onLottieBitmap", listOf(BITMAP), BITMAP)
    private val swapComposeColorRef = ImmutableMethodReference(HOOK, "swapComposeColor", listOf("J"), "J")
    private val recolorPaletteRef = ImmutableMethodReference(HOOK, "recolorComposePalette", listOf("Ljava/lang/Object;"), "V")

    private val fpPinkConst = Fingerprint(
        name = "AccentPinkConstantsAndSetters",
        description = "Константы акцентов TikTok и UI-методы окраски интерфейса",
        required = true,
    )

    override val id: String = "accent-color"
    override val name: String = "Акцентный цвет интерфейса"
    override val description: String =
        "Перекрашивает розовый акцент, синие переключатели, лайки, репосты, бейджи и Compose-тему."
    override val fingerprints: List<Fingerprint> = listOf(fpPinkConst)

    override fun apply(context: PatchExecutionContext): PatchOutcome {
        val totalConsts = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val dynamicHooks = AtomicInteger(0)
        val hitCounts = ConcurrentHashMap<String, Int>()

        // Обнаруживаем обфусцированные классы (Tux Color Attrs, Compose ColorKt/Palette, Lottie ImageLayer) по отпечаткам
        val discoveredAttrResolvers = ConcurrentHashMap.newKeySet<String>()
        val discoveredComposeColorKt = ConcurrentHashMap.newKeySet<String>()
        val discoveredComposeColorMethods = ConcurrentHashMap.newKeySet<Triple<String, String, List<String>>>()
        val discoveredComposePaletteClasses = ConcurrentHashMap.newKeySet<String>()
        val discoveredComposePaletteBuilders = ConcurrentHashMap.newKeySet<String>()
        val discoveredLottieImageLayers = ConcurrentHashMap.newKeySet<String>()
        val discoveredTuxButtons = ConcurrentHashMap.newKeySet<String>()

        // Проход 1: перехватываем константы и прямые вызовы UI + собираем отпечатки обфусцированных узлов.
        context.forEachDex(parallelism = 4) { entry ->
            val dexFile = entry.dexFile()
            val mask = PatchHelpers.buildTargetMethodMask(dexFile, redirects)
            var constCount = 0
            var callCount = 0

            val mightHaveComposeAnchor = entry.containsAnyAscii(listOf(ANCHOR_COMPOSE_COLOR, ANCHOR_LOTTIE_IMAGES))
            for (cls in entry.classes()) {
                if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue

                collectClassFingerprints(
                    cls = cls,
                    mightHaveStrings = mightHaveComposeAnchor,
                    attrResolvers = discoveredAttrResolvers,
                    composeColorKt = discoveredComposeColorKt,
                    composeColorMethods = discoveredComposeColorMethods,
                    paletteClasses = discoveredComposePaletteClasses,
                    paletteBuilders = discoveredComposePaletteBuilders,
                    lottieLayers = discoveredLottieImageLayers,
                    tuxButtons = discoveredTuxButtons,
                    runtimeProps = context.runtimeProps,
                )

                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    val hasAccentConst = FastDexMethodScanner.mightContainAnyConstInt(impl, ACCENT_CONST_INTS)
                    val mightHaveCall = mask != null && FastDexMethodScanner.mightContainInvokeTarget(impl, mask)
                    val isTuxIconCtor = cls.type == TUX_ICON_DRAWABLE &&
                        method.name == "<init>" &&
                        method.parameterTypes.map { it.toString() } == listOf(CTX, "I")
                    if (!hasAccentConst && !mightHaveCall && !isTuxIconCtor) continue

                    val constHits = if (hasAccentConst) mutableListOf<Pair<Int, Int>>() else emptyList()
                    val callHits = if (mightHaveCall) mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>() else emptyList()

                    var idx = 0
                    for (insn in impl.instructions) {
                        if (hasAccentConst && insn.opcode == Opcode.CONST && insn is OneRegisterInstruction) {
                            val lit = (insn as NarrowLiteralInstruction).narrowLiteral
                            if (lit in ACCENT_CONST_INTS) {
                                (constHits as MutableList).add(idx to lit)
                            }
                        }
                        if (mightHaveCall) {
                            val rule = PatchHelpers.matchCallRule(insn, redirects, targetOwners)
                            if (rule != null) {
                                (callHits as MutableList).add(idx to rule)
                            }
                        }
                        idx++
                    }

                    if (constHits.isEmpty() && callHits.isEmpty() && !isTuxIconCtor) continue

                    val mutable = MutableMethodImplementation(impl)
                    for ((hitIdx, rule) in callHits) {
                        if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                            callCount++
                            hitCounts["${rule.owner}->${rule.methodName}"] =
                                (hitCounts["${rule.owner}->${rule.methodName}"] ?: 0) + 1
                        }
                    }

                    // Сначала заменяем вызовы (1:1 без сдвига индексов), затем константы по убыванию индексов.
                    for ((hitIdx, lit) in constHits.sortedByDescending { it.first }) {
                        val orig = mutable.instructions[hitIdx] as? OneRegisterInstruction ?: continue
                        val regA = orig.registerA
                        if (lit == TIKTOK_PINK) {
                            mutable.replaceInstruction(
                                hitIdx,
                                BuilderInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, accentConstRef),
                            )
                            mutable.addInstruction(hitIdx + 1, BuilderInstruction11x(Opcode.MOVE_RESULT, regA))
                        } else {
                            // Сохраняем исходный `const vA, #lit` и сразу пропускаем через swapConst(vA)
                            val invokeInsn = if (regA < 16) {
                                BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, regA, 0, 0, 0, 0, swapConstRef)
                            } else {
                                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, regA, 1, swapConstRef)
                            }
                            mutable.addInstruction(hitIdx + 1, invokeInsn)
                            mutable.addInstruction(hitIdx + 2, BuilderInstruction11x(Opcode.MOVE_RESULT, regA))
                        }
                        constCount++
                    }

                    if (isTuxIconCtor && injectTuxIconCtorTail(method, mutable)) {
                        dynamicHooks.incrementAndGet()
                    }

                    entry.replaceMethod(cls, method, mutable)
                }
            }

            totalConsts.addAndGet(constCount)
            totalCalls.addAndGet(callCount)
            true
        }

        // Проход 2: внедряем фильтры возвращаемых значений в обнаруженные обфусцированные классы
        // (Tux 0x7f06* attr resolver, Compose ColorKt, палитра Tux Compose, Lottie ImageLayer).
        val targetsPresent = discoveredAttrResolvers.isNotEmpty() ||
            discoveredComposeColorKt.isNotEmpty() ||
            discoveredComposePaletteClasses.isNotEmpty() ||
            discoveredLottieImageLayers.isNotEmpty() ||
            discoveredTuxButtons.isNotEmpty()

        if (targetsPresent) {
            val secondPassMarkers = (
                discoveredAttrResolvers +
                    discoveredComposeColorKt +
                    discoveredComposePaletteClasses +
                    discoveredComposePaletteBuilders +
                    discoveredLottieImageLayers +
                    discoveredTuxButtons
                ).map { it.removePrefix("L") }.distinct()

            val composeRedirectRules = if (discoveredComposeColorMethods.isNotEmpty()) {
                buildComposeColorRules(discoveredComposeColorMethods)
            } else {
                emptyList()
            }
            val tuxButtonRules = buildTuxButtonRules(discoveredTuxButtons)

            context.forEachDex(quickByteMarkers = secondPassMarkers, parallelism = 4) { entry ->
                var localDyn = 0
                val composeMask = if (composeRedirectRules.isNotEmpty()) {
                    PatchHelpers.buildTargetMethodMask(entry.dexFile(), composeRedirectRules)
                } else {
                    null
                }
                val tuxBtnMask = if (tuxButtonRules.isNotEmpty()) {
                    PatchHelpers.buildTargetMethodMask(entry.dexFile(), tuxButtonRules)
                } else {
                    null
                }
                for (cls in entry.classes()) {
                    if (cls.type.startsWith("Ldev/driggy/tiktok/")) continue

                    // 1) Обфусцированный резолвер атрибутов Tux (LX/02vA): методы returning Integer (c Context)
                    if (cls.type in discoveredAttrResolvers) {
                        for (m in cls.methods) {
                            val impl = m.implementation ?: continue
                            if (m.returnType != JAVA_INT) continue
                            val params = m.parameterTypes.map { it.toString() }
                            if (CTX !in params) continue
                            if (injectReturnObjectFilter(impl, swapAttrColorRef, keepResult = true)?.let {
                                    entry.replaceMethod(cls, m, it)
                                    localDyn++
                                    true
                                } == true) continue
                        }
                    }

                    // 2) Lottie ImageLayer (LX/1RMb / LX/02Yx): методы ():Bitmap
                    if (cls.type in discoveredLottieImageLayers) {
                        for (m in cls.methods) {
                            val impl = m.implementation ?: continue
                            if (m.returnType != BITMAP) continue
                            injectReturnObjectFilter(impl, onLottieBitmapRef, keepResult = true)?.let {
                                entry.replaceMethod(cls, m, it)
                                localDyn++
                            }
                        }
                    }

                    // 3) Методы, возвращающие палитру Tux Compose (LX/0BKu) -> recolorComposePalette(palette)
                    if (discoveredComposePaletteClasses.isNotEmpty()) {
                        for (m in cls.methods) {
                            val impl = m.implementation ?: continue
                            if (m.returnType in discoveredComposePaletteClasses) {
                                injectReturnObjectFilter(impl, recolorPaletteRef, keepResult = false)?.let {
                                    entry.replaceMethod(cls, m, it)
                                    localDyn++
                                }
                            }
                        }
                    }

                    // 4) Вызовы setBackground / setBackgroundDrawable / setBackgroundResource на обфусцированном TuxButton
                    if (tuxBtnMask != null) {
                        for (m in cls.methods) {
                            val impl = m.implementation ?: continue
                            if (!FastDexMethodScanner.mightContainInvokeTarget(impl, tuxBtnMask)) continue
                            val btnHits = mutableListOf<Pair<Int, PatchHelpers.CallRedirect>>()
                            var idx = 0
                            for (insn in impl.instructions) {
                                val r = PatchHelpers.matchCallRule(insn, tuxButtonRules, discoveredTuxButtons)
                                if (r != null) btnHits.add(idx to r)
                                idx++
                            }
                            if (btnHits.isNotEmpty()) {
                                val mutable = MutableMethodImplementation(impl)
                                var changed = false
                                for ((hitIdx, rule) in btnHits) {
                                    if (PatchHelpers.rewriteCallInstruction(mutable, hitIdx, rule)) {
                                        localDyn++
                                        changed = true
                                    }
                                }
                                if (changed) entry.replaceMethod(cls, m, mutable)
                            }
                        }
                    }

                    // 5) Compose ColorKt (LX/01NZ): статические методы, возвращающие J кроме строителя палитры
                    if (composeMask != null && cls.type !in discoveredComposePaletteBuilders) {
                        for (m in cls.methods) {
                            val impl = m.implementation ?: continue
                            if (!FastDexMethodScanner.mightContainInvokeTarget(impl, composeMask)) continue
                            var anyHit = false
                            val hitList = mutableListOf<Int>()
                            var idx = 0
                            for (insn in impl.instructions) {
                                if (PatchHelpers.matchCallRule(insn, composeRedirectRules, discoveredComposeColorKt) != null) {
                                    hitList.add(idx)
                                }
                                idx++
                            }
                            if (hitList.isNotEmpty()) {
                                val mutable = MutableMethodImplementation(impl)
                                for (hitIdx in hitList.sortedDescending()) {
                                    if (injectWideReturnFilterAfterCall(mutable, hitIdx)) {
                                        anyHit = true
                                        localDyn++
                                    }
                                }
                                if (anyHit) entry.replaceMethod(cls, m, mutable)
                            }
                        }
                    }
                }
                dynamicHooks.addAndGet(localDyn)
                true
            }
        }

        val c = totalConsts.get()
        val m = totalCalls.get()
        val d = dynamicHooks.get()
        if (c == 0 && m == 0) {
            return PatchOutcome(
                patchId = id,
                patchName = name,
                status = PatchOutcome.Status.FAILED_FINGERPRINT,
                replacements = 0,
                details = "Не найдены акцентные константы и методы окраски",
                missingFingerprints = listOf(fpPinkConst.name),
            )
        }
        return PatchOutcome(
            patchId = id,
            patchName = name,
            status = PatchOutcome.Status.APPLIED,
            replacements = c + m + d,
            details = "Констант=$c, UI/Color вызовов=$m, динам. узлов=$d " +
                "(tuxAttr=${discoveredAttrResolvers.size}, palette=${discoveredComposePaletteClasses.size}, lottie=${discoveredLottieImageLayers.size})",
        )
    }

    private fun collectClassFingerprints(
        cls: ClassDef,
        mightHaveStrings: Boolean,
        attrResolvers: MutableSet<String>,
        composeColorKt: MutableSet<String>,
        composeColorMethods: MutableSet<Triple<String, String, List<String>>>,
        paletteClasses: MutableSet<String>,
        paletteBuilders: MutableSet<String>,
        lottieLayers: MutableSet<String>,
        tuxButtons: MutableSet<String>,
        runtimeProps: MutableMap<String, String>,
    ) {
        if (cls.superclass == TUX_TEXT && cls.methods.any { it.name.startsWith("setDefaultTintColorRes") }) {
            tuxButtons.add(cls.type)
        }
        // TuxIconDrawable вызывает статический резолвер (ILandroid/content/Context;)Ljava/lang/Integer;
        // и имеет обфусцированные поля Drawable/Integer, имена которых меняются между версиями TikTok.
        if (cls.type == TUX_ICON_DRAWABLE) {
            inspectTuxIconDrawable(cls, attrResolvers, runtimeProps)
        }

        // Строитель палитры Compose содержит константу COMPOSE_DARK_MINT_CONST (#FF00F1C8) и возвращает объект палитры (LX/0BKu)
        var hasComposeStr = false
        for (m in cls.methods) {
            val impl = m.implementation ?: continue
            var hasMintLong = false
            var hasLottieStr = false
            for (insn in impl.instructions) {
                if (insn is WideLiteralInstruction && insn.wideLiteral == COMPOSE_DARK_MINT_CONST) {
                    hasMintLong = true
                } else if (mightHaveStrings && insn is ReferenceInstruction) {
                    val str = (insn.reference as? StringReference)?.string ?: continue
                    if (str == ANCHOR_COMPOSE_COLOR) hasComposeStr = true
                    else if (str == ANCHOR_LOTTIE_IMAGES) hasLottieStr = true
                }
            }
            if (hasMintLong) {
                paletteBuilders.add(cls.type)
                if (m.returnType.startsWith("L") && m.returnType != "Ljava/lang/Object;") {
                    paletteClasses.add(m.returnType)
                }
            }
            if (hasLottieStr) lottieLayers.add(cls.type)
        }
        if (hasComposeStr) {
            composeColorKt.add(cls.type)
            for (m in cls.methods) {
                if ((m.accessFlags and AccessFlags.STATIC.value) != 0 && m.returnType == "J") {
                    composeColorMethods.add(
                        Triple(cls.type, m.name, m.parameterTypes.map { it.toString() }),
                    )
                }
            }
        }
    }

    private fun buildComposeColorRules(
        methods: Set<Triple<String, String, List<String>>>,
    ): List<PatchHelpers.CallRedirect> = methods.map { (owner, name, params) ->
        PatchHelpers.CallRedirect(owner, name, params, "J", HOOK, "swapComposeColor", listOf("J"), isStatic = true)
    }

    private fun buildTuxButtonRules(
        tuxButtons: Set<String>,
    ): List<PatchHelpers.CallRedirect> = tuxButtons.flatMap { owner ->
        listOf(
            PatchHelpers.CallRedirect(owner, "setBackground", listOf(DRAWABLE), "V", HOOK, "setBackground", listOf(VIEW, DRAWABLE)),
            PatchHelpers.CallRedirect(owner, "setBackgroundDrawable", listOf(DRAWABLE), "V", HOOK, "setBackgroundDrawable", listOf(VIEW, DRAWABLE)),
            PatchHelpers.CallRedirect(owner, "setBackgroundResource", listOf("I"), "V", HOOK, "setBackgroundResource", listOf(VIEW, "I")),
        )
    }

    private fun inspectTuxIconDrawable(
        cls: ClassDef,
        attrResolvers: MutableSet<String>,
        runtimeProps: MutableMap<String, String>,
    ) {
        for (m in cls.methods) {
            val impl = m.implementation ?: continue
            val params = m.parameterTypes.map { it.toString() }
            if (params == listOf("I", CTX)) {
                for (insn in impl.instructions) {
                    val mr = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                    if (mr.returnType == JAVA_INT && mr.parameterTypes.map { it.toString() } == listOf("I", CTX)) {
                        attrResolvers.add(mr.definingClass)
                    }
                }
            } else if (m.name == "<init>" && params == listOf(CTX, "I")) {
                for (insn in impl.instructions) {
                    if (insn.opcode != Opcode.IPUT_OBJECT) continue
                    val fr = (insn as? ReferenceInstruction)?.reference as? com.android.tools.smali.dexlib2.iface.reference.FieldReference ?: continue
                    if (fr.definingClass == TUX_ICON_DRAWABLE && fr.type == DRAWABLE) {
                        runtimeProps.putIfAbsent("tux_icon_drawable_field", fr.name)
                        break
                    }
                }
            } else if ((m.accessFlags and AccessFlags.STATIC.value) == 0 && m.returnType == "V" && params == listOf("I")) {
                var callsIntegerValueOf = false
                var tintFieldCandidate: String? = null
                for (insn in impl.instructions) {
                    val ref = (insn as? ReferenceInstruction)?.reference
                    if (ref is MethodReference &&
                        ref.definingClass == JAVA_INT &&
                        ref.name == "valueOf" &&
                        ref.returnType == JAVA_INT
                    ) {
                        callsIntegerValueOf = true
                    } else if (insn.opcode == Opcode.IPUT_OBJECT &&
                        ref is com.android.tools.smali.dexlib2.iface.reference.FieldReference &&
                        ref.definingClass == TUX_ICON_DRAWABLE &&
                        ref.type == JAVA_INT
                    ) {
                        tintFieldCandidate = ref.name
                    }
                }
                if (callsIntegerValueOf && tintFieldCandidate != null) {
                    runtimeProps.putIfAbsent("tux_icon_tint_field", tintFieldCandidate)
                }
            }
        }
    }

    private fun injectTuxIconCtorTail(method: Method, mutable: MutableMethodImplementation): Boolean {
        val paramCount = 1 + method.parameterTypes.size // this + Context + int
        val localCount = mutable.registerCount - paramCount
        if (localCount < 0) return false
        val rets = mutableListOf<Int>()
        for ((i, insn) in mutable.instructions.withIndex()) {
            if (insn.opcode == Opcode.RETURN_VOID) rets.add(i)
        }
        if (rets.isEmpty()) return false
        for (idx in rets.sortedDescending()) {
            mutable.replaceInstruction(
                idx,
                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, localCount, paramCount, onTuxIconCreatedRef),
            )
            mutable.addInstruction(idx + 1, BuilderInstruction10x(Opcode.RETURN_VOID))
        }
        return true
    }

    private fun injectReturnObjectFilter(
        impl: MethodImplementation,
        hookRef: ImmutableMethodReference,
        keepResult: Boolean,
    ): MutableMethodImplementation? {
        val rets = mutableListOf<Int>()
        for ((idx, insn) in impl.instructions.withIndex()) {
            if (insn.opcode == Opcode.RETURN_OBJECT && insn is OneRegisterInstruction) {
                rets.add(idx)
            }
        }
        if (rets.isEmpty()) return null
        val mutable = MutableMethodImplementation(impl)
        for (idx in rets.sortedDescending()) {
            val orig = mutable.instructions[idx] as? OneRegisterInstruction ?: continue
            val regA = orig.registerA
            val invokeInsn = if (regA < 16) {
                BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, regA, 0, 0, 0, 0, hookRef)
            } else {
                BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, regA, 1, hookRef)
            }
            mutable.replaceInstruction(idx, invokeInsn)
            if (keepResult) {
                mutable.addInstruction(idx + 1, BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, regA))
                mutable.addInstruction(idx + 2, BuilderInstruction11x(Opcode.RETURN_OBJECT, regA))
            } else {
                mutable.addInstruction(idx + 1, BuilderInstruction11x(Opcode.RETURN_OBJECT, regA))
            }
        }
        return mutable
    }

    private fun injectWideReturnFilterAfterCall(mutable: MutableMethodImplementation, callIdx: Int): Boolean {
        if (callIdx + 1 >= mutable.instructions.size) return false
        val next = mutable.instructions[callIdx + 1]
        if (next.opcode != Opcode.MOVE_RESULT_WIDE || next !is OneRegisterInstruction) return false
        val regA = next.registerA
        val invokeInsn = BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, regA, 2, swapComposeColorRef)
        mutable.addInstruction(callIdx + 2, invokeInsn)
        mutable.addInstruction(callIdx + 3, BuilderInstruction11x(Opcode.MOVE_RESULT_WIDE, regA))
        return true
    }
}
