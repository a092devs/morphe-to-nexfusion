package io.github.a092devs.morphe2nexfusion

import io.github.a092devs.morphe2nexfusion.converter.MorpheToNexFusionConverter
import io.github.a092devs.morphe2nexfusion.model.ConversionConfig
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

data class CliArgs(
    val input: String = "",
    val output: String = "",
    val app: String = "YouTube Music",
    val packageName: String = "com.google.android.apps.youtube.music",
    val version: String = "unknown",
    val targets: String = "",
    val pinSupported: String = "",
    val include: String = "",
    val exclude: String = "",
    val iconColor: String = "",
    val bundleName: String = "",
)

private fun parseArgs(args: Array<String>): CliArgs {
    var input = ""
    var output = ""
    var app = "YouTube Music"
    var packageName = "com.google.android.apps.youtube.music"
    var version = "unknown"
    var targets = ""
    var pinSupported = ""
    var include = ""
    var exclude = ""
    var iconColor = ""
    var bundleName = ""

    var i = 0
    while (i < args.size) {
        val flag = args[i]
        fun nextVal(): String {
            if (i + 1 >= args.size) throw IllegalArgumentException("Missing value for $flag")
            i += 1
            return args[i]
        }
        when (flag) {
            "-i", "--input" -> input = nextVal()
            "-o", "--output" -> output = nextVal()
            "-a", "--app" -> app = nextVal()
            "-p", "--package" -> packageName = nextVal()
            "-v", "--version" -> version = nextVal()
            "--targets" -> targets = nextVal()
            "--pin-supported" -> pinSupported = nextVal()
            "--include" -> include = nextVal()
            "--exclude" -> exclude = nextVal()
            "--icon-color" -> iconColor = nextVal()
            "--bundle-name" -> bundleName = nextVal()
            "-h", "--help" -> {
                println("Usage: converter -i <inputDir> -o <outputDir> [-a <appName>] [-p <packageName>] [-v <version>] [--targets <v1,v2>] [--pin-supported <v1,v2>] [--include <p1,p2>] [--exclude <p1,p2>] [--icon-color <0xRRGGBB>] [--bundle-name <name>]")
                exitProcess(0)
            }
            else -> throw IllegalArgumentException("Unknown argument: $flag")
        }
        i += 1
    }
    if (input.isBlank() || output.isBlank()) {
        throw IllegalArgumentException("--input and --output are required")
    }
    return CliArgs(
        input = input,
        output = output,
        app = app,
        packageName = packageName,
        version = version,
        targets = targets,
        pinSupported = pinSupported,
        include = include,
        exclude = exclude,
        iconColor = iconColor,
        bundleName = bundleName,
    )
}

fun main(args: Array<String>) {
    val cliArgs = try {
        parseArgs(args)
    } catch (e: IllegalArgumentException) {
        System.err.println("Argument error: ${e.message}")
        exitProcess(2)
    }

    val config = ConversionConfig(
        inputDir = File(cliArgs.input).requireExists(),
        outputDir = File(cliArgs.output).also { it.mkdirs() },
        appName = cliArgs.app,
        packageName = cliArgs.packageName,
        patchVersion = cliArgs.version.ifBlank { "unknown" },
        targetVersions = cliArgs.targets.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        pinnedSupportedVersions = cliArgs.pinSupported.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        includePatches = cliArgs.include.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        excludePatches = cliArgs.exclude.split(",").map { it.trim() }.filter { it.isNotEmpty() },
        appIconColor = cliArgs.iconColor.takeIf { it.isNotBlank() }?.let { Integer.parseInt(it.replace("0x", "").replace("#", ""), 16) },
        bundleName = cliArgs.bundleName.takeIf { it.isNotBlank() } ?:
            "nexfusion-${cliArgs.app.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')}-${cliArgs.version}-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))}"
    )

    println("Morphe -> NexFusion Converter")
    println("  Input:   ${config.inputDir}")
    println("  Output:  ${config.outputDir}")
    println("  App:     ${config.appName} (${config.packageName})")
    println("  Version: ${config.patchVersion}")
    println("  Bundle:  ${config.bundleName}.nxb")

    val converter = MorpheToNexFusionConverter(config)
    val result = converter.convert()

    if (result.success) {
        println("\nConversion successful!")
        println("  Bundle: ${result.bundlePath}")
        println("  Patches converted: ${result.patchCount}")
    } else {
        System.err.println("\nConversion failed:")
        result.errors.forEach { System.err.println("  - $it") }
        exitProcess(1)
    }
}

private fun File.requireExists(): File {
    if (!exists()) {
        throw IllegalArgumentException("Path does not exist: $absolutePath")
    }
    return this
}