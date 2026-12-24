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

        // Prevent watch_list scrolls/overscrolls from triggering WatchPanelBehavior/FlexyBehavior
        // (and OverScrollLinearLayoutManager) while in inverted bottom-player mode.
        watchPanelOnStartNestedScrollMethod.addInstructions(
            0,
            """
                invoke-static { }, $EXTENSION_CLASS_DESCRIPTOR->isBottomPlayerActive()Z
                move-result v0
                if-eqz v0, :normal_watch_panel_scroll
                const/4 v0, 0x0
                return v0
                :normal_watch_panel_scroll
                nop
            """
        )

        // FlexyBehavior.l has registers=7, ins=7 (no locals); v1 (CoordinatorLayout) is overwritten
        // immediately at instruction 0x03 and never read.
        flexyOnStartNestedScrollMethod.addInstructions(
            0,
            """
                invoke-static { }, $EXTENSION_CLASS_DESCRIPTOR->isBottomPlayerActive()Z
                move-result v1
                if-eqz v1, :normal_flexy_scroll
                const/4 v1, 0x0
                return v1
                :normal_flexy_scroll
                nop
            """
        )

        // Prevent NextGenWatchLayout from hijacking gestures that start inside the recommendation
        // panel above the bottom player (e.g. pulling down at the top edge causing fullscreen).
        nextGenWatchOnInterceptTouchMethod.addInstructions(
            0,
            """
                invoke-static { p1 }, $EXTENSION_CLASS_DESCRIPTOR->shouldIgnoreWatchDrag(Landroid/view/MotionEvent;)Z
                move-result v0
                if-eqz v0, :normal_watch_intercept
                const/4 v0, 0x0
                return v0
                :normal_watch_intercept
                nop
            """
        )
    }
}
