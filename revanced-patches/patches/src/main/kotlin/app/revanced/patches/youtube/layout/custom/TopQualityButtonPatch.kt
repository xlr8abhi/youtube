package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.patches.youtube.misc.playercontrols.initializeTopControl
import app.revanced.patches.youtube.misc.playercontrols.playerControlsPatch
import app.revanced.patches.youtube.video.quality.videoQualityDialogButtonPatch

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/TopQualityButtonPatch;"

@Suppress("unused")
val topQualityButtonPatch = bytecodePatch(
    name = "Top quality button",
    description = "Adds a direct video quality badge button (e.g. 720p) to the top player control strip beside CC and Settings.",
) {
    dependsOn(
        sharedExtensionPatch,
        playerControlsPatch,
        videoQualityDialogButtonPatch,
    )

    compatibleWith(
        "com.google.android.youtube"(
            "20.40.45"
        ),
    )

    apply {
        initializeTopControl(EXTENSION_CLASS_DESCRIPTOR)
    }
}
