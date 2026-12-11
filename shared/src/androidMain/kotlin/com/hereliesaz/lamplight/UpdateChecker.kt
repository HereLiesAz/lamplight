package com.hereliesaz.lamplight

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.hereliesaz.aznavrail.updates.AzUpdateChannel
import com.hereliesaz.aznavrail.updates.AzUpdateChecker
import com.hereliesaz.aznavrail.updates.AzGitHubFeed

/**
 * How this install reached the device. Update checks must stay confined to the matching
 * source -- a Play install should only ever hear about Play updates, a sideloaded install
 * should only ever hear about GitHub releases.
 */
enum class InstallSource { GOOGLE_PLAY, OTHER }

fun detectInstallSource(context: Context): InstallSource =
    if (AzUpdateChecker.channel(context) == AzUpdateChannel.PLAY) InstallSource.GOOGLE_PLAY else InstallSource.OTHER

data class GitHubUpdate(val versionName: String, val downloadUrl: String)

private val VERSION_CODE_LINE = Regex("""version_code:\s*(\d+)""")
private val VERSION_NAME_LINE = Regex("""version_name:\s*(\S+)""")

/**
 * Checks GitHub Releases for a build newer than the one installed. Only meaningful for a
 * sideloaded install -- callers must gate this on [detectInstallSource] returning
 * [InstallSource.OTHER], never call it for a Play install.
 *
 * CI (.github/workflows/build-and-release.yml) embeds "version_code: N" / "version_name: X"
 * lines in each release's notes specifically so this has something structured to parse; a
 * GitHub release's tag alone only carries major.minor, not the full build-numbered version.
 */
suspend fun fetchGitHubUpdate(context: Context): GitHubUpdate? = withContext(Dispatchers.IO) {
    runCatching {
        val installedVersionCode = installedVersionCode(context) ?: return@runCatching null

        val feed = AzUpdateChecker.readGitHubReleases(
            context, "HereLiesAz/lamplight", includePrereleases = true,
        ) as? AzGitHubFeed.Loaded ?: return@runCatching null

        // Legacy releases publish version_code/version_name; newer grouped releases carry
        // the exact four-part build in the APK filename. GitHub versionCode equals its build.
        val candidates = feed.releases.flatMap { release ->
            val code = VERSION_CODE_LINE.find(release.notes)?.groupValues?.get(1)?.toLongOrNull()
            val version = VERSION_NAME_LINE.find(release.notes)?.groupValues?.get(1)
            if (code != null && version != null) {
                val asset = release.assets.maxByOrNull { it.createdAt.orEmpty() }
                if (asset != null && code > installedVersionCode) listOf(code to GitHubUpdate(version, asset.downloadUrl))
                else emptyList()
            } else {
                release.assets.mapNotNull { asset ->
                    val name = Regex("""(?<![0-9.])([0-9]+(?:\.[0-9]+){3})(?![0-9.])""").find(asset.name)
                        ?.groupValues?.get(1) ?: return@mapNotNull null
                    val build = name.substringAfterLast('.').toLongOrNull() ?: return@mapNotNull null
                    if (build > installedVersionCode) build to GitHubUpdate(name, asset.downloadUrl) else null
                }
            }
        }
        candidates.maxByOrNull { it.first }?.second
    }.getOrNull()
}

private fun installedVersionCode(context: Context): Long? = runCatching {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
}.getOrNull()
