package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * GitHub Releases backed in-app auto-updater for JARVIS.
 * - Checks latest release via GitHub Releases API (or attached version.json asset).
 * - Downloads APK only from strict HTTPS GitHub hosts with validated redirects.
 * - Verifies SHA-256 checksum AND installed APK signing certificate before opening Installer.
 * - Reuses the existing jarvis_update_prefs store for snoozed ("Update Later") versions.
 */
object GitHubUpdater {
  private const val TAG = "GitHubUpdater"
  private const val PREFS_NAME = "jarvis_update_prefs"
  private const val KEY_SNOOZED_TAG = "github_snoozed_tag"
  private const val UPDATES_SUBDIR = "updates"
  private const val APK_FILE_NAME = "jarvis-update.apk"
  private const val APK_PART_NAME = "jarvis-update.apk.part"
  private const val MAX_REDIRECTS = 5
  private const val MAX_APK_BYTES = 200L * 1024L * 1024L // 200 MB safety cap
  private const val MAX_JSON_BYTES = 512L * 1024L // 512 KB safety cap
  private const val MAX_SHA_FILE_BYTES = 64L * 1024L

  private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
  private val SHA256_LINE_REGEX = Regex("(?:sha-?256\\s*[:=]?\\s*)?([0-9a-fA-F]{64})", RegexOption.IGNORE_CASE)

  private val ALLOWED_GITHUB_HOSTS =
    setOf(
      "api.github.com",
      "github.com",
      "objects.githubusercontent.com",
      "release-assets.githubusercontent.com",
    )

  private val client =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .followRedirects(false)
      .followSslRedirects(false)
      .build()

  @Volatile private var activeDownloadCall: Call? = null

  data class RemoteRelease(
    val tagName: String,
    val versionName: String,
    val versionCode: Long,
    val changelog: String,
    val apkUrl: String,
    val sha256Hex: String?,
    val expectedSizeBytes: Long,
  )

  sealed class RemoteUpdateState {
    data object Idle : RemoteUpdateState()
    data object NotConfigured : RemoteUpdateState()
    data object Checking : RemoteUpdateState()
    data class UpToDate(val currentVersionName: String) : RemoteUpdateState()
    data class Available(val release: RemoteRelease, val snoozed: Boolean = false) : RemoteUpdateState()
    data class Downloading(
      val release: RemoteRelease,
      val downloadedBytes: Long,
      val totalBytes: Long,
      val percent: Int,
    ) : RemoteUpdateState()
    data class Verifying(val release: RemoteRelease) : RemoteUpdateState()
    data class ReadyToInstall(
      val release: RemoteRelease,
      val apkFile: File,
      val verifiedSha256: String,
      val needsInstallPermission: Boolean = false,
    ) : RemoteUpdateState()
    data class Error(val message: String, val release: RemoteRelease? = null) : RemoteUpdateState()
  }

  sealed class InstallLaunchResult {
    data object Launched : InstallLaunchResult()
    data object NeedsPermission : InstallLaunchResult()
    data class Failed(val reason: String) : InstallLaunchResult()
  }

  fun configuredRepoSlug(): String {
    return BuildConfig.GITHUB_UPDATE_REPO.trim()
  }

  fun isValidRepoSlug(slug: String): Boolean {
    return REPO_SLUG_REGEX.matches(slug.trim())
  }

  fun isAllowedGitHubUrl(rawUrl: String): Boolean {
    return try {
      val uri = URI(rawUrl.trim())
      val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
      val host = uri.host?.lowercase(Locale.ROOT) ?: return false
      if (scheme != "https") return false
      if (!uri.userInfo.isNullOrEmpty()) return false
      if (uri.port != -1 && uri.port != 443) return false
      host in ALLOWED_GITHUB_HOSTS
    } catch (_: Exception) {
      false
    }
  }

  fun normalizeVersionName(tagOrVersion: String): String {
    return tagOrVersion.trim().removePrefix("v").removePrefix("V").trim()
  }

  /**
   * Returns positive if remote is newer than current, 0 if equal, negative if older.
   */
  fun compareVersions(remoteRaw: String, currentRaw: String): Int {
    val remoteParts = extractNumericParts(remoteRaw)
    val currentParts = extractNumericParts(currentRaw)
    val count = max(remoteParts.size, currentParts.size)
    if (count == 0) return 0
    for (i in 0 until count) {
      val r = remoteParts.getOrElse(i) { 0 }
      val c = currentParts.getOrElse(i) { 0 }
      if (r != c) return r.compareTo(c)
    }
    return 0
  }

  private fun extractNumericParts(raw: String): List<Int> {
    val cleaned = normalizeVersionName(raw)
    val prefix = cleaned.split('-', '+').firstOrNull().orEmpty()
    return prefix.split('.').mapNotNull { it.trim().toIntOrNull() }
  }

  fun isVersionNewer(
    remoteVersionCode: Long,
    remoteVersionName: String,
    currentVersionCode: Long,
    currentVersionName: String,
  ): Boolean {
    return if (remoteVersionCode > 0L) {
      remoteVersionCode > currentVersionCode
    } else {
      compareVersions(remoteVersionName, currentVersionName) > 0
    }
  }

  fun snoozeRelease(context: Context, tagName: String) {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().putString(KEY_SNOOZED_TAG, tagName).apply()
  }

  fun isReleaseSnoozed(context: Context, tagName: String): Boolean {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val snoozed = prefs.getString(KEY_SNOOZED_TAG, "").orEmpty()
    return snoozed.isNotBlank() && snoozed == tagName
  }

  fun clearSnooze(context: Context) {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    prefs.edit().remove(KEY_SNOOZED_TAG).apply()
  }

  fun cancelDownload() {
    try {
      activeDownloadCall?.cancel()
    } catch (_: Exception) {
    } finally {
      activeDownloadCall = null
    }
  }

  fun checkLatestRelease(context: Context): RemoteUpdateState {
    val repoSlug = configuredRepoSlug()
    if (repoSlug.isBlank()) {
      return RemoteUpdateState.NotConfigured
    }
    if (!isValidRepoSlug(repoSlug)) {
      return RemoteUpdateState.Error("GitHub repo format galat hai (expected: owner/repo).")
    }

    val apiUrl = "https://api.github.com/repos/$repoSlug/releases/latest"
    val bodyText =
      try {
        fetchSmallText(
          url = apiUrl,
          acceptHeader = "application/vnd.github+json",
          maxBytes = MAX_JSON_BYTES,
        )
      } catch (e: HttpStatusException) {
        return when (e.code) {
          404 -> RemoteUpdateState.UpToDate(BuildConfig.VERSION_NAME)
          403, 429 -> RemoteUpdateState.Error("GitHub limit/access error (${e.code}). Thodi der baad try karo.")
          else -> RemoteUpdateState.Error("Update check fail hua (HTTP ${e.code}).")
        }
      } catch (e: IOException) {
        return RemoteUpdateState.Error("Internet ya GitHub connection fail hua. Dobara try karo.")
      } catch (e: Exception) {
        AppLog.e(TAG, "Unexpected update check failure", e)
        return RemoteUpdateState.Error("Update check nahi ho paya.")
      }

    val releaseJson =
      try {
        JSONObject(bodyText)
      } catch (_: Exception) {
        return RemoteUpdateState.Error("GitHub release response samajh nahi aaya.")
      }

    val parsed =
      parseRelease(releaseJson)
        ?: return RemoteUpdateState.Error("Latest GitHub release me APK asset nahi mila.")

    val currentCode = ApkVerifier.getInstalledVersionCode(context)
    val currentName = BuildConfig.VERSION_NAME
    if (!isVersionNewer(parsed.versionCode, parsed.versionName, currentCode, currentName)) {
      clearSnooze(context)
      return RemoteUpdateState.UpToDate(currentName)
    }

    val snoozed = isReleaseSnoozed(context, parsed.tagName)
    return RemoteUpdateState.Available(release = parsed, snoozed = snoozed)
  }

  private fun parseRelease(releaseJson: JSONObject): RemoteRelease? {
    val tagName = releaseJson.optString("tag_name").trim()
    val bodyChangelog = releaseJson.optString("body").trim()
    val assets = releaseJson.optJSONArray("assets") ?: return null

    var versionJsonUrl: String? = null
    var apkUrl: String? = null
    var apkSize = 0L
    var apkDigest: String? = null
    var shaFileUrl: String? = null

    for (i in 0 until assets.length()) {
      val asset = assets.optJSONObject(i) ?: continue
      val name = asset.optString("name").trim()
      val lower = name.lowercase(Locale.ROOT)
      val downloadUrl = asset.optString("browser_download_url").trim()
      if (!isAllowedGitHubUrl(downloadUrl)) continue

      when {
        lower == "version.json" -> versionJsonUrl = downloadUrl
        lower.endsWith(".apk") && apkUrl == null -> {
          apkUrl = downloadUrl
          apkSize = asset.optLong("size", 0L)
          apkDigest = ApkVerifier.normalizeSha256(asset.optString("digest", ""))
        }
        (lower.endsWith(".sha256") || lower == "sha256sums.txt") && shaFileUrl == null -> {
          shaFileUrl = downloadUrl
        }
      }
    }

    // Prefer explicit version.json if attached to the GitHub Release
    if (!versionJsonUrl.isNullOrBlank()) {
      val manifest =
        try {
          JSONObject(fetchSmallText(versionJsonUrl, "application/json", MAX_JSON_BYTES))
        } catch (e: Exception) {
          AppLog.w(TAG, "version.json read failed, falling back to release metadata: ${e.message}")
          null
        }
      if (manifest != null) {
        val mApkUrl = manifest.optString("apkUrl").trim().ifBlank { apkUrl.orEmpty() }
        if (isAllowedGitHubUrl(mApkUrl)) {
          val mVersionName =
            normalizeVersionName(manifest.optString("versionName").ifBlank { tagName })
          val mVersionCode = manifest.optLong("versionCode", 0L)
          val mChangelog =
            manifest.optString("changelog").trim().ifBlank {
              bodyChangelog.ifBlank { "Naye improvements aur bug fixes." }
            }
          val mSha =
            ApkVerifier.normalizeSha256(manifest.optString("sha256"))
              ?: apkDigest
              ?: fetchShaFromAsset(shaFileUrl)
              ?: extractShaFromText(bodyChangelog)
          return RemoteRelease(
            tagName = tagName.ifBlank { "v$mVersionName" },
            versionName = mVersionName.ifBlank { "latest" },
            versionCode = mVersionCode,
            changelog = mChangelog,
            apkUrl = mApkUrl,
            sha256Hex = mSha,
            expectedSizeBytes = manifest.optLong("sizeBytes", apkSize),
          )
        }
      }
    }

    val finalApkUrl = apkUrl ?: return null
    val finalVersionName = normalizeVersionName(tagName).ifBlank { return null }
    val finalSha =
      apkDigest
        ?: fetchShaFromAsset(shaFileUrl)
        ?: extractShaFromText(bodyChangelog)

    return RemoteRelease(
      tagName = tagName.ifBlank { "v$finalVersionName" },
      versionName = finalVersionName,
      versionCode = 0L,
      changelog = bodyChangelog.ifBlank { "Naye improvements aur bug fixes." },
      apkUrl = finalApkUrl,
      sha256Hex = finalSha,
      expectedSizeBytes = apkSize,
    )
  }

  private fun fetchShaFromAsset(shaUrl: String?): String? {
    if (shaUrl.isNullOrBlank() || !isAllowedGitHubUrl(shaUrl)) return null
    return try {
      val text = fetchSmallText(shaUrl, "text/plain", MAX_SHA_FILE_BYTES)
      extractShaFromText(text)
    } catch (_: Exception) {
      null
    }
  }

  fun extractShaFromText(text: String): String? {
    if (text.isBlank()) return null
    val explicitLine =
      text.lineSequence().firstOrNull { line ->
        line.contains("sha", ignoreCase = true) && line.contains(Regex("[0-9a-fA-F]{64}"))
      }
    if (explicitLine != null) {
      val match = SHA256_LINE_REGEX.find(explicitLine)?.groupValues?.getOrNull(1)
      return ApkVerifier.normalizeSha256(match)
    }
    val bare = text.trim()
    if (Regex("^[0-9a-fA-F]{64}(\\s+.*)?$").matches(bare)) {
      return ApkVerifier.normalizeSha256(bare)
    }
    return null
  }

  fun downloadAndVerifyApk(
    context: Context,
    release: RemoteRelease,
    onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit,
    onVerifying: () -> Unit,
  ): RemoteUpdateState {
    if (!isAllowedGitHubUrl(release.apkUrl)) {
      return RemoteUpdateState.Error("Unsafe download URL roka gaya (sirf HTTPS GitHub allowed hai).", release)
    }
    if (ApkVerifier.normalizeSha256(release.sha256Hex) == null) {
      return RemoteUpdateState.Error(
        "Is release me SHA-256 hash nahi diya gaya hai. Suraksha ke liye download roka gaya.",
        release,
      )
    }

    val updatesDir = File(context.cacheDir, UPDATES_SUBDIR)
    if (!updatesDir.exists() && !updatesDir.mkdirs()) {
      return RemoteUpdateState.Error("Cache folder nahi ban paya.", release)
    }

    val baseCanonical = updatesDir.canonicalPath + File.separator
    val partFile = File(updatesDir, APK_PART_NAME)
    val finalFile = File(updatesDir, APK_FILE_NAME)
    if (!partFile.canonicalPath.startsWith(baseCanonical) ||
      !finalFile.canonicalPath.startsWith(baseCanonical)
    ) {
      return RemoteUpdateState.Error("Invalid update file path.", release)
    }

    deleteQuietly(partFile)
    deleteQuietly(finalFile)

    var response: Response? = null
    try {
      response = executeWithValidatedRedirects(release.apkUrl, "application/vnd.android.package-archive")
      if (!response.isSuccessful) {
        return RemoteUpdateState.Error("APK download fail hua (HTTP ${response.code}).", release)
      }
      val body =
        response.body ?: return RemoteUpdateState.Error("Server se khaali response mila.", release)

      val contentLength = body.contentLength()
      val totalExpected = if (contentLength > 0L) contentLength else release.expectedSizeBytes
      if (totalExpected > MAX_APK_BYTES) {
        return RemoteUpdateState.Error("APK file size limit (200 MB) se zyada hai.", release)
      }

      var downloaded = 0L
      var lastPercent = -1
      body.byteStream().use { input ->
        FileOutputStream(partFile).use { output ->
          val buffer = ByteArray(32 * 1024)
          while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            downloaded += read
            if (downloaded > MAX_APK_BYTES) {
              throw IOException("APK exceeded max allowed size")
            }
            output.write(buffer, 0, read)
            val pct =
              if (totalExpected > 0L) {
                ((downloaded * 100L) / totalExpected).toInt().coerceIn(0, 100)
              } else {
                0
              }
            if (pct != lastPercent || read == buffer.size && downloaded % (256 * 1024) < buffer.size) {
              lastPercent = pct
              onProgress(downloaded, totalExpected, pct)
            }
          }
          output.flush()
        }
      }

      if (!partFile.renameTo(finalFile)) {
        partFile.copyTo(finalFile, overwrite = true)
        deleteQuietly(partFile)
      }
    } catch (e: IOException) {
      deleteQuietly(partFile)
      deleteQuietly(finalFile)
      val canceled = e.message?.contains("Canceled", ignoreCase = true) == true
      return if (canceled) {
        RemoteUpdateState.Available(release, snoozed = isReleaseSnoozed(context, release.tagName))
      } else {
        RemoteUpdateState.Error("Download beech me ruk gaya. Internet check karke dobara try karo.", release)
      }
    } catch (e: Exception) {
      deleteQuietly(partFile)
      deleteQuietly(finalFile)
      AppLog.e(TAG, "APK download failed", e)
      return RemoteUpdateState.Error("Download fail hua.", release)
    } finally {
      response?.close()
      activeDownloadCall = null
    }

    onVerifying()
    val verifyResult =
      ApkVerifier.verifyApkForInstall(
        context = context,
        apkFile = finalFile,
        expectedSha256Raw = release.sha256Hex,
        expectedMinVersionCode = release.versionCode,
      )

    return when (verifyResult) {
      is ApkVerifier.VerifyResult.Verified -> {
        val needsPerm =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        RemoteUpdateState.ReadyToInstall(
          release = release,
          apkFile = finalFile,
          verifiedSha256 = verifyResult.sha256Hex,
          needsInstallPermission = needsPerm,
        )
      }
      is ApkVerifier.VerifyResult.Rejected -> {
        deleteQuietly(finalFile)
        AppLog.w(TAG, "Downloaded APK rejected: ${verifyResult.reason}")
        RemoteUpdateState.Error(verifyResult.reason, release)
      }
    }
  }

  fun launchInstaller(context: Context, apkFile: File): InstallLaunchResult {
    if (!apkFile.exists() || !apkFile.isFile) {
      return InstallLaunchResult.Failed("Update APK file nahi mili. Dobara download karo.")
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      return try {
        val settingsIntent =
          Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        context.startActivity(settingsIntent)
        InstallLaunchResult.NeedsPermission
      } catch (_: Exception) {
        InstallLaunchResult.Failed(
          "Settings me 'Install unknown apps' permission enable karo, phir Install Now dabao."
        )
      }
    }

    return try {
      val contentUri =
        FileProvider.getUriForFile(
          context,
          "${context.packageName}.fileprovider",
          apkFile,
        )
      val installIntent =
        Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(contentUri, "application/vnd.android.package-archive")
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(installIntent)
      InstallLaunchResult.Launched
    } catch (_: ActivityNotFoundException) {
      InstallLaunchResult.Failed("Android package installer is phone par nahi khul paya.")
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to launch installer", e)
      InstallLaunchResult.Failed("Installer kholne me error aaya.")
    }
  }

  private fun fetchSmallText(url: String, acceptHeader: String, maxBytes: Long): String {
    executeWithValidatedRedirects(url, acceptHeader).use { response ->
      if (!response.isSuccessful) {
        throw HttpStatusException(response.code)
      }
      val body = response.body ?: throw IOException("Empty response")
      val len = body.contentLength()
      if (len > maxBytes) throw IOException("Response too large")
      val bytes = body.byteStream().use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
          val n = input.read(buf)
          if (n <= 0) break
          total += n
          if (total > maxBytes) throw IOException("Response exceeded cap")
          out.write(buf, 0, n)
        }
        out.toByteArray()
      }
      return String(bytes, Charsets.UTF_8)
    }
  }

  private fun executeWithValidatedRedirects(startUrl: String, acceptHeader: String): Response {
    var currentUrl = startUrl
    repeat(MAX_REDIRECTS + 1) {
      if (!isAllowedGitHubUrl(currentUrl)) {
        throw IOException("Blocked disallowed redirect host")
      }
      val req =
        Request.Builder()
          .url(currentUrl)
          .header("Accept", acceptHeader)
          .header("User-Agent", "JarvisAndroidUpdater/${BuildConfig.VERSION_NAME}")
          .build()
      val call = client.newCall(req)
      if (acceptHeader.contains("package-archive")) {
        activeDownloadCall = call
      }
      val res = call.execute()
      if (res.code in setOf(301, 302, 303, 307, 308)) {
        val location = res.header("Location").orEmpty().trim()
        res.close()
        if (location.isBlank()) throw IOException("Missing redirect location")
        currentUrl = URI(currentUrl).resolve(location).toString()
      } else {
        return res
      }
    }
    throw IOException("Too many redirects")
  }

  private fun deleteQuietly(file: File) {
    try {
      if (file.exists()) file.delete()
    } catch (_: Exception) {
    }
  }

  private class HttpStatusException(val code: Int) : IOException("HTTP $code")
}
