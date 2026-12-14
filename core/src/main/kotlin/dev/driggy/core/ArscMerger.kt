/*
 * Driggy — модификация клиента TikTok для Android.
 * Copyright (C) 2026 Driggy Contributors
 *
 * Написано независимо в рамках проекта Driggy.
 * Лицензия: GNU General Public License v3.0 or later (см. LICENSE и NOTICE.md).
 */
package dev.driggy.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Аккуратное объединение и точечное дополнение таблиц ресурсов (`resources.arsc`)
 * без пересборки всех ресурсов через внешней утилиты.
 *
 * Поддерживает форматы android:FLAG_SPARSE (0x01), FLAG_OFFSET16 (0x02) и ENTRY_FLAG_COMPACT (0x08).
 * Если у сплита нет собственного resources.arsc (например, ABI split arm64-v8a), слияние не требуется.
 */
object ArscMerger {

    data class AddedMipmapIcon(
        val updatedArsc: ByteArray,
        val bgResId: Int,
        val fgResId: Int,
        val launcherResId: Int,
    )

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val RES_TABLE_TYPE_SPEC_TYPE = 0x0202

    private const val TYPE_STRING = 0x03
    private const val FLAG_SPARSE = 0x01
    private const val FLAG_OFFSET16 = 0x02
    private const val ENTRY_FLAG_COMPLEX = 0x0001
    private const val ENTRY_FLAG_COMPACT = 0x0008
    private const val NO_ENTRY_32 = -1
    private const val NO_ENTRY_16 = 0xFFFF
    private const val DEFAULT_CONFIG_SIZE = 64

    fun merge(baseArsc: ByteArray, splitArscList: List<ByteArray>): ByteArray {
        if (splitArscList.isEmpty()) return baseArsc

        val base = ParsedTable.parse(baseArsc)
        var changed = false

        for (splitBytes in splitArscList) {
            val split = ParsedTable.parse(splitBytes)
            val globalRemap = IntArray(split.globalPool.strings.size) { idx ->
                base.globalPool.indexOfOrAdd(split.globalPool.strings[idx])
            }

            for (splitPkg in split.packages) {
                val basePkg = base.packages.firstOrNull { it.id == splitPkg.id } ?: continue
                val keyRemap = IntArray(splitPkg.keyPool?.strings?.size ?: 0) { idx ->
                    val name = splitPkg.keyPool!!.strings[idx]
                    basePkg.keyPool!!.indexOfOrAdd(name)
                }

                for (chunk in splitPkg.chunks) {
                    if (chunk !is PkgSubChunk.Type) continue
                    val splitTypeName = splitPkg.typePool?.strings?.getOrNull(chunk.typeId - 1)
                    val targetTypeId = if (splitTypeName != null && basePkg.typePool != null) {
                        val existing = basePkg.typePool.strings.indexOf(splitTypeName)
                        if (existing >= 0) existing + 1 else chunk.typeId
                    } else {
                        chunk.typeId
                    }
                    val remappedChunk = remapTypeChunk(
                        raw = chunk.raw,
                        targetTypeId = targetTypeId,
                        globalRemap = globalRemap,
                        keyRemap = keyRemap,
                    )
                    basePkg.insertTypeChunk(targetTypeId, remappedChunk)
                    changed = true
                }
            }
        }

        return if (changed) base.build() else baseArsc
    }

    /**
     * Добавляет в основной пакет (`0x7f`) три новых ресурса типа `mipmap`:
     * фон адаптивной иконки, передний слой и саму иконку лаунчера (default + `anydpi-v26`),
     * не задевая существующие ID и не переупорядочивая остальные ресурсы TikTok.
     */
    fun tryAddMipmapAdaptiveLauncherIcon(
        baseArsc: ByteArray,
        bgPath: String,
        fgPath: String,
        legacyPath: String,
        adaptiveXmlPath: String,
        bgKey: String = "driggy_ic_bg",
        fgKey: String = "driggy_ic_fg",
        launcherKey: String = "driggy_ic_launcher",
    ): AddedMipmapIcon? {
        if (baseArsc.size < 12) return null
        val kind = ByteBuffer.wrap(baseArsc).order(ByteOrder.LITTLE_ENDIAN).getShort(0).toInt() and 0xFFFF
        if (kind != RES_TABLE_TYPE) return null
        return addMipmapAdaptiveLauncherIcon(
            baseArsc = baseArsc,
            bgPath = bgPath,
            fgPath = fgPath,
            legacyPath = legacyPath,
            adaptiveXmlPath = adaptiveXmlPath,
            bgKey = bgKey,
            fgKey = fgKey,
            launcherKey = launcherKey,
        )
    }

    fun addMipmapAdaptiveLauncherIcon(
        baseArsc: ByteArray,
        bgPath: String,
        fgPath: String,
        legacyPath: String,
        adaptiveXmlPath: String,
        bgKey: String = "driggy_ic_bg",
        fgKey: String = "driggy_ic_fg",
        launcherKey: String = "driggy_ic_launcher",
    ): AddedMipmapIcon {
        val table = ParsedTable.parse(baseArsc)
        val pkg = table.packages.firstOrNull { it.id == 0x7f }
            ?: table.packages.firstOrNull { it.typePool?.strings?.contains("mipmap") == true }
            ?: error("В resources.arsc не найден пакет приложения с типом mipmap.")

        val typePool = pkg.typePool ?: error("В пакете 0x${pkg.id.toString(16)} отсутствует typeStrings.")
        val keyPool = pkg.keyPool ?: error("В пакете 0x${pkg.id.toString(16)} отсутствует keyStrings.")
        val mipmapNameIdx = typePool.strings.indexOf("mipmap")
        require(mipmapNameIdx >= 0) { "В пакете 0x${pkg.id.toString(16)} не найден тип ресурсов mipmap." }

        val typeIdOffset = if (pkg.rawHeader.size >= 288) {
            ByteBuffer.wrap(pkg.rawHeader).order(ByteOrder.LITTLE_ENDIAN).getInt(284)
        } else {
            0
        }
        val mipmapTypeId = mipmapNameIdx + 1 + typeIdOffset

        val specIdx = pkg.chunks.indexOfFirst { chunk ->
            chunk is PkgSubChunk.Spec && chunk.typeId == mipmapTypeId
        }
        val baseCount = if (specIdx >= 0) {
            val spec = pkg.chunks[specIdx] as PkgSubChunk.Spec
            val oldCount = ByteBuffer.wrap(spec.raw).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
            pkg.chunks[specIdx] = PkgSubChunk.Spec(
                mipmapTypeId,
                expandTypeSpec(spec.raw, intArrayOf(0x00000000, 0x00000000, 0x00000500)),
            )
            oldCount
        } else {
            pkg.chunks.filterIsInstance<PkgSubChunk.Type>()
                .filter { it.typeId == mipmapTypeId }
                .maxOfOrNull { ByteBuffer.wrap(it.raw).order(ByteOrder.LITTLE_ENDIAN).getInt(12) }
                ?: 0
        }

        val bgIndex = baseCount
        val fgIndex = baseCount + 1
        val launcherIndex = baseCount + 2
        val totalCount = baseCount + 3

        val bgStrIdx = table.globalPool.indexOfOrAdd(bgPath)
        val fgStrIdx = table.globalPool.indexOfOrAdd(fgPath)
        val legacyStrIdx = table.globalPool.indexOfOrAdd(legacyPath)
        val adaptiveStrIdx = table.globalPool.indexOfOrAdd(adaptiveXmlPath)

        val bgKeyIdx = keyPool.indexOfOrAdd(bgKey)
        val fgKeyIdx = keyPool.indexOfOrAdd(fgKey)
        val launcherKeyIdx = keyPool.indexOfOrAdd(launcherKey)

        val defaultChunk = buildMipmapTypeChunk(
            typeId = mipmapTypeId,
            entryCount = totalCount,
            density = 0,
            sdkVersion = 0,
            entries = mapOf(
                bgIndex to (bgKeyIdx to bgStrIdx),
                fgIndex to (fgKeyIdx to fgStrIdx),
                launcherIndex to (launcherKeyIdx to legacyStrIdx),
            ),
        )
        val anydpiV26Chunk = buildMipmapTypeChunk(
            typeId = mipmapTypeId,
            entryCount = totalCount,
            density = 0xFFFE,
            sdkVersion = 26,
            entries = mapOf(
                launcherIndex to (launcherKeyIdx to adaptiveStrIdx),
            ),
        )

        pkg.insertTypeChunk(mipmapTypeId, defaultChunk)
        pkg.insertTypeChunk(mipmapTypeId, anydpiV26Chunk)

        val pkgShift = (pkg.id and 0xFF) shl 24
        val typeShift = (mipmapTypeId and 0xFF) shl 16
        return AddedMipmapIcon(
            updatedArsc = table.build(),
            bgResId = pkgShift or typeShift or (bgIndex and 0xFFFF),
            fgResId = pkgShift or typeShift or (fgIndex and 0xFFFF),
            launcherResId = pkgShift or typeShift or (launcherIndex and 0xFFFF),
        )
    }

    private fun expandTypeSpec(rawSpec: ByteArray, extraFlags: IntArray): ByteArray {
        val bb = ByteBuffer.wrap(rawSpec).order(ByteOrder.LITTLE_ENDIAN)
        val hdrSize = bb.getShort(2).toInt() and 0xFFFF
        val oldCount = bb.getInt(12)
        val newCount = oldCount + extraFlags.size
        val out = ByteArray(hdrSize + newCount * 4)
        System.arraycopy(rawSpec, 0, out, 0, minOf(rawSpec.size, hdrSize + oldCount * 4))
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        outBb.putInt(4, out.size)
        outBb.putInt(12, newCount)
        for (i in extraFlags.indices) {
            outBb.putInt(hdrSize + (oldCount + i) * 4, extraFlags[i])
        }
        return out
    }

    private fun buildMipmapTypeChunk(
        typeId: Int,
        entryCount: Int,
        density: Int,
        sdkVersion: Int,
        entries: Map<Int, Pair<Int, Int>>,
    ): ByteArray {
        val headerSize = 20 + DEFAULT_CONFIG_SIZE // 84 байта
        val offsetsSize = entryCount * 4
        val entriesStart = headerSize + offsetsSize
        val sortedItems = entries.entries.sortedBy { it.key }
        val payloadSize = sortedItems.size * 16
        val totalSize = entriesStart + payloadSize

        val out = ByteArray(totalSize)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(RES_TABLE_TYPE_TYPE.toShort())
        bb.putShort(headerSize.toShort())
        bb.putInt(totalSize)
        bb.put((typeId and 0xFF).toByte())
        bb.put(0.toByte()) // flags = 0 (обычная 32-битная таблица смещений)
        bb.putShort(0.toShort())
        bb.putInt(entryCount)
        bb.putInt(entriesStart)

        // ResTable_config (64 байта): density по +14, sdkVersion по +24 от начала config (chunk+20)
        bb.putInt(20, DEFAULT_CONFIG_SIZE)
        if (density != 0) bb.putShort(20 + 14, density.toShort())
        if (sdkVersion != 0) bb.putShort(20 + 24, sdkVersion.toShort())

        for (i in 0 until entryCount) {
            bb.putInt(headerSize + i * 4, NO_ENTRY_32)
        }

        var relOff = 0
        for ((index, pair) in sortedItems) {
            val (keyIdx, globalStrIdx) = pair
            bb.putInt(headerSize + index * 4, relOff)
            val ep = entriesStart + relOff
            bb.putShort(ep, 8.toShort())       // ResTable_entry.size
            bb.putShort(ep + 2, 0.toShort())   // ResTable_entry.flags
            bb.putInt(ep + 4, keyIdx)          // ResTable_entry.key
            bb.putShort(ep + 8, 8.toShort())   // Res_value.size
            bb.put(ep + 10, 0.toByte())        // Res_value.res0
            bb.put(ep + 11, TYPE_STRING.toByte())
            bb.putInt(ep + 12, globalStrIdx)
            relOff += 16
        }
        return out
    }

    private fun remapTypeChunk(
        raw: ByteArray,
        targetTypeId: Int,
        globalRemap: IntArray,
        keyRemap: IntArray,
    ): ByteArray {
        val out = raw.copyOf()
        out[8] = (targetTypeId and 0xFF).toByte()
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = bb.getShort(2).toInt() and 0xFFFF
        val flags = bb.get(9).toInt() and 0xFF
        val entryCount = bb.getInt(12)
        val entriesStart = bb.getInt(16)

        val offsets = mutableListOf<Int>()
        if ((flags and FLAG_SPARSE) != 0) {
            for (i in 0 until entryCount) {
                val off = bb.getShort(headerSize + i * 4 + 2).toInt() and 0xFFFF
                offsets.add(off * 4)
            }
        } else if ((flags and FLAG_OFFSET16) != 0) {
            for (i in 0 until entryCount) {
                val off = bb.getShort(headerSize + i * 2).toInt() and 0xFFFF
                if (off != NO_ENTRY_16) offsets.add(off * 4)
            }
        } else {
            for (i in 0 until entryCount) {
                val off = bb.getInt(headerSize + i * 4)
                if (off != NO_ENTRY_32) offsets.add(off)
            }
        }

        for (relOff in offsets) {
            val entryPos = entriesStart + relOff
            if (entryPos + 8 > out.size) continue
            val sizeOrKey = bb.getShort(entryPos).toInt() and 0xFFFF
            val entryFlags = bb.getShort(entryPos + 2).toInt() and 0xFFFF

            if ((entryFlags and ENTRY_FLAG_COMPACT) != 0) {
                if (sizeOrKey in keyRemap.indices) {
                    bb.putShort(entryPos, keyRemap[sizeOrKey].toShort())
                }
                val valueType = (entryFlags ushr 8) and 0xFF
                if (valueType == TYPE_STRING) {
                    val dataIdx = bb.getInt(entryPos + 4)
                    if (dataIdx in globalRemap.indices) {
                        bb.putInt(entryPos + 4, globalRemap[dataIdx])
                    }
                }
            } else {
                val keyIdx = bb.getInt(entryPos + 4)
                if (keyIdx in keyRemap.indices) {
                    bb.putInt(entryPos + 4, keyRemap[keyIdx])
                }
                if ((entryFlags and ENTRY_FLAG_COMPLEX) == 0) {
                    val valPos = entryPos + sizeOrKey
                    if (valPos + 8 <= out.size) {
                        val kind = bb.get(valPos + 3).toInt() and 0xFF
                        if (kind == TYPE_STRING) {
                            val dataIdx = bb.getInt(valPos + 4)
                            if (dataIdx in globalRemap.indices) {
                                bb.putInt(valPos + 4, globalRemap[dataIdx])
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private sealed class PkgSubChunk {
        abstract val raw: ByteArray

        class Spec(val typeId: Int, override val raw: ByteArray) : PkgSubChunk()
        class Type(val typeId: Int, override val raw: ByteArray) : PkgSubChunk()
        class Raw(override val raw: ByteArray) : PkgSubChunk()
    }

    private class PackageChunk(
        val id: Int,
        val rawHeader: ByteArray,
        val typePool: MutableStringPool?,
        val keyPool: MutableStringPool?,
        val chunks: MutableList<PkgSubChunk>,
    ) {
        fun insertTypeChunk(typeId: Int, rawChunk: ByteArray) {
            val newChunk = PkgSubChunk.Type(typeId, rawChunk)
            val lastSameType = chunks.indexOfLast {
                (it is PkgSubChunk.Type && it.typeId == typeId) ||
                    (it is PkgSubChunk.Spec && it.typeId == typeId)
            }
            if (lastSameType >= 0) {
                chunks.add(lastSameType + 1, newChunk)
            } else {
                chunks.add(newChunk)
            }
        }

        fun build(): ByteArray {
            val body = ByteArrayOutputStream()
            val header = rawHeader.copyOf()
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)

            val typeStringsOffset = if (typePool != null) header.size else 0
            if (typePool != null) body.write(typePool.build())

            val keyStringsOffset = if (keyPool != null) header.size + body.size() else 0
            if (keyPool != null) body.write(keyPool.build())

            for (chunk in chunks) body.write(chunk.raw)

            val totalSize = header.size + body.size()
            bb.putInt(4, totalSize)
            bb.putInt(268, typeStringsOffset)
            if (typePool != null) bb.putInt(272, typePool.strings.size)
            bb.putInt(276, keyStringsOffset)
            if (keyPool != null) bb.putInt(280, keyPool.strings.size)

            return header + body.toByteArray()
        }
    }

    private class ParsedTable(
        val globalPool: MutableStringPool,
        val packages: List<PackageChunk>,
    ) {
        fun build(): ByteArray {
            val body = ByteArrayOutputStream()
            body.write(globalPool.build())
            for (pkg in packages) {
                body.write(pkg.build())
            }
            val payload = body.toByteArray()
            val header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(RES_TABLE_TYPE.toShort())
                .putShort(12)
                .putInt(12 + payload.size)
                .putInt(packages.size)
                .array()
            return header + payload
        }

        companion object {
            fun parse(data: ByteArray): ParsedTable {
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val kind = bb.getShort(0).toInt() and 0xFFFF
                require(kind == RES_TABLE_TYPE) { "Некорректный заголовок resources.arsc: $kind" }
                val headerSize = bb.getShort(2).toInt() and 0xFFFF
                var pos = headerSize
                var globalPool: MutableStringPool? = null
                val packages = mutableListOf<PackageChunk>()

                while (pos + 8 <= data.size) {
                    val ctype = bb.getShort(pos).toInt() and 0xFFFF
                    val csize = bb.getInt(pos + 4)
                    require(csize >= 8 && pos + csize <= data.size) { "Повреждённый ARSC chunk $ctype" }
                    when (ctype) {
                        RES_STRING_POOL_TYPE -> globalPool = MutableStringPool.parse(data, pos)
                        RES_TABLE_PACKAGE_TYPE -> packages.add(parsePackage(data, pos, csize))
                    }
                    pos += csize
                }
                return ParsedTable(
                    globalPool ?: error("Отсутствует глобальный StringPool в resources.arsc"),
                    packages,
                )
            }

            private fun parsePackage(data: ByteArray, start: Int, size: Int): PackageChunk {
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val headerSize = bb.getShort(start + 2).toInt() and 0xFFFF
                val id = bb.getInt(start + 8)
                val typeStringsRel = bb.getInt(start + 268)
                val keyStringsRel = bb.getInt(start + 276)

                var typePool: MutableStringPool? = null
                var keyPool: MutableStringPool? = null
                val chunks = mutableListOf<PkgSubChunk>()

                var pos = start + headerSize
                val end = start + size
                while (pos + 8 <= end) {
                    val ctype = bb.getShort(pos).toInt() and 0xFFFF
                    val csize = bb.getInt(pos + 4)
                    if (csize < 8 || pos + csize > end) break
                    val rel = pos - start
                    when {
                        ctype == RES_STRING_POOL_TYPE && rel == typeStringsRel ->
                            typePool = MutableStringPool.parse(data, pos)
                        ctype == RES_STRING_POOL_TYPE && rel == keyStringsRel ->
                            keyPool = MutableStringPool.parse(data, pos)
                        ctype == RES_TABLE_TYPE_TYPE -> {
                            val typeId = data[pos + 8].toInt() and 0xFF
                            chunks.add(PkgSubChunk.Type(typeId, data.copyOfRange(pos, pos + csize)))
                        }
                        ctype == RES_TABLE_TYPE_SPEC_TYPE -> {
                            val typeId = data[pos + 8].toInt() and 0xFF
                            chunks.add(PkgSubChunk.Spec(typeId, data.copyOfRange(pos, pos + csize)))
                        }
                        else -> chunks.add(PkgSubChunk.Raw(data.copyOfRange(pos, pos + csize)))
                    }
                    pos += csize
                }

                return PackageChunk(
                    id = id,
                    rawHeader = data.copyOfRange(start, start + headerSize),
                    typePool = typePool,
                    keyPool = keyPool,
                    chunks = chunks,
                )
            }
        }
    }

    private class MutableStringPool(
        val strings: MutableList<String>,
        val flags: Int,
        val styleOffsets: List<Int>,
        val styles: ByteArray,
    ) {
        private val utf8: Boolean get() = (flags and (1 shl 8)) != 0
        private val indexMap = HashMap<String, Int>().apply {
            for (i in strings.indices) putIfAbsent(strings[i], i)
        }

        fun indexOfOrAdd(value: String): Int {
            indexMap[value]?.let { return it }
            val idx = strings.size
            strings.add(value)
            indexMap[value] = idx
            return idx
        }

        fun build(): ByteArray {
            val offsets = IntArray(strings.size)
            val blob = ByteArrayOutputStream()
            val offsetCache = HashMap<String, Int>()
            for (i in strings.indices) {
                val s = strings[i]
                val prev = offsetCache[s]
                if (prev != null) {
                    offsets[i] = prev
                    continue
                }
                val off = blob.size()
                offsetCache[s] = off
                offsets[i] = off
                encodeString(blob, s, utf8)
            }
            while (blob.size() % 4 != 0) blob.write(0)

            val headerSize = 28
            val stringsStart = headerSize + offsets.size * 4 + styleOffsets.size * 4
            val stylesStart = if (styles.isNotEmpty()) stringsStart + blob.size() else 0
            val totalSize = stringsStart + blob.size() + styles.size
            val cleanFlags = flags and 1.inv() // сброс SORTED после добавления строк

            val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
            out.putShort(RES_STRING_POOL_TYPE.toShort())
            out.putShort(headerSize.toShort())
            out.putInt(totalSize)
            out.putInt(offsets.size)
            out.putInt(styleOffsets.size)
            out.putInt(cleanFlags)
            out.putInt(stringsStart)
            out.putInt(stylesStart)
            offsets.forEach { out.putInt(it) }
            styleOffsets.forEach { out.putInt(it) }
            out.put(blob.toByteArray())
            out.put(styles)
            return out.array()
        }

        companion object {
            fun parse(data: ByteArray, start: Int): MutableStringPool {
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val headerSize = bb.getShort(start + 2).toInt() and 0xFFFF
                val size = bb.getInt(start + 4)
                val count = bb.getInt(start + 8)
                val styleCount = bb.getInt(start + 12)
                val flags = bb.getInt(start + 16)
                val stringsStart = bb.getInt(start + 20)
                val stylesStart = bb.getInt(start + 24)
                val offsets = IntArray(count) { i -> bb.getInt(start + headerSize + i * 4) }
                val styleOffsets = List(styleCount) { i ->
                    bb.getInt(start + headerSize + count * 4 + i * 4)
                }
                val isUtf8 = (flags and (1 shl 8)) != 0
                val base = start + stringsStart
                val strings = MutableList(count) { i -> readString(data, base + offsets[i], isUtf8) }
                val styles = if (styleCount > 0 && stylesStart > 0) {
                    data.copyOfRange(start + stylesStart, start + size)
                } else {
                    ByteArray(0)
                }
                return MutableStringPool(strings, flags, styleOffsets, styles)
            }

            private fun readString(data: ByteArray, pos0: Int, utf8: Boolean): String {
                var pos = pos0
                if (utf8) {
                    pos = readLen(data, pos, true).second
                    val (nbytes, next) = readLen(data, pos, true)
                    return String(data, next, nbytes, StandardCharsets.UTF_8)
                }
                val (nchars, next) = readLen(data, pos, false)
                return String(data, next, nchars * 2, StandardCharsets.UTF_16LE)
            }

            private fun readLen(data: ByteArray, pos: Int, utf8: Boolean): Pair<Int, Int> {
                return if (utf8) {
                    val f = data[pos].toInt() and 0xFF
                    if ((f and 0x80) != 0) {
                        val s = data[pos + 1].toInt() and 0xFF
                        (((f and 0x7F) shl 8) or s) to (pos + 2)
                    } else f to (pos + 1)
                } else {
                    val f = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
                    if ((f and 0x8000) != 0) {
                        val s = (data[pos + 2].toInt() and 0xFF) or ((data[pos + 3].toInt() and 0xFF) shl 8)
                        (((f and 0x7FFF) shl 16) or s) to (pos + 4)
                    } else f to (pos + 2)
                }
            }

            private fun encodeString(out: ByteArrayOutputStream, value: String, utf8: Boolean) {
                if (utf8) {
                    val raw = value.toByteArray(StandardCharsets.UTF_8)
                    writeLen(out, value.length, true)
                    writeLen(out, raw.size, true)
                    out.write(raw)
                    out.write(0)
                } else {
                    val raw = value.toByteArray(StandardCharsets.UTF_16LE)
                    writeLen(out, raw.size / 2, false)
                    out.write(raw)
                    out.write(0)
                    out.write(0)
                }
            }

            private fun writeLen(out: ByteArrayOutputStream, value: Int, utf8: Boolean) {
                if (utf8) {
                    if (value > 0x7F) {
                        out.write(0x80 or ((value ushr 8) and 0x7F))
                        out.write(value and 0xFF)
                    } else out.write(value)
                } else {
                    if (value > 0x7FFF) {
                        val hi = 0x8000 or ((value ushr 16) and 0x7FFF)
                        val lo = value and 0xFFFF
                        out.write(hi and 0xFF); out.write((hi ushr 8) and 0xFF)
                        out.write(lo and 0xFF); out.write((lo ushr 8) and 0xFF)
                    } else {
                        out.write(value and 0xFF); out.write((value ushr 8) and 0xFF)
                    }
                }
            }
        }
    }
}
