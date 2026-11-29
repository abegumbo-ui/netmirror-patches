package app.abe.nmexport

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

object Constants {
    val COMPATIBILITY = Compatibility(
        name = "NetMirror",
        packageName = "com.community.newroom",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xE50914,
        targets = listOf(
            AppTarget(version = "nemi.3.0.15.4000.02"),
            AppTarget(version = null, isExperimental = true),
        ),
    )
}

/**
 * ZS0.n(Context): builds the app's one Media3 DownloadManager (all downloads, whatever the source:
 * HLS, DASH or a plain file, go through it). Names are the obfuscated ones of NetMirror 3.1.
 */
internal object CreateDownloadManagerFingerprint : Fingerprint(
    definingClass = "LAB/ZS0;",
    name = "n",
    returnType = "LAB/lU;",
    parameters = listOf("Landroid/content/Context;"),
)

private val exportManifestPatch = patch {
    execute {
        resourceXml("AndroidManifest.xml").use { manifest ->
            val root = manifest.root
            val application = manifest.elements("application").first()
            val have = manifest.elements("uses-permission").mapNotNull { it.attribute("android:name") }.toSet()
            listOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
            ).filter { it !in have }.forEach { permission ->
                root.insertChild(application.index, "uses-permission") {
                    setAttribute("android:name", permission)
                }
            }
            // Only matters on Android 9 and older; newer versions save through MediaStore for free.
            root.insertChild(application.index, "uses-permission") {
                setAttribute("android:name", "android.permission.WRITE_EXTERNAL_STORAGE")
                setAttribute("android:maxSdkVersion", "28")
            }
            application.appendChild("service") {
                setAttribute("android:name", "app.abe.nmexport.ExportService")
                setAttribute("android:exported", "false")
                setAttribute("android:foregroundServiceType", "dataSync")
            }
            application.appendChild("activity") {
                setAttribute("android:name", "app.abe.nmexport.LibraryActivity")
                setAttribute("android:label", "Saved downloads")
                setAttribute("android:exported", "true")
                appendChild("intent-filter") {
                    appendChild("action") {
                        setAttribute("android:name", "android.intent.action.MAIN")
                    }
                    appendChild("category") {
                        setAttribute("android:name", "android.intent.category.LAUNCHER")
                    }
                }
            }
        }
    }
}

/** Development only: lets adb feed test streams into the cache and run the export. Not part of the normal build. */
@Suppress("unused")
val exportTestHookPatch = patch(
    name = "Export test hook",
    description = "Debug: adds a receiver that exports test files placed in the app's storage. Leave off.",
    default = false,
) {
    compatibleWith(Constants.COMPATIBILITY)
    execute {
        resourceXml("AndroidManifest.xml").use { manifest ->
            val application = manifest.elements("application").first()
            application.appendChild("receiver") {
                setAttribute("android:name", "app.abe.nmexport.TestReceiver")
                setAttribute("android:exported", "true")
                appendChild("intent-filter") {
                    appendChild("action") {
                        setAttribute("android:name", "app.abe.nmexport.TEST")
                    }
                }
            }
        }
    }
}

@Suppress("unused")
val saveDownloadsPatch = bytecodePatch(
    name = "Save downloads to storage",
    description = "Every finished download (YouTube, your own servers, anything the app downloads) is also " +
        "saved as a normal video file in Movies/NetMirror in your regular storage, with its real title. " +
        "The app's own offline copy is untouched. A second launcher icon, \"Saved downloads\", lists " +
        "everything, lets you switch the automatic saving off and save any download by hand.",
) {
    compatibleWith(Constants.COMPATIBILITY)
    dependsOn(exportManifestPatch)
    extendWith("extensions/nmexport.mpe")

    execute {
        CreateDownloadManagerFingerprint.method.apply {
            val impl = implementation!!
            // p0 = this, p1 = context (the last register).
            val contextRegister = impl.registerCount - 1
            val returns = impl.instructions.toList().withIndex()
                .filter { it.value.opcode == Opcode.RETURN_OBJECT }
                .map { it.index to (it.value as OneRegisterInstruction).registerA }
            returns.asReversed().forEach { (index, register) ->
                addInstructions(
                    index,
                    "invoke-static/range { v$register .. v$register }, " +
                        "Lapp/abe/nmexport/Exporter;->attach(Ljava/lang/Object;)V",
                )
            }
            addInstructions(
                0,
                "invoke-static/range { v$contextRegister .. v$contextRegister }, " +
                    "Lapp/abe/nmexport/Exporter;->init(Landroid/content/Context;)V",
            )
        }
    }
}
