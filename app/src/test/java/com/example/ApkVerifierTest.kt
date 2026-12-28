package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ApkVerifierTest {

  @Test
  fun computeSha256Hex_matchesKnownVector() {
    val tmp = File.createTempFile("jarvis_sha_test", ".bin")
    try {
      tmp.writeText("abc")
      val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
      assertEquals(expected, ApkVerifier.computeSha256Hex(tmp))
      assertTrue(ApkVerifier.verifySha256(tmp, expected))
      assertTrue(ApkVerifier.verifySha256(tmp, "sha256:${expected.uppercase()}"))
      assertFalse(ApkVerifier.verifySha256(tmp, "0".repeat(64)))
      assertFalse(ApkVerifier.verifySha256(tmp, ""))
      assertFalse(ApkVerifier.verifySha256(tmp, null))
    } finally {
      tmp.delete()
    }
  }

  @Test
  fun isAllowedGitHubUrl_enforcesHttpsAndHostAllowlist() {
    assertTrue(GitHubUpdater.isAllowedGitHubUrl("https://api.github.com/repos/vicky/jarvis/releases/latest"))
    assertTrue(GitHubUpdater.isAllowedGitHubUrl("https://github.com/vicky/jarvis/releases/download/v2.9/app.apk"))
    assertTrue(GitHubUpdater.isAllowedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
    assertTrue(GitHubUpdater.isAllowedGitHubUrl("https://release-assets.githubusercontent.com/123"))

    assertFalse(GitHubUpdater.isAllowedGitHubUrl("http://github.com/vicky/jarvis/releases/download/v2.9/app.apk"))
    assertFalse(GitHubUpdater.isAllowedGitHubUrl("https://evil-github.com/app.apk"))
    assertFalse(GitHubUpdater.isAllowedGitHubUrl("https://github.com.evil.example/app.apk"))
    assertFalse(GitHubUpdater.isAllowedGitHubUrl("https://user:pass@github.com/vicky/jarvis/app.apk"))
    assertFalse(GitHubUpdater.isAllowedGitHubUrl("https://github.com:8443/vicky/jarvis/app.apk"))
    assertFalse(GitHubUpdater.isAllowedGitHubUrl("file:///sdcard/app.apk"))
  }

  @Test
  fun compareVersions_andRepoSlugValidation_workCorrectly() {
    assertTrue(GitHubUpdater.compareVersions("v2.10", "2.9") > 0)
    assertTrue(GitHubUpdater.compareVersions("v3.0", "v2.9.9") > 0)
    assertEquals(0, GitHubUpdater.compareVersions("v2.9", "2.9.0"))
    assertTrue(GitHubUpdater.compareVersions("2.8", "2.9") < 0)

    assertTrue(GitHubUpdater.isValidRepoSlug("vicky/jarvis"))
    assertTrue(GitHubUpdater.isValidRepoSlug("my-org/Jarvis_App.2"))
    assertFalse(GitHubUpdater.isValidRepoSlug("https://github.com/vicky/jarvis"))
    assertFalse(GitHubUpdater.isValidRepoSlug("vicky/../evil"))
    assertFalse(GitHubUpdater.isValidRepoSlug(""))
  }

  @Test
  fun extractShaFromText_parsesBodyAndChecksumFiles() {
    val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    assertEquals(hash, GitHubUpdater.extractShaFromText("What's new\nSHA-256: $hash\nEnjoy!"))
    assertEquals(hash, GitHubUpdater.extractShaFromText("$hash  jarvis-release.apk"))
    assertNull(GitHubUpdater.extractShaFromText("No hash here"))
  }
}
