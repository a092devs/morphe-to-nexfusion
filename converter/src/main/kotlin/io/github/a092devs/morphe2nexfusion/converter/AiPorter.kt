package io.github.a092devs.morphe2nexfusion.converter

import io.github.a092devs.morphe2nexfusion.model.MorphePatch
import io.github.a092devs.morphe2nexfusion.model.NexFusionPatch
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Universal multi-provider AI porter with fast timeouts and automatic fallback across:
 * 1. Any OpenAI-compatible endpoint (OPENAI_API_KEY / OPENAI_API_KEYS + optional OPENAI_BASE_URL + OPENAI_MODEL)
 * 2. Optional provider fallbacks: NVIDIA NIM, OpenCode Zen, Cloudflare Workers AI
 */
class AiPorter {

    private data class EndpointTarget(
        val provider: String,
        val model: String,
        val url: String,
        val apiKey: String,
    )

    private val openAiKeys: List<String> = collectKeys("OPENAI_API_KEYS", "OPENAI_API_KEY")
    private val openAiBaseUrl: String = System.getenv("OPENAI_BASE_URL")?.trim().orEmpty()
    private val openAiModels: List<String> = collectKeys("OPENAI_MODELS", "OPENAI_MODEL")
        .ifEmpty { listOf("gpt-4o", "gpt-4o-mini") }

    private val nimKeys: List<String> = collectKeys("NVIDIA_NIM_API_KEYS", "NVIDIA_NIM_API_KEY")
    private val cfTokens: List<String> = collectKeys("CLOUDFLARE_API_TOKENS", "CLOUDFLARE_API_TOKEN")
    private val cfAccountId: String = System.getenv("CLOUDFLARE_ACCOUNT_ID")?.trim().orEmpty()
    private val openCodeKeys: List<String> = collectKeys("OPENCODE_API_KEYS", "OPENCODE_API_KEY")

    private val targets: List<EndpointTarget> = buildList {
        val perProvider = mutableListOf<List<EndpointTarget>>()

        if (openAiKeys.isNotEmpty()) {
            val base = openAiBaseUrl.ifEmpty { "https://api.openai.com/v1" }.trimEnd('/')
            val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
            perProvider.add(buildList {
                for (model in openAiModels) {
                    for (key in openAiKeys) {
                        add(EndpointTarget("OpenAI", model, url, key))
                    }
                }
            })
        }

        if (nimKeys.isNotEmpty()) {
            val nimModels = buildList {
                System.getenv("NVIDIA_NIM_MODEL")?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                addAll(
                    listOf(
                        "minimaxai/minimax-m3.1-flash",
                        "z-ai/glm-5.3-flash",
                        "qwen/qwen4-35b-a3b",
                        "nvidia/nemotron-3.5-lightning-30b-a3b",
                        "poolside/laguna-xs-2.1",
                        "moonshotai/kimi-k3.1-pro",
                        "google/gemma-3-12b-it",
                        "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
                        "nvidia/nemotron-3.5-super-vl-120b-a12b",
                    ).filter { !contains(it) }
                )
            }
            perProvider.add(buildList {
                for (model in nimModels) {
                    for (key in nimKeys) {
                        add(EndpointTarget("NIM", model, "https://integrate.api.nvidia.com/v1/chat/completions", key))
                    }
                }
            })
        }

        if (openCodeKeys.isNotEmpty()) {
            val ocModels = listOf(
                "deepseek-v4.1-flash-free",
                "mimo-v2.6-flash-free",
                "big-pickle",
            )
            perProvider.add(buildList {
                for (model in ocModels) {
                    for (key in openCodeKeys) {
                        add(EndpointTarget("OpenCode", model, "https://opencode.ai/zen/v1/chat/completions", key))
                    }
                }
            })
        }

        if (cfAccountId.isNotEmpty() && cfTokens.isNotEmpty()) {
            val cfModels = listOf(
                "@cf/qwen/qwen3.8-27b",
                "@cf/deepseek-ai/deepseek-v4.1-flash-1214",
                "@cf/qwen/qwen2.5-coder-32b-instruct",
                "@cf/openai/gpt-oss-120b",
                "@cf/meta/llama-4-scout-17b-16e-instruct",
                "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                "@cf/mistralai/mistral-small-3.1-24b-instruct",
            )
            val cfUrl = "https://api.cloudflare.com/client/v4/accounts/$cfAccountId/ai/v1/chat/completions"
            perProvider.add(buildList {
                for (model in cfModels) {
                    for (token in cfTokens) {
                        add(EndpointTarget("Cloudflare", model, cfUrl, token))
                    }
                }
            })
        }

        // Interleave providers round-robin so fallback hops to a different provider immediately
        val maxLen = perProvider.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in perProvider) {
                if (i < list.size) add(list[i])
            }
        }
    }

    private val disabledTargets = HashSet<String>()
    private val timeoutCounts = HashMap<String, Int>()
    private val rateLimitStrikes = HashMap<String, Int>()
    private val cooldownUntilMs = HashMap<String, Long>()
    private val providerCooldownUntilMs = HashMap<String, Long>()
    private var stickyTargetIndex = 0
    private var lastCallTimeMs = 0L

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .build()

    val isEnabled: Boolean get() = targets.isNotEmpty()

    private fun collectKeys(multiEnv: String, singleEnv: String): List<String> = buildList {
        System.getenv(multiEnv)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.let { addAll(it) }
        System.getenv(singleEnv)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !contains(it) }
            ?.let { add(it) }
    }

    fun portPatch(morphe: MorphePatch, baseStub: NexFusionPatch): NexFusionPatch? {
        if (!isEnabled) return null

        val fpSummary = if (morphe.fingerprints.isEmpty()) "None" else morphe.fingerprints.joinToString("\n") { fp ->
            "- ${fp.name}: method=${fp.methodName}, returnType=${fp.returnType}, strings=${fp.strings}"
        }
        val extContext = if (morphe.extensionSources.isEmpty()) "" else {
            "\n\nRelated Morphe extension code:\n" + morphe.extensionSources.joinToString("\n\n")
        }

        val shortDesc = summarizeDescription(morphe.description)
        val prompt = """
Convert the following Morphe build-time patch into a compilable NexFusion runtime patch Kotlin file.

Target app: ${morphe.packageName}
Symbol name (MUST be exact): `val ${baseStub.name} = patch(...)`
Patch name: "${morphe.name}"
Patch description (summarize into 1-2 short, clear lines, max 140 chars, no install instructions or history): "$shortDesc"
Default enabled (`use`): ${morphe.isEnabledByDefault}

Parsed fingerprints:
$fpSummary

Available NexFusion runtime APIs (ONLY use these + standard Android/Java/Kotlin SDK + DexKit):
- `import io.github.a092devs.nexfusion.patch`
- `import io.github.a092devs.nexfusion.PatcherLog`
- `import io.github.a092devs.nexfusion.hookMethod`
- `import io.github.a092devs.nexfusion.compat.XC_MethodHook`
- `import io.github.a092devs.nexfusion.compat.XposedBridge`
- `import io.github.a092devs.nexfusion.compat.XposedHelpers`
- `import io.github.a092devs.nexfusion.morphe.findMethodDirect`
- `import io.github.a092devs.nexfusion.morphe.findMethodListDirect`
- `import org.luckypray.dexkit.query.enums.StringMatchType`

EXACT required structure (note `patch` has parameters `name`, `description`, `use` and a zero-arg lambda `{ ... }` where `classLoader` and `appContext` are implicit receiver properties; inside `before { ... }` and `after { ... }`, the parameter is `it: XC_MethodHook.MethodHookParam`, so you MUST write `it.result`, `it.args`, `it.thisObject` — NEVER bare `result`, `args`, or `thisObject`):
```kotlin
import io.github.a092devs.nexfusion.PatcherLog
import io.github.a092devs.nexfusion.hookMethod
import io.github.a092devs.nexfusion.morphe.findMethodDirect
import io.github.a092devs.nexfusion.patch
import org.luckypray.dexkit.query.enums.StringMatchType

private val exampleMethod = findMethodDirect {
    findMethod {
        matcher { usingStrings(listOf("example"), StringMatchType.Contains) }
    }.first()
}

val ${baseStub.name} = patch(
    name = "${morphe.name}",
    description = "$shortDesc",
    use = ${morphe.isEnabledByDefault},
) {
    runCatching {
        ::exampleMethod.hookMethod {
            before { it.result = null }
        }
    }.onFailure { PatcherLog.info(it) { "${morphe.name} hook skipped" } }
}
```
Important rules:
- There is NO `findClassDirect`! To look up a class by name, use `XposedHelpers.findClassIfExists("com.example.Foo", classLoader)`.
- Every `findMethodDirect` / `findMethodListDirect` MUST be declared as a top-level `private val` (NEVER a local `val` inside `patch { ... }`, because `::localVar` fails to compile).
- Inside `findMethodDirect { findMethod { matcher { ... } }.first() }`, `matcher` supports `name = "..."`, `returnType = "void" / "boolean" / "int"`, `paramCount = N`, `declaredClass = "..."`, `usingStrings(listOf("..."), StringMatchType.Contains)`.
- Only call `.hookMethod { before { ... } }` on `::prop` (top-level `KProperty0`), `Member`, or `DexMethod` — NEVER on `MethodData` directly, and NEVER pass `{ before { ... } }` to `XposedBridge.hookMethod(...)` (for `XposedBridge.hookMethod`, pass `object : XC_MethodHook() { override fun beforeHookedMethod(param: MethodHookParam) { ... } }`).
- To get a Java `Class<*>`, write `Foo::class.java` (NEVER `Foo::class.javaClass`).
- Always import `io.github.a092devs.nexfusion.compat.XposedHelpers` if you reference `XposedHelpers`.
- Wrap hooks in `runCatching { ... }.onFailure { err -> PatcherLog.info(err) { "..." } }` (use explicit `err ->` so `it` is never shadowed).
- If you use `Intent`, `File`, `Context`, etc., import them (`android.content.Intent`, `java.io.File`, `android.content.Context`).
- NEVER import `app.morphe.*`, `com.android.tools.smali.*`, or `de.robv.android.xposed.*`.
- NEVER declare a `package` line in your output. Return ONLY valid Kotlin code inside a single ```kotlin code block.

Morphe patch source:
```kotlin
${morphe.sourceCode}
```$extContext
""".trimIndent()

        val response = callWithFallback(prompt, "port '${morphe.name}'") ?: return null
        return parseKotlinResponse(response, baseStub)
    }

    fun fixCompileError(patch: NexFusionPatch, compilerErrors: String, rotateModel: Boolean = false): NexFusionPatch? {
        if (!isEnabled) return null
        val fullCode = buildString {
            patch.imports.forEach { appendLine(if (it.startsWith("import ")) it else "import $it") }
            appendLine()
            append(patch.hookCode)
        }
        val prompt = """
Fix the Kotlin compilation errors in this NexFusion patch file.
Keep `val ${patch.name} = patch(...)` and do NOT declare a `package` line.
Rules:
- Inside `before { ... }` / `after { ... }`, the lambda parameter is `it: XC_MethodHook.MethodHookParam` — use `it.result`, `it.args`, `it.thisObject` (NEVER bare `result`, `args`, `thisObject`).
- Only call `.hookMethod { ... }` on `::prop`, `Member`, or `DexMethod` — NEVER on `MethodData`. For `findMethodListDirect`, use `md.getMethodInstance(classLoader)` + `XposedBridge.hookMethod(m, ...)`.
- There is NO `findClassDirect`; use `XposedHelpers.findClassIfExists("...", classLoader)` and always import `io.github.a092devs.nexfusion.compat.XposedHelpers` when used.
- In `runCatching { ... }.onFailure { err -> PatcherLog.info(err) { "..." } }`, always use an explicit parameter name `err ->`.
- Use only `io.github.a092devs.nexfusion.*`, `org.luckypray.dexkit.*`, and standard Android/Java/Kotlin APIs (import `android.content.Intent`, `android.content.Context`, `java.io.File`, etc. if used).
Return ONLY the corrected Kotlin code inside a single ```kotlin block.

Compiler errors:
$compilerErrors

Current code:
```kotlin
$fullCode
```
""".trimIndent()

        val response = callWithFallback(prompt, "self-heal '${patch.name}'", startOffset = if (rotateModel) 1 else 0) ?: return null
        return parseKotlinResponse(response, patch)
    }

    private fun parseKotlinResponse(raw: String, template: NexFusionPatch): NexFusionPatch? {
        val code = extractCodeBlock(raw).trim()
        if (!code.contains("val ${template.name}") || !code.contains("patch(")) return null
        if (code.contains("app.morphe.") || code.contains("com.android.tools.smali.") || code.contains("de.robv.android.xposed.")) {
            return null
        }

        val lines = code.lines()
        val imports = mutableListOf<String>()
        val bodyLines = mutableListOf<String>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("package ")) continue
            if (trimmed.startsWith("import ")) {
                imports.add(trimmed.removePrefix("import ").trim())
            } else {
                bodyLines.add(line)
            }
        }
        val hookCode = bodyLines.joinToString("\n").trim()
        if (hookCode.isEmpty()) return null

        return template.copy(
            imports = imports.distinct().sorted(),
            hookCode = hookCode,
            hasRuntimeHook = true,
            aiPorted = true,
        )
    }

    private fun extractCodeBlock(text: String): String {
        val start = text.indexOf("```kotlin")
        if (start >= 0) {
            val afterStart = start + "```kotlin".length
            val end = text.indexOf("```", afterStart)
            if (end > afterStart) return text.substring(afterStart, end)
        }
        val genericStart = text.indexOf("```")
        if (genericStart >= 0) {
            val afterStart = genericStart + 3
            val end = text.indexOf("```", afterStart)
            if (end > afterStart) return text.substring(afterStart, end)
        }
        return text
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

    private fun callWithFallback(prompt: String, actionLabel: String, startOffset: Int = 0): String? {
        if (targets.isEmpty()) return null
        val sys = "You are an expert Android Xposed and DexKit Kotlin engineer. Output only clean, compilable Kotlin code."
        val n = targets.size

        val now = System.currentTimeMillis()
        val elapsedSinceLast = now - lastCallTimeMs
        if (elapsedSinceLast in 0 until 450L) {
            runCatching { Thread.sleep(450L - elapsedSinceLast) }
        }

        // If all active targets are on cooldown, wait briefly (up to 15s) if one clears soon; otherwise skip cleanly.
        val activeTargets = targets.filter { "${it.provider}:${it.model}" !in disabledTargets }
        if (activeTargets.isEmpty()) return null
        val minReadyAt = activeTargets.minOf {
            maxOf(
                cooldownUntilMs["${it.provider}:${it.model}"] ?: 0L,
                providerCooldownUntilMs[it.provider] ?: 0L,
            )
        }
        if (minReadyAt > System.currentTimeMillis()) {
            val waitMs = minReadyAt - System.currentTimeMillis()
            if (waitMs <= 15_000L) {
                runCatching { Thread.sleep(waitMs) }
            } else {
                return null
            }
        }

        for (offset in 0 until n) {
            val idx = (stickyTargetIndex + startOffset + offset) % n
            val target = targets[idx]
            val targetId = "${target.provider}:${target.model}"
            if (targetId in disabledTargets) continue
            val nowLoop = System.currentTimeMillis()
            val readyAt = maxOf(
                cooldownUntilMs[targetId] ?: 0L,
                providerCooldownUntilMs[target.provider] ?: 0L,
            )
            if (nowLoop < readyAt) continue

            val sinceLast = nowLoop - lastCallTimeMs
            if (sinceLast in 0 until 450L) {
                runCatching { Thread.sleep(450L - sinceLast) }
            }

            val body = """
                {
                  "model": "${jsonEscape(target.model)}",
                  "messages": [
                    {"role": "system", "content": "${jsonEscape(sys)}"},
                    {"role": "user", "content": "${jsonEscape(prompt)}"}
                  ],
                  "temperature": 0.15,
                  "max_tokens": 4096
                }
            """.trimIndent()

            val timeoutSec = if (idx == stickyTargetIndex && startOffset == 0) 60L else 45L
            val req = HttpRequest.newBuilder()
                .uri(URI.create(target.url))
                .timeout(Duration.ofSeconds(timeoutSec))
                .header("Authorization", "Bearer ${target.apiKey}")
                .header("Content-Type", "application/json")
                .header("User-Agent", "morphe-to-nexfusion/1.0")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()

            lastCallTimeMs = System.currentTimeMillis()
            val res = runCatching { client.send(req, HttpResponse.BodyHandlers.ofString()) }
                .onFailure { err ->
                    val count = (timeoutCounts[targetId] ?: 0) + 1
                    timeoutCounts[targetId] = count
                    if (count >= 3) {
                        System.err.println("  [$targetId] ${err.javaClass.simpleName} ($count/3) — disabling for this run")
                        disabledTargets.add(targetId)
                    } else {
                        cooldownUntilMs[targetId] = System.currentTimeMillis() + 10_000L
                        System.err.println("  [$targetId] ${err.javaClass.simpleName}: ${err.message} (cooldown 10s)")
                    }
                }
                .getOrNull() ?: continue

            if (res.statusCode() in 200..299) {
                val content = extractJsonContent(res.body())
                if (!content.isNullOrBlank()) {
                    stickyTargetIndex = idx
                    rateLimitStrikes[targetId] = 0
                    providerCooldownUntilMs.remove(target.provider)
                    println("  [$targetId] $actionLabel succeeded")
                    return content
                }
                System.err.println("  [$targetId] $actionLabel returned empty content, trying fallback...")
            } else if (res.statusCode() == 429) {
                val strikes = (rateLimitStrikes[targetId] ?: 0) + 1
                rateLimitStrikes[targetId] = strikes
                val retryAfterSec = res.headers().firstValue("Retry-After").orElse("")
                    .toLongOrNull()?.coerceIn(5L, 15L)
                val cooldownSec = retryAfterSec ?: when (strikes) {
                    1 -> 5L
                    2 -> 10L
                    else -> 15L
                }
                val until = System.currentTimeMillis() + cooldownSec * 1000L
                cooldownUntilMs[targetId] = until
                providerCooldownUntilMs[target.provider] = until
                System.err.println("  [$targetId] HTTP 429 (provider ${target.provider} cooldown ${cooldownSec}s), trying fallback...")
            } else {
                System.err.println("  [$targetId] $actionLabel HTTP ${res.statusCode()}, trying fallback...")
                if (res.statusCode() in setOf(400, 401, 402, 403, 404, 410)) {
                    disabledTargets.add(targetId)
                }
            }
        }
        return null
    }

    private fun jsonEscape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun extractJsonContent(json: String): String? {
        val key = "\"content\":"
        var searchFrom = 0
        while (true) {
            val idx = json.indexOf(key, searchFrom)
            if (idx < 0) return null
            var i = idx + key.length
            while (i < json.length && json[i].isWhitespace()) i++
            if (i >= json.length) return null
            if (json[i] != '"') {
                searchFrom = i
                continue
            }
            i++
            val sb = StringBuilder()
            while (i < json.length) {
                val ch = json[i]
                if (ch == '\\' && i + 1 < json.length) {
                    when (val esc = json[i + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'u' -> if (i + 5 < json.length) {
                            val hex = json.substring(i + 2, i + 6)
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                    i += 2
                    continue
                }
                if (ch == '"') break
                sb.append(ch)
                i++
            }
            val res = sb.toString()
            if (res.isNotBlank()) return res
            searchFrom = i + 1
        }
    }
}
