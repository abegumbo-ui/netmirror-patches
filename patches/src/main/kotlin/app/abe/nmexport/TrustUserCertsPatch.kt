package app.abe.nmexport

import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

/**
 * Lets this app's own network stack trust a user-installed CA certificate (e.g. mitmproxy's),
 * in addition to the system ones it already trusts. For capturing/debugging this app's own
 * HTTPS traffic on a device you control - never meant for the build you actually use day to day.
 */
@Suppress("unused")
val trustUserCertsPatch = resourcePatch(
    name = "Trust user-installed certificates",
    description = "Lets the app's HTTPS traffic be intercepted by a user-installed CA (e.g. " +
        "mitmproxy), for debugging what it actually sends/receives. Diagnostic only.",
    default = false,
) {
    compatibleWith(Constants.COMPATIBILITY)

    execute {
        document("res/xml/network_security_config.xml").use { document ->
            val baseConfig = document.getElementsByTagName("base-config").item(0) as Element
            val trustAnchors = baseConfig.getElementsByTagName("trust-anchors").item(0) as Element
            val userCert = document.createElement("certificates")
            userCert.setAttribute("src", "user")
            trustAnchors.appendChild(userCert)
        }
    }
}
