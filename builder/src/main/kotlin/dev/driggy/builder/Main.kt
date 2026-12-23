/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.builder

import com.android.apksig.ApkVerifier
import dev.driggy.core.DriggyPatchEngine
import dev.driggy.core.PatchOutcome
import dev.driggy.core.TikTokSignature
import dev.driggy.patches.DriggyPatches
import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    var inputPath: String? = null
    var downloadLatest = false
    var outputPath: String? = null
    var keystorePath: String? = null
    var badgesJsonPath: String? = null
    val disabledIds = HashSet<String>()
    var installOnDevice = false
    var helpRequested = false

    var i = 0
    while (i < args.size) {
        when (val arg = args[i]) {
            "--help", "-h" -> helpRequested = true
            "--download", "-d" -> downloadLatest = true
            "--install" -> installOnDevice = true
            "--input", "-i" -> inputPath = args.getOrNull(++i)
                ?: fail("После --input нужно указать путь к APK/.apks/.apkm/.xapk.")
            "--out", "-o" -> outputPath = args.getOrNull(++i)
                ?: fail("После --out нужно указать путь к итоговому APK.")
            "--keystore", "-k" -> keystorePath = args.getOrNull(++i)
                ?: fail("После --keystore нужно указать путь к файлу ключа (.p12).")
            "--badges", "-b" -> badgesJsonPath = args.getOrNull(++i)
                ?: fail("После --badges нужно указать путь к badges.json.")
            "--disable" -> {
                val raw = args.getOrNull(++i) ?: fail("После --disable нужно указать ID патчей через запятую.")
                raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { disabledIds.add(it) }
            }
            else -> {
                if (!arg.startsWith("-") && inputPath == null) {
                    inputPath = arg
                } else {
                    fail("Неизвестный параметр: $arg (используйте --help).")
                }
            }
        }
        i++
    }

    if (helpRequested || (!downloadLatest && inputPath == null)) {
        printUsage()
        if (!helpRequested) exitProcess(1)
        return
    }

    val projectRoot = resolveProjectRoot()
    val workDir = File(projectRoot, "work").apply { mkdirs() }
    val distDir = File(projectRoot, "dist").apply { mkdirs() }

    val sourceFile = if (downloadLatest) {
        println("==> Получение официального APK TikTok из каталога MargyT...")
        ApkDownloader.fetchLatestFromMargyT(workDir) { done, total, status ->
            if (total > 0L) {
                val pct = (done * 100L / total).coerceIn(0, 100)
                println("    [$pct%] $status (${done / (1024 * 1024)} / ${total / (1024 * 1024)} МБ)")
            } else {
                println("    $status")
            }
        }
    } else {
        File(inputPath!!).let { f ->
            if (f.isAbsolute || f.exists()) f else File(projectRoot, inputPath!!)
        }
    }

    if (!sourceFile.isFile) {
        fail("Входной файл не найден: ${sourceFile.absolutePath}")
    }

    println("==> Проверка сертификата и манифеста: ${sourceFile.name}...")
    if (!TikTokSignature.isReferenceConfigured()) {
        fail("Константа OFFICIAL_TIKTOK_CERT_SHA256 не заполнена!")
    }

    val inspectWork = File(workDir, "inspect")
    val inspection = DriggyPatchEngine.inspectInput(
        inputFile = sourceFile,
        workDir = inspectWork,
        onProgress = { msg -> println("    $msg") },
    )
    if (!inspection.prepared.signature.valid) {
        fail("Подпись входного APK НЕ совпадает с официальным сертификатом TikTok: ${inspection.prepared.signature.message}")
    }

    val verName = inspection.prepared.manifest.versionName.ifBlank { "unknown" }
    println("    Подпись подтверждена! Пакет: ${inspection.prepared.manifest.packageName}, версия: $verName")
    inspection.warningMessage?.let { println("    [!] $it") }

    val extensionDexBytes = loadExtensionDex()
    println("==> Загружен extension.dex: ${extensionDexBytes.size / 1024} КБ")

    val badgesFile = badgesJsonPath?.let { p ->
        File(p).let { if (it.isAbsolute || it.exists()) it else File(projectRoot, p) }
    } ?: File(projectRoot, "config/badges.json")
    val iconsDir = File(badgesFile.parentFile ?: projectRoot, "badge_icons")
    val (extraAssets, badgeCount) = BadgeAssetsLoader.loadExtraAssets(badgesFile, iconsDir)
    println("==> Значков вшито в APK: $badgeCount (файлов assets: ${extraAssets.size})")

    val keystoreFile = keystorePath?.let { p ->
        File(p).let { f -> if (f.isAbsolute || f.exists()) f else File(projectRoot, p) }
    } ?: File(workDir, "driggy-release.p12")
    val outFile = outputPath?.let {
        File(it).let { f -> if (f.isAbsolute) f else File(projectRoot, it) }
    } ?: File(distDir, "Driggy $verName.apk")

    val selectedPatches = DriggyPatches.byIds(disabledIds)
    println("==> Применение патчей (${selectedPatches.size} шт.)...")
    var lastBucket = -1
    val patchWork = File(workDir, "patch-tmp")
    val report = DriggyPatchEngine.patchAndSignWithProgress(
        inspection = inspection,
        patches = selectedPatches,
        extensionDexBytes = extensionDexBytes,
        workDir = patchWork,
        outputApk = outFile,
        keyStoreFile = keystoreFile,
        extraAssets = extraAssets,
    ) { upd ->
        val bucket = ((upd.fraction ?: 0f) * 20).toInt()
        if (bucket != lastBucket) {
            lastBucket = bucket
            val pct = ((upd.fraction ?: 0f) * 100).toInt().coerceIn(0, 100)
            println("    [$pct%] ${upd.message}")
        }
    }

    println()
    println("=== Отчёт по патчам ===")
    var hasFailedRequired = false
    for (o in report.outcomes) {
        val tag = when (o.status) {
            PatchOutcome.Status.APPLIED -> "[OK]"
            PatchOutcome.Status.WARNING_PARTIAL -> "[WARN]"
            PatchOutcome.Status.FAILED_FINGERPRINT -> {
                hasFailedRequired = true
                "[FAIL]"
            }
        }
        println(" $tag ${o.patchId} (${o.patchName}) -> замен: ${o.replacements} | ${o.details}")
        if (o.missingFingerprints.isNotEmpty()) {
            println("        Отсутствуют отпечатки: ${o.missingFingerprints.joinToString(", ")}")
        }
    }

    val verified = ApkVerifier.Builder(outFile).build().verify()
    if (!verified.isVerified) {
        fail("Итоговый APK не прошёл проверку подписи: ${verified.errors}")
    }
    val sizeMb = String.format("%.2f", outFile.length() / (1024.0 * 1024.0))
    println()
    println("=== Готово ===")
    println(" Итоговый APK: ${outFile.absolutePath} ($sizeMb МБ)")
    println(" Подпись v1/v2/v3: ПРОВЕРЕНА (apksig)")

    if (hasFailedRequired) {
        println(" [!] Внимание: не все отпечатки сработали для этой версии TikTok.")
    }

    if (installOnDevice) {
        println()
        val adbExecutable = resolveAdbExecutable(projectRoot)
        println("==> Установка на подключённый телефон через $adbExecutable install -r ...")
        val proc = ProcessBuilder(adbExecutable, "install", "-r", outFile.absolutePath)
            .inheritIO()
            .start()
        val exit = proc.waitFor()
        if (exit != 0) {
            fail("adb install -r завершился с кодом $exit")
        }
    }
}

private fun resolveAdbExecutable(projectRoot: File): String {
    val candidates = mutableListOf<File>()
    val localProps = File(projectRoot, "local.properties")
    if (localProps.isFile) {
        val props = java.util.Properties()
        localProps.inputStream().use { props.load(it) }
        props.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }?.let { sdk ->
            candidates += File(sdk, "platform-tools/adb.exe")
            candidates += File(sdk, "platform-tools/adb")
        }
    }
    listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT")).forEach { sdk ->
        candidates += File(sdk, "platform-tools/adb.exe")
        candidates += File(sdk, "platform-tools/adb")
    }
    return candidates.firstOrNull { it.isFile }?.absolutePath ?: "adb"
}

private fun resolveProjectRoot(): File {
    var dir = File(System.getProperty("user.dir")).absoluteFile
    while (dir.parentFile != null) {
        if (File(dir, "settings.gradle.kts").isFile) return dir
        dir = dir.parentFile
    }
    return File(System.getProperty("user.dir")).absoluteFile
}

private fun loadExtensionDex(): ByteArray {
    val stream = object {}.javaClass.getResourceAsStream("/dev/driggy/builder/extension.dex")
        ?: fail("Ресурс extension.dex не найден в сборке :builder.")
    return stream.use { it.readBytes() }
}

private fun printUsage() {
    println(
        """
        Driggy APK Builder — автономная сборка пропатченного TikTok APK на ПК

        Использование:
          .\gradlew.bat :builder:run --args="--download"
          .\gradlew.bat :builder:run --args="--input TikTok_48.3.3_2024803030.apks --install"

        Параметры:
          --download, -d         Скачать официальный TikTok (с проверкой SHA-256 подписи)
          --input, -i <путь>     Путь к локальному APK, .apks, .apkm или .xapk
          --out, -o <путь>       Куда сохранить итоговый APK (по умолчанию dist/Driggy <ver>.apk)
          --keystore, -k <путь>  Файл .p12 для подписи релиза (создаётся автоматически при первом запуске)
          --badges, -b <путь>    Конфиг локальных значков (по умолчанию config/badges.json)
          --disable <ids>        Отключить патчи по ID через запятую
          --install              Сразу установить собранный APK на телефон через adb install -r
        """.trimIndent(),
    )
}

private fun fail(message: String): Nothing {
    System.err.println("ОШИБКА: $message")
    exitProcess(1)
}
