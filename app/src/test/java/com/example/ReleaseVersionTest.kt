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
        val githubRepo = props.getProperty("GITHUB_REPOSITORY")?.trim().orEmpty()

        val expectedVersionName = if (preRelease.isEmpty()) {
            "$major.$minor.$patch"
        } else {
            "$major.$minor.$patch-$preRelease"
        }

        assertEquals(expectedVersionName, BuildConfig.VERSION_NAME)
        assertEquals(preRelease, BuildConfig.VERSION_PRERELEASE)
        assertEquals(code, BuildConfig.VERSION_CODE)
        assertEquals("d-oit/do-google-calendar-android-widget", githubRepo)
        assertEquals(githubRepo, BuildConfig.GITHUB_REPOSITORY)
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
        assertTrue("Expected actions/attest-build-provenance@v4 step", workflow.contains("actions/attest-build-provenance@v4"))
        assertTrue("Expected SHA-256 checksums generation", workflow.contains("checksums-sha256.txt"))
        assertTrue("Expected Draft GitHub Release support", workflow.contains("draft:"))
        assertTrue("Expected trunk/hotfix ancestry verification", workflow.contains("origin/hotfix/*"))
        assertTrue("Expected non-empty signed AAB verification", workflow.contains("Expected signed release AAB was not produced"))
        assertTrue("Expected non-empty R8 mapping.txt verification", workflow.contains("Expected R8 mapping.txt was not produced"))
        assertTrue("Expected artifact & signature verification script", workflow.contains("scripts/verify-release-artifacts.sh"))
        assertTrue("Expected E2E emulator smoke job", workflow.contains("e2e-emulator-smoke"))
        assertTrue("Expected logcat capture during E2E smoke", workflow.contains("adb logcat"))
        assertTrue("Expected Google Play production environment gate", workflow.contains("name: production"))
        assertTrue("Expected Google Play upload action", workflow.contains("r0adkll/upload-google-play@v1"))
    }

    @Test
    fun `ci and security workflows use upgraded GitHub Actions and enforce quality gates`() {
        val ci = resolveRepoFile(".github/workflows/ci.yml").readText()
        assertTrue(ci.contains("actions/checkout@v7"))
        assertTrue(ci.contains("actions/setup-java@v6"))
        assertTrue(ci.contains("gradle/actions/setup-gradle@v6"))
        assertTrue(ci.contains("dorny/test-reporter@v3"))
        assertTrue(ci.contains("actions/upload-artifact@v7"))
        assertTrue(ci.contains("actions/dependency-review-action@v5"))
        assertTrue(ci.contains("bump-version.sh patch --update-changelog --dry-run"))
        assertTrue(ci.contains("scripts/verify-release-artifacts.sh"))
        assertTrue(ci.contains(":app:jacocoDebugUnitTestReport"))
        assertTrue(ci.contains(":app:lintDebug"))
        assertTrue(ci.contains(":app:compileReleaseKotlin"))

        val security = resolveRepoFile(".github/workflows/security.yml").readText()
        assertTrue(security.contains("actions/checkout@v7"))
        assertTrue(security.contains("github/codeql-action/init@v4"))
        assertTrue(security.contains("github/codeql-action/analyze@v4"))
        assertTrue(security.contains("calendar_widget_db"))
    }

    @Test
    fun `dependabot groups coupled libraries and changelog uses real repository compare links`() {
        val dependabot = resolveRepoFile(".github/dependabot.yml").readText()
        assertTrue("Expected coroutines group in dependabot.yml", dependabot.contains("org.jetbrains.kotlinx:kotlinx-coroutines-*"))
        assertTrue("Expected okhttp group in dependabot.yml", dependabot.contains("com.squareup.okhttp3:*"))

        val changelog = resolveRepoFile("CHANGELOG.md").readText()
        assertTrue("Expected real repo URL in CHANGELOG.md", changelog.contains("d-oit/do-google-calendar-android-widget"))
        assertTrue("Must not leave placeholder OWNER/REPO in CHANGELOG.md", !changelog.contains("github.com/OWNER/REPO"))

        val readme = resolveRepoFile("README.md").readText()
        assertTrue("README.md minSdk should match app/build.gradle.kts (minSdk 24)", readme.contains("minSdk 24"))
    }

    @Test
    fun `dora metrics workflow, docs and release ops skill are configured`() {
        val doraWorkflow = resolveRepoFile(".github/workflows/dora-metrics.yml").readText()
        assertTrue(doraWorkflow.contains("scripts/dora-metrics.py"))
        assertTrue(doraWorkflow.contains("dora-metrics-report"))

        val doraScript = resolveRepoFile("scripts/dora-metrics.py").readText()
        assertTrue(doraScript.contains("deployment_frequency"))
        assertTrue(doraScript.contains("lead_time_for_changes"))
        assertTrue(doraScript.contains("change_failure_rate"))
        assertTrue(doraScript.contains("mean_time_to_recovery"))

        val doraDocs = resolveRepoFile("docs/DORA.md").readText()
        assertTrue(doraDocs.contains("Deployment Frequency"))

        val skill = resolveRepoFile(".github/skills/android-release-ops/SKILL.md").readText()
        assertTrue(skill.contains("scripts/bump-version.sh"))
        assertTrue(skill.contains("scripts/verify-release-artifacts.sh"))
        assertTrue(skill.contains("scripts/dora-metrics.py"))
    }

    @Test
    fun `e2e script and play release readiness checks are configured`() {
        val e2eScript = resolveRepoFile("scripts/e2e-verify-ui.py").readText()
        assertTrue(e2eScript.contains("uiautomator"))
        assertTrue(e2eScript.contains("about_version_value"))

        val verifyScript = resolveRepoFile("scripts/verify-release-artifacts.sh").readText()
        assertTrue(verifyScript.contains("Lcom/example/CalendarApp;"))
        assertTrue(verifyScript.contains("Lcom/example/MainActivity;"))

        val proguard = resolveRepoFile("app/proguard-rules.pro").readText()
        assertTrue(proguard.contains("com.example.CalendarApp"))
        assertTrue(proguard.contains("com.example.MainActivity"))

        val releaseWorkflow = resolveRepoFile(".github/workflows/release.yml").readText()
        assertTrue(releaseWorkflow.contains("scripts/e2e-verify-ui.py"))

        val manifest = resolveRepoFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(!manifest.contains("android.permission.READ_EXTERNAL_STORAGE"))
        assertTrue(!manifest.contains("android.permission.READ_MEDIA_IMAGES"))
        assertTrue(!manifest.contains("android.permission.READ_MEDIA_VIDEO"))

        val buildGradle = resolveRepoFile("app/build.gradle.kts").readText()
        assertTrue(buildGradle.contains("isMinifyEnabled = true"))
        assertTrue(buildGradle.contains("isShrinkResources = true"))

        val stringsXml = resolveRepoFile("app/src/main/res/values/strings.xml").readText()
        val appNameMatch = Regex("""<string name="app_name">([^<]+)</string>""").find(stringsXml)
        val appName = appNameMatch?.groupValues?.get(1)?.trim().orEmpty()
        assertTrue("app_name '$appName' must be non-empty and <= 30 chars for Play Policy", appName.isNotEmpty() && appName.length <= 30)
    }
}
