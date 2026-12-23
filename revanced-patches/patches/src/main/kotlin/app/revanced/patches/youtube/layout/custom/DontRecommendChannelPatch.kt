package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.shared.misc.litho.filter.addLithoFilter
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.patches.youtube.misc.litho.filter.lithoFilterPatch
import app.revanced.util.getReference
import app.revanced.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/DontRecommendChannelPatch;"
private const val FILTER_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/litho/BlockedChannelsFilter;"

@Suppress("unused")
val dontRecommendChannelPatch = bytecodePatch(
    name = "Don't recommend channel",
    description = "Adds a client-side \"Don't recommend channel\" item to video 3-dot menus and filters blocked channels out of recommendations, Home, Search, and Subscriptions.",
) {
    dependsOn(
        sharedExtensionPatch,
        lithoFilterPatch,
    )

    compatibleWith(
        "com.google.android.youtube"(
            "20.40.45"
        ),
    )

    apply {
        addLithoFilter(FILTER_CLASS_DESCRIPTOR)

        // Insert right after the menu items loop (before the isEmpty check and adapter build).
        bottomSheetMenuBuildViewMethod.apply {
            val isEmptyIndex = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_VIRTUAL &&
                    getReference<MethodReference>()?.name == "isEmpty"
            }
            addInstructions(
                isEmptyIndex,
                "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->maybeAddMenuItem(Ljava/lang/Object;)V"
            )
        }

        // Intercept clicks on our injected item (ListView path; RecyclerView uses Lanpw.j Runnable).
        bottomSheetMenuItemClickMethod.addInstructions(
            0,
            """
                invoke-static { p0, p1 }, $EXTENSION_CLASS_DESCRIPTOR->handleMenuClick(Ljava/lang/Object;Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :not_blocked_item
                return-void
                :not_blocked_item
                nop
            """
        )
    }
}
