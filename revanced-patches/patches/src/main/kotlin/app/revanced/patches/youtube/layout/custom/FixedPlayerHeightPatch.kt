package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.util.indexOfFirstInstructionReversedOrThrow
import com.android.tools.smali.dexlib2.Opcode

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/FixedPlayerHeightPatch;"

@Suppress("unused")
val fixedPlayerHeightPatch = bytecodePatch(
    name = "Fixed player height",
    description = "Locks the portrait watch-page player to a fixed 16:9 height regardless of video aspect ratio.",
) {
    dependsOn(sharedExtensionPatch)

    compatibleWith(
        "com.google.android.youtube"(
            "20.40.45"
        ),
    )

    apply {
        flexySetAspectRatioMethod.addInstructions(
            0,
            """
                invoke-static { p1 }, $EXTENSION_CLASS_DESCRIPTOR->overrideAspectRatio(F)F
                move-result p1
            """
        )

        flexyUpdateAspectBoundsMethod.apply {
            val returnIndex = indexOfFirstInstructionReversedOrThrow(Opcode.RETURN_VOID)
            addInstructions(
                returnIndex,
                "invoke-static { p0 }, $EXTENSION_CLASS_DESCRIPTOR->lockFlexyBounds(Ljava/lang/Object;)V"
            )
        }
    }
}
