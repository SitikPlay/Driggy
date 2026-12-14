/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Контекст, позволяющий патчу модифицировать методы внутри DEX-файлов без удержания их всех в RAM.
 */
interface BytecodePatch {
    val id: String
    val name: String
    val description: String
    val fingerprints: List<Fingerprint>

    fun apply(context: PatchExecutionContext): PatchOutcome
}

data class PatchOutcome(
    val patchId: String,
    val patchName: String,
    val status: Status,
    val replacements: Int,
    val details: String,
    val missingFingerprints: List<String> = emptyList(),
) {
    enum class Status {
        APPLIED,
        WARNING_PARTIAL,
        FAILED_FINGERPRINT,
    }
}

class DexEntry private constructor(
    val name: String,
    val diskFile: File?,
    private var memoryBytes: ByteArray?,
    val opcodes: Opcodes,
) {
    constructor(name: String, bytes: ByteArray, opcodes: Opcodes) : this(
        name = name,
        diskFile = null,
        memoryBytes = bytes,
        opcodes = opcodes,
    )

    constructor(name: String, file: File, opcodes: Opcodes) : this(
        name = name,
        diskFile = file,
        memoryBytes = null,
        opcodes = opcodes,
    )

    private var parsed: DexBackedDexFile? = null
    private val modifiedClasses = LinkedHashMap<String, ClassDef>()
    var dirty: Boolean = false
        private set
    var wasModified: Boolean = false
        private set

    fun dexFile(): DexBackedDexFile {
        val current = parsed
        if (current != null) return current
        val loaded = if (diskFile != null) {
            BufferedInputStream(FileInputStream(diskFile), 65536).use { input ->
                DexBackedDexFile.fromInputStream(opcodes, input)
            }
        } else {
            DexBackedDexFile.fromInputStream(
                opcodes,
                BufferedInputStream(ByteArrayInputStream(memoryBytes!!)),
            )
        }
        parsed = loaded
        return loaded
    }

    fun classes(): Collection<ClassDef> {
        val dex = dexFile()
        if (modifiedClasses.isEmpty()) return dex.classes
        return dex.classes.map { modifiedClasses[it.type] ?: it }
    }

    fun containsAnyAscii(markers: List<String>): Boolean {
        if (markers.isEmpty()) return true
        val patterns = markers.map { it.toByteArray(Charsets.UTF_8) }.filter { it.isNotEmpty() }
        if (patterns.isEmpty()) return true

        val mem = memoryBytes
        if (mem != null) {
            return patterns.any { containsBytes(mem, mem.size, it) }
        }

        val file = diskFile ?: return false
        val maxLen = patterns.maxOf { it.size }
        val overlap = maxLen - 1
        val chunkSize = 65536
        val buf = ByteArray(chunkSize + overlap)
        var keep = 0
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf, keep, chunkSize)
                if (read <= 0) break
                val total = keep + read
                for (pat in patterns) {
                    if (containsBytes(buf, total, pat)) return true
                }
                if (overlap > 0) {
                    keep = minOf(overlap, total)
                    System.arraycopy(buf, total - keep, buf, 0, keep)
                } else {
                    keep = 0
                }
            }
        }
        return false
    }

    fun replaceMethod(classDef: ClassDef, originalMethod: Method, newImpl: MutableMethodImplementation) {
        val currentClass = modifiedClasses[classDef.type] ?: classDef
        val updatedMethods = currentClass.methods.map { m ->
            if (m.name == originalMethod.name &&
                m.returnType == originalMethod.returnType &&
                Fingerprint.paramsEqual(m.parameterTypes, originalMethod.parameterTypes.map { it.toString() })
            ) {
                ImmutableMethod(
                    m.definingClass,
                    m.name,
                    m.parameters,
                    m.returnType,
                    m.accessFlags,
                    m.annotations,
                    m.hiddenApiRestrictions,
                    ImmutableMethodImplementation.of(newImpl),
                )
            } else {
                m
            }
        }
        val replacedClass = ImmutableClassDef(
            currentClass.type,
            currentClass.accessFlags,
            currentClass.superclass,
            currentClass.interfaces,
            currentClass.sourceFile,
            currentClass.annotations,
            currentClass.fields,
            updatedMethods,
        )
        modifiedClasses[currentClass.type] = replacedClass
        dirty = true
    }

    fun addMethod(classDef: ClassDef, newMethod: Method) {
        val currentClass = modifiedClasses[classDef.type] ?: classDef
        if (currentClass.methods.any { m ->
                m.name == newMethod.name &&
                    m.returnType == newMethod.returnType &&
                    Fingerprint.paramsEqual(m.parameterTypes, newMethod.parameterTypes.map { it.toString() })
            }
        ) {
            return
        }
        val updatedMethods = currentClass.methods + ImmutableMethod.of(newMethod)
        val updatedClass = ImmutableClassDef(
            currentClass.type,
            currentClass.accessFlags,
            currentClass.superclass,
            currentClass.interfaces,
            currentClass.sourceFile,
            currentClass.annotations,
            currentClass.fields,
            updatedMethods,
        )
        modifiedClasses[currentClass.type] = updatedClass
        dirty = true
    }

    /**
     * Записывает изменённый DEX через преаллоцированный MemoryDataStore одним системным вызовом
     * (без сотен тысяч небуферизованных записей на флеш-память) и сразу освобождает объекты из RAM.
     */
    fun commitAndRelease() {
        if (!dirty) {
            parsed = null
            return
        }
        val pool = DexPool(opcodes)
        for (cls in classes()) {
            pool.internClass(cls)
        }
        val file = diskFile
        if (file != null) {
            val initialCap = (file.length().toInt() + 1024 * 1024).coerceAtLeast(256 * 1024)
            val store = MemoryDataStore(initialCap)
            pool.writeTo(store)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(store.buffer, 0, store.size)
            }
            if (file.exists()) {
                file.delete()
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } else {
            val store = MemoryDataStore()
            pool.writeTo(store)
            memoryBytes = store.data.copyOf(store.size)
        }
        wasModified = true
        dirty = false
        modifiedClasses.clear()
        parsed = null
    }

    fun rebuildIfDirty(): ByteArray {
        commitAndRelease()
        return memoryBytes ?: diskFile!!.readBytes()
    }

    companion object {
        private fun containsBytes(haystack: ByteArray, length: Int, needle: ByteArray): Boolean {
            if (needle.size > length) return false
            outer@ for (i in 0..(length - needle.size)) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return true
            }
            return false
        }
    }
}

class PatchExecutionContext(
    val dexEntries: List<DexEntry>,
    private val progressReporter: (done: Int, total: Int, dexName: String) -> Unit = { _, _, _ -> },
) {
    /**
     * Метаданные отпечатка (например, обфусцированные имена Compose-классов),
     * передаваемые вшиваемому расширению через `assets/driggy_runtime.properties`.
     */
    val runtimeProps = java.util.concurrent.ConcurrentHashMap<String, String>()
    /**
     * Потоковый обход DEX-файлов (последовательно или с ограниченным пулом воркеров):
     * после обработки каждого DEX его изменения сразу сбрасываются на диск и память освобождается.
     */
    fun forEachDex(
        quickByteMarkers: List<String> = emptyList(),
        parallelism: Int = 1,
        block: (DexEntry) -> Boolean,
    ) {
        val total = dexEntries.size
        if (total == 0) return

        val workers = parallelism.coerceAtMost(total).coerceAtLeast(1)
        if (workers == 1) {
            for (idx in dexEntries.indices) {
                val entry = dexEntries[idx]
                progressReporter(idx, total, entry.name)
                if (!entry.containsAnyAscii(quickByteMarkers)) {
                    continue
                }
                val keepGoing = try {
                    block(entry)
                } finally {
                    entry.commitAndRelease()
                }
                if (!keepGoing) break
            }
            progressReporter(total, total, "")
            return
        }

        val completed = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val futures = dexEntries.map { entry ->
                pool.submit(
                    Callable {
                        try {
                            if (entry.containsAnyAscii(quickByteMarkers)) {
                                block(entry)
                            }
                        } finally {
                            entry.commitAndRelease()
                            val done = completed.incrementAndGet()
                            progressReporter(done, total, entry.name)
                        }
                    },
                )
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    fun anyDexContainsAscii(marker: String): Boolean =
        dexEntries.any { it.containsAnyAscii(listOf(marker)) }

    /**
     * Быстрый фильтр по сырому DEX (удобно для небольших тестовых DEX).
     */
    fun findMatchingMethods(
        fingerprint: Fingerprint,
        quickByteMarkers: List<String> = emptyList(),
    ): Pair<List<FingerprintMatch>, Pair<Int, Int>> {
        val matches = mutableListOf<FingerprintMatch>()
        var classesScanned = 0
        var methodsScanned = 0

        for (entry in dexEntries) {
            if (!entry.containsAnyAscii(quickByteMarkers)) {
                continue
            }
            for (cls in entry.classes()) {
                classesScanned++
                if (!fingerprint.evaluateClass(cls)) continue
                for (method in cls.methods) {
                    methodsScanned++
                    val hit = fingerprint.matchMethod(entry.name, cls, method)
                    if (hit != null) {
                        matches.add(hit)
                    }
                }
            }
        }
        return matches to (classesScanned to methodsScanned)
    }

    fun entryNamed(dexName: String): DexEntry =
        dexEntries.first { it.name == dexName }
}
