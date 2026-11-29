package com.example

import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies release version metadata integrity across version.properties, BuildConfig,
 * CHANGELOG.md, and the GitHub Release workflow.
 */
class ReleaseVersionTest {

    private val semVerRegex = Regex("""^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-[0-9A-Za-z.-]+)?$""")

    private fun resolveRepoFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("../$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Expected $relativePath to exist at repository root")
    }

    @Test
    fun `buildConfig versionName follows Semantic Versioning 2_0_0`() {
        assertTrue(
            "Expected BuildConfig.VERSION_NAME (${BuildConfig.VERSION_NAME}) to be valid SemVer",
            semVerRegex.matches(BuildConfig.VERSION_NAME)
        )
        assertTrue(
            "Expected BuildConfig.VERSION_CODE (${BuildConfig.VERSION_CODE}) to be >= 2 for v0.2.0+",
            BuildConfig.VERSION_CODE >= 2
        )
    }

    @Test
    fun `version_properties matches BuildConfig versionName versionPreRelease and versionCode`() {
        val versionFile = resolveRepoFile("version.properties")

        val props = Properties().apply {
            versionFile.inputStream().use { load(it) }
        }
        val major = props.getProperty("VERSION_MAJOR")?.trim()
        val minor = props.getProperty("VERSION_MINOR")?.trim()
        val patch = props.getProperty("VERSION_PATCH")?.trim()
        val preRelease = props.getProperty("VERSION_PRERELEASE")?.trim().orEmpty()
        val code = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull()

        val expectedVersionName = if (preRelease.isEmpty()) {
            "$major.$minor.$patch"
        } else {
            "$major.$minor.$patch-$preRelease"
        }

        assertEquals(expectedVersionName, BuildConfig.VERSION_NAME)
        assertEquals(preRelease, BuildConfig.VERSION_PRERELEASE)
        assertEquals(code, BuildConfig.VERSION_CODE)
    }

    @Test
    fun `changelog contains non-empty dated release section for current version`() {
        val changelog = resolveRepoFile("CHANGELOG.md").readText()
        val baseVersion = BuildConfig.VERSION_NAME.substringBefore('-')
        val sectionRegex = Regex(
            pattern = """^## \[(?:${Regex.escape(BuildConfig.VERSION_NAME)}|${Regex.escape(baseVersion)})\] - \d{4}-\d{2}-\d{2}\s*\n(.*?)(?=^## \[|\z)""",
            options = setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)
        )
        val match = sectionRegex.find(changelog)
        assertTrue(
            "Expected CHANGELOG.md to contain a dated section for ${BuildConfig.VERSION_NAME}",
            match != null && match.groupValues[1].isNotBlank()
        )
    }

    @Test
    fun `release workflow enforces draft release default checksums and build provenance attestation`() {
        val workflow = resolveRepoFile(".github/workflows/release.yml").readText()
        assertTrue("Expected id-token: write permission for OIDC attestation", workflow.contains("id-token: write"))
        assertTrue("Expected attestations: write permission for provenance", workflow.contains("attestations: write"))
        assertTrue("Expected actions/attest-build-provenance step", workflow.contains("actions/attest-build-provenance@"))
        assertTrue("Expected SHA-256 checksums generation", workflow.contains("checksums-sha256.txt"))
        assertTrue("Expected Draft GitHub Release support", workflow.contains("draft:"))
        assertTrue("Expected trunk/hotfix ancestry verification", workflow.contains("origin/hotfix/*"))
    }
}
