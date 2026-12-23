package app.revanced.patches.youtube.layout.custom

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.replaceInstruction
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.all.misc.transformation.transformInstructionsPatch
import app.revanced.patches.youtube.misc.extension.sharedExtensionPatch
import app.revanced.patches.youtube.shared.mainActivityOnCreateMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS_DESCRIPTOR =
    "Lapp/revanced/extension/youtube/patches/LockPortraitPatch;"

private const val REPLACEMENT =
    "$EXTENSION_CLASS_DESCRIPTOR->setRequestedOrientation(Landroid/app/Activity;I)V"

@Suppress("unused")
val lockPortraitPatch = bytecodePatch(
    name = "Lock portrait orientation",
    description = "Stops the app from rotating with the device. The fullscreen button still works.",
) {
    dependsOn(
        sharedExtensionPatch,
        // Route every orientation request of the app through the extension.
        transformInstructionsPatch(
            filterMap = filterMap@{ classDef, _, instruction, instructionIndex ->
                if (classDef.type.startsWith("Lapp/revanced/")) return@filterMap null
                val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                    ?: return@filterMap null
                if (reference.name != "setRequestedOrientation" || !reference.definingClass.endsWith("Activity;") ||
                    reference.parameterTypes.map { it.toString() } != listOf("I")
                ) {
                    return@filterMap null
                }

                when {
                    instruction.opcode == Opcode.INVOKE_VIRTUAL -> (instruction as Instruction35c).let {
                        instructionIndex to "invoke-static { v${it.registerC}, v${it.registerD} }, $REPLACEMENT"
                    }

                    instruction.opcode == Opcode.INVOKE_VIRTUAL_RANGE -> (instruction as Instruction3rc).let {
                        instructionIndex to
                            "invoke-static/range { v${it.startRegister} .. v${it.startRegister + 1} }, $REPLACEMENT"
                    }

                    else -> null
                }
            },
            transform = { method, (index, replacement) ->
                method.replaceInstruction(index, replacement)
            },
        ),
    )

    compatibleWith(
        "com.google.android.youtube"(
            "20.40.45"
        ),
    )

    apply {
        mainActivityOnCreateMethod.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS_DESCRIPTOR->onCreate(Landroid/app/Activity;)V"
        )
    }
}
