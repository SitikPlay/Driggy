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
 * Чтение и точечное редактирование бинарного AndroidManifest.xml (AXML)
 * без пересборки таблицы ресурсов resources.arsc.
 */
class AxmlEditor private constructor(
    private val pool: StringPool,
    private val resourceMap: MutableList<Int>,
    private val nodes: MutableList<Node>,
) {
    data class ManifestInfo(
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val minSdkVersion: Int,
        val splitName: String?,
        val requiredSplitTypes: String?,
        val isSplitRequired: Boolean,
    )

    data class BrandingResult(
        val originalIconResId: Int,
        val driggyIconResId: Int,
        val targetActivity: String,
    )

    private val pending = mutableListOf<Node>()

    fun inspect(): ManifestInfo {
        val manifest = elements("manifest").firstOrNull()
            ?: throw IllegalStateException("В AndroidManifest.xml не найден тег <manifest>.")
        val usesSdk = elements("uses-sdk").firstOrNull()
        val app = elements("application").firstOrNull()

        val pkg = attrString(manifest, "package", noNs = true) ?: ""
        val verName = attrString(manifest, "versionName") ?: ""
        val verCode = attrInt(manifest, "versionCode")?.toLong()?.and(0xFFFFFFFFL) ?: 0L
        val minSdk = usesSdk?.let { attrInt(it, "minSdkVersion") } ?: 23
        val splitName = attrString(manifest, "split", noNs = true)
        val reqSplits = attrString(manifest, "requiredSplitTypes")
        val splitRequired = (manifest.let { attrBool(it, "isSplitRequired") } == true) ||
            (app?.let { attrBool(it, "isSplitRequired") } == true) ||
            !reqSplits.isNullOrEmpty()

        return ManifestInfo(
            packageName = pkg,
            versionName = verName,
            versionCode = verCode,
            minSdkVersion = minSdk,
            splitName = splitName,
            requiredSplitTypes = reqSplits,
            isSplitRequired = splitRequired,
        )
    }

    /**
     * Удаляет метаданные split-установки при склейке .apkm/.xapk в универсальный APK.
     */
    fun stripSplitMetadata() {
        elements("manifest").firstOrNull()?.let { m ->
            removeAttr(m, "requiredSplitTypes")
            removeAttr(m, "splitTypes")
            removeAttr(m, "isSplitRequired")
            removeAttr(m, "split", noNs = true)
        }
        elements("application").firstOrNull()?.let { app ->
            removeAttr(app, "isSplitRequired")
        }
        val removeNames = setOf(
            "com.android.vending.splits.required",
            "com.android.vending.splits",
            "com.android.vending.derived.apk.id",
            "com.android.stamp.source",
            "com.android.stamp.type",
        )
        removeElementsIf("meta-data") { node ->
            attrString(node, "name") in removeNames
        }
    }

    /**
     * Устанавливает android:extractNativeLibs="true", если .so библиотеки не гарантируют
     * специальную упаковку или наоборот сохраняет консистентность при слиянии split APK.
     */
    fun ensureExtractNativeLibs(enabled: Boolean) {
        val app = elements("application").firstOrNull() ?: return
        setAttrBool(app, "extractNativeLibs", enabled)
    }

    fun hasQueriesPackage(packageName: String): Boolean {
        val existingQueries = elements("queries").firstOrNull() ?: return false
        return childrenOf(existingQueries).any { child ->
            pool.get(child.name) == "package" && attrString(child, "name") == packageName
        }
    }

    fun hasActivity(className: String): Boolean =
        elements("activity").any { attrString(it, "name") == className }

    fun hasActivityAlias(className: String): Boolean =
        elements("activity-alias").any { attrString(it, "name") == className }

    fun hasProvider(className: String): Boolean =
        elements("provider").any { attrString(it, "name") == className }

    /**
     * Регистрирует неэкспортируемую Activity внутри `<application>` пропатченного APK.
     */
    fun ensureActivity(
        className: String,
        label: String,
        exported: Boolean = false,
        configChanges: Int = 0x0580,
    ) {
        if (hasActivity(className)) return
        val app = elements("application").firstOrNull()
            ?: throw IllegalStateException("В AndroidManifest.xml не найден <application>.")
        val activity = makeElement("activity")
        setAttrString(activity, "label", label)
        setAttrString(activity, "name", className)
        setAttrBool(activity, "exported", exported)
        setAttr(activity, "configChanges", TYPE_INT_HEX, configChanges)
        insertInto(app, listOf(activity, closeElement(activity)))
    }

    /**
     * Регистрирует неэкспортируемый инициализирующий ContentProvider (стартует до Application.onCreate).
     */
    fun ensureProvider(
        className: String,
        authority: String,
        exported: Boolean = false,
    ) {
        if (hasProvider(className)) return
        val app = elements("application").firstOrNull()
            ?: throw IllegalStateException("В AndroidManifest.xml не найден <application>.")
        val provider = makeElement("provider")
        setAttrString(provider, "name", className)
        setAttrBool(provider, "exported", exported)
        setAttrString(provider, "authorities", authority)
        insertInto(app, listOf(provider, closeElement(provider)))
    }

    /**
     * Добавляет <package android:name="..." /> в <queries> манифеста TikTok,
     * чтобы на Android 11+ пропатченный TikTok видел ContentProvider приложения Driggy.
     */
    fun ensureQueriesPackage(packageName: String) {
        val existingQueries = elements("queries").firstOrNull()
        if (existingQueries != null) {
            if (hasQueriesPackage(packageName)) return

            val pkgStart = makeElement("package")
            setAttrString(pkgStart, "name", packageName)
            val pkgEnd = closeElement(pkgStart)
            insertInto(existingQueries, listOf(pkgStart, pkgEnd))
            return
        }

        val manifest = elements("manifest").firstOrNull()
            ?: throw IllegalStateException("В AndroidManifest.xml не найден <manifest>.")
        val qStart = makeElement("queries")
        val pkgStart = makeElement("package")
        setAttrString(pkgStart, "name", packageName)
        val pkgEnd = closeElement(pkgStart)
        val qEnd = closeElement(qStart)
        insertInto(manifest, listOf(qStart, pkgStart, pkgEnd, qEnd))
    }

    /**
     * Заменяет базовую иконку и имя приложения на Driggy, а вместо жёсткой иконки
     * добавляет пару `<activity-alias>` для мгновенного переключения «Driggy ↔ Притвориться TikTok».
     */
    fun configureLauncherBranding(
        driggyIconResId: Int,
        appName: String = "Driggy",
        driggyAliasClass: String = "dev.driggy.tiktok.LauncherDriggy",
        tiktokAliasClass: String = "dev.driggy.tiktok.LauncherTikTok",
        disguiseLabel: String = "TikTok",
    ): BrandingResult {
        val app = elements("application").firstOrNull()
            ?: throw IllegalStateException("В AndroidManifest.xml не найден <application>.")
        val originalIconResId = attrReference(app, "icon")
            ?: attrReference(app, "roundIcon")
            ?: 0x7f0e0002

        setAttrString(app, "label", appName)
        setAttrReference(app, "icon", driggyIconResId)
        setAttrReference(app, "roundIcon", driggyIconResId)

        val splashNode = (elements("activity-alias") + elements("activity")).firstOrNull { node ->
            attrString(node, "name") == "com.ss.android.ugc.aweme.splash.SplashActivity"
        } ?: (elements("activity-alias") + elements("activity")).firstOrNull { node ->
            hasLauncherCategory(node)
        }

        val targetActivity = if (splashNode != null) {
            removeDescendantElementsIf(splashNode, "category") { cat ->
                attrString(cat, "name") == ANDROID_CATEGORY_LAUNCHER
            }
            setAttrString(splashNode, "label", appName)
            setAttrReference(splashNode, "icon", driggyIconResId)
            setAttrReference(splashNode, "roundIcon", driggyIconResId)
            if (pool.get(splashNode.name) == "activity-alias") {
                attrString(splashNode, "targetActivity") ?: DEFAULT_MAIN_ACTIVITY
            } else {
                attrString(splashNode, "name") ?: DEFAULT_MAIN_ACTIVITY
            }
        } else {
            DEFAULT_MAIN_ACTIVITY
        }

        ensureLauncherAlias(
            app = app,
            aliasClass = driggyAliasClass,
            targetActivity = targetActivity,
            label = appName,
            iconResId = driggyIconResId,
            enabled = true,
        )
        ensureLauncherAlias(
            app = app,
            aliasClass = tiktokAliasClass,
            targetActivity = targetActivity,
            label = disguiseLabel,
            iconResId = originalIconResId,
            enabled = false,
        )

        return BrandingResult(
            originalIconResId = originalIconResId,
            driggyIconResId = driggyIconResId,
            targetActivity = targetActivity,
        )
    }

    private fun hasLauncherCategory(parent: Node): Boolean {
        val startIdx = nodes.indexOf(parent)
        if (startIdx < 0) return false
        var depth = 0
        for (i in (startIdx + 1) until nodes.size) {
            val n = nodes[i]
            if (n.kind == RES_XML_START_ELEMENT) {
                if (pool.get(n.name) == "category" && attrString(n, "name") == ANDROID_CATEGORY_LAUNCHER) {
                    return true
                }
                depth++
            } else if (n.kind == RES_XML_END_ELEMENT) {
                if (depth == 0) break
                depth--
            }
        }
        return false
    }

    private fun removeDescendantElementsIf(parent: Node, tagName: String, predicate: (Node) -> Boolean) {
        val startIdx = nodes.indexOf(parent)
        if (startIdx < 0) return
        var depth = 0
        var i = startIdx + 1
        while (i < nodes.size) {
            val n = nodes[i]
            if (n.kind == RES_XML_START_ELEMENT) {
                if (pool.get(n.name) == tagName && predicate(n)) {
                    var subDepth = 0
                    var end = i + 1
                    while (end < nodes.size) {
                        if (nodes[end].kind == RES_XML_START_ELEMENT) subDepth++
                        else if (nodes[end].kind == RES_XML_END_ELEMENT) {
                            if (subDepth == 0) break
                            subDepth--
                        }
                        end++
                    }
                    if (end < nodes.size) {
                        nodes.subList(i, end + 1).clear()
                        continue
                    }
                }
                depth++
            } else if (n.kind == RES_XML_END_ELEMENT) {
                if (depth == 0) break
                depth--
            }
            i++
        }
    }

    private fun ensureLauncherAlias(
        app: Node,
        aliasClass: String,
        targetActivity: String,
        label: String,
        iconResId: Int,
        enabled: Boolean,
    ) {
        if (hasActivityAlias(aliasClass)) return
        val alias = makeElement("activity-alias")
        setAttrString(alias, "label", label)
        setAttrReference(alias, "icon", iconResId)
        setAttrString(alias, "name", aliasClass)
        setAttrBool(alias, "enabled", enabled)
        setAttrBool(alias, "exported", true)
        setAttr(alias, "launchMode", TYPE_INT_DEC, 1)
        setAttrString(alias, "targetActivity", targetActivity)
        setAttrReference(alias, "roundIcon", iconResId)

        val filter = makeElement("intent-filter")
        val action = makeElement("action")
        setAttrString(action, "name", ANDROID_ACTION_MAIN)
        val cat = makeElement("category")
        setAttrString(cat, "name", ANDROID_CATEGORY_LAUNCHER)

        insertInto(
            app,
            listOf(
                alias,
                filter,
                action,
                closeElement(action),
                cat,
                closeElement(cat),
                closeElement(filter),
                closeElement(alias),
            ),
        )
    }

    fun ensureUsesPermission(permissionName: String) {
        val manifest = elements("manifest").firstOrNull()
            ?: error("В AndroidManifest.xml не найден тег <manifest>.")
        val exists = elements("uses-permission").any { attrString(it, "name") == permissionName }
        if (exists) return

        val node = makeElement("uses-permission")
        setAttrString(node, "name", permissionName)
        insertInto(manifest, listOf(node, closeElement(node)))
    }

    fun ensureService(
        className: String,
        permission: String? = null,
        exported: Boolean = false,
    ) {
        val app = elements("application").firstOrNull()
            ?: error("В AndroidManifest.xml не найден тег <application>.")
        val exists = elements("service").any { attrString(it, "name") == className }
        if (exists) return

        val service = makeElement("service")
        setAttrString(service, "name", className)
        if (!permission.isNullOrBlank()) {
            setAttrString(service, "permission", permission)
        }
        setAttrBool(service, "exported", exported)
        insertInto(app, listOf(service, closeElement(service)))
    }

    fun ensureReceiver(
        className: String,
        exported: Boolean = false,
        enabled: Boolean = true,
        intentActions: List<String> = emptyList(),
    ) {
        val app = elements("application").firstOrNull()
            ?: error("В AndroidManifest.xml не найден тег <application>.")
        val exists = elements("receiver").any { attrString(it, "name") == className }
        if (exists) return

        val receiver = makeElement("receiver")
        setAttrString(receiver, "name", className)
        setAttrBool(receiver, "enabled", enabled)
        setAttrBool(receiver, "exported", exported)

        val subtree = mutableListOf<Node>(receiver)
        if (intentActions.isNotEmpty()) {
            val filter = makeElement("intent-filter")
            subtree += filter
            for (actionName in intentActions) {
                val action = makeElement("action")
                setAttrString(action, "name", actionName)
                subtree += action
                subtree += closeElement(action)
            }
            subtree += closeElement(filter)
        }
        subtree += closeElement(receiver)
        insertInto(app, subtree)
    }

    fun build(): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(pool.build())
        if (resourceMap.isNotEmpty()) {
            val mapSize = 8 + resourceMap.size * 4
            val buf = ByteBuffer.allocate(mapSize).order(ByteOrder.LITTLE_ENDIAN)
            buf.putShort(RES_XML_RESOURCE_MAP.toShort())
            buf.putShort(8)
            buf.putInt(mapSize)
            resourceMap.forEach { buf.putInt(it) }
            body.write(buf.array())
        }
        nodes.forEach { body.write(it.pack()) }
        val payload = body.toByteArray()
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(RES_XML.toShort())
            .putShort(8)
            .putInt(8 + payload.size)
            .array()
        return header + payload
    }

    private fun elements(name: String): List<Node> =
        nodes.filter { it.kind == RES_XML_START_ELEMENT && pool.get(it.name) == name }

    private fun childrenOf(parent: Node): List<Node> {
        val idx = nodes.indexOf(parent)
        if (idx < 0) return emptyList()
        val out = mutableListOf<Node>()
        var depth = 0
        for (i in (idx + 1) until nodes.size) {
            val n = nodes[i]
            if (n.kind == RES_XML_START_ELEMENT) {
                if (depth == 0) out += n
                depth++
            } else if (n.kind == RES_XML_END_ELEMENT) {
                if (depth == 0) break
                depth--
            }
        }
        return out
    }

    private fun findAttr(node: Node, name: String, noNs: Boolean = false): Attribute? =
        node.attributes.firstOrNull { a ->
            pool.get(a.name) == name && if (noNs) a.ns == NO_ENTRY else pool.get(a.ns) in listOf(ANDROID_NS, null)
        }

    private fun attrString(node: Node, name: String, noNs: Boolean = false): String? {
        val a = findAttr(node, name, noNs) ?: return null
        return if (a.kind == TYPE_STRING) pool.get(a.data) else pool.get(a.raw)
    }

    private fun attrInt(node: Node, name: String): Int? {
        val a = findAttr(node, name) ?: return null
        return when (a.kind) {
            TYPE_INT_DEC, TYPE_INT_HEX -> a.data
            else -> null
        }
    }

    private fun attrBool(node: Node, name: String): Boolean? {
        val a = findAttr(node, name) ?: return null
        return if (a.kind == TYPE_INT_BOOLEAN) a.data != 0 else null
    }

    private fun attrReference(node: Node, name: String): Int? {
        val a = findAttr(node, name) ?: return null
        return if (a.kind == TYPE_REFERENCE && a.data != 0) a.data else null
    }

    private fun removeAttr(node: Node, name: String, noNs: Boolean = false) {
        node.attributes.removeAll { a ->
            pool.get(a.name) == name && if (noNs) a.ns == NO_ENTRY else pool.get(a.ns) in listOf(ANDROID_NS, null)
        }
    }

    private fun removeElementsIf(tagName: String, predicate: (Node) -> Boolean) {
        var i = 0
        while (i < nodes.size) {
            val n = nodes[i]
            if (n.kind == RES_XML_START_ELEMENT && pool.get(n.name) == tagName && predicate(n)) {
                var depth = 0
                var end = i + 1
                while (end < nodes.size) {
                    if (nodes[end].kind == RES_XML_START_ELEMENT) depth++
                    else if (nodes[end].kind == RES_XML_END_ELEMENT) {
                        if (depth == 0) break
                        depth--
                    }
                    end++
                }
                if (end < nodes.size) {
                    nodes.subList(i, end + 1).clear()
                    continue
                }
            }
            i++
        }
    }

    private fun attributeNameIndex(name: String): Int {
        val wantedId = ATTR_IDS[name] ?: error("Неизвестный Android-атрибут: $name")
        for (i in resourceMap.indices) {
            if (resourceMap[i] == wantedId) {
                return i
            }
        }
        val at = resourceMap.size
        pool.strings.add(at, name)
        resourceMap.add(wantedId)
        shiftIndices(at)
        return at
    }

    private fun shiftIndices(at: Int) {
        fun bump(idx: Int): Int = if (idx != NO_ENTRY && idx >= at) idx + 1 else idx
        val visited = IdentitySet<Node>()
        for (node in nodes + pending) {
            if (!visited.add(node)) continue
            if (node.kind == RES_XML_START_NAMESPACE || node.kind == RES_XML_END_NAMESPACE) {
                node.prefix = bump(node.prefix)
                node.uri = bump(node.uri)
                continue
            }
            node.ns = bump(node.ns)
            node.name = bump(node.name)
            for (a in node.attributes) {
                a.ns = bump(a.ns)
                a.name = bump(a.name)
                a.raw = bump(a.raw)
                if (a.kind == TYPE_STRING) {
                    a.data = bump(a.data)
                }
            }
            if (node.kind == RES_XML_CDATA && node.tail.size == 8) {
                val bb = ByteBuffer.wrap(node.tail).order(ByteOrder.LITTLE_ENDIAN)
                val size = bb.short
                val res0 = bb.get()
                val kind = bb.get().toInt() and 0xFF
                val data = bb.int
                if (kind == TYPE_STRING) {
                    node.tail = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putShort(size)
                        .put(res0)
                        .put(kind.toByte())
                        .putInt(bump(data))
                        .array()
                }
            }
        }
    }

    private fun setAttr(node: Node, name: String, kind: Int, data: Int, raw: Int = NO_ENTRY) {
        val nameIdx = attributeNameIndex(name)
        val nsIdx = pool.indexOfOrAdd(ANDROID_NS)
        val existing = findAttr(node, name)
        if (existing != null) {
            existing.ns = nsIdx
            existing.name = nameIdx
            existing.raw = raw
            existing.size = 8
            existing.res0 = 0
            existing.kind = kind
            existing.data = data
            return
        }
        val attr = Attribute(nsIdx, nameIdx, raw, 8, 0, kind, data)
        val targetId = ATTR_IDS[name] ?: 0
        var insertAt = node.attributes.size
        for (i in node.attributes.indices) {
            val attrNameIdx = node.attributes[i].name
            val attrName = pool.get(attrNameIdx)
            val attrId = resourceMap.getOrNull(attrNameIdx)
                ?: (if (attrName != null) ATTR_IDS[attrName] ?: 0 else 0)
            if (attrId != 0 && attrId > targetId) {
                insertAt = i
                break
            }
        }
        node.attributes.add(insertAt, attr)
    }

    private fun setAttrString(node: Node, name: String, value: String) {
        attributeNameIndex(name)
        val idx = pool.indexOfOrAdd(value)
        setAttr(node, name, TYPE_STRING, idx, raw = idx)
    }

    private fun setAttrBool(node: Node, name: String, value: Boolean) {
        setAttr(node, name, TYPE_INT_BOOLEAN, if (value) -1 else 0)
    }

    private fun setAttrReference(node: Node, name: String, resId: Int) {
        setAttr(node, name, TYPE_REFERENCE, resId)
    }

    private fun makeElement(name: String): Node {
        val node = Node(RES_XML_START_ELEMENT, 0, NO_ENTRY)
        node.ns = NO_ENTRY
        node.name = pool.indexOfOrAdd(name)
        pending.add(node)
        return node
    }

    private fun closeElement(start: Node): Node {
        val node = Node(RES_XML_END_ELEMENT, 0, NO_ENTRY)
        node.ns = start.ns
        node.name = start.name
        pending.add(node)
        return node
    }

    private fun insertInto(parent: Node, subtree: List<Node>) {
        val startIdx = nodes.indexOf(parent)
        require(startIdx >= 0) { "Родительский узел не найден" }
        var depth = 0
        for (i in (startIdx + 1) until nodes.size) {
            val n = nodes[i]
            if (n.kind == RES_XML_START_ELEMENT) depth++
            else if (n.kind == RES_XML_END_ELEMENT) {
                if (depth == 0) {
                    nodes.addAll(i, subtree)
                    pending.removeAll(subtree.toSet())
                    return
                }
                depth--
            }
        }
        error("У элемента нет закрывающего тега")
    }

    private class IdentitySet<T> {
        private val map = java.util.IdentityHashMap<T, Boolean>()
        fun add(item: T): Boolean = map.put(item, java.lang.Boolean.TRUE) == null
    }

    private class StringPool(
        val strings: MutableList<String>,
        flags: Int,
        val styles: ByteArray,
        val styleOffsets: List<Int>,
    ) {
        private val flags = flags and FLAG_SORTED.inv()
        private val utf8: Boolean get() = (flags and FLAG_UTF8) != 0

        fun get(index: Int): String? =
            if (index == NO_ENTRY || index < 0 || index >= strings.size) null else strings[index]

        fun indexOfOrAdd(value: String): Int {
            val idx = strings.indexOf(value)
            if (idx >= 0) return idx
            strings.add(value)
            return strings.size - 1
        }

        fun build(): ByteArray {
            val offsets = IntArray(strings.size)
            val blob = ByteArrayOutputStream()
            val seen = HashMap<String, Int>()
            for (i in strings.indices) {
                val s = strings[i]
                val prev = seen[s]
                if (prev != null) {
                    offsets[i] = prev
                    continue
                }
                val off = blob.size()
                seen[s] = off
                offsets[i] = off
                blob.write(encodePoolString(s, utf8))
            }
            while (blob.size() % 4 != 0) blob.write(0)

            val headerSize = 28
            val stringsStart = headerSize + offsets.size * 4 + styleOffsets.size * 4
            val stylesStart = if (styles.isNotEmpty()) stringsStart + blob.size() else 0
            val totalSize = stringsStart + blob.size() + styles.size

            val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
            out.putShort(RES_STRING_POOL.toShort())
            out.putShort(headerSize.toShort())
            out.putInt(totalSize)
            out.putInt(offsets.size)
            out.putInt(styleOffsets.size)
            out.putInt(flags)
            out.putInt(stringsStart)
            out.putInt(stylesStart)
            offsets.forEach { out.putInt(it) }
            styleOffsets.forEach { out.putInt(it) }
            out.put(blob.toByteArray())
            out.put(styles)
            return out.array()
        }

        companion object {
            const val FLAG_SORTED = 1 shl 0
            const val FLAG_UTF8 = 1 shl 8

            fun parse(data: ByteArray, start: Int): StringPool {
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val kind = bb.getShort(start).toInt() and 0xFFFF
                require(kind == RES_STRING_POOL) { "Ожидался string pool по смещению $start" }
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
                val base = start + stringsStart
                val isUtf8 = (flags and FLAG_UTF8) != 0
                val list = MutableList(count) { i -> readPoolString(data, base + offsets[i], isUtf8) }
                val styles = if (styleCount > 0 && stylesStart > 0) {
                    data.copyOfRange(start + stylesStart, start + size)
                } else {
                    ByteArray(0)
                }
                return StringPool(list, flags, styles, styleOffsets)
            }
        }
    }

    private data class Attribute(
        var ns: Int,
        var name: Int,
        var raw: Int,
        var size: Int,
        var res0: Int,
        var kind: Int,
        var data: Int,
    ) {
        fun pack(): ByteArray = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ns)
            .putInt(name)
            .putInt(raw)
            .putShort(size.toShort())
            .put(res0.toByte())
            .put(kind.toByte())
            .putInt(data)
            .array()
    }

    private class Node(
        val kind: Int,
        val line: Int,
        val comment: Int,
    ) {
        var prefix: Int = 0
        var uri: Int = 0
        var ns: Int = NO_ENTRY
        var name: Int = NO_ENTRY
        var idIndex: Int = 0
        var classIndex: Int = 0
        var styleIndex: Int = 0
        val attributes = mutableListOf<Attribute>()
        var tail: ByteArray = ByteArray(0)

        fun pack(): ByteArray {
            val body = ByteArrayOutputStream()
            when (kind) {
                RES_XML_START_NAMESPACE, RES_XML_END_NAMESPACE -> {
                    body.write(
                        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(prefix)
                            .putInt(uri)
                            .array(),
                    )
                }
                RES_XML_START_ELEMENT -> {
                    body.write(
                        ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(ns)
                            .putInt(name)
                            .putShort(20)
                            .putShort(20)
                            .putShort(attributes.size.toShort())
                            .putShort(idIndex.toShort())
                            .putShort(classIndex.toShort())
                            .putShort(styleIndex.toShort())
                            .array(),
                    )
                    attributes.forEach { body.write(it.pack()) }
                }
                RES_XML_END_ELEMENT -> {
                    body.write(
                        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(ns)
                            .putInt(name)
                            .array(),
                    )
                }
                RES_XML_CDATA -> {
                    body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(name).array())
                    body.write(tail)
                }
                else -> error("Неподдерживаемый тип узла: $kind")
            }
            val payload = body.toByteArray()
            val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(kind.toShort())
                .putShort(16)
                .putInt(16 + payload.size)
                .putInt(line)
                .putInt(comment)
                .array()
            return header + payload
        }
    }

    companion object {
        private const val RES_STRING_POOL = 0x0001
        private const val RES_XML = 0x0003
        private const val RES_XML_START_NAMESPACE = 0x0100
        private const val RES_XML_END_NAMESPACE = 0x0101
        private const val RES_XML_START_ELEMENT = 0x0102
        private const val RES_XML_END_ELEMENT = 0x0103
        private const val RES_XML_CDATA = 0x0104
        private const val RES_XML_RESOURCE_MAP = 0x0180

        private const val TYPE_REFERENCE = 0x01
        private const val TYPE_STRING = 0x03
        private const val TYPE_INT_DEC = 0x10
        private const val TYPE_INT_HEX = 0x11
        private const val TYPE_INT_BOOLEAN = 0x12

        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val ANDROID_ACTION_MAIN = "android.intent.action.MAIN"
        private const val ANDROID_CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
        private const val DEFAULT_MAIN_ACTIVITY = "com.ss.android.ugc.aweme.main.MainActivity"
        private const val NO_ENTRY = -1

        private val ATTR_IDS = mapOf(
            "theme" to 0x01010000,
            "label" to 0x01010001,
            "icon" to 0x01010002,
            "name" to 0x01010003,
            "permission" to 0x01010006,
            "enabled" to 0x0101000e,
            "exported" to 0x01010010,
            "process" to 0x01010011,
            "authorities" to 0x01010018,
            "priority" to 0x0101001c,
            "launchMode" to 0x0101001d,
            "configChanges" to 0x0101001f,
            "value" to 0x01010024,
            "drawable" to 0x01010199,
            "targetActivity" to 0x01010202,
            "minSdkVersion" to 0x0101020c,
            "versionCode" to 0x0101021b,
            "versionName" to 0x0101021c,
            "extractNativeLibs" to 0x010104ea,
            "roundIcon" to 0x0101052c,
            "isSplitRequired" to 0x01010591,
            "requiredSplitTypes" to 0x0101064e,
            "splitTypes" to 0x0101064f,
        )

        /**
         * Генерирует бинарный XML `<adaptive-icon>` для API 26+.
         */
        fun buildAdaptiveIconXml(bgResId: Int, fgResId: Int): ByteArray {
            val pool = StringPool(
                strings = mutableListOf(
                    "drawable",
                    "adaptive-icon",
                    "android",
                    "background",
                    "foreground",
                    ANDROID_NS,
                ),
                flags = StringPool.FLAG_UTF8,
                styles = ByteArray(0),
                styleOffsets = emptyList(),
            )
            val resourceMap = mutableListOf(0x01010199)
            val nsIdx = 5
            val prefixIdx = 2

            fun nsNode(kind: Int): Node = Node(kind, 2, NO_ENTRY).apply {
                prefix = prefixIdx
                uri = nsIdx
            }

            fun elem(nameIdx: Int, attrRef: Int? = null): Pair<Node, Node> {
                val start = Node(RES_XML_START_ELEMENT, 2, NO_ENTRY).apply {
                    ns = NO_ENTRY
                    name = nameIdx
                    if (attrRef != null) {
                        attributes.add(Attribute(nsIdx, 0, NO_ENTRY, 8, 0, TYPE_REFERENCE, attrRef))
                    }
                }
                val end = Node(RES_XML_END_ELEMENT, 2, NO_ENTRY).apply {
                    ns = NO_ENTRY
                    name = nameIdx
                }
                return start to end
            }

            val (rootS, rootE) = elem(1)
            val (bgS, bgE) = elem(3, bgResId)
            val (fgS, fgE) = elem(4, fgResId)
            val nodes = mutableListOf(
                nsNode(RES_XML_START_NAMESPACE),
                rootS,
                bgS,
                bgE,
                fgS,
                fgE,
                rootE,
                nsNode(RES_XML_END_NAMESPACE),
            )
            return AxmlEditor(pool, resourceMap, nodes).build()
        }

        fun parse(data: ByteArray): AxmlEditor {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val kind = bb.getShort(0).toInt() and 0xFFFF
            require(kind == RES_XML) { "Файл не является бинарным XML (тип $kind)." }
            val headerSize = bb.getShort(2).toInt() and 0xFFFF

            var pos = headerSize
            var pool: StringPool? = null
            val resourceMap = mutableListOf<Int>()
            val nodes = mutableListOf<Node>()

            while (pos + 8 <= data.size) {
                val ctype = bb.getShort(pos).toInt() and 0xFFFF
                val chdr = bb.getShort(pos + 2).toInt() and 0xFFFF
                val csize = bb.getInt(pos + 4)
                require(csize >= 8 && pos + csize <= data.size) { "Повреждённый AXML chunk $ctype" }

                when (ctype) {
                    RES_STRING_POOL -> pool = StringPool.parse(data, pos)
                    RES_XML_RESOURCE_MAP -> {
                        val count = (csize - chdr) / 4
                        for (i in 0 until count) {
                            resourceMap.add(bb.getInt(pos + chdr + i * 4))
                        }
                    }
                    RES_XML_START_NAMESPACE,
                    RES_XML_END_NAMESPACE,
                    RES_XML_START_ELEMENT,
                    RES_XML_END_ELEMENT,
                    RES_XML_CDATA -> nodes.add(parseNode(bb, data, pos, ctype, chdr, csize))
                }
                pos += csize
            }

            return AxmlEditor(
                pool ?: error("В AndroidManifest.xml отсутствует таблица строк"),
                resourceMap,
                nodes,
            )
        }

        private fun parseNode(
            bb: ByteBuffer,
            data: ByteArray,
            pos: Int,
            ctype: Int,
            chdr: Int,
            csize: Int,
        ): Node {
            val line = bb.getInt(pos + 8)
            val comment = bb.getInt(pos + 12)
            val node = Node(ctype, line, comment)
            val body = pos + chdr
            when (ctype) {
                RES_XML_START_NAMESPACE, RES_XML_END_NAMESPACE -> {
                    node.prefix = bb.getInt(body)
                    node.uri = bb.getInt(body + 4)
                }
                RES_XML_START_ELEMENT -> {
                    node.ns = bb.getInt(body)
                    node.name = bb.getInt(body + 4)
                    val attrStart = bb.getShort(body + 8).toInt() and 0xFFFF
                    val attrSize = bb.getShort(body + 10).toInt() and 0xFFFF
                    val attrCount = bb.getShort(body + 12).toInt() and 0xFFFF
                    node.idIndex = bb.getShort(body + 14).toInt() and 0xFFFF
                    node.classIndex = bb.getShort(body + 16).toInt() and 0xFFFF
                    node.styleIndex = bb.getShort(body + 18).toInt() and 0xFFFF
                    for (i in 0 until attrCount) {
                        val at = body + attrStart + i * attrSize
                        node.attributes.add(
                            Attribute(
                                ns = bb.getInt(at),
                                name = bb.getInt(at + 4),
                                raw = bb.getInt(at + 8),
                                size = bb.getShort(at + 12).toInt() and 0xFFFF,
                                res0 = bb.get(at + 14).toInt() and 0xFF,
                                kind = bb.get(at + 15).toInt() and 0xFF,
                                data = bb.getInt(at + 16),
                            ),
                        )
                    }
                }
                RES_XML_END_ELEMENT -> {
                    node.ns = bb.getInt(body)
                    node.name = bb.getInt(body + 4)
                }
                RES_XML_CDATA -> {
                    node.name = bb.getInt(body)
                    node.tail = data.copyOfRange(body + 4, pos + csize)
                }
            }
            return node
        }

        private fun readPoolString(data: ByteArray, start: Int, utf8: Boolean): String {
            var pos = start
            if (utf8) {
                pos = skipLen(data, pos, true)
                val (nbytes, next) = readLen(data, pos, true)
                return String(data, next, nbytes, StandardCharsets.UTF_8)
            }
            val (nchars, next) = readLen(data, pos, false)
            return String(data, next, nchars * 2, StandardCharsets.UTF_16LE)
        }

        private fun skipLen(data: ByteArray, pos: Int, utf8: Boolean): Int =
            readLen(data, pos, utf8).second

        private fun readLen(data: ByteArray, pos: Int, utf8: Boolean): Pair<Int, Int> {
            return if (utf8) {
                val first = data[pos].toInt() and 0xFF
                if ((first and 0x80) != 0) {
                    val second = data[pos + 1].toInt() and 0xFF
                    (((first and 0x7F) shl 8) or second) to (pos + 2)
                } else {
                    first to (pos + 1)
                }
            } else {
                val first = ((data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8))
                if ((first and 0x8000) != 0) {
                    val second = ((data[pos + 2].toInt() and 0xFF) or ((data[pos + 3].toInt() and 0xFF) shl 8))
                    (((first and 0x7FFF) shl 16) or second) to (pos + 4)
                } else {
                    first to (pos + 2)
                }
            }
        }

        private fun encodePoolString(value: String, utf8: Boolean): ByteArray {
            val out = ByteArrayOutputStream()
            if (utf8) {
                val raw = value.toByteArray(StandardCharsets.UTF_8)
                val chars = value.length
                writeLen(out, chars, true)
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
            return out.toByteArray()
        }

        private fun writeLen(out: ByteArrayOutputStream, value: Int, utf8: Boolean) {
            if (utf8) {
                if (value > 0x7F) {
                    out.write(0x80 or ((value ushr 8) and 0x7F))
                    out.write(value and 0xFF)
                } else {
                    out.write(value)
                }
            } else {
                if (value > 0x7FFF) {
                    val hi = 0x8000 or ((value ushr 16) and 0x7FFF)
                    val lo = value and 0xFFFF
                    out.write(hi and 0xFF)
                    out.write((hi ushr 8) and 0xFF)
                    out.write(lo and 0xFF)
                    out.write((lo ushr 8) and 0xFF)
                } else {
                    out.write(value and 0xFF)
                    out.write((value ushr 8) and 0xFF)
                }
            }
        }
    }
}
