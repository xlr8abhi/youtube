package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.shared.misc.litho.filter.addLithoFilter
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.patches.youtube.misc.litho.filter.lithoFilterPatch

private const val FILTER_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/litho/WatchVideoOnlyFilter;"

@Suppress("unused")
val watchVideoOnlyPatch = bytecodePatch(
    name = "Watch recommendations video-only",
    description = "Uses a strict allowlist on the watch-page recommendation list so only regular video cards are shown and all other cards (posts, polls, Shorts, shelves, playlists, ads, etc.) are dropped.",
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
    }
}
