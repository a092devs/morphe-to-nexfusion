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
        println("📥 Parsing Morphe patches...")
        var morphePatches = parser.parseDirectory(config.inputDir, config.packageName)
        if (config.includePatches.isNotEmpty()) {
            morphePatches = morphePatches.filter { p ->
                config.includePatches.any { inc -> p.name.contains(inc, ignoreCase = true) }
            }
        }
        if (config.excludePatches.isNotEmpty()) {
            morphePatches = morphePatches.filterNot { p ->
                config.excludePatches.any { exc -> p.name.contains(exc, ignoreCase = true) }
            }
        }
        println("  Found ${morphePatches.size} patches")

        if (morphePatches.isEmpty()) {
            return ConversionResult(
                success = false,
                errors = listOf("No patches found for package: ${config.packageName}")
            )
        }

        val upstreamExperimental = parser.extractExperimentalTargetVersions(config.inputDir, config.packageName) -
            config.pinnedSupportedVersions.toSet()
        val effectiveConfig = if (config.targetVersions.isEmpty()) {
            val detected = parser.extractTargetVersions(config.inputDir, config.packageName)
            val merged = (detected + config.pinnedSupportedVersions).distinct()
            if (merged.isNotEmpty()) {
                println("  Auto-detected target versions: ${merged.joinToString(", ")}")
                config.copy(targetVersions = merged, experimentalVersions = upstreamExperimental)
            } else {
                config.copy(experimentalVersions = upstreamExperimental)
            }
        } else {
            val merged = (config.targetVersions + config.pinnedSupportedVersions).distinct()
            config.copy(targetVersions = merged, experimentalVersions = upstreamExperimental)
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
        var result = builder.build(workingPatches)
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
            result = builder.build(workingPatches)
        }
        if (!result.success && builder.lastErrorOutput.contains("compileReleaseKotlin")) {
            println("  ⚠️ Self-heal failed, reverting remaining failing AI patches to safe stubs...")
            for (i in workingPatches.indices) {
                if (workingPatches[i].aiPorted && builder.lastErrorOutput.contains("${workingPatches[i].name}.kt")) {
                    workingPatches[i] = basePatches[i]
                }
            }
            result = builder.build(workingPatches)
        }

        if (result.success) {
            val detHooked = workingPatches.filter { it.hasRuntimeHook && !it.aiPorted }
            val aiHooked = workingPatches.filter { it.hasRuntimeHook && it.aiPorted }
            val manualPairs = workingPatches.zip(morphePatches).filter { (nx, _) -> !nx.hasRuntimeHook }
            val report = buildString {
                appendLine("### Conversion Report")
                appendLine("- **Total patches:** ${workingPatches.size}")
                appendLine("- **Deterministic runtime hooks:** ${detHooked.size}")
                appendLine("- **AI-ported runtime hooks:** ${aiHooked.size}")
                appendLine("- **Stubbed (needs manual porting):** ${manualPairs.size}")
                if (manualPairs.isNotEmpty()) {
                    appendLine()
                    appendLine("Patches requiring manual runtime porting:")
                    manualPairs.forEach { (nx, mp) ->
                        val kind = if (mp.isResourcePatch) "resourcePatch" else "bytecodePatch"
                        appendLine("- [${kind}] **${mp.name}**: ${nx.description.ifBlank { nx.name }}")
                    }
                }
            }
            java.io.File(effectiveConfig.outputDir, "conversion-report.md").writeText(report)
        }

        return result
    }
}