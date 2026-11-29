# NetMirror Patches for Morphe

Morphe patches for NetMirror (`com.community.newroom`).

> [!WARNING]
> **Everything in this repository is experimental.** These patches are built and tested informally
> against one specific NetMirror build, on one device. They may break on other versions, may stop
> working after an app update, and are provided with no guarantee they will work correctly (or at
> all) for you. Use at your own risk, and always keep a backup of anything important before
> installing a patched build over an existing one.

## Included Patches

<details>
  <summary><code>Disable self-updater</code></summary>

  Stops the app's own built-in self-update mechanism (it ships its own updater instead of using an
  app store) from ever starting. Without this, it could silently download and prompt to install
  the official, un-patched APK over this patched one - which Android would refuse outright because
  the two are signed with different keys, forcing an uninstall that would wipe out every patch.
</details>

<details>
  <summary><code>Save downloads to storage</code></summary>

  Copies every finished in-app download out of NetMirror's private cache and into
  `Movies/NetMirror` as a normal, playable video file, so it survives outside the app and can be
  opened with any player. Runs automatically as downloads complete; if a saved copy is later
  deleted (e.g. from a file manager), it will be detected as missing and re-saved on the next
  check, rather than being skipped forever.
</details>

<details>
  <summary><code>Skip interstitial ads</code></summary>

  Skips the interstitial ad gate the app shows before certain actions, so the action continues
  immediately instead.
</details>

<details>
  <summary><code>Spoof own signature</code></summary>

  Makes the app report its original signature to itself (and anything it tells about itself, like
  a self/tamper check) instead of the key this patch re-signs it with. Needed for the app's own
  signature check to keep passing after patching. Note: in testing, this did not resolve every
  possible server-side rejection the app can show (some are unrelated to signature checking
  entirely, such as region restrictions) - see the repository's commit history for details.
</details>

<details>
  <summary><code>Trust user-installed certificates</code></summary>

  Diagnostic-only, disabled by default. Lets the app's HTTPS traffic be intercepted by a
  user-installed CA (e.g. mitmproxy), for debugging what it actually sends/receives. Not meant for
  normal use - only enable this if you specifically need to inspect the app's network traffic.
</details>

## Install

Add this repository as a Morphe patch source, then apply it to your own copy of the stock
NetMirror APK (this repository does not distribute the APK itself).

## Build

Before running Gradle locally, authenticate to Morphe's GitHub Packages registry with either:

- `gpr.user` and `gpr.key` in `~/.gradle/gradle.properties`
- `GITHUB_ACTOR` and `GITHUB_TOKEN` as environment variables

Build the patch bundle:

```powershell
.\gradlew.bat :patches:build
```

Apply it to your own stock APK with the Morphe CLI/desktop tool, signing with your own keystore.

## License

Released under the [GNU General Public License v3.0](LICENSE).
