package io.github.a092devs.morphe2nexfusion.model

import java.io.File

data class ConversionConfig(
    val inputDir: File,
    val outputDir: File,
    val appName: String,
    val packageName: String,
    val patchVersion: String,
    val targetVersions: List<String> = emptyList(),
    val experimentalVersions: Set<String> = emptySet(),
    val pinnedSupportedVersions: List<String> = emptyList(),
    val includePatches: List<String> = emptyList(),
    val excludePatches: List<String> = emptyList(),
    val appIconColor: Int? = null,
    val bundleName: String,
)

data class ConversionResult(
    val success: Boolean,
    val bundlePath: String = "",
    val patchCount: Int = 0,
    val errors: List<String> = emptyList(),
)

/** Represents a parsed Morphe patch */
data class MorphePatch(
    val name: String,
    val description: String,
    val category: String,
    val packageName: String,
    val dependencies: List<String> = emptyList(),
    val fingerprints: List<MorpheFingerprint> = emptyList(),
    val preferences: List<MorphePreference> = emptyList(),
    val hooks: List<MorpheHook> = emptyList(),
    val extensionClass: String? = null,
    val isEnabledByDefault: Boolean = false,
    val isResourcePatch: Boolean = false,
    val sourceCode: String = "",
    val extensionSources: List<String> = emptyList(),
)

data class MorpheFingerprint(
    val name: String,
    val className: String = "",
    val methodName: String = "",
    val returnType: String = "",
    val parameters: List<String> = emptyList(),
    val strings: List<String> = emptyList(),
    val filters: List<String> = emptyList(),
)

data class MorpheComposableTarget(
    val name: String,
    val paramCount: Int? = null,
)

data class MorphePreference(
    val key: String,
    val titleKey: String?,
    val summary: Boolean,
    val type: String, // SwitchPreference, etc.
)

data class MorpheHook(
    val targetClass: String,
    val targetMethod: String,
    val hookType: String, // return_const, return_void, hide_composable, log_only
    val code: String,
    val fingerprint: MorpheFingerprint? = null,
    val returnConst: String? = null,
    val composables: List<MorpheComposableTarget> = emptyList(),
)

/** Represents a generated NexFusion patch */
data class NexFusionPatch(
    val name: String,
    val description: String,
    val use: Boolean = false,
    val dependencies: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val hookCode: String,
    val imports: List<String> = emptyList(),
    val hasRuntimeHook: Boolean = false,
    val aiPorted: Boolean = false,
)

/** App target version info */
data class AppTarget(
    val version: String,
    val experimental: Boolean = false,
)