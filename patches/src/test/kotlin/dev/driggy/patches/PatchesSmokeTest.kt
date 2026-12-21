package dev.driggy.patches

import com.android.apksig.ApkVerifier
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21t
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import dev.driggy.core.AxmlEditor
import dev.driggy.core.DexEntry
import dev.driggy.core.DriggyPatchEngine
import dev.driggy.core.PatchExecutionContext
import dev.driggy.core.PatchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PatchesSmokeTest {

    private fun assembleSmaliToDexBytes(vararg smaliFiles: Pair<String, String>): ByteArray {
        val dir = java.nio.file.Files.createTempDirectory("smali-test").toFile()
        val dexOut = File.createTempFile("out", ".dex")
        try {
            smaliFiles.forEach { (name, body) ->
                File(dir, name).writeText(body, Charsets.UTF_8)
            }
            val opts = SmaliOptions().apply {
                apiLevel = 23
                outputDexFile = dexOut.absolutePath
            }
            assertTrue("Smali assembly failed", Smali.assemble(opts, dir.absolutePath))
            return dexOut.readBytes()
        } finally {
            dir.deleteRecursively()
            dexOut.delete()
        }
    }

    @Test
    fun `top live uses the visibility method in both toolbar implementations`() {
        val owner = "Lcom/bytedance/tiktok/homepage/mainfragment/toolbar/LiveIconGenerator;"
        val observer = "Lcom/bytedance/tiktok/homepage/mainfragment/toolbar/LiveIconGenerator\$show\$1;"
        val toolbar = "Lcom/bytedance/tiktok/homepage/mainfragment/ability/IMFToolBarAbility;"
        val service = "Lcom/ss/android/ugc/aweme/live/ILiveOuterService;"
        val modern = """
            invoke-interface {v0, p1}, ${service}->s3(Z)LX/06qM;
            new-instance v0, $observer
            invoke-direct {v0, p0}, ${observer}-><init>($owner)V
        """.trimIndent()
        val legacy = "invoke-interface {v0, p1}, ${toolbar}->update(Z)V"
        for (body in listOf(legacy, modern)) {
            val source = """
                .class public final $owner
                .super Ljava/lang/Object;

                .method public final showIcon(Z)V
                    .registers 3
                    const/4 v0, 0x0
                    $body
                    return-void
                .end method

                .method public final unrelated(Z)V
                    .registers 3
                    const/4 v0, 0x0
                    invoke-interface {v0, p1}, ${service}->s3(Z)LX/06qM;
                    return-void
                .end method
            """.trimIndent()
            val reader = """
                .class public Lexample/Reader;
                .super Ljava/lang/Object;
                .method public static load(Lcom/ss/android/ugc/aweme/feed/model/FeedItemList;)V
                    .registers 1
                    invoke-virtual {p0}, Lcom/ss/android/ugc/aweme/feed/model/FeedItemList;->getItems()Ljava/util/List;
                    return-void
                .end method
            """.trimIndent()
            val bytes = assembleSmaliToDexBytes("Live.smali" to source, "Reader.smali" to reader)
            val entry = DexEntry("classes.dex", bytes, Opcodes.forApi(23))
            val outcome = FeedFilterPatch.apply(PatchExecutionContext(listOf(entry)))
            assertEquals(PatchOutcome.Status.APPLIED, outcome.status)
            assertEquals(2, outcome.replacements)
            val rebuilt = DexEntry("classes.dex", entry.rebuildIfDirty(), Opcodes.forApi(23))
            val methods = rebuilt.classes().first { it.type == owner }.methods
            val prologue = methods.first { it.name == "showIcon" }.implementation!!.instructions.take(2)
            val call = (prologue[0] as ReferenceInstruction).reference as MethodReference
            assertEquals("resolveTopLiveVisible", call.name)
            assertEquals(Opcode.MOVE_RESULT, prologue[1].opcode)
            assertEquals(2, (prologue[1] as OneRegisterInstruction).registerA)
            assertEquals(Opcode.CONST_4, methods.first { it.name == "unrelated" }.implementation!!.instructions.first().opcode)
        }
    }

    @Test
    fun `spoof region and google auth patches rewrite synthetic dex cleanly`() {
        val regionUserSmali = """
            .class public final Lcom/example/RegionReader;
            .super Ljava/lang/Object;

            .method public read(Landroid/telephony/TelephonyManager;Landroid/telephony/SubscriptionInfo;Ljava/util/Locale;)Ljava/lang/String;
                .registers 6
                invoke-virtual {p1}, Landroid/telephony/TelephonyManager;->getSimCountryIso()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p1}, Landroid/telephony/TelephonyManager;->getNetworkCountryIso()Ljava/lang/String;
                move-result-object v1
                invoke-static {}, Landroid/telephony/SubscriptionManager;->getDefaultDataSubscriptionId()I
                invoke-virtual {p2}, Landroid/telephony/SubscriptionInfo;->getCountryIso()Ljava/lang/String;
                move-result-object v0
                const-string v0, "gsm.sim.operator.iso-country"
                invoke-static {v0}, Landroid/os/SystemProperties;->get(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p3}, Ljava/util/Locale;->getCountry()Ljava/lang/String;
                move-result-object v0
                return-object v0
            .end method
        """.trimIndent()

        val googleAuthSmali = """
            .class public final Lcom/bytedance/lobby/google/GoogleAuth;
            .super Ljava/lang/Object;

            .method public final isAvailable()Z
                .registers 2
                const/4 v0, 0x1
                return v0
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes(
            "RegionReader.smali" to regionUserSmali,
            "GoogleAuth.smali" to googleAuthSmali,
        )
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))
        val ctx = PatchExecutionContext(listOf(entry))

        val regionRes = SpoofRegionPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, regionRes.status)
        assertEquals(6, regionRes.replacements)

        val authRes = GoogleAuthFallbackPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, authRes.status)
        assertEquals(1, authRes.replacements)

        val rebuiltBytes = entry.rebuildIfDirty()
        val rebuiltCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", rebuiltBytes, Opcodes.forApi(23))))

        val googleClass = rebuiltCtx.dexEntries.first().classes().first { it.type == "Lcom/bytedance/lobby/google/GoogleAuth;" }
        val isAvail = googleClass.methods.first { it.name == "isAvailable" }
        val origAvail = googleClass.methods.firstOrNull { it.name == "driggyOrigIsAvailable" }
        assertNotNull("Original isAvailable must be preserved as driggyOrigIsAvailable", origAvail)
        val insns = isAvail.implementation!!.instructions.toList()
        assertEquals(Opcode.INVOKE_STATIC, insns[0].opcode)
        assertEquals(
            "Ldev/driggy/tiktok/DriggyConfig;->googleAuthFallback",
            ((insns[0] as ReferenceInstruction).reference as MethodReference).let { "${it.definingClass}->${it.name}" },
        )
        assertEquals(Opcode.MOVE_RESULT, insns[1].opcode)
        assertEquals(Opcode.IF_EQZ, insns[2].opcode)

        val readerClass = rebuiltCtx.dexEntries.first().classes().first { it.type == "Lcom/example/RegionReader;" }
        val calledTargets = readerClass.methods.first { it.name == "read" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }

        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getSimCountryIso"))
        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getNetworkCountryIso"))
        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getSubscriptionCountryIso"))
        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getDefaultDataSubscriptionId"))
        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getSystemProperty"))
        assertTrue(calledTargets.contains("Ldev/driggy/tiktok/RegionInterceptor;->getLocaleCountry"))
    }

    @Test
    fun `all feature patches rewrite accent, download, feed, seekbar, flags, privacy and badges cleanly`() {
        val sampleFeaturesSmali = """
            .class public final Lcom/example/FeaturesHarness;
            .super Ljava/lang/Object;

            .method public colorAndText(Landroid/graphics/Paint;Lcom/bytedance/tux/input/TuxTextView;Lcom/ss/android/ugc/aweme/profile/model/User;Lcom/ss/android/ugc/aweme/friends/model/MutualUser;Lcom/bytedance/android/live/base/model/user/User;Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUserBaseInfo;Lcom/bytedance/android/live/design/widget/SimpleLiveTextView;)V
                .registers 14
                const v0, -0x1d3ab
                invoke-virtual {p1, v0}, Landroid/graphics/Paint;->setColor(I)V
                invoke-virtual {p3}, Lcom/ss/android/ugc/aweme/profile/model/User;->getNickname()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {p3}, Lcom/ss/android/ugc/aweme/profile/model/User;->getUserDisplayName()Ljava/lang/String;
                move-result-object v1
                iget-object v1, p3, Lcom/ss/android/ugc/aweme/profile/model/User;->nickname:Ljava/lang/String;
                invoke-virtual {p4}, Lcom/ss/android/ugc/aweme/friends/model/MutualUser;->getNickname()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {p5}, Lcom/bytedance/android/live/base/model/user/User;->getNickName()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {p6}, Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;->getContactName()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {p7}, Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUserBaseInfo;->getContactNickName()Ljava/lang/String;
                move-result-object v1
                invoke-virtual/range {p8 .. p8}, Lcom/bytedance/android/live/design/widget/SimpleLiveTextView;->getText()Ljava/lang/CharSequence;
                invoke-virtual {p2, v1}, Lcom/bytedance/tux/input/TuxTextView;->setText(Ljava/lang/CharSequence;)V
                invoke-virtual/range {p8 .. p8}, Landroid/view/View;->getContext()Landroid/content/Context;
                const-string v2, "test"
                invoke-virtual {p8, v2}, Lcom/bytedance/android/live/design/widget/SimpleLiveTextView;->setText(Ljava/lang/CharSequence;)V
                invoke-virtual {p2, v0}, Lcom/bytedance/tux/input/TuxTextView;->setTextColorRes(I)V
                return-void
            .end method

            .method public mediaFeedSeekbarClip(Lcom/ss/android/ugc/aweme/feed/model/Video;Lcom/ss/android/ugc/aweme/feed/model/PhotoModeImageUrlModel;Lcom/ss/android/ugc/aweme/feed/model/FeedItemList;Landroid/view/View;Landroid/content/ClipboardManager;Landroid/content/ClipData;Lcom/ss/android/ugc/feed/platform/panel/digg/IDiggComponentAbility;Landroid/view/MotionEvent;)V
                .registers 12
                invoke-virtual {p1}, Lcom/ss/android/ugc/aweme/feed/model/Video;->getDownloadAddr()Lcom/ss/android/ugc/aweme/base/model/UrlModel;
                move-result-object v0
                iget-object v1, p2, Lcom/ss/android/ugc/aweme/feed/model/PhotoModeImageUrlModel;->ownerWatermarkImage:Lcom/ss/android/ugc/aweme/base/model/UrlModel;
                invoke-virtual {p3}, Lcom/ss/android/ugc/aweme/feed/model/FeedItemList;->getItems()Ljava/util/List;
                move-result-object v0
                const/4 v0, 0x2
                invoke-virtual {p4, v0}, Landroid/view/View;->setSeekBarShowType(I)V
                invoke-interface {p7, p8}, Lcom/ss/android/ugc/feed/platform/panel/digg/IDiggComponentAbility;->handleDoubleClick(Landroid/view/MotionEvent;)V
                invoke-virtual {p5, p6}, Landroid/content/ClipboardManager;->setPrimaryClip(Landroid/content/ClipData;)V
                return-void
            .end method

            .method public watermarkCanvas(Landroid/graphics/Canvas;Landroid/graphics/Bitmap;Landroid/graphics/Paint;)V
                .registers 6
                const-string v0, "[tiktok_logo]"
                const/4 v1, 0x0
                invoke-virtual {p1, p2, v1, v1, p3}, Landroid/graphics/Canvas;->drawBitmap(Landroid/graphics/Bitmap;FFLandroid/graphics/Paint;)V
                return-void
            .end method

            .method public probeFlags(LX/FakeFlags;)Z
                .registers 4
                const-string v0, "long_press_speed_up_lock"
                const/4 v1, 0x0
                invoke-virtual {p1, v0, v1}, LX/FakeFlags;->LIZ(Ljava/lang/String;Z)Z
                move-result v0
                return v0
            .end method
        """.trimIndent()

        val fakeFlagReaderSmali = """
            .class public final LX/FakeFlags;
            .super Ljava/lang/Object;

            .method public final LIZ(Ljava/lang/String;Z)Z
                .registers 5
                return p2
            .end method

            .method public final LJIJI(Ljava/lang/Class;Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;
                .registers 13
                return-object p2
            .end method

            .method public final LJIJJLI(ZLjava/lang/String;ILjava/lang/Class;Ljava/lang/Object;I)Ljava/lang/Object;
                .registers 24
                return-object p5
            .end method
        """.trimIndent()

        val fakeVideoCellSmali = """
            .class public final Lcom/ss/android/ugc/aweme/feed/adapter/VideoViewCell;
            .super Ljava/lang/Object;

            .method public onRenderFirstFrame(LX/070C;)V
                .registers 8
                return-void
            .end method

            .method public onPlayProgressChange(Ljava/lang/String;JJ)V
                .registers 13
                return-void
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes(
            "FeaturesHarness.smali" to sampleFeaturesSmali,
            "FakeFlags.smali" to fakeFlagReaderSmali,
            "VideoViewCell.smali" to fakeVideoCellSmali,
        )
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))
        val ctx = PatchExecutionContext(listOf(entry))

        val patches = listOf(
            AccentColorPatch,
            DownloadNoWatermarkPatch,
            FeedFilterPatch,
            PlayerEnhancementsPatch,
            PrivacyAndCommentsPatch,
            BadgesPatch,
        )
        for (p in patches) {
            val res = p.apply(ctx)
            if (p == FeedFilterPatch) {
                // Этот пример содержит ленту без LiveIconGenerator.
                assertEquals(PatchOutcome.Status.WARNING_PARTIAL, res.status)
                assertEquals(listOf("TopLiveIconGenerator"), res.missingFingerprints)
            } else {
                assertEquals("Patch ${p.id} should succeed: ${res.details}", PatchOutcome.Status.APPLIED, res.status)
            }
            assertTrue("Patch ${p.id} replacements > 0", res.replacements > 0)
        }

        val rebuilt = entry.rebuildIfDirty()
        val verifyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", rebuilt, Opcodes.forApi(23))))
        val harness = verifyCtx.dexEntries.first().classes().first { it.type == "Lcom/example/FeaturesHarness;" }
        val allCalled = harness.methods.flatMap { m ->
            m.implementation!!.instructions
                .filterIsInstance<ReferenceInstruction>()
                .mapNotNull { it.reference as? MethodReference }
                .map { "${it.definingClass}->${it.name}" }
        }.toSet()

        assertTrue(allCalled.contains("Ldev/driggy/tiktok/AccentHook;->accent"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/AccentHook;->setColor"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/AccentHook;->setTextColorRes"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/DownloadHook;->getDownloadAddr"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/DownloadHook;->ownerWatermarkImage"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/WatermarkHook;->drawBitmap"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/FeedHook;->getItems"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/PlayerHook;->setSeekBarShowType"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/PlayerHook;->handleDoubleClick"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/PrivacyHook;->setPrimaryClip"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getNickname"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getUserDisplayName"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->nicknameField"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getGenericNickname"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getNickName"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getContactName"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getContactNickName"))
        assertTrue(allCalled.contains("Ldev/driggy/tiktok/BadgeHook;->setText"))

        // Проверяем корректный адрес прыжка пролога FlagsHook (должен перепрыгнуть вперед на оригинальный return p2, а не на 0)
        val flagReaderCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/FakeFlags;" }
        val lizInsns = flagReaderCls.methods.first { it.name == "LIZ" }.implementation!!.instructions.toList()
        assertEquals(Opcode.INVOKE_STATIC, lizInsns[0].opcode)
        assertEquals(Opcode.MOVE_RESULT_OBJECT, lizInsns[1].opcode)
        assertEquals(Opcode.IF_EQZ, lizInsns[2].opcode)
        val jump = lizInsns[2] as Instruction21t
        assertTrue("if-eqz target code offset must jump past prologue, was ${jump.codeOffset}", jump.codeOffset > 0)

        val lijiInsns = flagReaderCls.methods.first { it.name == "LJIJI" }.implementation!!.instructions.toList()
        assertEquals(Opcode.INVOKE_STATIC, lijiInsns[0].opcode)
        val lijiRef = (lijiInsns[0] as ReferenceInstruction).reference as MethodReference
        assertEquals("Ldev/driggy/tiktok/FlagsHook;->forcedObject", "${lijiRef.definingClass}->${lijiRef.name}")
        assertEquals(Opcode.MOVE_RESULT_OBJECT, lijiInsns[1].opcode)
        assertEquals(Opcode.IF_EQZ, lijiInsns[2].opcode)
        assertTrue((lijiInsns[2] as Instruction21t).codeOffset > 0)
        assertEquals(Opcode.RETURN_OBJECT, lijiInsns[3].opcode)

        val hiObjInsns = flagReaderCls.methods.first { it.name == "LJIJJLI" }.implementation!!.instructions.toList()
        assertEquals(Opcode.MOVE_OBJECT_FROM16, hiObjInsns[0].opcode)
        assertEquals(Opcode.MOVE_OBJECT_FROM16, hiObjInsns[1].opcode)
        assertEquals(Opcode.INVOKE_STATIC, hiObjInsns[2].opcode)
        val hiRef = (hiObjInsns[2] as ReferenceInstruction).reference as MethodReference
        assertEquals("Ldev/driggy/tiktok/FlagsHook;->forcedObject", "${hiRef.definingClass}->${hiRef.name}")

        val vvcCls = verifyCtx.dexEntries.first().classes().first {
            it.type == "Lcom/ss/android/ugc/aweme/feed/adapter/VideoViewCell;"
        }
        val vvcCalled = vvcCls.methods.flatMap { m ->
            m.implementation!!.instructions
                .filterIsInstance<ReferenceInstruction>()
                .mapNotNull { it.reference as? MethodReference }
                .map { "${it.definingClass}->${it.name}" }
        }.toSet()
        assertTrue(vvcCalled.contains("Ldev/driggy/tiktok/PlayerHook;->onVideoFirstFrame"))
        assertTrue(vvcCalled.contains("Ldev/driggy/tiktok/PlayerHook;->onVideoProgress"))
    }

    @Test
    fun `badges patch rewrites nicknames only in search, comments, profile protocol and transitive TextView subclasses`() {
        val customLabelSmali = """
            .class public final Lcom/example/CustomBadgeLabel;
            .super Lcom/bytedance/tux/input/TuxTextView;

            .method public setText(Ljava/lang/CharSequence;Landroid/widget/TextView${"$"}BufferType;)V
                .registers 3
                return-void
            .end method

            .method public append(Ljava/lang/CharSequence;)V
                .registers 2
                return-void
            .end method
        """.trimIndent()

        val protocolSmali = """
            .class public final Lcom/ss/android/ugc/profile/business/ur/nickname/ProfileInfoOtherNicknameProtocol;
            .super Ljava/lang/Object;

            .method public final LJJLL()Z
                .registers 5
                invoke-virtual {v0}, Lcom/ss/android/ugc/profile/platform/base/data/Describe;->getText()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v2}, Lcom/ss/android/ugc/aweme/profile/model/User;->getNickname()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v3, v1}, Lcom/example/CustomBadgeLabel;->setText(Ljava/lang/CharSequence;)V
                const/4 v0, 0x1
                return v0
            .end method
        """.trimIndent()

        val accountHandleProtocolSmali = """
            .class public final Lcom/ss/android/ugc/profile/business/ur/platform/AccountUserNameProtocol;
            .super Ljava/lang/Object;

            .method public final LJJLL()Z
                .registers 4
                invoke-virtual {v0}, Lcom/ss/android/ugc/profile/platform/base/data/Describe;->getText()Ljava/lang/String;
                move-result-object v1
                invoke-virtual {v2, v1}, Lcom/example/CustomBadgeLabel;->setText(Ljava/lang/CharSequence;)V
                const/4 v0, 0x1
                return v0
            .end method
        """.trimIndent()

        val searchAndCommentSmali = """
            .class public final Lcom/example/SearchPeopleCell;
            .super Ljava/lang/Object;

            .method public final bind(Lcom/ss/android/ugc/aweme/profile/model/User;Lcom/example/CustomBadgeLabel;Lcom/ss/android/ugc/aweme/comment/model/Comment;)V
                .registers 6
                invoke-virtual {p1}, Lcom/ss/android/ugc/aweme/profile/model/User;->getSearchUserDesc()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p2, v0}, Lcom/example/CustomBadgeLabel;->setText(Ljava/lang/CharSequence;)V
                invoke-virtual {p1}, Lcom/ss/android/ugc/aweme/profile/model/User;->getSearchUserName()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p1}, Lcom/ss/android/ugc/aweme/profile/model/User;->getUniqueId()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p2, v0}, Lcom/example/CustomBadgeLabel;->append(Ljava/lang/CharSequence;)V
                invoke-virtual {p3}, Lcom/ss/android/ugc/aweme/comment/model/Comment;->getReplyToUserName()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p3}, Lcom/ss/android/ugc/aweme/comment/model/Comment;->getReplyToNickName()Ljava/lang/String;
                move-result-object v0
                return-void
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes(
            "CustomBadgeLabel.smali" to customLabelSmali,
            "ProfileInfoOtherNicknameProtocol.smali" to protocolSmali,
            "AccountUserNameProtocol.smali" to accountHandleProtocolSmali,
            "SearchPeopleCell.smali" to searchAndCommentSmali,
        )
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))
        val ctx = PatchExecutionContext(listOf(entry))
        val outcome = BadgesPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, outcome.status)

        val rebuilt = entry.rebuildIfDirty()
        val verifyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", rebuilt, Opcodes.forApi(23))))
        val classes = verifyCtx.dexEntries.first().classes().associateBy { it.type }

        val protoInsns = classes.getValue("Lcom/ss/android/ugc/profile/business/ur/nickname/ProfileInfoOtherNicknameProtocol;")
            .methods.first { it.name == "LJJLL" }.implementation!!.instructions.toList()
        assertEquals(Opcode.INVOKE_STATIC_RANGE, protoInsns[0].opcode)
        val bindRef = (protoInsns[0] as ReferenceInstruction).reference as MethodReference
        assertEquals("Ldev/driggy/tiktok/BadgeHook;->bindProfileProtocol", "${bindRef.definingClass}->${bindRef.name}")
        val protoCalled = protoInsns.filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
            .toSet()
        assertTrue(protoCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getProtocolDescribeText"))
        assertTrue(protoCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getNickname"))
        assertTrue(protoCalled.contains("Ldev/driggy/tiktok/BadgeHook;->setText"))

        val accountHandleCalled = classes.getValue("Lcom/ss/android/ugc/profile/business/ur/platform/AccountUserNameProtocol;")
            .methods.first { it.name == "LJJLL" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
            .toSet()
        assertTrue(!accountHandleCalled.contains("Ldev/driggy/tiktok/BadgeHook;->bindProfileProtocol"))
        assertTrue(!accountHandleCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getProtocolDescribeText"))
        assertTrue(accountHandleCalled.contains("Lcom/ss/android/ugc/profile/platform/base/data/Describe;->getText"))

        val searchCalled = classes.getValue("Lcom/example/SearchPeopleCell;")
            .methods.first { it.name == "bind" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
            .toSet()
        assertTrue(searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getSearchUserDesc"))
        assertTrue(searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->append"))
        assertTrue(searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getReplyToNickName"))
        assertTrue(searchCalled.contains("Lcom/ss/android/ugc/aweme/profile/model/User;->getSearchUserName"))
        assertTrue(searchCalled.contains("Lcom/ss/android/ugc/aweme/profile/model/User;->getUniqueId"))
        assertTrue(searchCalled.contains("Lcom/ss/android/ugc/aweme/comment/model/Comment;->getReplyToUserName"))
        assertTrue(!searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getSearchUserName"))
        assertTrue(!searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getUniqueId"))
        assertTrue(!searchCalled.contains("Ldev/driggy/tiktok/BadgeHook;->getReplyToUserName"))
    }

    @Test
    fun `compose settings row patch clones cell and hooks ManagePostsVM group cleanly`() {
        val cellSmali = """
            .class public final LX/FakeCell;
            .super Ljava/lang/Object;

            .method public static final LIZ(LX/FakeState;ZZLX/FakeComposer;I)V
                .registers 24
                const/4 v1, 0x0
                new-instance v0, Lkotlin/jvm/internal/AwS0S0121000_test;
                move-object v6, v0
                move-object/from16 v7, p0
                move/from16 v8, p1
                move/from16 v9, p2
                move/from16 v10, p4
                const/4 v11, 0x1
                invoke-direct/range {v6 .. v11}, Lkotlin/jvm/internal/AwS0S0121000_test;-><init>(LX/FakeState;ZZII)V
                iput-object v0, v1, LX/FakeScope;->lambda:Lkotlin/jvm/functions/Function2;
                sget-object v0, LX/FakeIcons;->note:LX/FakeIconEnum;
                move-object/from16 v2, p3
                invoke-static {v0, v2}, LX/FakeIconFactory;->icon(LX/FakeIconEnum;LX/FakeComposer;)Ljava/lang/Object;
                move-result-object v19
                const v0, 0x7f110001
                invoke-static {v0, v2}, LX/FakeStrings;->get(ILX/FakeComposer;)Ljava/lang/String;
                move-result-object v0
                return-void
            .end method

            .method public static final LIZIZ(ZZLcom/ss/android/ugc/aweme/setting/ui/rvmpcompose/group/content/cell/DisplayVM;LX/FakeComposer;II)V
                .registers 6
                return-void
            .end method
        """.trimIndent()

        val groupSmali = """
            .class public final LX/FakeGroup;
            .super Ljava/lang/Object;

            .method public static final top(LX/FakeVM;ZZLX/FakeComposer;I)V
                .registers 16
                const/4 v9, 0x1
                const/4 v10, 0x0
                const/4 v11, 0x0
                move-object v12, p3
                const/4 v13, 0x0
                const/4 v14, 0x0
                invoke-static/range {v9 .. v14}, LX/FakePostsCell;->draw(ZZLcom/ss/android/ugc/aweme/setting/ui/rvmpcompose/group/top/cell/ManagePostsVM;LX/FakeComposer;II)V
                return-void
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes(
            "FakeCell.smali" to cellSmali,
            "FakeGroup.smali" to groupSmali,
        )
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))
        val ctx = PatchExecutionContext(listOf(entry))

        val res = ComposeSettingsRowPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, res.status)
        assertEquals("X.FakeCell", ctx.runtimeProps["compose.cell"])
        assertEquals("X.FakeState", ctx.runtimeProps["compose.state"])
        assertEquals("driggyCell", ctx.runtimeProps["compose.method"])

        val rebuilt = entry.rebuildIfDirty()
        val verifyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", rebuilt, Opcodes.forApi(23))))
        val cellCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/FakeCell;" }
        val driggyCell = cellCls.methods.firstOrNull { it.name == "driggyCell" }
        assertNotNull("driggyCell method must be added", driggyCell)

        val cellTargets = driggyCell!!.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(cellTargets.contains("Ldev/driggy/tiktok/DriggyComposeRow;->title"))
        assertTrue(cellTargets.contains("Ldev/driggy/tiktok/DriggyComposeRow;->again"))
        assertTrue(cellTargets.contains("Ldev/driggy/tiktok/DriggyComposeRow;->iconPainter"))
        assertEquals("java.lang.Object", ctx.runtimeProps["compose.painter"])

        val groupCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/FakeGroup;" }
        val groupTargets = groupCls.methods.first { it.name == "top" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(groupTargets.contains("Ldev/driggy/tiktok/DriggyComposeRow;->draw"))
    }

    @Test
    fun `reports missing fingerprint when GoogleAuth is absent`() {
        val emptySmali = """
            .class public final Lcom/example/Dummy;
            .super Ljava/lang/Object;
            .method public hello()V
                .registers 1
                const-string v0, "google_web"
                return-void
            .end method
        """.trimIndent()
        val dexBytes = assembleSmaliToDexBytes("Dummy.smali" to emptySmali)
        val ctx = PatchExecutionContext(listOf(DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))))

        val authRes = GoogleAuthFallbackPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.FAILED_FINGERPRINT, authRes.status)
        assertEquals(listOf("GoogleAuth.isAvailable"), authRes.missingFingerprints)
    }

    @Test
    fun `patch engine processes disk-backed multi-dex apk with extra assets and verifies output`() {
        val workDir = java.nio.file.Files.createTempDirectory("driggy-engine-test").toFile()
        try {
            val dex1 = assembleSmaliToDexBytes(
                "RegionReader.smali" to """
                    .class public final Lcom/example/RegionReader;
                    .super Ljava/lang/Object;
                    .method public read(Landroid/telephony/TelephonyManager;)Ljava/lang/String;
                        .registers 3
                        invoke-virtual {p1}, Landroid/telephony/TelephonyManager;->getSimCountryIso()Ljava/lang/String;
                        move-result-object v0
                        invoke-virtual {p1}, Landroid/telephony/TelephonyManager;->getNetworkCountryIso()Ljava/lang/String;
                        move-result-object v0
                        return-object v0
                    .end method
                """.trimIndent(),
            )
            val dex2 = assembleSmaliToDexBytes(
                "GoogleAuth.smali" to """
                    .class public final Lcom/bytedance/lobby/google/GoogleAuth;
                    .super Ljava/lang/Object;
                    .method public final isAvailable()Z
                        .registers 2
                        const/4 v0, 0x1
                        return v0
                    .end method
                """.trimIndent(),
            )
            val extraDex = assembleSmaliToDexBytes(
                "RegionInterceptor.smali" to """
                    .class public final Ldev/driggy/tiktok/RegionInterceptor;
                    .super Ljava/lang/Object;
                    .method public static getSimCountryIso(Landroid/telephony/TelephonyManager;)Ljava/lang/String;
                        .registers 2
                        const-string v0, "US"
                        return-object v0
                    .end method
                """.trimIndent(),
            )

            val inputApk = File(workDir, "universal.apk")
            ZipOutputStream(inputApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write(buildMinimalTikTokManifest())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("resources.arsc"))
                zos.write("ARSC".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("lib/arm64-v8a/libtest.so"))
                zos.write(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write(dex1)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("classes2.dex"))
                zos.write(dex2)
                zos.closeEntry()
            }

            val inspection = DriggyPatchEngine.InspectionReport(
                prepared = dev.driggy.core.SplitApkMerger.PreparedInput(
                    universalApk = inputApk,
                    manifest = AxmlEditor.parse(buildMinimalTikTokManifest()).inspect(),
                    signature = dev.driggy.core.TikTokSignature.VerificationResult(true, emptyList(), null, "OK"),
                    wasSplitBundle = false,
                    mergedSplitNames = emptyList(),
                ),
                versionSupport = DriggyPatchEngine.VersionSupport.OFFICIALLY_TESTED,
                warningMessage = null,
            )

            val outputApk = File(workDir, "patched.apk")
            val keystoreFile = File(workDir, "test.p12")
            val patchWorkDir = File(workDir, "patch-work")

            val report = DriggyPatchEngine.patchAndSign(
                inspection = inspection,
                patches = listOf(SpoofRegionPatch, GoogleAuthFallbackPatch),
                extensionDexBytes = extraDex,
                workDir = patchWorkDir,
                outputApk = outputApk,
                keyStoreFile = keystoreFile,
                extraAssets = mapOf("assets/driggy_badges.json" to """{"badges":[]}""".toByteArray()),
            )

            assertEquals(2, report.outcomes.size)
            assertTrue(report.outcomes.all { it.status == PatchOutcome.Status.APPLIED })
            assertTrue(outputApk.isFile && outputApk.length() > 0)
            val verified = ApkVerifier.Builder(outputApk).build().verify()
            assertTrue("Patched APK failed signature verification: ${verified.errors}", verified.isVerified)
            ZipFile(outputApk).use { zf ->
                assertNotNull(zf.getEntry("classes3.dex"))
                assertNotNull(zf.getEntry("assets/driggy_badges.json"))
                val rebuiltManifest = zf.getInputStream(zf.getEntry("AndroidManifest.xml")).use { it.readBytes() }
                val axml = AxmlEditor.parse(rebuiltManifest)
                assertTrue(axml.hasProvider(DriggyPatchEngine.DRIGGY_INIT_PROVIDER))
                assertTrue(axml.hasActivity(DriggyPatchEngine.DRIGGY_SETTINGS_ACTIVITY))
                assertTrue(axml.hasActivity(DriggyPatchEngine.DRIGGY_REGION_ACTIVITY))
                assertTrue(axml.hasActivity(DriggyPatchEngine.DRIGGY_AD_EDITOR_ACTIVITY))
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun `loading shapes patch injects morphing spinner hook cleanly`() {
        val loaderSmali = """
            .class public final LX/FakeLoader;
            .super Landroid/view/View;

            .field private mode:Landroid/graphics/PorterDuffXfermode;

            .method public final setProgressBarInfo(I)V
                .registers 2
                return-void
            .end method

            .method public final onDraw(Landroid/graphics/Canvas;)V
                .registers 5
                return-void
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes("FakeLoader.smali" to loaderSmali)
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(23))
        val ctx = PatchExecutionContext(listOf(entry))

        val loadingRes = LoadingShapesPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, loadingRes.status)
        assertEquals(1, loadingRes.replacements)

        val rebuilt = entry.rebuildIfDirty()
        val verifyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", rebuilt, Opcodes.forApi(23))))
        val loaderCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/FakeLoader;" }
        val onDrawTargets = loaderCls.methods.first { it.name == "onDraw" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(onDrawTargets.contains("Ldev/driggy/tiktok/LoadingHook;->draw"))
    }

    @Test
    fun `accent patch discovers obfuscated TuxIconDrawable field names across versions`() {
        val smali = """
            .class public Lcom/bytedance/tux/drawable/TuxIconDrawable;
            .super Landroid/graphics/drawable/Drawable;
            .field public LIZ:Landroid/graphics/drawable/Drawable;
            .field public LJIILL:Ljava/lang/Integer;
            .method public constructor <init>(Landroid/content/Context;I)V
                .registers 5
                invoke-direct {p0}, Landroid/graphics/drawable/Drawable;-><init>()V
                invoke-virtual {p1, p2}, Landroid/content/Context;->getDrawable(I)Landroid/graphics/drawable/Drawable;
                move-result-object v0
                iput-object v0, p0, Lcom/bytedance/tux/drawable/TuxIconDrawable;->LIZ:Landroid/graphics/drawable/Drawable;
                return-void
            .end method
            .method public final LJFF(I)V
                .registers 3
                invoke-static {p1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
                move-result-object v0
                iput-object v0, p0, Lcom/bytedance/tux/drawable/TuxIconDrawable;->LJIILL:Ljava/lang/Integer;
                return-void
            .end method
        """.trimIndent()
        val dexBytes = assembleSmaliToDexBytes("TuxIconDrawable.smali" to smali)
        val ctx = PatchExecutionContext(listOf(DexEntry("classes.dex", dexBytes, Opcodes.forApi(26))))

        val outcome = AccentColorPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, outcome.status)
        assertEquals("LIZ", ctx.runtimeProps["tux_icon_drawable_field"])
        assertEquals("LJIILL", ctx.runtimeProps["tux_icon_tint_field"])
    }

    @Test
    fun `share ad patch discovers protocol builder comparator and report sheet action metadata`() {
        val fakePkgSmali = """
            .class public Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
            .super Ljava/lang/Object;
            .method public constructor <init>()V
                .registers 1
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                return-void
            .end method
        """.trimIndent()

        val fakeAwemePkgSmali = """
            .class public Lcom/ss/android/ugc/aweme/share/improve/pkg/AwemeSharePackage;
            .super Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
            .field public aweme:Lcom/ss/android/ugc/aweme/feed/model/Aweme;
            .method public final LJJI()Lcom/ss/android/ugc/aweme/feed/model/Aweme;
                .registers 2
                iget-object v0, p0, Lcom/ss/android/ugc/aweme/share/improve/pkg/AwemeSharePackage;->aweme:Lcom/ss/android/ugc/aweme/feed/model/Aweme;
                return-object v0
            .end method
        """.trimIndent()

        val fakeEnumSmali = """
            .class public final enum LX/0gmn;
            .super Ljava/lang/Enum;
            .field public static final enum ShareButton:LX/0gmn;
            .method static constructor <clinit>()V
                .registers 1
                return-void
            .end method
        """.trimIndent()

        val fakeStyleEnumSmali = """
            .class public final enum LX/17ju;
            .super Ljava/lang/Enum;
            .field public static final enum NORMAL:LX/17ju;
            .method static constructor <clinit>()V
                .registers 1
                return-void
            .end method
        """.trimIndent()

        val fakeIfaceSmali = """
            .class public interface abstract LX/0Hwp;
            .super Ljava/lang/Object;
            .method public abstract LJ()I
            .end method
            .method public abstract LJII()LX/0gmn;
            .end method
            .method public abstract LJIIIIZZ()Ljava/lang/String;
            .end method
            .method public abstract LJIIL()I
            .end method
            .method public abstract LJIJJ(Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;Landroid/content/Context;)V
            .end method
            .method public abstract LJJI()Z
            .end method
            .method public abstract LJJIIZI(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
            .end method
            .method public abstract LJJIJIIJI()LX/17ju;
            .end method
            .method public abstract LJJIJIIJIL(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
            .end method
            .method public abstract LJJIJL(Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;Landroid/content/Context;)V
            .end method
            .method public abstract LJJIL(Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;Landroid/content/Context;)V
            .end method
            .method public abstract LJJJI(Landroid/widget/TextView;)V
            .end method
            .method public abstract LJJJJJ(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
            .end method
            .method public abstract enable()Z
            .end method
            .method public abstract key()Ljava/lang/String;
            .end method
        """.trimIndent()

        val fakeHelperSmali = """
            .class public final LX/0M91;
            .super Ljava/lang/Object;
            .method public static LIZ(LX/0Hwp;Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                .registers 3
                invoke-interface {p0, p1, p2}, LX/0Hwp;->LJJIJIIJIL(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                return-void
            .end method
            .method public static LIZIZ(LX/0Hwp;Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                .registers 5
                invoke-interface {p0, p1, p2}, LX/0Hwp;->LJJJJJ(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                invoke-virtual {p1}, Landroid/view/View;->getContext()Landroid/content/Context;
                move-result-object v0
                invoke-interface {p0, p2, v0}, LX/0Hwp;->LJJIJL(Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;Landroid/content/Context;)V
                return-void
            .end method
            .method public static LIZLLL(Landroid/content/Context;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;LX/0Hwp;)V
                .registers 3
                invoke-interface {p2, p1, p0}, LX/0Hwp;->LJIJJ(Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;Landroid/content/Context;)V
                return-void
            .end method
            .method public static LJ(LX/0Hwp;Landroid/widget/TextView;)V
                .registers 3
                invoke-interface {p0}, LX/0Hwp;->LJIIIIZZ()Ljava/lang/String;
                move-result-object v0
                invoke-virtual {p1, v0}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V
                return-void
            .end method
        """.trimIndent()

        val fakeReportSmali = """
            .class public final LX/0Lzi;
            .super Ljava/lang/Object;
            .implements LX/0Hwp;
            .method public final LJ()I
                .registers 2
                const v0, 0x7f0407fc
                return v0
            .end method
            .method public final LJII()LX/0gmn;
                .registers 2
                sget-object v0, LX/0gmn;->ShareButton:LX/0gmn;
                return-object v0
            .end method
            .method public final LJIIIIZZ()Ljava/lang/String;
                .registers 2
                const-string v0, ""
                return-object v0
            .end method
            .method public final LJIIL()I
                .registers 2
                const v0, 0x7f040047
                return v0
            .end method
            .method public final LJJI()Z
                .registers 2
                const/4 v0, 0x1
                return v0
            .end method
            .method public final LJJIIZI(Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                .registers 3
                invoke-static {p0, p1, p2}, LX/0M91;->LIZ(LX/0Hwp;Landroid/view/View;Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;)V
                return-void
            .end method
            .method public final LJJIJIIJI()LX/17ju;
                .registers 2
                sget-object v0, LX/17ju;->NORMAL:LX/17ju;
                return-object v0
            .end method
            .method public final LJJJI(Landroid/widget/TextView;)V
                .registers 2
                invoke-static {p0, p1}, LX/0M91;->LJ(LX/0Hwp;Landroid/widget/TextView;)V
                return-void
            .end method
            .method public final enable()Z
                .registers 2
                const/4 v0, 0x1
                return v0
            .end method
            .method public final key()Ljava/lang/String;
                .registers 2
                const-string v0, "report"
                return-object v0
            .end method
        """.trimIndent()

        val fakeComparatorSmali = """
            .class public final LX/0Ly8;
            .super Ljava/lang/Object;
            .implements Ljava/util/Comparator;
            .method public final LIZIZ(Ljava/lang/Iterable;)Ljava/util/List;
                .registers 3
                new-instance v0, Ljava/util/ArrayList;
                invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
                return-object v0
            .end method
            .method public compare(Ljava/lang/Object;Ljava/lang/Object;)I
                .registers 4
                const/4 v0, 0x0
                return v0
            .end method
        """.trimIndent()

        val fakeBuilderSmali = """
            .class public final LX/0Ly3;
            .super Ljava/lang/Object;
            .field public LJFF:Ljava/util/List;
            .field public LJIJ:LX/0Ly8;
            .field public LJJIIJ:Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
            .method public final LJFF()LX/0Kts;
                .registers 3
                new-instance v0, LX/0Kts;
                invoke-direct {v0, p0}, LX/0Kts;-><init>(LX/0Ly3;)V
                return-object v0
            .end method
        """.trimIndent()

        val fakeKtsSmali = """
            .class public final LX/0Kts;
            .super Ljava/lang/Object;
            .field public final LIZ:Ljava/util/List;
            .field public final LJFF:Ljava/util/List;
            .field public final LJIJJ:Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
            .method public constructor <init>(LX/0Ly3;)V
                .registers 5
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                new-instance v0, Ljava/util/ArrayList;
                invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
                iput-object v0, p0, LX/0Kts;->LIZ:Ljava/util/List;
                iget-object v0, p1, LX/0Ly3;->LJFF:Ljava/util/List;
                iget-object v1, p1, LX/0Ly3;->LJIJ:LX/0Ly8;
                invoke-virtual {v1, v0}, LX/0Ly8;->LIZIZ(Ljava/lang/Iterable;)Ljava/util/List;
                move-result-object v2
                iput-object v2, p0, LX/0Kts;->LJFF:Ljava/util/List;
                iget-object v0, p1, LX/0Ly3;->LJJIIJ:Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
                iput-object v0, p0, LX/0Kts;->LJIJJ:Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
                return-void
            .end method
        """.trimIndent()

        val fakeProtocolSmali = """
            .class public final Lcom/ss/android/ugc/aweme/share/config/TTSheetActionProtocol;
            .super Ljava/lang/Object;
            .method public final lk(LX/0Ly3;)V
                .registers 4
                iget-object v0, p1, LX/0Ly3;->LJJIIJ:Lcom/ss/android/ugc/aweme/share/base/model/BaseSharePackage;
                new-instance v1, Ljava/util/ArrayList;
                invoke-direct {v1}, Ljava/util/ArrayList;-><init>()V
                iget-object v0, p1, LX/0Ly3;->LJFF:Ljava/util/List;
                invoke-interface {v0, v1}, Ljava/util/List;->addAll(Ljava/util/Collection;)Z
                return-void
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes(
            "BaseSharePackage.smali" to fakePkgSmali,
            "AwemeSharePackage.smali" to fakeAwemePkgSmali,
            "EnumBtn.smali" to fakeEnumSmali,
            "EnumStyle.smali" to fakeStyleEnumSmali,
            "Hwp.smali" to fakeIfaceSmali,
            "M91.smali" to fakeHelperSmali,
            "Lzi.smali" to fakeReportSmali,
            "Ly8.smali" to fakeComparatorSmali,
            "Ly3.smali" to fakeBuilderSmali,
            "Kts.smali" to fakeKtsSmali,
            "TTSheetActionProtocol.smali" to fakeProtocolSmali,
        )
        val entry = DexEntry("classes.dex", dexBytes, Opcodes.forApi(26))
        val ctx = PatchExecutionContext(listOf(entry))

        val outcome = ShareAdPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, outcome.status)
        assertEquals(3, outcome.replacements)
        assertEquals("LJFF", ctx.runtimeProps["share.builder.actionsField"])
        assertEquals("LJJIIJ", ctx.runtimeProps["share.builder.pkgField"])
        assertEquals("LJFF", ctx.runtimeProps["share.kts.actionsField"])
        assertEquals("LJIJJ", ctx.runtimeProps["share.kts.pkgField"])
        assertEquals("X.0Hwp", ctx.runtimeProps["share.sheetAction.iface"])
        assertEquals("LJIIIIZZ", ctx.runtimeProps["share.method.label"])
        assertEquals("LJJI", ctx.runtimeProps["share.method.visible"])
        assertEquals("LJ", ctx.runtimeProps["share.method.icon1"])
        assertEquals(0x7f0407fc.toString(), ctx.runtimeProps["share.report.icon1"])
        assertEquals("LJIIL", ctx.runtimeProps["share.method.icon2"])
        assertEquals(0x7f040047.toString(), ctx.runtimeProps["share.report.icon2"])
        assertEquals("LJII", ctx.runtimeProps["share.method.sheetKind"])
        assertEquals("X.0gmn", ctx.runtimeProps["share.enum.shareButton"])
        assertEquals("LJJI", ctx.runtimeProps["share.awemePkg.awemeMethod"])
        val clickNames = (ctx.runtimeProps["share.method.clickNames"] ?: "").split(',').toSet()
        assertTrue(clickNames.contains("LJJIIZI"))
        assertTrue(clickNames.contains("LJJIJIIJIL"))
        assertTrue(clickNames.contains("LJJJJJ"))
        assertTrue(clickNames.contains("LJJIJL"))
        assertTrue(clickNames.contains("LJIJJ"))
        assertTrue(!clickNames.contains("LJJIL"))

        val verifyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", entry.rebuildIfDirty(), Opcodes.forApi(26))))
        val protoCls = verifyCtx.dexEntries.first().classes().first { it.type == "Lcom/ss/android/ugc/aweme/share/config/TTSheetActionProtocol;" }
        val protoCalls = protoCls.methods.first { it.name == "lk" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(protoCalls.contains("Ldev/driggy/tiktok/ShareHook;->onSheetBuilt"))

        val compCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/0Ly8;" }
        val compCalls = compCls.methods.first { it.name == "LIZIZ" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(compCalls.contains("Ldev/driggy/tiktok/ShareHook;->moveReportActionFirst"))

        val ktsCls = verifyCtx.dexEntries.first().classes().first { it.type == "LX/0Kts;" }
        val ktsCalls = ktsCls.methods.first { it.name == "<init>" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(ktsCalls.contains("Ldev/driggy/tiktok/ShareHook;->onShareConfigCreated"))
    }

    @Test
    fun `voice search patch hooks ISearchDynamicService delegate launch and enabled check`() {
        val delegateSmali = """
            .class public final LX/0TestVoiceDelegate;
            .super Ljava/lang/Object;
            .implements Lcom/ss/android/ugc/aweme/search/ISearchDynamicService;

            .method public constructor <init>()V
                .registers 2
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                const-string v0, "com.ss.android.ugc.aweme.search.core.communicate.SearchDynamicServiceImpl"
                return-void
            .end method

            .method public LIZ(Landroid/app/Activity;Landroidx/fragment/app/Fragment;Ljava/util/HashMap;ZLjava/lang/Object;Ljava/lang/String;I)V
                .registers 16
                return-void
            .end method

            .method public LIZLLL()Z
                .registers 2
                const/4 v0, 0x0
                return v0
            .end method
        """.trimIndent()

        val dexBytes = assembleSmaliToDexBytes("TestVoiceDelegate.smali" to delegateSmali)
        val entry = DexEntry("classes10.dex", dexBytes, Opcodes.forApi(26))
        val ctx = PatchExecutionContext(listOf(entry))

        val outcome = VoiceSearchPatch.apply(ctx)
        assertEquals(PatchOutcome.Status.APPLIED, outcome.status)
        assertEquals(2, outcome.replacements)

        val rebuiltCtx = PatchExecutionContext(listOf(DexEntry("classes10.dex", entry.rebuildIfDirty(), Opcodes.forApi(26))))
        val cls = rebuiltCtx.dexEntries.first().classes().first { it.type == "LX/0TestVoiceDelegate;" }
        val launchCalls = cls.methods.first { it.name == "LIZ" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(launchCalls.contains("Ldev/driggy/tiktok/VoiceSearchHook;->onStartVoiceSearch"))

        val enabledCalls = cls.methods.first { it.name == "LIZLLL" }.implementation!!.instructions
            .filterIsInstance<ReferenceInstruction>()
            .mapNotNull { it.reference as? MethodReference }
            .map { "${it.definingClass}->${it.name}" }
        assertTrue(enabledCalls.contains("Ldev/driggy/tiktok/VoiceSearchHook;->forcedIsVoiceEnabled"))
    }

    @Test
    fun `streaks patch resolves contracts when present and degrades gracefully when missing`() {
        val emptyDex = assembleSmaliToDexBytes(
            "Empty.smali" to """
                .class public final Lcom/example/Empty;
                .super Ljava/lang/Object;
            """.trimIndent(),
        )
        val emptyCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", emptyDex, Opcodes.forApi(23))))
        val unsupported = StreaksPatch.apply(emptyCtx)
        assertEquals(PatchOutcome.Status.WARNING_PARTIAL, unsupported.status)
        assertEquals("false", emptyCtx.runtimeProps["streaks.supported"])
        assertTrue((emptyCtx.runtimeProps["streaks.reason"] ?: "").isNotBlank())

        val richDex = assembleSmaliToDexBytes(
            "IStreakService.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/streak/api/IStreakService;
                .super Ljava/lang/Object;
                .field public static final LJJZZI:LX/StreakComp;
                .method public abstract d5(Ljava/lang/String;Z)Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;
                .end method
                .method public abstract X4(ILjava/lang/String;)LX/RangeSub;
                .end method
            """.trimIndent(),
            "StreakComp.smali" to """
                .class public final LX/StreakComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/ss/android/ugc/aweme/im/streak/api/IStreakService;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "StreakData.smali" to """
                .class public final Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "RangeBase.smali" to """
                .class public LX/RangeBase;
                .super Ljava/lang/Object;
                .field public final LL:J
                .field public final LLJJIJI:J
            """.trimIndent(),
            "RangeSub.smali" to """
                .class public final LX/RangeSub;
                .super LX/RangeBase;
                .method public getStart()Ljava/lang/Comparable;
                    .registers 3
                    iget-wide v0, p0, LX/RangeBase;->LL:J
                    const/4 v0, 0x0
                    return-object v0
                .end method
                .method public toString()Ljava/lang/String;
                    .registers 4
                    iget-wide v0, p0, LX/RangeBase;->LL:J
                    iget-wide v0, p0, LX/RangeBase;->LLJJIJI:J
                    const-string v0, "r"
                    return-object v0
                .end method
            """.trimIndent(),
            "IMContactApi.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/contacts/api/IMContactApi;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/ContactComp;
                .method public abstract LIZIZ()LX/UserSvc;
                .end method
                .method public abstract LIZLLL()LX/InteractionRepo;
                .end method
            """.trimIndent(),
            "ContactComp.smali" to """
                .class public final LX/ContactComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/ss/android/ugc/aweme/im/contacts/api/IMContactApi;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "UserSvc.smali" to """
                .class public interface abstract LX/UserSvc;
                .super Ljava/lang/Object;
                .method public abstract LJ(Ljava/lang/String;Ljava/lang/String;)Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;
                .end method
            """.trimIndent(),
            "IMUser.smali" to """
                .class public Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "InteractionRepo.smali" to """
                .class public interface abstract LX/InteractionRepo;
                .super Ljava/lang/Object;
                .method public abstract LIZJ(Ljava/lang/String;LX/TargetEnum;LX/BizEnum;)Lcom/ss/android/ugc/aweme/im/contacts/api/model/UserInteractionRecord;
                .end method
                .method public abstract LIZLLL(ILjava/util/List;)Ljava/util/List;
                .end method
            """.trimIndent(),
            "UserInteractionRecord.smali" to """
                .class public final Lcom/ss/android/ugc/aweme/im/contacts/api/model/UserInteractionRecord;
                .super Ljava/lang/Object;
                .field public final targetType:LX/TargetEnum;
            """.trimIndent(),
            "TargetEnum.smali" to """
                .class public final enum LX/TargetEnum;
                .super Ljava/lang/Enum;
            """.trimIndent(),
            "IIMCoreProxyService.smali" to """
                .class public interface abstract Lcom/bytedance/ies/im/core/api/proxy/IIMCoreProxyService;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/ImCoreComp;
                .method public abstract LIZ(LX/ImBizEnum;)LX/InternalSvc;
                .end method
                .method public abstract LIZIZ(LX/ImBizEnum;)LX/ConvProxy;
                .end method
                .method public abstract LIZJ(LX/ImBizEnum;)LX/MsgOpProxy;
                .end method
            """.trimIndent(),
            "ImCoreComp.smali" to """
                .class public final LX/ImCoreComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/bytedance/ies/im/core/api/proxy/IIMCoreProxyService;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "ImBizEnum.smali" to """
                .class public final enum LX/ImBizEnum;
                .super Ljava/lang/Enum;
                .field public static final enum TIKTOK_SOCIAL_IM:LX/ImBizEnum;
            """.trimIndent(),
            "InternalSvc.smali" to """
                .class public final LX/InternalSvc;
                .super Ljava/lang/Object;
                .field public final LIZLLL:LX/CpfDao;
                .method public LIZ(ILjava/lang/String;)Ljava/lang/String;
                    .registers 4
                    const-string v0, "InternalService"
                    const-string v0, "getConversationIdByUid toUid invalid: "
                    return-object v0
                .end method
            """.trimIndent(),
            "CpfDao.smali" to """
                .class public interface abstract LX/CpfDao;
                .super Ljava/lang/Object;
                .method public abstract LJJLIIIJLJLI(Ljava/lang/String;JLjava/util/List;Ljava/lang/Integer;JLjava/lang/Integer;)Ljava/util/List;
                .end method
            """.trimIndent(),
            "ConvProxy.smali" to """
                .class public interface abstract LX/ConvProxy;
                .super Ljava/lang/Object;
                .method public abstract LIZ()LX/ConvListIface;
                .end method
            """.trimIndent(),
            "ConvListIface.smali" to """
                .class public interface abstract LX/ConvListIface;
                .super Ljava/lang/Object;
                .method public abstract LJIILL(Ljava/lang/String;)Lcom/bytedance/im/core/conversation/core/model/Conversation;
                .end method
            """.trimIndent(),
            "ConvListProxyAnchor.smali" to """
                .class public final LX/ConvListProxyAnchor;
                .super Ljava/lang/Object;
                .implements LX/ConvListIface;
                .method public LJIILL(Ljava/lang/String;)Lcom/bytedance/im/core/conversation/core/model/Conversation;
                    .registers 3
                    const-string v0, "ConvListModelProxy"
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "CMT.smali" to """
                .class public final LX/CMT;
                .super Ljava/lang/Object;
                .method public LJIILL(Ljava/lang/String;)Lcom/bytedance/im/core/conversation/core/model/Conversation;
                    .registers 3
                    const-string v0, "ConversationListModel getConversation async"
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "MsgOpProxy.smali" to """
                .class public final LX/MsgOpProxy;
                .super Ljava/lang/Object;
                .method public LJIILJJIL(Ljava/lang/String;JLjava/lang/String;)Ljava/util/List;
                    .registers 6
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "Conversation.smali" to """
                .class public Lcom/bytedance/im/core/conversation/core/model/Conversation;
                .super Ljava/lang/Object;
                .method public getLastShowMessage()LX/Msg;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "Msg.smali" to """
                .class public LX/Msg;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "IMStickerApi.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/sticker/api/IMStickerApi;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/StickerComp;
                .method public abstract getImStickerStoreService()LX/StoreSvc;
                .end method
                .method public abstract getImStickerMessageService()LX/StickerMsgSvc;
                .end method
            """.trimIndent(),
            "StickerComp.smali" to """
                .class public final LX/StickerComp;
                .super Ljava/lang/Object;
                .method public final LIZIZ()Lcom/ss/android/ugc/aweme/im/sticker/api/IMStickerApi;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "StoreSvc.smali" to """
                .class public interface abstract LX/StoreSvc;
                .super Ljava/lang/Object;
                .method public abstract LJJJJ()LX/StickerRepo;
                .end method
            """.trimIndent(),
            "StickerRepo.smali" to """
                .class public interface abstract LX/StickerRepo;
                .super Ljava/lang/Object;
                .method public abstract getFavouriteStickersFlow()Ljava/lang/Object;
                .end method
            """.trimIndent(),
            "ResBase.smali" to """
                .class public abstract LX/ResBase;
                .super Ljava/lang/Object;
                .method public final LIZ()Ljava/lang/Object;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "ResOk.smali" to """
                .class public final LX/ResOk;
                .super LX/ResBase;
                .method public toString()Ljava/lang/String;
                    .registers 2
                    const-string v0, "Success(data="
                    return-object v0
                .end method
            """.trimIndent(),
            "StickerMsgSvc.smali" to """
                .class public interface abstract LX/StickerMsgSvc;
                .super Ljava/lang/Object;
                .method public abstract LJIIIZ(Landroid/content/Context;LX/Cb;Ljava/lang/Object;LX/Enter;Lcom/ss/android/ugc/aweme/im/common/model/StickerItem;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/util/Map;Ljava/util/Map;Ljava/lang/Object;Z)V
                .end method
                .method public abstract LJIILLIIL(Landroid/content/Context;LX/Cb;Ljava/lang/Object;LX/Enter;Lcom/ss/android/ugc/aweme/im/common/model/SetSticker;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/util/Map;Ljava/util/Map;Ljava/lang/Object;Z)V
                .end method
            """.trimIndent(),
            "Cb.smali" to """
                .class public interface abstract LX/Cb;
                .super Ljava/lang/Object;
                .method public abstract LIZJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;Ljava/lang/Object;)V
                .end method
                .method public abstract LJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                .end method
            """.trimIndent(),
            "Enter.smali" to """
                .class public interface abstract LX/Enter;
                .super Ljava/lang/Object;
                .method public abstract getValue()Ljava/lang/String;
                .end method
            """.trimIndent(),
            "CbDispatch.smali" to """
                .class public final LX/CbDispatch;
                .super Ljava/lang/Object;
                .method public final onEvent(LX/Cb;Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                    .registers 5
                    const-string v0, "fast_send_sdk_fail"
                    const/4 v0, 0x0
                    invoke-interface {p1, p2, p3}, LX/Cb;->LJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                    invoke-interface {p1, p2, p3, v0}, LX/Cb;->LIZJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;Ljava/lang/Object;)V
                    return-void
                .end method
            """.trimIndent(),
        )
        val okCtx = PatchExecutionContext(listOf(DexEntry("classes.dex", richDex, Opcodes.forApi(23))))
        val applied = StreaksPatch.apply(okCtx)
        assertEquals(applied.details, PatchOutcome.Status.APPLIED, applied.status)
        assertEquals("true", okCtx.runtimeProps["streaks.supported"])
        assertEquals("d5", okCtx.runtimeProps["streaks.service.getDataMethod"])
        assertEquals("X4", okCtx.runtimeProps["streaks.service.dayWindowMethod"])
        assertEquals("LL", okCtx.runtimeProps["streaks.range.startField"])
        assertEquals("LLJJIJI", okCtx.runtimeProps["streaks.range.endField"])
        assertEquals("LJJLIIIJLJLI", okCtx.runtimeProps["streaks.imcore.cpfQueryMethod"])
        assertEquals("LJIILL", okCtx.runtimeProps["streaks.imcore.getConvSyncMethod"])
        assertEquals("LJIIIZ", okCtx.runtimeProps["streaks.sticker.sendItemMethod"])
        assertEquals("LJIILLIIL", okCtx.runtimeProps["streaks.sticker.sendSetMethod"])
        assertEquals("LJ", okCtx.runtimeProps["streaks.sticker.cbSuccessMethod"])
        assertEquals("LIZJ", okCtx.runtimeProps["streaks.sticker.cbFailMethod"])
    }

    @Test
    fun `streaks patch resolves concrete StoreImpl and ignores coroutine or delegator overwrites`() {
        val multiDex = assembleSmaliToDexBytes(
            "IStreakService.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/streak/api/IStreakService;
                .super Ljava/lang/Object;
                .field public static final LJJZZI:LX/StreakComp;
                .method public abstract d5(Ljava/lang/String;Z)Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;
                .end method
                .method public abstract X4(ILjava/lang/String;)LX/RangeSub;
                .end method
            """.trimIndent(),
            "StreakComp.smali" to """
                .class public final LX/StreakComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/ss/android/ugc/aweme/im/streak/api/IStreakService;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "StreakData.smali" to """
                .class public final Lcom/ss/android/ugc/aweme/im/streak/api/StreakData;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "RangeBase.smali" to """
                .class public LX/RangeBase;
                .super Ljava/lang/Object;
                .field public final LL:J
                .field public final LLJJIJI:J
            """.trimIndent(),
            "RangeSub.smali" to """
                .class public final LX/RangeSub;
                .super LX/RangeBase;
                .method public getStart()Ljava/lang/Comparable;
                    .registers 3
                    iget-wide v0, p0, LX/RangeBase;->LL:J
                    const/4 v0, 0x0
                    return-object v0
                .end method
                .method public toString()Ljava/lang/String;
                    .registers 4
                    iget-wide v0, p0, LX/RangeBase;->LL:J
                    iget-wide v0, p0, LX/RangeBase;->LLJJIJI:J
                    const-string v0, "r"
                    return-object v0
                .end method
            """.trimIndent(),
            "IMContactApi.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/contacts/api/IMContactApi;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/ContactComp;
                .method public abstract LIZIZ()LX/UserSvc;
                .end method
                .method public abstract LIZLLL()LX/InteractionRepo;
                .end method
            """.trimIndent(),
            "ContactComp.smali" to """
                .class public final LX/ContactComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/ss/android/ugc/aweme/im/contacts/api/IMContactApi;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "UserSvc.smali" to """
                .class public interface abstract LX/UserSvc;
                .super Ljava/lang/Object;
                .method public abstract LJ(Ljava/lang/String;Ljava/lang/String;)Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;
                .end method
            """.trimIndent(),
            "IMUser.smali" to """
                .class public Lcom/ss/android/ugc/aweme/im/contacts/api/model/IMUser;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "InteractionRepo.smali" to """
                .class public interface abstract LX/InteractionRepo;
                .super Ljava/lang/Object;
                .method public abstract LIZJ(Ljava/lang/String;LX/TargetEnum;LX/BizEnum;)Lcom/ss/android/ugc/aweme/im/contacts/api/model/UserInteractionRecord;
                .end method
                .method public abstract LIZLLL(ILjava/util/List;)Ljava/util/List;
                .end method
            """.trimIndent(),
            "UserInteractionRecord.smali" to """
                .class public final Lcom/ss/android/ugc/aweme/im/contacts/api/model/UserInteractionRecord;
                .super Ljava/lang/Object;
                .field public final targetType:LX/TargetEnum;
            """.trimIndent(),
            "TargetEnum.smali" to """
                .class public final enum LX/TargetEnum;
                .super Ljava/lang/Enum;
            """.trimIndent(),
            "IIMCoreProxyService.smali" to """
                .class public interface abstract Lcom/bytedance/ies/im/core/api/proxy/IIMCoreProxyService;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/ImCoreComp;
                .method public abstract LIZ(LX/ImBizEnum;)LX/InternalSvc;
                .end method
                .method public abstract LIZIZ(LX/ImBizEnum;)LX/ConvProxy;
                .end method
                .method public abstract LIZJ(LX/ImBizEnum;)LX/MsgOpProxy;
                .end method
            """.trimIndent(),
            "ImCoreComp.smali" to """
                .class public final LX/ImCoreComp;
                .super Ljava/lang/Object;
                .method public final LIZ()Lcom/bytedance/ies/im/core/api/proxy/IIMCoreProxyService;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "ImBizEnum.smali" to """
                .class public final enum LX/ImBizEnum;
                .super Ljava/lang/Enum;
                .field public static final enum TIKTOK_SOCIAL_IM:LX/ImBizEnum;
            """.trimIndent(),
            "InternalSvc.smali" to """
                .class public final LX/InternalSvc;
                .super Ljava/lang/Object;
                .field public final LIZLLL:LX/CpfDao;
                .method public LIZ(ILjava/lang/String;)Ljava/lang/String;
                    .registers 4
                    const-string v0, "getConversationIdByUid toUid invalid: "
                    return-object v0
                .end method
            """.trimIndent(),
            "CpfDao.smali" to """
                .class public interface abstract LX/CpfDao;
                .super Ljava/lang/Object;
                .method public abstract LJJLIIIJLJLI(Ljava/lang/String;JLjava/util/List;Ljava/lang/Integer;JLjava/lang/Integer;)Ljava/util/List;
                .end method
            """.trimIndent(),
            "ConvProxy.smali" to """
                .class public interface abstract LX/ConvProxy;
                .super Ljava/lang/Object;
                .method public abstract LIZ()LX/CMQ;
                .end method
            """.trimIndent(),
            "CMQ.smali" to """
                .class public interface abstract LX/CMQ;
                .super Ljava/lang/Object;
                .method public abstract LJJJJI(Ljava/lang/String;)Lcom/bytedance/im/core/conversation/core/model/Conversation;
                .end method
            """.trimIndent(),
            "CMTReal.smali" to """
                .class public final LX/CMTReal;
                .super Ljava/lang/Object;
                .implements LX/CMQ;
                .method public LJJJJI(Ljava/lang/String;)Lcom/bytedance/im/core/conversation/core/model/Conversation;
                    .registers 3
                    const-string v0, "ConversationListModel getConversationFromDBSync"
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            // Имитация корутины-помехи, содержащей ту же строку лога, но без getConv метода
            "CoroutineNoise.smali" to """
                .class public final LX/uPk;
                .super Ljava/lang/Object;
                .method public invokeSuspend()V
                    .registers 2
                    const-string v0, "ConversationListModel getConversation async"
                    return-void
                .end method
            """.trimIndent(),
            "MsgOpProxy.smali" to """
                .class public final LX/MsgOpProxy;
                .super Ljava/lang/Object;
                .method public LJIILJJIL(Ljava/lang/String;JLjava/lang/String;)Ljava/util/List;
                    .registers 6
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "Conversation.smali" to """
                .class public Lcom/bytedance/im/core/conversation/core/model/Conversation;
                .super Ljava/lang/Object;
                .method public getLastShowMessage()LX/Msg;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "Msg.smali" to """
                .class public LX/Msg;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "IMStickerApi.smali" to """
                .class public interface abstract Lcom/ss/android/ugc/aweme/im/sticker/api/IMStickerApi;
                .super Ljava/lang/Object;
                .field public static final LIZ:LX/StickerComp;
                .method public abstract getImStickerStoreService()LX/StoreSvcIface;
                .end method
                .method public abstract getImStickerMessageService()LX/StickerMsgSvc;
                .end method
            """.trimIndent(),
            "StickerComp.smali" to """
                .class public final LX/StickerComp;
                .super Ljava/lang/Object;
                .method public final LIZIZ()Lcom/ss/android/ugc/aweme/im/sticker/api/IMStickerApi;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "StoreSvcIface.smali" to """
                .class public interface abstract LX/StoreSvcIface;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "StoreStub.smali" to """
                .class public final LX/StoreStub;
                .super Ljava/lang/Object;
                .implements LX/StoreSvcIface;
            """.trimIndent(),
            "StoreRealImpl.smali" to """
                .class public final LX/StoreRealImpl;
                .super Ljava/lang/Object;
                .implements LX/StoreSvcIface;
                .method public final LJJJJ()LX/StickerRepo;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "StickerRepo.smali" to """
                .class public interface abstract LX/StickerRepo;
                .super Ljava/lang/Object;
                .method public abstract getFavouriteStickersFlow()Ljava/lang/Object;
                .end method
            """.trimIndent(),
            "RepoDelegator.smali" to """
                .class public final LX/Jbs;
                .super Ljava/lang/Object;
                .implements LX/StickerRepo;
                .method public getFavouriteStickersFlow()Ljava/lang/Object;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
            """.trimIndent(),
            "BasicRepoReal.smali" to """
                .class public final LX/BasicRepoReal;
                .super Ljava/lang/Object;
                .implements LX/StickerRepo;
                .field public final LJI:LX/RecentHolder;
                .method public getFavouriteStickersFlow()Ljava/lang/Object;
                    .registers 2
                    const/4 v0, 0x0
                    return-object v0
                .end method
                .method public getFavouriteSticker(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;
                    .registers 4
                    const/4 v0, 0x0
                    check-cast v0, LX/ResBase;
                    invoke-virtual {v0}, LX/ResBase;->LIZ()Ljava/lang/Object;
                    move-result-object v0
                    return-object v0
                .end method
                .method public LJ(Lcom/ss/android/ugc/aweme/im/common/model/StickerItem;)V
                    .registers 3
                    iget-object v0, p0, LX/BasicRepoReal;->LJI:LX/RecentHolder;
                    return-void
                .end method
            """.trimIndent(),
            "StickerItem.smali" to """
                .class public final Lcom/ss/android/ugc/aweme/im/common/model/StickerItem;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "RecentHolder.smali" to """
                .class public final LX/RecentHolder;
                .super Ljava/lang/Object;
                .field public final LIZ:LX/FlowVal;
            """.trimIndent(),
            "FlowVal.smali" to """
                .class public final LX/FlowVal;
                .super Ljava/lang/Object;
            """.trimIndent(),
            "ResBase.smali" to """
                .class public abstract LX/ResBase;
                .super Ljava/lang/Object;
                .method public abstract LIZ()Ljava/lang/Object;
                .end method
            """.trimIndent(),
            "NoiseToString.smali" to """
                .class public final LX/Zzz;
                .super Ljava/lang/Object;
                .method public toString()Ljava/lang/String;
                    .registers 2
                    const-string v0, "Success(data="
                    return-object v0
                .end method
            """.trimIndent(),
            "StickerMsgSvc.smali" to """
                .class public interface abstract LX/StickerMsgSvc;
                .super Ljava/lang/Object;
                .method public abstract LJIIIZ(Landroid/content/Context;LX/Cb;Ljava/lang/Object;LX/Enter;Lcom/ss/android/ugc/aweme/im/common/model/StickerItem;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/util/Map;Ljava/util/Map;Ljava/lang/Object;Z)V
                .end method
                .method public abstract LJIILLIIL(Landroid/content/Context;LX/Cb;Ljava/lang/Object;LX/Enter;Lcom/ss/android/ugc/aweme/im/common/model/SetSticker;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;Ljava/util/Map;Ljava/util/Map;Ljava/lang/Object;Z)V
                .end method
            """.trimIndent(),
            "Cb.smali" to """
                .class public interface abstract LX/Cb;
                .super Ljava/lang/Object;
                .method public abstract LIZJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;Ljava/lang/Object;)V
                .end method
                .method public abstract LJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                .end method
            """.trimIndent(),
            "Enter.smali" to """
                .class public interface abstract LX/Enter;
                .super Ljava/lang/Object;
                .method public abstract getValue()Ljava/lang/String;
                .end method
            """.trimIndent(),
            "CbDispatch.smali" to """
                .class public final LX/CbDispatch;
                .super Ljava/lang/Object;
                .method public final onEvent(LX/Cb;Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                    .registers 5
                    const-string v0, "fast_send_sdk_fail"
                    const/4 v0, 0x0
                    invoke-interface {p1, p2, p3}, LX/Cb;->LJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;)V
                    invoke-interface {p1, p2, p3, v0}, LX/Cb;->LIZJ(Lcom/bytedance/im/core/conversation/core/model/Conversation;LX/Msg;Ljava/lang/Object;)V
                    return-void
                .end method
            """.trimIndent(),
        )
        val ctx = PatchExecutionContext(listOf(DexEntry("classes.dex", multiDex, Opcodes.forApi(23))))
        val outcome = StreaksPatch.apply(ctx)
        assertEquals(outcome.details, PatchOutcome.Status.APPLIED, outcome.status)
        assertEquals("LJJJJI", ctx.runtimeProps["streaks.imcore.getConvSyncMethod"])
        assertEquals("LJJJJ", ctx.runtimeProps["streaks.sticker.storeToRepoMethod"])
        assertEquals("LJI", ctx.runtimeProps["streaks.sticker.recentHolderField"])
        assertEquals("LIZ", ctx.runtimeProps["streaks.sticker.recentFlowField"])
        assertEquals("LIZ", ctx.runtimeProps["streaks.sticker.resourceUnwrapMethod"])
    }

    private fun buildMinimalTikTokManifest(): ByteArray {
        val strings = listOf(
            "minSdkVersion",
            "http://schemas.android.com/apk/res/android",
            "android",
            "manifest",
            "package",
            "com.zhiliaoapp.musically",
            "uses-sdk",
            "application",
        )
        val poolBytes = ByteArrayOutputStream().apply {
            val offsets = IntArray(strings.size)
            val blob = ByteArrayOutputStream()
            for (i in strings.indices) {
                offsets[i] = blob.size()
                val raw = strings[i].toByteArray(Charsets.UTF_8)
                blob.write(strings[i].length)
                blob.write(raw.size)
                blob.write(raw)
                blob.write(0)
            }
            while (blob.size() % 4 != 0) blob.write(0)
            val stringsStart = 28 + offsets.size * 4
            val totalSize = stringsStart + blob.size()
            val hdr = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(0x0001).putShort(28).putInt(totalSize)
                .putInt(strings.size).putInt(0).putInt(1 shl 8)
                .putInt(stringsStart).putInt(0).array()
            write(hdr)
            val offBuf = ByteBuffer.allocate(offsets.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            offsets.forEach { offBuf.putInt(it) }
            write(offBuf.array())
            write(blob.toByteArray())
        }.toByteArray()

        val resMap = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0180).putShort(8).putInt(12).putInt(0x0101020c).array()

        fun chunk(type: Int, line: Int, body: ByteArray): ByteArray {
            val size = 16 + body.size
            val hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(type.toShort()).putShort(16).putInt(size).putInt(line).putInt(-1).array()
            return hdr + body
        }

        val nsStart = chunk(0x0100, 1, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())
        val manifestStart = chunk(
            0x0102, 1,
            ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(3).putShort(20).putShort(20).putShort(1).putShort(0).putShort(0).putShort(0)
                .putInt(-1).putInt(4).putInt(5).putShort(8).put(0).put(0x03).putInt(5)
                .array(),
        )
        val usesSdkStart = chunk(
            0x0102, 2,
            ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(6).putShort(20).putShort(20).putShort(1).putShort(0).putShort(0).putShort(0)
                .putInt(1).putInt(0).putInt(-1).putShort(8).put(0).put(0x10).putInt(26)
                .array(),
        )
        val usesSdkEnd = chunk(0x0103, 2, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(6).array())
        val appStart = chunk(
            0x0102, 3,
            ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(-1).putInt(7).putShort(20).putShort(20).putShort(0).putShort(0).putShort(0).putShort(0)
                .array(),
        )
        val appEnd = chunk(0x0103, 3, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(7).array())
        val manifestEnd = chunk(0x0103, 4, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).putInt(3).array())
        val nsEnd = chunk(0x0101, 4, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())

        val body = poolBytes + resMap + nsStart + manifestStart + usesSdkStart + usesSdkEnd + appStart + appEnd + manifestEnd + nsEnd
        val top = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0003).putShort(8).putInt(8 + body.size).array()
        return top + body
    }
}
