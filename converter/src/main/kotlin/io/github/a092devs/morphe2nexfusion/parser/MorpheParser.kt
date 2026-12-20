package io.github.a092devs.morphe2nexfusion.parser

import io.github.a092devs.morphe2nexfusion.model.MorpheComposableTarget
import io.github.a092devs.morphe2nexfusion.model.MorpheFingerprint
import io.github.a092devs.morphe2nexfusion.model.MorpheHook
import io.github.a092devs.morphe2nexfusion.model.MorphePatch
import io.github.a092devs.morphe2nexfusion.model.MorphePreference
import java.io.File
import java.util.regex.Pattern

/** Parses Morphe patch Kotlin files to extract patch metadata */
class MorpheParser {

    private val patchDeclPattern = Pattern.compile(
        """val\s+(\w+)(?:\s*:\s*[\w<>?,.\s]+)?\s*=\s*(bytecodePatch|resourcePatch|patch)\s*\("""
    )
    private val nameArgPattern = Pattern.compile("""name\s*=\s*"([^"]+)"""")
    private val descArgPattern = Pattern.compile("""description\s*=\s*"([^"]+)"""")

    private val dependsOnPattern = Pattern.compile("""dependsOn\s*\(\s*([^)]+)\s*\)""", Pattern.DOTALL)
    private val compatibleWithPattern = Pattern.compile("""compatibleWith\s*\(\s*([^)]+)\s*\)""")
    private val extensionClassPattern = Pattern.compile("""private\s+const\s+val\s+EXTENSION_CLASS\s*=\s*"([^"]+)"""")
    private val fingerprintPattern = Pattern.compile(
        """(\w+Fingerprint)\.(\w+)\s*(?:\[(\d+)\])?\s*\.\s*(method|instructionMatches)""",
        Pattern.DOTALL
    )
    private val preferencePattern = Pattern.compile(
        """SwitchPreference\s*\(\s*"([^"]+)"\s*(?:,\s*titleKey\s*=\s*"([^"]+)")?\s*(?:,\s*summary\s*=\s*(true|false))?""",
        Pattern.DOTALL
    )

    fun parseDirectory(rootDir: File, targetPackage: String): List<MorphePatch> {
        val patches = mutableListOf<MorphePatch>()

        // Find all patch files for the target package
        val patchFiles = findPatchFiles(rootDir, targetPackage)

        // Collect all Fingerprint(...) definitions across the app's Kotlin files
        val allFingerprints = mutableMapOf<String, MorpheFingerprint>()
        for (file in patchFiles) {
            extractFingerprintDefinitions(file.readText()).forEach { fp ->
                allFingerprints[fp.name] = fp
            }
        }

        val extensionFiles = File(rootDir, "extensions").takeIf { it.exists() }
            ?.walkTopDown()
            ?.filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            ?.toList()
            .orEmpty()

        for (file in patchFiles) {
            val content = file.readText()
            patches.addAll(parsePatchFile(file, content, targetPackage, allFingerprints, extensionFiles))
        }

        return patches.distinctBy { it.name }
    }

    fun detectAvailablePackages(rootDir: File): List<String> {
        val patchesDir = File(rootDir, "patches/src/main/kotlin")
        if (!patchesDir.exists()) return emptyList()
        val found = LinkedHashSet<String>()
        val pkgAssignPat = Pattern.compile(
            """(?:packageName\s*=\s*|\w*PACKAGE\w*\s*=\s*|compatibleWith\s*\(\s*)"([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)""""
        )
        patchesDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val m = pkgAssignPat.matcher(file.readText())
                while (m.find()) {
                    val pkg = m.group(1).trim()
                    if (pkg.isNotEmpty() &&
                        !pkg.startsWith("app.morphe.") &&
                        !pkg.startsWith("app.hush") &&
                        !pkg.startsWith("com.android.") &&
                        !pkg.startsWith("android.") &&
                        !pkg.startsWith("java.") &&
                        !pkg.startsWith("kotlin.") &&
                        !pkg.endsWith(".hush")
                    ) {
                        found.add(pkg)
                    }
                }
            }
        return found.toList()
    }

    fun extractTargetVersions(rootDir: File, targetPackage: String): List<String> {
        val patchesDir = File(rootDir, "patches/src/main/kotlin")
        val allKtFiles = if (patchesDir.exists()) {
            patchesDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        } else emptyList()

        // Collect string constants across the repo so AppTarget(version = SOME_CONST) resolves
        val stringConsts = HashMap<String, String>()
        val constPat = Pattern.compile("""(?:const\s+)?val\s+(\w+)\s*=\s*"([^"]+)"""")
        for (file in allKtFiles) {
            val cm = constPat.matcher(file.readText())
            while (cm.find()) {
                stringConsts[cm.group(1)] = cm.group(2)
            }
        }

        val searchFiles = (findPatchFiles(rootDir, targetPackage) +
            allKtFiles.filter { it.readText().contains("\"$targetPackage\"") }).distinct()
        val versions = LinkedHashSet<String>()
        val targetLitPattern = Pattern.compile("""AppTarget\s*\(\s*(?:version\s*=\s*)?"([^"]+)"""")
        val targetConstPattern = Pattern.compile("""AppTarget\s*\(\s*(?:version\s*=\s*)?([A-Z][A-Z0-9_]+)""")
        val compatTargetPattern = Pattern.compile("""compatibleWith\s*\([^)]*"$targetPackage"\s*\(([^)]+)\)""")
        val versionsListPattern = Pattern.compile("""val\s+\w*VERSIONS?\w*\s*=\s*(?:listOf|setOf|arrayOf)\s*\(([^)]+)\)""", Pattern.DOTALL)
        val compatBlockStartPat = Pattern.compile("""Compatibility\s*\(""")

        for (file in searchFiles) {
            val text = file.readText()
            // If file defines multiple Compatibility(...) blocks (e.g. AppCompatibilities.kt),
            // only scan the block(s) belonging to targetPackage.
            val compatMatches = mutableListOf<String>()
            val cbm = compatBlockStartPat.matcher(text)
            while (cbm.find()) {
                val block = extractBalancedParenContent(text, cbm.end() - 1) ?: continue
                if (block.contains("\"$targetPackage\"")) {
                    compatMatches.add(block)
                }
            }
            val scopedTexts = if (compatMatches.isNotEmpty()) compatMatches else listOf(text)
            for (scoped in scopedTexts) {
                val m = targetLitPattern.matcher(scoped)
                while (m.find()) {
                    val v = m.group(1).trim()
                    if (v.isNotEmpty() && v != "null") versions.add(v)
                }
                val tcm = targetConstPattern.matcher(scoped)
                while (tcm.find()) {
                    val resolved = stringConsts[tcm.group(1)]?.trim()
                    if (!resolved.isNullOrEmpty() && resolved != "null") versions.add(resolved)
                }
                val cm = compatTargetPattern.matcher(scoped)
                while (cm.find()) {
                    val inner = cm.group(1)
                    val q = Pattern.compile(""""([^"]+)"""").matcher(inner)
                    while (q.find()) {
                        val v = q.group(1).trim()
                        if (v.isNotEmpty()) versions.add(v)
                    }
                }
                val lm = versionsListPattern.matcher(scoped)
                while (lm.find()) {
                    val inner = lm.group(1)
                    val q = Pattern.compile(""""([^"]+)"""").matcher(inner)
                    while (q.find()) {
                        val v = q.group(1).trim()
                        if (v.isNotEmpty() && v != "null") versions.add(v)
                    }
                }
            }
        }
        return versions.toList()
    }

    fun extractExperimentalTargetVersions(rootDir: File, targetPackage: String): Set<String> {
        val patchFiles = findPatchFiles(rootDir, targetPackage)
        val experimental = LinkedHashSet<String>()
        val expPattern = Pattern.compile("""AppTarget\s*\(\s*(?:version\s*=\s*)?"([^"]+)"[^)]*(?:isExperimental|experimental)\s*=\s*true""")
        for (file in patchFiles) {
            val m = expPattern.matcher(file.readText())
            while (m.find()) {
                val v = m.group(1).trim()
                if (v.isNotEmpty() && v != "null") experimental.add(v)
            }
        }
        return experimental
    }

    private fun findPatchFiles(rootDir: File, targetPackage: String): List<File> {
        val patchesDir = File(rootDir, "patches/src/main/kotlin")
        if (!patchesDir.exists()) return emptyList()

        val allKtFiles = patchesDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

        // 1. Single-app repo: include all Kotlin files under patchesDir.
        val detectedPackages = detectAvailablePackages(rootDir)
        if (detectedPackages.size <= 1 && (detectedPackages.isEmpty() || detectedPackages.single() == targetPackage)) {
            return allKtFiles
        }

        val fileContents = allKtFiles.associateWith { it.readText() }

        // 2. Dynamically discover constants & Compatibility symbols/functions tied to targetPackage.
        val pkgSymbols = HashSet<String>()
        val constDeclPat = Pattern.compile("""(?:const\s+)?val\s+(\w+)\s*=\s*"([^"]+)"""")
        for ((_, text) in fileContents) {
            val cm = constDeclPat.matcher(text)
            while (cm.find()) {
                if (cm.group(2) == targetPackage) {
                    pkgSymbols.add(cm.group(1))
                }
            }
        }

        val compatSymbols = HashSet<String>()
        val compatDeclPat = Pattern.compile("""(?:val|fun)\s+(\w+)\s*(?:\([^)]*\))?(?:\s*:\s*[^=]+)?\s*=\s*""")
        val nextDeclPat = Pattern.compile("""\n\s*(?:(?:private|internal|public|protected)\s+)?(?:(?:val|var|fun|object|class)\s+\w+)""")
        for ((_, text) in fileContents) {
            val m = compatDeclPat.matcher(text)
            while (m.find()) {
                val sym = m.group(1)
                val afterEq = text.substring(m.end(), (m.end() + 1200).coerceAtMost(text.length))
                val openParen = afterEq.indexOf('(')
                val tail = if (openParen in 0..40) {
                    extractBalancedParenContent(afterEq, openParen)
                        ?: afterEq.substring(0, nextDeclPat.matcher(afterEq).let { if (it.find()) it.start() else afterEq.length })
                } else {
                    afterEq.substring(0, nextDeclPat.matcher(afterEq).let { if (it.find()) it.start() else afterEq.length })
                }
                if (tail.contains("\"$targetPackage\"") || pkgSymbols.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(tail) }) {
                    compatSymbols.add(sym)
                }
            }
        }

        // 3. Collect any directory whose patch files call compatibleWith(...) with targetPackage or its Compatibility symbols.
        val matchedDirs = LinkedHashSet<File>()
        val compatCallPat = Pattern.compile("""compatibleWith\s*\(([^)]+)\)""")
        for ((file, text) in fileContents) {
            val m = compatCallPat.matcher(text)
            var matchesTarget = false
            while (m.find()) {
                val arg = m.group(1)
                if (arg.contains("\"$targetPackage\"") ||
                    pkgSymbols.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(arg) } ||
                    compatSymbols.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(arg) }
                ) {
                    matchesTarget = true
                    break
                }
            }
            if (matchesTarget) {
                file.parentFile?.let { matchedDirs.add(it) }
            }
        }

        // 4. Also match files in directories named after the package segments (e.g. com.foo.bar -> foo/bar)
        val pkgSegments = targetPackage.split('.').filter { it.length >= 3 && it !in setOf("com", "org", "net", "app", "android", "google", "apps") }
        for (file in allKtFiles) {
            val dirName = file.parentFile?.name?.lowercase() ?: continue
            if (dirName in pkgSegments && fileContents[file]?.contains("\"$targetPackage\"") == true) {
                file.parentFile?.let { matchedDirs.add(it) }
            }
        }

        val results = LinkedHashSet<File>()
        for (dir in matchedDirs) {
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { results.add(it) }
        }
        return results.toList()
    }

    private fun extractBalancedParenContent(content: String, openParenIndex: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openParenIndex until content.length) {
            val ch = content[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        return content.substring(openParenIndex + 1, i)
                    }
                }
            }
        }
        return null
    }

    private fun parsePatchFile(
        file: File,
        content: String,
        targetPackage: String,
        allFingerprints: Map<String, MorpheFingerprint>,
        extensionFiles: List<File>,
    ): List<MorphePatch> {
        val patches = mutableListOf<MorphePatch>()
        val matcher = patchDeclPattern.matcher(content)
        val category = extractCategory(file, targetPackage)
        val dependencies = extractDependencies(content)
        val extensionClass = extractExtensionClass(content)
        val preferences = extractPreferences(content)

        while (matcher.find()) {
            val patchKind = matcher.group(2)
            val openParenIdx = matcher.end() - 1
            val argsBlock = extractBalancedParenContent(content, openParenIdx) ?: continue
            val nameMatcher = nameArgPattern.matcher(argsBlock)
            val name = if (nameMatcher.find()) nameMatcher.group(1) else continue
            val description = extractDescription(argsBlock).ifEmpty { "Morphe patch for $name" }

            // Find the trailing { ... } execute body for this patch
            var bodyStart = openParenIdx + argsBlock.length + 2
            while (bodyStart < content.length && content[bodyStart].isWhitespace()) bodyStart++
            val patchBody = if (bodyStart < content.length && content[bodyStart] == '{') {
                extractBalancedBraceContent(content, bodyStart) ?: ""
            } else ""

            val fingerprints = extractFingerprintsFromBody(patchBody.ifEmpty { content }, allFingerprints)
            val hooks = extractHooksFromBody(patchBody.ifEmpty { content }, fingerprints)
            val extSnippets = findRelatedExtensionSources(content, extensionFiles)

            patches.add(
                MorphePatch(
                    name = name,
                    description = description,
                    category = category,
                    packageName = targetPackage,
                    dependencies = dependencies,
                    fingerprints = fingerprints,
                    preferences = preferences,
                    hooks = hooks,
                    extensionClass = extensionClass,
                    isEnabledByDefault = argsBlock.contains("use = true") || argsBlock.contains("default = true"),
                    isResourcePatch = patchKind == "resourcePatch",
                    sourceCode = content.take(9000),
                    extensionSources = extSnippets,
                )
            )
        }
        return patches
    }

    private fun findRelatedExtensionSources(content: String, extensionFiles: List<File>): List<String> {
        if (extensionFiles.isEmpty()) return emptyList()
        val hits = mutableListOf<String>()
        val classRefs = Pattern.compile("""L([a-zA-Z0-9_/]+);|([a-zA-Z0-9_]+\.[a-zA-Z0-9_.]+)""").matcher(content)
        val tokens = HashSet<String>()
        while (classRefs.find()) {
            val raw = classRefs.group(1)?.replace('/', '.') ?: classRefs.group(2) ?: continue
            val simple = raw.substringAfterLast('.')
            if (simple.length >= 5) tokens.add(simple)
        }
        for (ef in extensionFiles) {
            val base = ef.nameWithoutExtension
            if (base in tokens) {
                hits.add("// ${ef.name}\n" + ef.readText().take(5000))
                if (hits.size >= 2) break
            }
        }
        return hits
    }

    private fun extractBalancedBraceContent(content: String, openBraceIndex: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openBraceIndex until content.length) {
            val ch = content[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return content.substring(openBraceIndex + 1, i)
                }
            }
        }
        return null
    }

    private fun extractFingerprintDefinitions(content: String): List<MorpheFingerprint> {
        val list = mutableListOf<MorpheFingerprint>()
        val decl = Pattern.compile("""(?:val|object)\s+(\w+)(?:\s*:\s*Fingerprint)?\s*(?:=\s*Fingerprint)?\s*\(""")
        val m = decl.matcher(content)
        val retPat = Pattern.compile("""returnType\s*=\s*"([^"]+)"""")
        val namePat = Pattern.compile("""name\s*=\s*"([^"]+)"""")
        val strFilterPat = Pattern.compile("""string\s*\(\s*"([^"]+)"""")
        val strListPat = Pattern.compile("""strings\s*(?:=|\()\s*(?:listOf\s*\()?([^)\n]+)""")

        while (m.find()) {
            val fpName = m.group(1)
            val openIdx = m.end() - 1
            val body = extractBalancedParenContent(content, openIdx) ?: continue
            val ret = retPat.matcher(body).let { if (it.find()) it.group(1) else "" }
            val methodName = namePat.matcher(body).let { if (it.find()) it.group(1) else "" }
            val strings = mutableListOf<String>()
            val sm = strFilterPat.matcher(body)
            while (sm.find()) strings.add(sm.group(1))
            val slm = strListPat.matcher(body)
            if (slm.find()) {
                val q = Pattern.compile(""""([^"]+)"""").matcher(slm.group(1))
                while (q.find()) strings.add(q.group(1))
            }
            if (strings.isNotEmpty() || methodName.isNotEmpty() || ret.isNotEmpty()) {
                list.add(
                    MorpheFingerprint(
                        name = fpName,
                        methodName = methodName,
                        returnType = ret,
                        strings = strings.distinct(),
                    )
                )
            }
        }
        return list
    }

    private fun extractFingerprintsFromBody(
        body: String,
        allFingerprints: Map<String, MorpheFingerprint>,
    ): List<MorpheFingerprint> {
        val fps = mutableListOf<MorpheFingerprint>()
        val refPat = Pattern.compile("""\b(\w*Fingerprint)\b""")
        val m = refPat.matcher(body)
        while (m.find()) {
            val fpName = m.group(1)
            fps.add(allFingerprints[fpName] ?: MorpheFingerprint(name = fpName, methodName = "method"))
        }
        return fps.distinctBy { it.name }
    }

    private fun extractHooksFromBody(body: String, fingerprints: List<MorpheFingerprint>): List<MorpheHook> {
        val hooks = mutableListOf<MorpheHook>()

        // 1. Loki hideComposables(..., composable("Name", count), ...)
        if (body.contains("hideComposables") || body.contains("composable(")) {
            val compPat = Pattern.compile("""composable\s*\(\s*"([^"]+)"(?:\s*,\s*(\d+))?""")
            val cm = compPat.matcher(body)
            val composables = mutableListOf<MorpheComposableTarget>()
            while (cm.find()) {
                composables.add(
                    MorpheComposableTarget(
                        name = cm.group(1),
                        paramCount = cm.group(2)?.toIntOrNull(),
                    )
                )
            }
            if (composables.isNotEmpty()) {
                hooks.add(
                    MorpheHook(
                        targetClass = "",
                        targetMethod = "hideComposables",
                        hookType = "hide_composable",
                        code = "",
                        composables = composables,
                    )
                )
            }
        }

        // 2. Early-return / constant-return patterns on fingerprinted methods
        val retEarlyPat = Pattern.compile("""(\w+)\b[^;\n]*?(?:\.\s*method\s*)?\.\s*returnEarly\s*\(\s*(true|false|-?\d+|null)?\s*\)""", Pattern.DOTALL)
        val rm = retEarlyPat.matcher(body)
        while (rm.find()) {
            val fpName = rm.group(1)
            val constVal = rm.group(2)?.takeIf { it.isNotBlank() }
            val fp = fingerprints.find { it.name == fpName }
                ?: fingerprints.find { it.name.equals(fpName, ignoreCase = true) }
            if (fp != null && (fp.strings.isNotEmpty() || fp.methodName.isNotEmpty())) {
                hooks.add(
                    MorpheHook(
                        targetClass = "",
                        targetMethod = fp.name,
                        hookType = if (constVal == null) "return_void" else "return_const",
                        code = "",
                        fingerprint = fp,
                        returnConst = constVal,
                    )
                )
            }
        }

        // 3. Direct smali return-void or const/4 return at index 0
        if (hooks.isEmpty() && fingerprints.isNotEmpty()) {
            val hasReturnVoid = body.contains("return-void")
            val hasReturnFalse = Regex("""const/4\s+[vp]\d+,\s*0x0\s+return\s+[vp]\d+""").containsMatchIn(body)
            val hasReturnTrue = Regex("""const/4\s+[vp]\d+,\s*0x1\s+return\s+[vp]\d+""").containsMatchIn(body)
            val fp = fingerprints.first()
            val hookType = when {
                hasReturnFalse || hasReturnTrue -> "return_const"
                hasReturnVoid && fp.returnType == "V" -> "return_void"
                else -> "log_only"
            }
            val retConst = when {
                hasReturnFalse -> "false"
                hasReturnTrue -> "true"
                else -> null
            }
            if (fp.strings.isNotEmpty() || fp.methodName.isNotEmpty()) {
                hooks.add(
                    MorpheHook(
                        targetClass = "",
                        targetMethod = fp.name,
                        hookType = hookType,
                        code = "",
                        fingerprint = fp,
                        returnConst = retConst,
                    )
                )
            }
        }

        return hooks
    }

    private fun extractDescription(argsBlock: String): String {
        val startPattern = Pattern.compile("""description\s*=\s*""")
        val m = startPattern.matcher(argsBlock)
        if (!m.find()) return ""
        var idx = m.end()
        val sb = StringBuilder()
        while (idx < argsBlock.length) {
            while (idx < argsBlock.length && (argsBlock[idx].isWhitespace() || argsBlock[idx] == '+')) idx++
            if (idx >= argsBlock.length || argsBlock[idx] != '"') break
            idx++ // skip opening quote
            while (idx < argsBlock.length) {
                val ch = argsBlock[idx]
                if (ch == '\\' && idx + 1 < argsBlock.length) {
                    sb.append(argsBlock[idx + 1])
                    idx += 2
                    continue
                }
                if (ch == '"') {
                    idx++
                    break
                }
                sb.append(ch)
                idx++
            }
            while (idx < argsBlock.length && argsBlock[idx].isWhitespace()) idx++
            if (idx >= argsBlock.length || argsBlock[idx] != '+') break
        }
        return sb.toString().trim()
    }

    private fun extractCategory(file: File, targetPackage: String): String {
        val relativePath = file.path
        val packagePath = targetPackage.replace(".", "/")
        val idx = relativePath.indexOf("patches/$packagePath/")
        if (idx >= 0) {
            val after = relativePath.substring(idx + "patches/$packagePath/".length)
            return after.split("/").firstOrNull() ?: "unknown"
        }
        return "unknown"
    }

    private fun extractDependencies(content: String): List<String> {
        val deps = mutableListOf<String>()
        val matcher = dependsOnPattern.matcher(content)
        while (matcher.find()) {
            val depStr = matcher.group(1)
            depStr.split(",").map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("//") }
                .forEach { deps.add(it) }
        }
        return deps.distinct()
    }

    private fun extractExtensionClass(content: String): String? {
        val matcher = extensionClassPattern.matcher(content)
        return if (matcher.find()) matcher.group(1) else null
    }

    private fun extractFingerprints(content: String): List<MorpheFingerprint> {
        val fps = mutableListOf<MorpheFingerprint>()
        val matcher = fingerprintPattern.matcher(content)
        while (matcher.find()) {
            fps.add(MorpheFingerprint(
                name = matcher.group(1),
                className = "", // Would need more parsing
                methodName = matcher.group(2),
                returnType = "",
                parameters = emptyList(),
                filters = emptyList()
            ))
        }
        return fps
    }

    private fun extractPreferences(content: String): List<MorphePreference> {
        val prefs = mutableListOf<MorphePreference>()
        val matcher = preferencePattern.matcher(content)
        while (matcher.find()) {
            prefs.add(MorphePreference(
                key = matcher.group(1),
                titleKey = matcher.group(2)?.takeIf { it.isNotBlank() },
                summary = matcher.group(3)?.toBoolean() ?: false,
                type = "SwitchPreference"
            ))
        }
        return prefs
    }

    private fun extractHooks(content: String): List<MorpheHook> {
        // Simplified - would need full Kotlin parsing for accurate extraction
        return emptyList()
    }
}