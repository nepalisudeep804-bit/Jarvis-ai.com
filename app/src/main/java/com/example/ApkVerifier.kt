package com.example

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Cryptographic verification helper for in-app APK updates.
 * Performs real SHA-256 digest checks (constant-time) and Android signing certificate
 * matching against the currently installed app before allowing installation.
 */
object ApkVerifier {
  private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

  sealed class VerifyResult {
    data class Verified(
      val sha256Hex: String,
      val packageName: String,
      val versionCode: Long,
      val signingCertDigests: Set<String>,
    ) : VerifyResult()

    data class Rejected(val reason: String) : VerifyResult()
  }

  data class ArchiveInfo(
    val packageName: String,
    val versionCode: Long,
    val signingCertDigests: Set<String>,
  )

  fun normalizeSha256(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val cleaned =
      raw.trim()
        .lowercase(Locale.ROOT)
        .removePrefix("sha256:")
        .removePrefix("sha-256:")
        .trim()
    val token = cleaned.split(Regex("\\s+")).firstOrNull().orEmpty()
    return if (SHA256_HEX_REGEX.matches(token)) token else null
  }

  fun computeSha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return bytesToHex(digest.digest())
  }

  fun verifySha256(file: File, expectedSha256Raw: String?): Boolean {
    val expected = normalizeSha256(expectedSha256Raw) ?: return false
    if (!file.exists() || !file.isFile || file.length() <= 0L) return false
    val actual = computeSha256Hex(file)
    return MessageDigest.isEqual(
      actual.toByteArray(Charsets.US_ASCII),
      expected.toByteArray(Charsets.US_ASCII),
    )
  }

  fun verifyApkForInstall(
    context: Context,
    apkFile: File,
    expectedSha256Raw: String?,
    expectedMinVersionCode: Long,
  ): VerifyResult {
    if (!apkFile.exists() || !apkFile.isFile || apkFile.length() <= 0L) {
      return VerifyResult.Rejected("Download ki gayi APK file khaali ya missing hai.")
    }

    val expectedHex =
      normalizeSha256(expectedSha256Raw)
        ?: return VerifyResult.Rejected(
          "Release me valid SHA-256 hash nahi mila. Suraksha ke liye install roka gaya."
        )

    val actualHex =
      try {
        computeSha256Hex(apkFile)
      } catch (e: Exception) {
        return VerifyResult.Rejected("APK SHA-256 check fail hua: ${e.message ?: "error"}")
      }

    val shaMatches =
      MessageDigest.isEqual(
        actualHex.toByteArray(Charsets.US_ASCII),
        expectedHex.toByteArray(Charsets.US_ASCII),
      )
    if (!shaMatches) {
      return VerifyResult.Rejected(
        "SHA-256 verification fail hua! File badli hui ya adhoori hai."
      )
    }

    val archiveInfo =
      extractArchiveInfo(context, apkFile)
        ?: return VerifyResult.Rejected("Downloaded APK valid Android package nahi hai.")

    if (archiveInfo.packageName != context.packageName) {
      return VerifyResult.Rejected(
        "APK package name match nahi hua (${archiveInfo.packageName})."
      )
    }

    val installedVersionCode = getInstalledVersionCode(context)
    if (archiveInfo.versionCode <= installedVersionCode) {
      return VerifyResult.Rejected(
        "Downloaded APK naye version ka nahi hai (downgrade roka gaya)."
      )
    }
    if (expectedMinVersionCode > 0L && archiveInfo.versionCode < expectedMinVersionCode) {
      return VerifyResult.Rejected("Downloaded APK ka version release se match nahi hua.")
    }

    val installedSigners = extractInstalledSigningDigests(context)
    if (installedSigners.isEmpty()) {
      return VerifyResult.Rejected("Installed app ka signature read nahi ho saka.")
    }
    if (archiveInfo.signingCertDigests.isEmpty()) {
      return VerifyResult.Rejected("Downloaded APK par valid signing certificate nahi hai.")
    }
    if (installedSigners.intersect(archiveInfo.signingCertDigests).isEmpty()) {
      return VerifyResult.Rejected(
        "APK signature mismatch! Ye official JARVIS signing key se sign nahi hai."
      )
    }

    return VerifyResult.Verified(
      sha256Hex = actualHex,
      packageName = archiveInfo.packageName,
      versionCode = archiveInfo.versionCode,
      signingCertDigests = archiveInfo.signingCertDigests,
    )
  }

  fun getInstalledVersionCode(context: Context): Long {
    return try {
      val info = getInstalledPackageInfo(context)
      packageVersionCode(info)
    } catch (_: Exception) {
      BuildConfig.VERSION_CODE.toLong()
    }
  }

  fun extractInstalledSigningDigests(context: Context): Set<String> {
    return try {
      val info = getInstalledPackageInfo(context)
      extractSigningDigestsFromPackageInfo(info)
    } catch (e: Exception) {
      AppLog.e("ApkVerifier", "Failed to read installed signing certs", e)
      emptySet()
    }
  }

  fun extractArchiveInfo(context: Context, apkFile: File): ArchiveInfo? {
    return try {
      val pm = context.packageManager
      val flags =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          PackageManager.GET_SIGNING_CERTIFICATES
        } else {
          @Suppress("DEPRECATION")
          PackageManager.GET_SIGNATURES
        }
      val info =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getPackageArchiveInfo(
            apkFile.absolutePath,
            PackageManager.PackageInfoFlags.of(flags.toLong()),
          )
        } else {
          @Suppress("DEPRECATION")
          pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: return null

      ArchiveInfo(
        packageName = info.packageName.orEmpty(),
        versionCode = packageVersionCode(info),
        signingCertDigests = extractSigningDigestsFromPackageInfo(info),
      )
    } catch (e: Exception) {
      AppLog.e("ApkVerifier", "Failed to inspect archive APK", e)
      null
    }
  }

  private fun getInstalledPackageInfo(context: Context): PackageInfo {
    val pm = context.packageManager
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
      } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_SIGNATURES
      }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      pm.getPackageInfo(
        context.packageName,
        PackageManager.PackageInfoFlags.of(flags.toLong()),
      )
    } else {
      @Suppress("DEPRECATION")
      pm.getPackageInfo(context.packageName, flags)
    }
  }

  private fun packageVersionCode(info: PackageInfo): Long {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      info.longVersionCode
    } else {
      @Suppress("DEPRECATION")
      info.versionCode.toLong()
    }
  }

  private fun extractSigningDigestsFromPackageInfo(info: PackageInfo): Set<String> {
    val digests = mutableSetOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val signingInfo = info.signingInfo ?: return emptySet()
      val certs =
        if (signingInfo.hasMultipleSigners()) {
          signingInfo.apkContentsSigners
        } else {
          signingInfo.signingCertificateHistory
        }
      certs?.forEach { sig ->
        digests.add(sha256Bytes(sig.toByteArray()))
      }
    } else {
      @Suppress("DEPRECATION")
      info.signatures?.forEach { sig ->
        digests.add(sha256Bytes(sig.toByteArray()))
      }
    }
    return digests
  }

  private fun sha256Bytes(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return bytesToHex(digest)
  }

  private fun bytesToHex(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    val hexDigits = "0123456789abcdef"
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      chars[i * 2] = hexDigits[v ushr 4]
      chars[i * 2 + 1] = hexDigits[v and 0x0F]
    }
    return String(chars)
  }
}
