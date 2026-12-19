package io.github.a092devs.morphe2nexfusion.generator

import io.github.a092devs.morphe2nexfusion.model.MorphePatch
import io.github.a092devs.morphe2nexfusion.model.NexFusionPatch

/** Converts Morphe patches to compilable NexFusion runtime hook patches */
class NexFusionGenerator {

    fun convert(patches: List<MorphePatch>): List<NexFusionPatch> {
        val usedNames = HashSet<String>()
        return patches.map { patch ->
            val base = toCamelCase(patch.name)
            var unique = base
            var idx = 2
            while (!usedNames.add(unique)) {
                unique = "${base}$idx"
                idx++
            }
            convertPatch(patch, unique)
        }
    }

    private fun convertPatch(morphe: MorphePatch, symbolName: String): NexFusionPatch {
        val imports = linkedSetOf("io.github.a092devs.nexfusion.patch")
        val safeName = escapeKotlinString(morphe.name)
        val shortDesc = summarizeDescription(morphe.description)
        val safeDesc = escapeKotlinString(shortDesc)
        val topLevelDecls = StringBuilder()
        val bodyCode = StringBuilder()

        var fpCounter = 0
        for (hook in morphe.hooks) {
            when (hook.hookType) {
                "hide_composable" -> {
                    imports.add("io.github.a092devs.nexfusion.PatcherLog")
                    imports.add("io.github.a092devs.nexfusion.compat.XC_MethodHook")
                    imports.add("io.github.a092devs.nexfusion.compat.XposedBridge")
                    imports.add("io.github.a092devs.nexfusion.morphe.findMethodListDirect")
                    imports.add("org.luckypray.dexkit.query.enums.StringMatchType")

                    for (comp in hook.composables) {
                        val listProp = "${symbolName.replaceFirstChar { it.lowercase() }}Comp${fpCounter++}"
                        val compEsc = escapeKotlinString(comp.name)
                        topLevelDecls.appendLine("private val $listProp = findMethodListDirect {")
                        topLevelDecls.appendLine("    val byName = findMethod {")
                        topLevelDecls.appendLine("        matcher {")
                        topLevelDecls.appendLine("            name = \"$compEsc\"")
                        if (comp.paramCount != null) {
                            topLevelDecls.appendLine("            paramCount = ${comp.paramCount}")
                        }
                        topLevelDecls.appendLine("            returnType = \"void\"")
                        topLevelDecls.appendLine("        }")
                        topLevelDecls.appendLine("    }")
                        topLevelDecls.appendLine("    if (byName.isNotEmpty()) byName else findMethod {")
                        topLevelDecls.appendLine("        matcher {")
                        topLevelDecls.appendLine("            usingStrings(listOf(\"$compEsc\"), StringMatchType.Contains)")
                        if (comp.paramCount != null) {
                            topLevelDecls.appendLine("            paramCount = ${comp.paramCount}")
                        }
                        topLevelDecls.appendLine("            returnType = \"void\"")
                        topLevelDecls.appendLine("        }")
                        topLevelDecls.appendLine("    }")
                        topLevelDecls.appendLine("}")
                        topLevelDecls.appendLine()

                        bodyCode.appendLine("    runCatching {")
                        bodyCode.appendLine("        ::$listProp.dexMethodList.forEach { md ->")
                        bodyCode.appendLine("            runCatching { md.getMethodInstance(classLoader) }.getOrNull()?.let { m ->")
                        bodyCode.appendLine("                XposedBridge.hookMethod(m, object : XC_MethodHook() {")
                        bodyCode.appendLine("                    override fun beforeHookedMethod(param: MethodHookParam) {")
                        bodyCode.appendLine("                        param.result = null")
                        bodyCode.appendLine("                    }")
                        bodyCode.appendLine("                })")
                        bodyCode.appendLine("            }")
                        bodyCode.appendLine("        }")
                        bodyCode.appendLine("    }.onFailure { PatcherLog.info(it) { \"$safeName: $compEsc hook skipped\" } }")
                    }
                }

                "return_const", "return_void" -> {
                    val fp = hook.fingerprint ?: continue
                    if (fp.strings.isEmpty() && fp.methodName.isEmpty()) continue
                    imports.add("io.github.a092devs.nexfusion.PatcherLog")
                    imports.add("io.github.a092devs.nexfusion.hookMethod")
                    imports.add("io.github.a092devs.nexfusion.morphe.findMethodDirect")
                    if (fp.strings.isNotEmpty()) {
                        imports.add("org.luckypray.dexkit.query.enums.StringMatchType")
                    }

                    val fpProp = "${symbolName.replaceFirstChar { it.lowercase() }}Method${fpCounter++}"
                    topLevelDecls.appendLine("private val $fpProp = findMethodDirect {")
                    topLevelDecls.appendLine("    findMethod {")
                    topLevelDecls.appendLine("        matcher {")
                    if (fp.methodName.isNotEmpty() && fp.methodName != "method") {
                        topLevelDecls.appendLine("            name = \"${escapeKotlinString(fp.methodName)}\"")
                    }
                    if (fp.returnType.isNotEmpty()) {
                        val rt = when (fp.returnType) {
                            "V" -> "void"
                            "Z" -> "boolean"
                            "I" -> "int"
                            "J" -> "long"
                            else -> fp.returnType
                        }
                        topLevelDecls.appendLine("            returnType = \"$rt\"")
                    }
                    if (fp.strings.isNotEmpty()) {
                        val strList = fp.strings.joinToString(", ") { "\"${escapeKotlinString(it)}\"" }
                        topLevelDecls.appendLine("            usingStrings(listOf($strList), StringMatchType.Contains)")
                    }
                    topLevelDecls.appendLine("        }")
                    topLevelDecls.appendLine("    }.first()")
                    topLevelDecls.appendLine("}")
                    topLevelDecls.appendLine()

                    bodyCode.appendLine("    runCatching {")
                    bodyCode.appendLine("        ::$fpProp.hookMethod {")
                    when (hook.hookType) {
                        "return_const" -> {
                            bodyCode.appendLine("            before { it.result = ${hook.returnConst ?: "null"} }")
                        }
                        "return_void" -> {
                            bodyCode.appendLine("            before { it.result = null }")
                        }
                    }
                    bodyCode.appendLine("        }")
                    bodyCode.appendLine("    }.onFailure { PatcherLog.info(it) { \"$safeName: ${fp.name} hook skipped\" } }")
                }
            }
        }

        val hasHook = bodyCode.isNotEmpty()
        if (!hasHook) {
            imports.add("io.github.a092devs.nexfusion.PatcherLog")
            bodyCode.appendLine("    PatcherLog.info { \"$safeName: active for ${morphe.packageName}\" }")
        }

        val hookCode = buildString {
            if (topLevelDecls.isNotEmpty()) {
                append(topLevelDecls.toString())
            }
            appendLine("val $symbolName = patch(")
            appendLine("    name = \"$safeName\",")
            appendLine("    description = \"$safeDesc\",")
            appendLine("    use = ${morphe.isEnabledByDefault},")
            appendLine(") {")
            append(bodyCode.toString())
            append("}")
        }

        return NexFusionPatch(
            name = symbolName,
            description = shortDesc,
            use = morphe.isEnabledByDefault,
            dependencies = morphe.dependencies,
            preferences = morphe.preferences.map { it.key },
            hookCode = hookCode,
            imports = imports.toList().sorted(),
            hasRuntimeHook = hasHook,
            aiPorted = false,
        )
    }

    private fun summarizeDescription(raw: String): String {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (cleaned.length <= 140) return cleaned
        val firstSentenceEnd = cleaned.indexOf('.').takeIf { it in 20..140 }
        return if (firstSentenceEnd != null) {
            cleaned.substring(0, firstSentenceEnd + 1)
        } else {
            cleaned.take(137).trimEnd() + "..."
        }
    }

    private fun escapeKotlinString(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", " ")
            .replace("\r", "")
            .replace("$", "\\$")
    }

    private fun toCamelCase(str: String): String {
        val cleaned = str.split(Regex("[^A-Za-z0-9]+"))
            .filter { it.isNotBlank() }
            .joinToString("") { part ->
                part.lowercase().replaceFirstChar { it.uppercase() }
            }
        return if (cleaned.isEmpty() || cleaned[0].isDigit()) "Patch$cleaned" else cleaned
    }
}