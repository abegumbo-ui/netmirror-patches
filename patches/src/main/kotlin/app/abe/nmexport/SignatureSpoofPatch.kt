package app.abe.nmexport

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.anyInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/**
 * Finds every call this app makes to PackageManager.getPackageInfo()/getPackageInfoAsUser() and
 * patches the returned PackageInfo's signature to the original, pre-patch signature (see
 * SignatureSpoof.java in the nmexport extension for the actual fix, and for where to change it
 * for a different app). Generic by design: the fingerprint matches by Android framework API
 * shape (PackageManager's own method names), not by anything specific to NetMirror's own
 * obfuscated code, so the same fingerprint/splice logic works unchanged on any target app -
 * only SignatureSpoof.java's two constants (TARGET_PACKAGE, ORIGINAL_SIGNATURE_HEX) are per-app.
 *
 * Static, no-root alternative to the dev.sigspoof.lsposed Xposed module: this is baked into the
 * APK itself at patch-build time, instead of requiring Vector/LSPosed + root + per-app scope
 * configured at runtime on the device.
 */
internal object GetSelfSignatureFingerprint : Fingerprint(
    filters = listOf(
        anyInstruction(
            methodCall(definingClass = "Landroid/content/pm/PackageManager;", name = "getPackageInfo"),
            methodCall(definingClass = "Landroid/content/pm/PackageManager;", name = "getPackageInfoAsUser"),
            // Reads a PackageInfo from an APK file on disk directly (e.g. the app reading its own
            // installed APK's path), bypassing the live-install read above entirely. NetMirror's
            // own tamper check does both and compares them, so both call sites must be patched.
            methodCall(definingClass = "Landroid/content/pm/PackageManager;", name = "getPackageArchiveInfo"),
        ),
    ),
)

@Suppress("unused")
val signatureSpoofPatch = bytecodePatch(
    name = "Spoof own signature",
    description = "Makes the app report its original signature to itself (and anything it tells " +
        "about itself, like a server-side check) instead of the key this patch re-signed it " +
        "with. Needed for any app-side tamper/signature check to keep passing after patching.",
) {
    compatibleWith(Constants.COMPATIBILITY)
    extendWith("extensions/nmexport.mpe")

    execute {
        // One fingerprint match per method that contains at least one matching call; a method
        // can contain more than one, so every call site within it is then found and patched below.
        GetSelfSignatureFingerprint.matchAll().forEach { match ->
            val method = match.method
            val instructions = method.implementation!!.instructions.toList()

            val callSites = instructions.withIndex().filter { (_, instruction) ->
                val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                reference != null &&
                    reference.definingClass == "Landroid/content/pm/PackageManager;" &&
                    (reference.name == "getPackageInfo" || reference.name == "getPackageInfoAsUser" ||
                        reference.name == "getPackageArchiveInfo") &&
                    reference.returnType == "Landroid/content/pm/PackageInfo;"
            }

            // Reversed so inserting earlier instructions doesn't shift the indexes of later ones.
            callSites.asReversed().forEach { (invokeIndex, _) ->
                val moveResultIndex = invokeIndex + 1
                val moveResult = instructions.getOrNull(moveResultIndex) ?: return@forEach
                if (moveResult.opcode != Opcode.MOVE_RESULT_OBJECT) return@forEach
                val register = (moveResult as OneRegisterInstruction).registerA

                method.addInstructions(
                    moveResultIndex + 1,
                    "invoke-static/range { v$register .. v$register }, " +
                        "Lapp/abe/nmexport/SignatureSpoof;->fix(Landroid/content/pm/PackageInfo;)V",
                )
            }
        }
    }
}
