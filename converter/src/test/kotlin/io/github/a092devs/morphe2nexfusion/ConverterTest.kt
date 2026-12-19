package io.github.a092devs.morphe2nexfusion

import io.github.a092devs.morphe2nexfusion.converter.MorpheToNexFusionConverter
import io.github.a092devs.morphe2nexfusion.generator.NexFusionGenerator
import io.github.a092devs.morphe2nexfusion.model.ConversionConfig
import io.github.a092devs.morphe2nexfusion.parser.MorpheParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class ConverterTest {

    @Test
    fun `extractTargetVersions parses version lists and experimental targets`(@TempDir tempDir: Path) {
        val patchDir = File(tempDir.toFile(), "patches/src/main/kotlin/app/template/patches/bare").apply { mkdirs() }
        File(patchDir, "Compatibility.kt").writeText(
            """
            package app.template.patches.bare
            internal const val BARE_PACKAGE_NAME = "org.barebrowser"
            internal val BARE_VERSIONS = listOf("2.0.8", "2.0.9", "2.0.10")
            internal val EXTRA = AppTarget(version = "2.1.0-beta", isExperimental = true)
            """.trimIndent()
        )

        val parser = MorpheParser()
        val versions = parser.extractTargetVersions(tempDir.toFile(), "org.barebrowser")
        val experimental = parser.extractExperimentalTargetVersions(tempDir.toFile(), "org.barebrowser")

        assertEquals(listOf("2.1.0-beta", "2.0.8", "2.0.9", "2.0.10"), versions)
        assertEquals(setOf("2.1.0-beta"), experimental)
    }

    @Test
    fun `parseDirectory distinguishes resourcePatch and deterministic hooks`(@TempDir tempDir: Path) {
        val patchDir = File(tempDir.toFile(), "patches/src/main/kotlin/app/demo").apply { mkdirs() }
        File(patchDir, "DemoPatches.kt").writeText(
            """
            package app.demo
            internal val compat = Compatibility(packageName = "com.example.demo")

            internal val sampleFingerprint = Fingerprint(
                returnType = "Z",
                filters = listOf(string("is_premium_user"))
            )

            val resPatch = resourcePatch(
                name = "Demo resource payload",
                description = "Copies native libs and applies a very long multi-sentence description that goes well beyond 140 characters to verify that both the generated patch and conversion report summarize descriptions cleanly.",
                default = false,
            ) {
                execute { }
            }

            val hookPatch = bytecodePatch(
                name = "Unlock premium",
                description = "Returns true",
                default = true,
            ) {
                execute {
                    sampleFingerprint.returnEarly(true)
                }
            }
            """.trimIndent()
        )

        val parser = MorpheParser()
        val parsed = parser.parseDirectory(tempDir.toFile(), "com.example.demo")
        assertEquals(2, parsed.size)

        val res = parsed.first { it.name == "Demo resource payload" }
        assertTrue(res.isResourcePatch)

        val hook = parsed.first { it.name == "Unlock premium" }
        assertFalse(hook.isResourcePatch)

        val generated = NexFusionGenerator().convert(parsed)
        val genHook = generated.first { it.name == "UnlockPremium" }
        assertTrue(genHook.hasRuntimeHook)
        assertTrue(genHook.hookCode.contains("it.result = true"))

        val genRes = generated.first { it.name == "DemoResourcePayload" }
        assertFalse(genRes.hasRuntimeHook)
        assertTrue(genRes.description.length <= 140)
    }

    @Test
    fun `detectAvailablePackages finds single and multiple packages`(@TempDir tempDir: Path) {
        val dir1 = File(tempDir.toFile(), "patches/src/main/kotlin/app/one").apply { mkdirs() }
        File(dir1, "Compat.kt").writeText("""internal const val PKG = "org.example.app" """.trim())
        File(dir1, "Compat2.kt").writeText("""internal val c = Compatibility(packageName = "org.example.app")""")

        val parser = MorpheParser()
        assertEquals(listOf("org.example.app"), parser.detectAvailablePackages(tempDir.toFile()))

        val dir2 = File(tempDir.toFile(), "patches/src/main/kotlin/app/two").apply { mkdirs() }
        File(dir2, "Compat.kt").writeText("""val p = bytecodePatch("x") { compatibleWith("com.other.app"("1.0")) }""")
        assertEquals(listOf("org.example.app", "com.other.app"), parser.detectAvailablePackages(tempDir.toFile()))
    }

    @Test
    fun `parses constant-based compatibilities and nested app subpackages`(@TempDir tempDir: Path) {
        val compatDir = File(tempDir.toFile(), "patches/src/main/kotlin/app/morphe/patches/shared/compat").apply { mkdirs() }
        File(compatDir, "AppCompatibilities.kt").writeText(
            """
            package app.morphe.patches.shared.compat
            internal object AppCompatibilities {
                const val FACEBOOK_PACKAGE = "com.facebook.katana"
                const val FACEBOOK_TARGET_VERSION = "590.1.0.55.111"
                fun facebook() = arrayOf(Compatibility(packageName = FACEBOOK_PACKAGE, targets = listOf(AppTarget(version = FACEBOOK_TARGET_VERSION))))
            }
            """.trimIndent()
        )
        val adsDir = File(tempDir.toFile(), "patches/src/main/kotlin/app/morphe/patches/facebook/ads").apply { mkdirs() }
        File(adsDir, "HideAds.kt").writeText(
            """
            val hideAds = patch(name = "Hide sponsored posts", description = "Removes ads.") {
                compatibleWith(*AppCompatibilities.facebook())
            }
            """.trimIndent()
        )
        val coexistDir = File(tempDir.toFile(), "patches/src/main/kotlin/app/morphe/patches/facebook/coexist").apply { mkdirs() }
        File(coexistDir, "Coexist.kt").writeText(
            """
            val coexist = patch(name = "Install beside Meta apps", description = "Side by side for com.facebook.katana") {
                compatibleWith(*AppCompatibilities.facebook())
            }
            """.trimIndent()
        )

        val parser = MorpheParser()
        assertEquals(listOf("com.facebook.katana"), parser.detectAvailablePackages(tempDir.toFile()))
        assertEquals(listOf("590.1.0.55.111"), parser.extractTargetVersions(tempDir.toFile(), "com.facebook.katana"))
        val parsed = parser.parseDirectory(tempDir.toFile(), "com.facebook.katana")
        assertEquals(setOf("Hide sponsored posts", "Install beside Meta apps"), parsed.map { it.name }.toSet())
    }

    @Test
    fun `converter fails cleanly instead of bundling unported stubs when no hooks exist`(@TempDir tempDir: Path) {
        val inputDir = File(tempDir.toFile(), "in").apply { mkdirs() }
        val outputDir = File(tempDir.toFile(), "out").apply { mkdirs() }
        val patchDir = File(inputDir, "patches/src/main/kotlin/app/demo").apply { mkdirs() }
        File(patchDir, "StubOnly.kt").writeText(
            """
            package app.demo
            internal val compat = Compatibility(packageName = "com.example.stubonly")
            val stubPatch = resourcePatch(name = "Stub only", description = "Needs manual port") {
                execute { }
            }
            """.trimIndent()
        )

        val result = MorpheToNexFusionConverter(
            ConversionConfig(
                inputDir = inputDir,
                outputDir = outputDir,
                packageName = "com.example.stubonly",
                appName = "StubOnly",
                bundleName = "stubonly",
                patchVersion = "1.0.0",
            )
        ).convert()

        assertFalse(result.success)
        assertTrue(result.errors.any { it.contains("No patches could be ported with runtime hooks") })
    }
}
