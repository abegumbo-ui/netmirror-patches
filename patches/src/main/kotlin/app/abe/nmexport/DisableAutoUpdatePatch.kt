package app.abe.nmexport

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.InstructionFilter
import app.morphe.patcher.anyInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

/**
 * NetMirror ships its own self-updater (AppUpdateDownloadService + a FileProvider +
 * REQUEST_INSTALL_PACKAGES in the manifest) instead of relying on an app store. If it ever runs,
 * it would download and prompt to install the official, un-patched APK over this patched one -
 * and since the two are signed with different keys (see "Spoof own signature"), Android would
 * refuse that install outright unless the patched app is uninstalled first, which would silently
 * wipe out every patch and any saved app-local state. Simplest fix: stop the self-updater from
 * ever starting at all.
 */
private const val UPDATE_SERVICE = "Lcom/community/newroom/update/download/AppUpdateDownloadService;"

/** Matches a `const-class` instruction referencing the self-updater's own Service class. */
private object ReferencesUpdateService : InstructionFilter {
    override fun matches(enclosingMethod: Method, instruction: Instruction): Boolean {
        if (instruction.opcode != Opcode.CONST_CLASS) {
            return false
        }
        val reference = (instruction as ReferenceInstruction).reference
        return reference is TypeReference && reference.type == UPDATE_SERVICE
    }
}

internal object StartsUpdateServiceFingerprint : Fingerprint(
    filters = listOf(anyInstruction(ReferencesUpdateService)),
)

@Suppress("unused")
val disableAutoUpdatePatch = bytecodePatch(
    name = "Disable self-updater",
    description = "Stops the app's own self-update mechanism from ever starting, so it can't " +
        "silently replace this patched build with the official, un-patched one.",
) {
    compatibleWith(Constants.COMPATIBILITY)

    execute {
        // Every method that references the Service class is a path that could start it
        // (directly, e.g. with new Intent(ctx, AppUpdateDownloadService.class)); make each one a
        // no-op immediately, rather than guessing which single call site is "the real" one.
        val matches = StartsUpdateServiceFingerprint.matchAll()
        if (matches.isEmpty()) {
            throw PatchException("could not find any reference to the self-updater's Service class")
        }
        matches.forEach { match -> match.method.addInstructions(0, "return-void") }
    }
}
