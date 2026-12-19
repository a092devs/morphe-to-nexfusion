package io.github.a092devs.morphe2nexfusion.builder

import io.github.a092devs.morphe2nexfusion.model.ConversionConfig
import io.github.a092devs.morphe2nexfusion.model.ConversionResult
import io.github.a092devs.morphe2nexfusion.model.NexFusionPatch
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Builds the NexFusion bundle Gradle project and compiles the .nxb bundle */
class BundleBuilder(private val config: ConversionConfig) {

    var lastErrorOutput: String = ""
        private set

    private fun safePackageSuffix(): String {
        val cleaned = config.bundleName.lowercase().replace(Regex("[^a-z0-9]"), "")
        return if (cleaned.isEmpty() || cleaned[0].isDigit()) "b$cleaned" else cleaned
    }

    fun build(patches: List<NexFusionPatch>): ConversionResult {
        val bundleDir = File(config.outputDir, config.bundleName)
        bundleDir.deleteRecursively()
        bundleDir.mkdirs()

        try {
            generateGradleProperties(bundleDir)
            generateVersionCatalog(bundleDir)
            generateSettingsGradle(bundleDir)
            generateBuildGradle(bundleDir)
            generateBundleEntry(bundleDir, patches)
            generatePatchFiles(bundleDir, patches)

            val gradleResult = runGradleBuild(bundleDir)
            if (!gradleResult) {
                return ConversionResult(success = false, errors = listOf("Gradle build failed"))
            }

            val outputBundle = findOutputBundle(bundleDir)
                ?: return ConversionResult(success = false, errors = listOf("Output .nxb bundle not found"))

            val finalBundle = File(config.outputDir, "${config.bundleName}.nxb")
            Files.copy(outputBundle.toPath(), finalBundle.toPath(), StandardCopyOption.REPLACE_EXISTING)

            return ConversionResult(
                success = true,
                bundlePath = finalBundle.absolutePath,
                patchCount = patches.size
            )
        } catch (e: Exception) {
            return ConversionResult(success = false, errors = listOf(e.message ?: "Unknown error"))
        }
    }

    private fun generateGradleProperties(dir: File) {
        File(dir, "gradle.properties").writeText("patcherApiVersion=1\n")
    }

    private fun generateVersionCatalog(dir: File) {
        val gradleDir = File(dir, "gradle").apply { mkdirs() }
        File(gradleDir, "libs.versions.toml").writeText("""
            [versions]
            patcher = "2.1.2"
            nexfusionBuildLogic = "1.0.0"
            agp = "9.5.3"
            dexkit = "2.3.0"
            gson = "2.15.0"
            kotlinxCoroutinesAndroid = "1.11.0"
            annotation = "1.9.1"

            [libraries]
            nexfusion-patcher = { group = "io.github.a092devs.nexfusion", name = "patcher", version.ref = "patcher" }
            dexkit = { group = "org.luckypray", name = "dexkit", version.ref = "dexkit" }
            gson = { group = "com.google.code.gson", name = "gson", version.ref = "gson" }
            kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "kotlinxCoroutinesAndroid" }
            annotation = { group = "androidx.annotation", name = "annotation", version.ref = "annotation" }

            [plugins]
            nexfusion-bundle = { id = "nexfusion.bundle", version.ref = "nexfusionBuildLogic" }
            android-application = { id = "com.android.application", version.ref = "agp" }
        """.trimIndent())
    }

    private fun generateSettingsGradle(dir: File) {
        File(dir, "settings.gradle.kts").writeText("""
            pluginManagement {
                repositories {
                    maven(url = "https://raw.githubusercontent.com/a092devs/NexFusion/maven")
                    google {
                        content {
                            includeGroupByRegex("com\\.android.*")
                            includeGroupByRegex("com\\.google.*")
                            includeGroupByRegex("androidx.*")
                        }
                    }
                    mavenCentral()
                    gradlePluginPortal()
                }
            }

            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    maven(url = "https://raw.githubusercontent.com/a092devs/NexFusion/maven")
                    google()
                    mavenCentral()
                    maven(url = "https://api.xposed.info") {
                        content {
                            includeGroup("de.robv.android.xposed")
                        }
                    }
                }
            }

            plugins {
                id("com.android.settings") version "9.2.1"
            }

            android {
                compileSdk = 37
                minSdk = 27
            }

            rootProject.name = "${config.bundleName}"
            include(":bundle")
        """.trimIndent())
    }

    private fun safeResourcePackageId(): String {
        val id = 0x50 + ((config.packageName.hashCode() and 0x7fffffff) % 0x2e) // 0x50..0x7d, avoiding 0x4e/0x4f
        return "0x${id.toString(16)}"
    }

    private fun generateBuildGradle(dir: File) {
        val bundleDir = File(dir, "bundle").apply { mkdirs() }
        val pkg = "io.github.a092devs.nexfusion.bundle.${safePackageSuffix()}"

        File(bundleDir, "build.gradle.kts").writeText("""
            import org.gradle.api.tasks.compile.JavaCompile

            plugins {
                alias(libs.plugins.nexfusion.bundle)
            }

            android {
                namespace = "$pkg"

                lint {
                    abortOnError = false
                }

                defaultConfig {
                    applicationId = "$pkg"
                    versionCode = 1
                    versionName = "${config.patchVersion}"
                }

                packaging {
                    resources {
                        excludes += listOf("META-INF/**", "kotlin/**")
                    }
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
            }

            nexfusionBundle {
                entry = "$pkg.BundleEntry"
                author = "morphe-to-nexfusion"
                descriptionResource = "bundle_description"
                resourcePackageId = ${safeResourcePackageId()}
                compatibilitySeries = "3.6"
                minManagerVersion = ""
            }

            dependencies {
                compileOnly(libs.nexfusion.patcher)
                compileOnly(libs.annotation)
                compileOnly(libs.dexkit)
                implementation(libs.gson)
                implementation(libs.kotlinx.coroutines.android)
                runtimeOnly(libs.dexkit)
            }

            tasks.withType<JavaCompile>().configureEach {
                options.encoding = "UTF-8"
            }
        """.trimIndent())
    }

    private fun generateBundleEntry(dir: File, patches: List<NexFusionPatch>) {
        val bundleDir = File(dir, "bundle")
        val packageName = "io.github.a092devs.nexfusion.bundle.${safePackageSuffix()}"
        val srcDir = File(bundleDir, "src/main/kotlin/${packageName.replace(".", "/")}").apply { mkdirs() }

        val manifestFile = File(bundleDir, "src/main/AndroidManifest.xml")
        manifestFile.parentFile.mkdirs()
        manifestFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">

                <application
                    android:hasCode="true"
                    android:label="@string/app_name">
                    <meta-data
                        android:name="nexfusion.bundle.entry"
                        android:value="${'$'}{nexfusionBundleEntry}" />
                    <meta-data
                        android:name="nexfusion.bundle.apiVersion"
                        android:value="${'$'}{nexfusionPatcherApiVersion}" />
                    <meta-data
                        android:name="nexfusion.bundle.author"
                        android:value="${'$'}{nexfusionBundleAuthor}" />
                    <meta-data
                        android:name="nexfusion.bundle.description"
                        android:value="${'$'}{nexfusionBundleDescription}" />
                    <meta-data
                        android:name="nexfusion.bundle.compatibilitySeries"
                        android:value="${'$'}{nexfusionCompatibilitySeries}" />
                    <meta-data
                        android:name="nexfusion.bundle.minManagerVersion"
                        android:value="${'$'}{nexfusionMinManagerVersion}" />
                    <meta-data
                        android:name="nexfusion.bundle.maxManagerVersion"
                        android:value="${'$'}{nexfusionMaxManagerVersion}" />
                </application>
            </manifest>
            """.trimIndent()
        )

        val resDir = File(bundleDir, "src/main/res/values").apply { mkdirs() }
        File(resDir, "strings.xml").writeText("""
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <string name="app_name">${config.appName} (Morphe2Nxb)</string>
                <string name="bundle_description">Converted from Morphe patches for ${config.appName} (${config.patchVersion})</string>
            </resources>
        """.trimIndent())

        val patchImports = patches.joinToString("\n") { "import $packageName.patches.${it.name}" }
        val patchArray = patches.joinToString(",\n                ") { it.name }

        val targets = config.targetVersions.map { version ->
            val isExp = version in config.experimentalVersions
            "AppTarget(\"$version\", experimental = $isExp)"
        }.joinToString(",\n                ")

        File(srcDir, "BundleEntry.kt").writeText("""
            package $packageName

            import io.github.a092devs.nexfusion.AppPatchInfo
            import io.github.a092devs.nexfusion.AppTarget
            import io.github.a092devs.nexfusion.PatchBundle
            $patchImports

            class BundleEntry : PatchBundle {
                override val apps: List<AppPatchInfo> = listOf(
                    AppPatchInfo(
                        appName = "${config.appName}",
                        packageName = "${config.packageName}",
                        patches = arrayOf(
                            $patchArray
                        ),
                        targets = listOf(
                            $targets
                        ),
                    )
                )
            }
        """.trimIndent())
    }

    private fun generatePatchFiles(dir: File, patches: List<NexFusionPatch>) {
        val bundleDir = File(dir, "bundle")
        val packageName = "io.github.a092devs.nexfusion.bundle.${safePackageSuffix()}"
        val patchesDir = File(bundleDir, "src/main/kotlin/${packageName.replace(".", "/")}/patches").apply { mkdirs() }

        for (patch in patches) {
            val importLines = patch.imports.joinToString("\n") { imp ->
                if (imp.startsWith("import ")) imp else "import $imp"
            }
            File(patchesDir, "${patch.name}.kt").writeText(
                "package $packageName.patches\n\n$importLines\n\n${patch.hookCode}\n"
            )
        }
    }

    private fun copyGradleWrapper(targetDir: File) {
        val wrapperJarSource = listOf(
            File("gradle/wrapper/gradle-wrapper.jar"),
            File("../gradle/wrapper/gradle-wrapper.jar"),
        ).firstOrNull { it.exists() }

        val targetWrapperDir = File(targetDir, "gradle/wrapper").apply { mkdirs() }
        if (wrapperJarSource != null) {
            Files.copy(
                wrapperJarSource.toPath(),
                File(targetWrapperDir, "gradle-wrapper.jar").toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
        for (scriptName in listOf("gradlew", "gradlew.bat")) {
            val src = listOf(File(scriptName), File("../$scriptName")).firstOrNull { it.exists() }
            if (src != null) {
                val dst = File(targetDir, scriptName)
                Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                if (scriptName == "gradlew") dst.setExecutable(true)
            }
        }
        File(targetWrapperDir, "gradle-wrapper.properties").writeText("""
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            distributionUrl=https\://services.gradle.org/distributions/gradle-9.5.0-bin.zip
            networkTimeout=10000
            validateDistributionUrl=true
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
        """.trimIndent())
    }

    private fun runGradleBuild(dir: File): Boolean {
        copyGradleWrapper(dir)
        if (System.getenv("ANDROID_HOME").isNullOrBlank() && System.getenv("ANDROID_SDK_ROOT").isNullOrBlank()) {
            val localAppData = System.getenv("LOCALAPPDATA")
            val defaultSdk = localAppData?.let { File(it, "Android/Sdk") }?.takeIf { it.exists() }
            if (defaultSdk != null) {
                File(dir, "local.properties").writeText("sdk.dir=${defaultSdk.absolutePath.replace("\\", "\\\\")}\n")
            }
        }
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val cmd = if (isWin) File(dir, "gradlew.bat").absolutePath else File(dir, "gradlew").absolutePath

        val process = ProcessBuilder(
            cmd,
            ":bundle:assembleBundle",
            "--no-daemon",
            "-Dorg.gradle.jvmargs=-Xmx2g"
        ).directory(dir).redirectErrorStream(true).start()

        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode != 0 && (!output.contains("BUILD SUCCESSFUL") || findOutputBundle(dir) == null)) {
            lastErrorOutput = output
            System.err.println("Gradle build failed (exit $exitCode):")
            System.err.println(output)
            return false
        }
        lastErrorOutput = ""
        return true
    }

    private fun findOutputBundle(dir: File): File? {
        return File(dir, "bundle/build/outputs/bundle")
            .walkTopDown()
            .firstOrNull { it.isFile && it.name.endsWith(".nxb") }
    }
}