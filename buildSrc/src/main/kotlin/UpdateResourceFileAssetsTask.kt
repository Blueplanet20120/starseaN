// Copyright 2026, starseaN contributors
// SPDX-License-Identifier: GPL-3.0

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

abstract class UpdateResourceFileAssetsTask : DefaultTask() {
    @get:OutputDirectory
    abstract val resourceFileAssetsDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fallbackAssetsDir: DirectoryProperty

    init {
        group = "resources"
        description = "Download bundled resource file assets."
    }

    @TaskAction
    fun updateAssets() {
        AndroidXrayResourceFileAssets.forEach { asset ->
            downloadFile(
                urls = asset.urls,
                target = File(resourceFileAssetsDir.get().asFile, "xray/${asset.fileName}"),
                fallback = File(fallbackAssetsDir.get().asFile, "xray/${asset.fileName}"),
            )
        }
    }

    private fun useExistingFile(target: File, reason: String): Boolean {
        if (!target.isFile || target.length() <= 0L) return false
        logger.lifecycle("$reason ${target.absolutePath} (${target.length()} bytes)")
        return true
    }

    private fun downloadFile(urls: List<String>, target: File, fallback: File) {
        if (useExistingFile(target, "Using existing")) return
        target.parentFile.mkdirs()
        var lastError: Exception? = null
        urls.forEach { url ->
            for (attempt in 1..DownloadAttemptsPerUrl) {
                try {
                    downloadOnce(url, target)
                    return
                } catch (error: Exception) {
                    lastError = error
                    logger.warn("Download failed ($attempt/$DownloadAttemptsPerUrl) $url: ${error.message}")
                    if (!error.isRetryableDownloadFailure() || attempt == DownloadAttemptsPerUrl) {
                        break
                    }
                    Thread.sleep(DownloadRetryDelayMillis * attempt)
                }
            }
        }
        if (useExistingFile(target, "Download failed; using existing")) return
        if (fallback.isFile && fallback.length() > 0L) {
            fallback.copyTo(target, overwrite = true)
            logger.lifecycle("Download failed; using bundled ${fallback.absolutePath} (${target.length()} bytes)")
            return
        }
        throw GradleException("Failed to download ${urls.first()}: ${lastError?.message}", lastError)
    }

    private fun downloadOnce(url: String, target: File) {
        val tempFile = target.resolveSibling("${target.name}.tmp")
        logger.lifecycle("Downloading $url")
        val connection = (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw HttpDownloadException(url, code)
            }
            connection.inputStream.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (error: Exception) {
            tempFile.delete()
            throw error
        } finally {
            connection.disconnect()
        }
        if (tempFile.length() <= 0L) {
            tempFile.delete()
            throw GradleException("Downloaded file is empty: $url")
        }
        if (target.exists()) {
            target.delete()
        }
        if (!tempFile.renameTo(target)) {
            tempFile.delete()
            throw GradleException("Unable to move ${tempFile.absolutePath} to ${target.absolutePath}")
        }
        logger.lifecycle("Updated ${target.absolutePath} (${target.length()} bytes)")
    }
}

private class HttpDownloadException(
    url: String,
    val code: Int,
) : IOException("Failed to download $url: HTTP $code")

private fun Exception.isRetryableDownloadFailure(): Boolean {
    val httpCode = (this as? HttpDownloadException)?.code
    return when {
        httpCode == null -> this is IOException
        httpCode == 408 || httpCode == 425 || httpCode == 429 -> true
        httpCode in 500..599 -> true
        else -> false
    }
}

private data class XrayResourceFileAsset(
    val fileName: String,
    val urls: List<String>,
)

private const val DownloadAttemptsPerUrl = 3
private const val DownloadRetryDelayMillis = 1_000L

private fun chinaIpListUrls(fileName: String): List<String> = listOf(
    "https://raw.githubusercontent.com/mayaxcn/china-ip-list/master/$fileName",
    "https://cdn.jsdelivr.net/gh/mayaxcn/china-ip-list@master/$fileName",
    "https://github.com/mayaxcn/china-ip-list/raw/master/$fileName",
)

private val AndroidXrayResourceFileAssets = listOf(
    XrayResourceFileAsset(
        fileName = "direct-cidr-v4.txt",
        urls = chinaIpListUrls("chnroute.txt"),
    ),
    XrayResourceFileAsset(
        fileName = "direct-cidr-v6.txt",
        urls = chinaIpListUrls("chnroute_v6.txt"),
    ),
)
