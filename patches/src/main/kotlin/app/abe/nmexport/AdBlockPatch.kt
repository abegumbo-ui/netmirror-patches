package app.abe.nmexport

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.bytecodePatch

/**
 * Finds the app's own "show an interstitial ad, then continue" gate - LAB/pN0;->d(Landroid/app/
 * Activity;LAB/g3;LAB/Tl;)V as of this build - identified by its call to the bundled Mintegral ad
 * SDK's zero-arg NonBidAdHandler.show(). That's the only place in the whole app that calls show()
 * with no arguments (confirmed by searching the full decompile), so matching on just the SDK call
 * itself is enough to land only in this one method.
 *
 * Makes it skip straight to the same success callback (Tl.a(g3)) the real SDK would eventually
 * invoke once the user closed the ad (see AB/Tx1.smali's onAdClose), instead of ever loading or
 * showing one. Whatever the app does next (start a download, play a video) runs immediately,
 * because it's getting the exact same "ad watched and closed" signal it always gets - nothing
 * downstream can tell the difference, and nothing is left waiting on a callback that would
 * otherwise never fire.
 */
internal object ShowInterstitialAdFingerprint : Fingerprint(
    filters = listOf(
        methodCall(
            definingClass = "Lcom/mbridge/msdk/out/strategy/base/NonBidAdHandler;",
            name = "show",
        ),
    ),
)

@Suppress("unused")
val adBlockPatch = bytecodePatch(
    name = "Skip interstitial ads",
    description = "Makes the app's own ad gate (shown before downloads/playback) report the ad as " +
        "already watched and closed, instead of actually loading and showing one.",
) {
    compatibleWith(Constants.COMPATIBILITY)

    execute {
        ShowInterstitialAdFingerprint.matchAll().forEach { match ->
            match.method.addInstructions(
                0,
                """
                invoke-virtual { p3, p2 }, LAB/Tl;->a(LAB/g3;)V
                return-void
                """.trimIndent(),
            )
        }
    }
}
