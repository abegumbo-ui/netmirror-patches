package app.abe.nmexport;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.util.Log;

import java.lang.reflect.Field;

/**
 * Makes this app's own PackageManager calls about itself report the original signature instead
 * of whatever key it's actually signed with now. Needed because this app is re-signed with a
 * different key after patching, and the app (or its server) may check its own signature and
 * reject a mismatch. Static, no-root replacement for the dev.sigspoof.lsposed Xposed module:
 * this is baked into the APK itself, called right after every
 * PackageManager.getPackageInfo()/getPackageInfoAsUser() in this app's own bytecode returns
 * (see SignatureSpoofPatch.kt for where that splice happens).
 *
 * <p>To reuse this file for a different app: change {@link #TARGET_PACKAGE} and
 * {@link #ORIGINAL_SIGNATURE_HEX} below. Nothing else about the patch needs to change.
 */
public final class SignatureSpoof {
    private static final String TAG = "NMSigSpoof";

    /** This app's own package name, so another app's PackageInfo passing through is never touched. */
    private static final String TARGET_PACKAGE = "com.community.newroom";

    /** Hex-encoded DER certificate captured from the ORIGINAL, unpatched app before re-signing. */
    private static final String ORIGINAL_SIGNATURE_HEX =
            "3082037e30820266a003020102020900cb2a930a3ae3bfc3300d06092a864886f70d01010b0500306c31"
            + "10300e06035504061307416e64726f69643110300e06035504081307416e64726f69643110300e0603"
            + "5504071307416e64726f69643110300e060355040a1307416e64726f69643110300e060355040b1307"
            + "416e64726f69643110300e06035504031307416e64726f69643020170d3236303532303039303934365a"
            + "180f32333030303330353039303934365a306c3110300e06035504061307416e64726f6964311030"
            + "0e06035504081307416e64726f69643110300e06035504071307416e64726f69643110300e060355"
            + "040a1307416e64726f69643110300e060355040b1307416e64726f69643110300e06035504031307"
            + "416e64726f696430820122300d06092a864886f70d01010105000382010f003082010a0282010100b0"
            + "2507314d92a57e3dc1e253f1ed4a1a4c2d77312f4bbe71939063b73afb6dc464816e8f59130bb5c8ad0"
            + "72246a8e95ad7dac6a05732c2ff4626ca9434a94aa5574e62e2367299aedfd49cca425f549886623"
            + "47d7cb6c90821d1d3fa5c1b6868ad1d9ab6c65b130234a3bf58f5d3106abeba14cd14d5a250ad893177"
            + "592f4477074c8de4ffbbdd71ee672392702271bc1e8fb94f7c45e7f52b68bd7353cd91f760367"
            + "22f030cb78ce41b7f55da16eaded1d29a89bbb35a0d676bc17c1f4e6105116ce3d7fd6e6ce0b64e5"
            + "e39640c99e87eb2911bf95f4e31abd2e3602545ce47ed0fc7b50f8c62eefd5df9eb016c38c05a9"
            + "15a2e567e9421c76bdca2be8c40bb0203010001a321301f301d0603551d0e04160414dd613fb009"
            + "de8d40e0256fa2e20a6eb2f1a0bbee300d06092a864886f70d01010b050003820101001ddb33740"
            + "deef794569b997b15cadd1fce324bd342bacff55766f20753a5cc1b1d16570963059868da524c6eb"
            + "82a861d69eb1147ef56121b03864488a03226e0aa534c803b2efbee852260c7bd11e8d11bdd8db8"
            + "04163b25fdaaaab9a6a9d6c04af455e3861f455b29420359d40331041734b61bc3af907db8802ed"
            + "746c7b11ed0c42eb6cfb620d7553ef40cad21d17b31bcd3aa4080cb8f92f4f3dc2c19366dd8566f"
            + "020763c0991d8481217a544e5cd8f47a5f3d7fe242f146ce75c17dfbbe0e8007ed1f7ae24796e4d"
            + "57eea5ea1ba689150f7c15c60ffbb2be5678227537ffaebb063a376f1c771643c4c343a2bfa0ffa"
            + "7e5bfc388c23a080862ca2e01d74";

    private SignatureSpoof() {
    }

    public static void fix(PackageInfo info) {
        try {
            if (info == null || info.packageName == null || !info.packageName.equals(TARGET_PACKAGE)) {
                return; // Not this app's own entry; never touch another app's signature.
            }
            Signature spoofed = new Signature(ORIGINAL_SIGNATURE_HEX);
            if (info.signatures != null) {
                info.signatures = new Signature[] { spoofed };
            }
            patchSigningInfo(info, spoofed);
            Log.i(TAG, "patched signature for " + TARGET_PACKAGE
                    + "; signatures[0] now starts with " + firstHex(info.signatures)
                    + "; signingInfo cert now starts with " + firstHex(readBackSigningInfo(info)));
        } catch (Throwable t) {
            Log.w(TAG, "could not patch the signature", t);
        }
    }

    /**
     * android.content.pm.SigningInfo wraps a hidden SigningDetails object holding the actual
     * Signature[] arrays. Field names match AOSP as of this writing but are not public API and
     * can shift between Android versions/OEM skins, so this degrades to a logged warning instead
     * of crashing the app if the layout doesn't match (ported from the already-verified
     * dev.sigspoof.lsposed Xposed module's Hook.patchSigningInfo).
     *
     * <p>Unlike that Xposed module, this runs as plain reflection in the app's own un-hooked
     * process, so it is fully subject to Android's hidden-API enforcement for this field's
     * access. It may simply be blocked here even when the classic .signatures field above works
     * fine (that one's a public SDK field, no reflection needed).
     */
    private static void patchSigningInfo(PackageInfo info, Signature spoofed) {
        Object signingInfo = info.signingInfo;
        if (signingInfo == null) {
            return;
        }
        try {
            Field detailsField = signingInfo.getClass().getDeclaredField("mSigningDetails");
            detailsField.setAccessible(true);
            Object details = detailsField.get(signingInfo);
            Signature[] one = new Signature[] { spoofed };
            setField(details, "signatures", one);
            setField(details, "pastSigningCertificates", one);
        } catch (Throwable t) {
            Log.w(TAG, "signingInfo layout not recognized (or blocked by hidden-API "
                    + "enforcement) on this Android build; a caller using "
                    + "GET_SIGNING_CERTIFICATES may still see the real signature", t);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** Reads mSigningDetails.signatures[0] back out, to confirm whether the write above actually stuck. */
    private static Signature readBackSigningInfo(PackageInfo info) {
        try {
            Object signingInfo = info.signingInfo;
            if (signingInfo == null) {
                return null;
            }
            Field detailsField = signingInfo.getClass().getDeclaredField("mSigningDetails");
            detailsField.setAccessible(true);
            Object details = detailsField.get(signingInfo);
            Field sigsField = details.getClass().getDeclaredField("signatures");
            sigsField.setAccessible(true);
            Signature[] sigs = (Signature[]) sigsField.get(details);
            return (sigs != null && sigs.length > 0) ? sigs[0] : null;
        } catch (Throwable t) {
            Log.w(TAG, "readback failed (confirms hidden-API block or field mismatch)", t);
            return null;
        }
    }

    private static String firstHex(Signature[] sigs) {
        return (sigs != null && sigs.length > 0) ? firstHex(sigs[0]) : "null";
    }

    private static String firstHex(Signature sig) {
        if (sig == null) {
            return "null";
        }
        String hex = sig.toCharsString();
        return hex.substring(0, Math.min(16, hex.length()));
    }
}
