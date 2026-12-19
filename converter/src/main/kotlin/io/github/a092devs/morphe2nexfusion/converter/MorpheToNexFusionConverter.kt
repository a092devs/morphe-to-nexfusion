package io.github.a092devs.morphe2nexfusion.converter

import io.github.a092devs.morphe2nexfusion.builder.BundleBuilder
import io.github.a092devs.morphe2nexfusion.generator.NexFusionGenerator
import io.github.a092devs.morphe2nexfusion.model.ConversionConfig
import io.github.a092devs.morphe2nexfusion.model.ConversionResult
import io.github.a092devs.morphe2nexfusion.parser.MorpheParser

/** Main converter orchestrator */
class MorpheToNexFusionConverter(private val config: ConversionConfig) {

    private val parser = MorpheParser()
    private val generator = NexFusionGenerator()
    private val builder = BundleBuilder(config)

    fun convert(): ConversionResult {
        val resolvedPackage = if (config.packageName.isBlank()) {
            val detected = parser.detectAvailablePackages(config.inputDir)
            when {
                detected.size == 1 -> {
                    println("  Auto-detected target package: ${detected.single()}")
                    detected.single()
                }
                detected.size > 1 -> {
                    return ConversionResult(
                        success = false,
                        errors = listOf("Multiple apps found in repo (${detected.joinToString(", ")}). Please specify Target App Package Name.")
                    )
                }
                else -> {
                    return ConversionResult(
                        success = false,
                        errors = listOf("No target package found in repo. Please specify Target App Package Name.")
                    )
                }
            }
        } else {
            config.packageName
        }

        val workingConfig = if (resolvedPackage == config.packageName) config else config.copy(packageName = resolvedPackage)

        println("📥 Parsing Morphe patches...")
        var morphePatches = parser.parseDirectory(workingConfig.inputDir, workingConfig.packageName)
        if (workingConfig.includePatches.isNotEmpty()) {
            morphePatches = morphePatches.filter { p ->
                workingConfig.includePatches.any { inc -> p.name.contains(inc, ignoreCase = true) }
            }
        }
        if (workingConfig.excludePatches.isNotEmpty()) {
            morphePatches = morphePatches.filterNot { p ->
                workingConfig.excludePatches.any { exc -> p.name.contains(exc, ignoreCase = true) }
            }
        }
        println("  Found ${morphePatches.size} patches")

        if (morphePatches.isEmpty()) {
            return ConversionResult(
                success = false,
                errors = listOf("No patches found for package: ${workingConfig.packageName}")
            )
        }

        val upstreamExperimental = parser.extractExperimentalTargetVersions(workingConfig.inputDir, workingConfig.packageName) -
            workingConfig.pinnedSupportedVersions.toSet()
        val effectiveConfig = if (workingConfig.targetVersions.isEmpty()) {
            val detected = parser.extractTargetVersions(workingConfig.inputDir, workingConfig.packageName)
            val merged = (detected + workingConfig.pinnedSupportedVersions).distinct()
            if (merged.isNotEmpty()) {
                println("  Auto-detected target versions: ${merged.joinToString(", ")}")
                workingConfig.copy(targetVersions = merged, experimentalVersions = upstreamExperimental)
            } else {
                workingConfig.copy(experimentalVersions = upstreamExperimental)
            }
        } else {
            val merged = (workingConfig.targetVersions + workingConfig.pinnedSupportedVersions).distinct()
            workingConfig.copy(targetVersions = merged, experimentalVersions = upstreamExperimental)
        }

        println("🔄 Converting to NexFusion format...")
        val basePatches = generator.convert(morphePatches)
        val aiPorter = AiPorter()
        val workingPatches = basePatches.toMutableList()
        if (aiPorter.isEnabled) {
            println("🤖 AI-assisted porting enabled (multi-provider fallback)...")
            for (i in workingPatches.indices) {
                if (!workingPatches[i].hasRuntimeHook) {
                    println("  Porting '${morphePatches[i].name}'...")
                    aiPorter.portPatch(morphePatches[i], workingPatches[i])?.let { ported ->
                        workingPatches[i] = ported
                    }
                }
            }
        }
        println("  Prepared ${workingPatches.size} patches")

        println("🏗️ Building .nxb bundle...")
        val builder = BundleBuilder(effectiveConfig)
        var portedPatches = workingPatches.filter { it.hasRuntimeHook }
        if (portedPatches.isEmpty()) {
            return ConversionResult(
                success = false,
                errors = listOf("No patches could be ported with runtime hooks (${workingPatches.size} total patches require manual porting).")
            )
        }
        println("  Including ${portedPatches.size} ported patches in .nxb bundle (excluding ${workingPatches.size - portedPatches.size} unported stubs)")
        var result = builder.build(portedPatches)
        for (attempt in 1..2) {
            if (result.success || !builder.lastErrorOutput.contains("compileReleaseKotlin")) break
            val failedNames = workingPatches.filter { p ->
                p.aiPorted && builder.lastErrorOutput.contains("${p.name}.kt")
            }.map { it.name }.toSet()
            if (failedNames.isEmpty()) break
            println("  ⚠️ Compile error in AI-ported patches (${failedNames.joinToString()}), attempting self-heal #$attempt...")
            for (i in workingPatches.indices) {
                val p = workingPatches[i]
                if (p.name in failedNames) {
                    val healed = aiPorter.fixCompileError(
                        p,
                        builder.lastErrorOutput.takeLast(2500),
                        rotateModel = (attempt > 1),
                    )
                    if (healed != null) workingPatches[i] = healed
                }
            }
            portedPatches = workingPatches.filter { it.hasRuntimeHook }
            result = builder.build(portedPatches)
        }
        if (!result.success && builder.lastErrorOutput.contains("compileReleaseKotlin")) {
            println("  ⚠️ Self-heal failed, excluding remaining failing AI patches from bundle...")
            for (i in workingPatches.indices) {
                if (workingPatches[i].aiPorted && builder.lastErrorOutput.contains("${workingPatches[i].name}.kt")) {
                    workingPatches[i] = basePatches[i]
                }
            }
            portedPatches = workingPatches.filter { it.hasRuntimeHook }
            if (portedPatches.isEmpty()) {
                return ConversionResult(
                    success = false,
                    errors = listOf("All AI-ported patches failed compilation; no ported patches remain to bundle.")
                )
            }
            result = builder.build(portedPatches)
        }

        if (result.success) {
            val detHooked = workingPatches.zip(morphePatches).filter { (nx, _) -> nx.hasRuntimeHook && !nx.aiPorted }
            val aiHooked = workingPatches.zip(morphePatches).filter { (nx, _) -> nx.hasRuntimeHook && nx.aiPorted }
            val manualPairs = workingPatches.zip(morphePatches).filter { (nx, _) -> !nx.hasRuntimeHook }
            val report = buildString {
                appendLine("### Conversion Report")
                appendLine("- **Total patches in source:** ${workingPatches.size}")
                appendLine("- **Included in bundle (deterministic):** ${detHooked.size}")
                appendLine("- **Included in bundle (AI-ported):** ${aiHooked.size}")
                appendLine("- **Excluded (not ported):** ${manualPairs.size}")
                val allPorted = detHooked + aiHooked
                if (allPorted.isNotEmpty()) {
                    appendLine()
                    appendLine("**Ported patches in bundle (${allPorted.size}):**")
                    detHooked.forEach { (_, mp) -> appendLine("- ✅ **${mp.name}** *(deterministic)*") }
                    aiHooked.forEach { (_, mp) -> appendLine("- 🤖 **${mp.name}** *(AI-ported)*") }
                }
                if (manualPairs.isNotEmpty()) {
                    appendLine()
                    appendLine("<details>")
                    appendLine("<summary>Excluded unported patches (${manualPairs.size})</summary>")
                    appendLine()
                    manualPairs.forEach { (nx, mp) ->
                        val kind = if (mp.isResourcePatch) "resourcePatch" else "bytecodePatch"
                        appendLine("- ⚠️ **${mp.name}** *([$kind] ${nx.description.ifBlank { mp.name }})*")
                    }
                    appendLine("</details>")
                }
            }
            java.io.File(effectiveConfig.outputDir, "conversion-report.md").writeText(report)
        }

        return result
    }
}