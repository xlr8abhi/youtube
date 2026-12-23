package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.util.indexOfFirstInstructionReversedOrThrow
import com.android.tools.smali.dexlib2.Opcode

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/BottomPlayerPatch;"

@Suppress("unused")
val bottomPlayerPatch = bytecodePatch(
    name = "Bottom player",
    description = "Moves the watch page video player to the bottom of the screen (one-handed mode).",
) {
    dependsOn(sharedExtensionPatch)

    compatibleWith(
        "com.google.android.youtube"(
            "20.40.45"
        ),
    )

    apply {
        // The comments box below the player needs the controller that shows engagement panels.
        firstMethodDeclaratively {
            // Engagement panel controller of 20.40.45.
            definingClass("Laeot;")
            name("<init>")
        }.apply {
            addInstructions(
                indexOfFirstInstructionReversedOrThrow(Opcode.RETURN_VOID),
                "invoke-static/range { p0 .. p0 }, Lapp/revanced/extension/youtube/patches/CommentsBoxPatch;->addPanelController(Ljava/lang/Object;)V"
            )
        }

        watchLayoutRectsUpdateMethod.apply {
            // Insert right before the listener-notifying call `U()`, the last invoke in h().
            val index = indexOfFirstInstructionReversedOrThrow(Opcode.INVOKE_VIRTUAL)

            addInstructions(
                index,
                "invoke-static { p0 }, $EXTENSION_CLASS_DESCRIPTOR->adjustLayoutRects(Ljava/lang/Object;)V"
            )
        }

        // When the player is moved below the panel, osv.h()/osx.h() collapse or invert the
        // engagement panel rect because they assume player.top < panel.bottom.
        listOf(engagementPanelRectMethod, engagementPanelChildRectMethod).forEach { method ->
            method.addInstructions(
                0,
                """
                    invoke-interface { p1 }, Lopv;->x()Landroid/graphics/Rect;
                    move-result-object v0
                    invoke-interface { p1 }, Lopv;->A()Landroid/graphics/Rect;
                    move-result-object v1
                    invoke-static { v0, v1 }, $EXTENSION_CLASS_DESCRIPTOR->getEngagementPanelRect(Landroid/graphics/Rect;Landroid/graphics/Rect;)Landroid/graphics/Rect;
                    move-result-object v0
                    if-eqz v0, :normal_rect
                    return-object v0
                    :normal_rect
                    nop
                """
            )
        }

        // Remove the top-player-height offset (`osu.c`) from the inner engagement panel sheet
        // so the playlist/engagement panel fills the entire space above the bottom player.
        engagementPanelSheetRectMethod.addInstructions(
            0,
            """
                invoke-interface { p1 }, Lopv;->x()Landroid/graphics/Rect;
                move-result-object v0
                invoke-interface { p1 }, Lopv;->A()Landroid/graphics/Rect;
                move-result-object v1
                iget v2, p0, Losu;->c:I
                invoke-static { v0, v1, v2 }, $EXTENSION_CLASS_DESCRIPTOR->getEngagementPanelSheetRect(Landroid/graphics/Rect;Landroid/graphics/Rect;I)Landroid/graphics/Rect;
                move-result-object v0
                if-eqz v0, :normal_sheet_rect
                return-object v0
                :normal_sheet_rect
                nop
            """
        )
    }
}
