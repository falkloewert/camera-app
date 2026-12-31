package de.falkloewert.cameraapp.scan

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")
private val HEX_CODE = Regex("^[0-9a-fA-F]{32,128}$")
private val SAFE_IMAGE_NAME = Regex("^[A-Za-z0-9._-]+\\.(jpg|jpeg|png)$", RegexOption.IGNORE_CASE)

internal data class PairingUri(
    val hosts: List<String>,
    val port: Int,
    val fingerprintSha256: String,
    val code: String,
    val name: String,
) {
    companion object {
        fun parse(raw: String): PairingUri? {
            val trimmed = raw.trim()
            val query = when {
                trimmed.startsWith("scan3d://pair?") -> trimmed.substringAfter("scan3d://pair?")
                // Legacy compatibility read path (#468/#472): older links use "roomscan://pair?".
                trimmed.startsWith("roomscan://pair?") -> trimmed.substringAfter("roomscan://pair?")
                else -> return null
            }
            val params = HashMap<String, String>()
            for (part in query.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq)
                val value = runCatching {
                    URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8.name())
                }.getOrNull() ?: return null
                params[key] = value
            }
            val hosts = params["hosts"]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && !it.any(Char::isWhitespace) && '/' !in it }
                ?.distinct()
                .orEmpty()
            val port = params["port"]?.toIntOrNull() ?: return null
            val fp = params["fp"]?.lowercase(Locale.ROOT) ?: return null
            val code = params["code"]?.trim() ?: return null
            val name = params["name"]?.trim().orEmpty().ifEmpty { "Computer" }
            if (hosts.isEmpty() || port !in 1..65535 || !HEX_64.matches(fp) || !HEX_CODE.matches(code)) {
                return null
            }
            return PairingUri(hosts, port, fp, code, name)
        }
    }
}

internal data class PairedComputer(
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val fingerprintSha256: String,
    val token: String,
)

internal data class ReachableComputer(
    val computer: PairedComputer,
    val host: String,
    val busy: Boolean,
    val busyJob: String?,
    /** Older versions know one quality only. */
    val offersPresets: Boolean,
    val queue: Boolean = false,
    val variants: Boolean = false,
)

internal data class RemoteJobStatus(
    val stamp: String,
    val preset: Preset,
    val state: String,
    val stage: Int,
    val step: Int,
    val totalSteps: Int,
    val splats: Int,
    val summary: String? = null,
    val error: String? = null,
    val etaSeconds: Int? = null,
)

internal class CompanionHttpException(val code: Int, message: String) : IOException(message)

/** Persists the paired computer in app-private storage (excluded from Android backups). */
internal class CompanionStore(private val filesDir: File) {
    private fun file() = File(filesDir, "companion.json")

    fun load(): PairedComputer? = runCatching {
        val f = file()
        if (!f.exists()) return null
        val json = JSONObject(f.readText())
        val hostsArr = json.getJSONArray("hosts")
        val hosts = List(hostsArr.length()) { hostsArr.getString(it) }.filter { it.isNotBlank() }
        val fp = json.getString("fp").lowercase(Locale.ROOT)
        val token = json.getString("token")
        val port = json.getInt("port")
        if (hosts.isEmpty() || !HEX_64.matches(fp) || token.isBlank() || port !in 1..65535) return null
        PairedComputer(
            name = json.optString("name", "Computer").ifBlank { "Computer" },
            hosts = hosts,
            port = port,
            fingerprintSha256 = fp,
            token = token,
        )
    }.getOrNull()

    fun save(pc: PairedComputer) {
        val json = JSONObject()
            .put("name", pc.name)
            .put("hosts", JSONArray(pc.hosts))
            .put("port", pc.port)
            .put("fp", pc.fingerprintSha256.lowercase(Locale.ROOT))
            .put("token", pc.token)
        val target = file()
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".tmp")
        tmp.writeText(json.toString())
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        check(tmp.renameTo(target)) { "Could not save companion config" }
    }

    fun clear() {
        file().delete()
    }
}

/**
 * Strict TLS certificate pinning by exact leaf SHA-256 DER digest.
 * Never trusts arbitrary self-signed certs and never transmits tokens before the pin matches.
 */
internal object PinnedTls {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }

    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    fun context(expectedFingerprintSha256: String): Pair<SSLContext, HostnameVerifier> {
        val expected = expectedFingerprintSha256.lowercase(Locale.ROOT)
        require(HEX_64.matches(expected)) { "Invalid SHA-256 fingerprint" }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client auth not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Empty certificate chain")
                val actual = sha256Hex(leaf.encoded)
                if (!constantTimeEquals(actual, expected)) {
                    throw CertificateException("Server certificate pin mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf<TrustManager>(tm), SecureRandom())
        val verifier = HostnameVerifier { _, session ->
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                ?: return@HostnameVerifier false
            constantTimeEquals(sha256Hex(leaf.encoded), expected)
        }
        return ssl to verifier
    }
}

internal object CompanionClient {
    private fun openConnection(
        host: String,
        port: Int,
        fingerprintSha256: String,
        path: String,
        method: String,
        token: String? = null,
        connectTimeoutMs: Int = 2500,
        readTimeoutMs: Int = 15_000,
    ): HttpsURLConnection {
        val hostPart = if (':' in host && !host.startsWith('[')) "[$host]" else host
        val url = URL("https://$hostPart:$port$path")
        val (ssl, verifier) = PinnedTls.context(fingerprintSha256)
        return (url.openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = ssl.socketFactory
            hostnameVerifier = verifier
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Connection", "close")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }
    }

    private fun readBody(conn: HttpsURLConnection): Pair<Int, String> {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        return code to text
    }

    fun pair(uri: PairingUri, deviceName: String): Result<PairedComputer> = runCatching {
        var lastError: Throwable? = null
        val payload = JSONObject()
            .put("code", uri.code)
            .put("device_name", deviceName)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        for (host in uri.hosts) {
            try {
                val conn = openConnection(
                    host = host,
                    port = uri.port,
                    fingerprintSha256 = uri.fingerprintSha256,
                    path = "/v1/pair",
                    method = "POST",
                    connectTimeoutMs = 2500,
                    readTimeoutMs = 5000,
                )
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(payload.size)
                try {
                    conn.outputStream.use { it.write(payload) }
                    val (code, body) = readBody(conn)
                    if (code != 200) {
                        val reason = runCatching { JSONObject(body).optString("error") }.getOrNull()
                            .orEmpty().ifBlank { "HTTP $code" }
                        // Auth/code error came from the real server; do not retry other hosts.
                        throw CompanionHttpException(code, reason)
                    }
                    val json = JSONObject(body)
                    val token = json.getString("token")
                    val name = json.optString("name", uri.name).ifBlank { uri.name }
                    // Put the working host first so later checks connect fastest.
                    val orderedHosts = listOf(host) + uri.hosts.filter { it != host }
                    return@runCatching PairedComputer(name, orderedHosts, uri.port, uri.fingerprintSha256, token)
                } finally {
                    conn.disconnect()
                }
            } catch (e: CompanionHttpException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Could not reach computer")
    }

    fun health(pc: PairedComputer, timeoutMs: Int = 1500): ReachableComputer? {
        for (host in pc.hosts) {
            val conn = try {
                openConnection(
                    host = host,
                    port = pc.port,
                    fingerprintSha256 = pc.fingerprintSha256,
                    path = "/v1/health",
                    method = "GET",
                    token = pc.token,
                    connectTimeoutMs = timeoutMs,
                    readTimeoutMs = timeoutMs,
                )
            } catch (_: Exception) {
                continue
            }
            try {
                val (code, body) = readBody(conn)
                if (code == 200) {
                    val json = JSONObject(body)
                    val name = json.optString("name", pc.name).ifBlank { pc.name }
                    val busy = json.optString("status") == "busy"
                    val busyJob = json.optString("busy_job").ifBlank { null }
                    return ReachableComputer(pc.copy(name = name), host, busy, busyJob, json.optInt("version") >= 2, json.optInt("version") >= 3, json.optInt("version") >= 4)
                }
            } catch (_: Exception) {
                // Try next host (e.g. Tailscale if LAN is unreachable).
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    fun unpair(pc: PairedComputer) {
        for (host in pc.hosts) {
            val conn = runCatching {
                openConnection(host, pc.port, pc.fingerprintSha256, "/v1/unpair", "POST", pc.token, 1500, 1500)
            }.getOrNull() ?: continue
            try {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
                conn.outputStream.close()
                if (conn.responseCode == 200) return
            } catch (_: Exception) {
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Packs only transforms.json, points3d.ply and depth images (if present), and photos — never meta.json. */
    fun packCaptureZip(captureDir: File, zipFile: File) {
        val transforms = File(captureDir, "transforms.json")
        require(transforms.isFile) { "Missing transforms.json" }
        val imagesDir = File(captureDir, "images")
        val images = imagesDir.listFiles()
            ?.filter { it.isFile && SAFE_IMAGE_NAME.matches(it.name) }
            ?.sortedBy { it.name }
            .orEmpty()
        require(images.isNotEmpty()) { "No capture images found" }

        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            fun add(entryName: String, file: File) {
                zos.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { it.copyTo(zos, 32 * 1024) }
                zos.closeEntry()
            }
            add("transforms.json", transforms)
            val ply = File(captureDir, "points3d.ply")
            if (ply.isFile) add("points3d.ply", ply)
            val depth = File(captureDir, DEPTH_FILE)
            if (depth.isFile) add(DEPTH_FILE, depth)
            for (img in images) add("images/${img.name}", img)
        }
    }

    fun startOrAttach(pc: PairedComputer, host: String, stamp: String, preset: Preset, zipFile: File): RemoteJobStatus {
        val conn = openConnection(
            host = host,
            port = pc.port,
            fingerprintSha256 = pc.fingerprintSha256,
            path = "/v1/jobs/$stamp",
            method = "PUT",
            token = pc.token,
            connectTimeoutMs = 5000,
            readTimeoutMs = 60_000,
        )
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/zip")
        conn.setRequestProperty("X-Preset", preset.name)
        conn.setRequestProperty("X-Queue", "1")
        conn.setFixedLengthStreamingMode(zipFile.length())
        try {
            FileInputStream(zipFile).use { input ->
                conn.outputStream.use { out -> input.copyTo(out, 32 * 1024) }
            }
            val (code, body) = readBody(conn)
            if (code !in 200..202) {
                val err = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
                throw CompanionHttpException(code, err)
            }
            return parseStatus(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun get(remote: ReachableComputer, path: String, proof: String? = null): String {
        val pc = remote.computer
        val conn = openConnection(remote.host, pc.port, pc.fingerprintSha256, path, "GET", pc.token, 2500, 5000)
        if (proof != null) conn.setRequestProperty("X-Capture", proof)
        try {
            val (code, body) = readBody(conn)
            if (code != 200) throw CompanionHttpException(code, "HTTP $code")
            return body
        } finally {
            conn.disconnect()
        }
    }

    fun jobs(remote: ReachableComputer): List<RemoteJobStatus> {
        val jobs = JSONArray(get(remote, "/v1/jobs"))
        return List(jobs.length()) { parseStatus(jobs.getJSONObject(it).toString()) }
    }

    fun captureProof(dir: File): String = PinnedTls.sha256Hex(File(dir, "transforms.json").readBytes())

    fun variants(remote: ReachableComputer, stamp: String, dir: File): Set<Preset> {
        val list = try {
            JSONArray(get(remote, "/v1/scans/$stamp", captureProof(dir)))
        } catch (e: CompanionHttpException) {
            if (e.code == 404) return emptySet()
            throw e
        }
        return List(list.length()) { list.getJSONObject(it).getString("preset") }
            .mapNotNull { name -> Preset.entries.find { it.name == name } }.toSet()
    }

    fun estimates(remote: ReachableComputer, photos: Int): Map<Preset, Int> {
        val estimates = JSONObject(get(remote, "/v1/estimates/$photos"))
        return Preset.entries.associateWith { estimates.optInt(it.name) }.filterValues { it > 0 }
    }

    fun pollJob(pc: PairedComputer, host: String, stamp: String): RemoteJobStatus {
        val conn = openConnection(
            host = host,
            port = pc.port,
            fingerprintSha256 = pc.fingerprintSha256,
            path = "/v1/jobs/$stamp",
            method = "GET",
            token = pc.token,
            connectTimeoutMs = 3000,
            readTimeoutMs = 5000,
        )
        try {
            val (code, body) = readBody(conn)
            if (code != 200) throw CompanionHttpException(code, "HTTP $code")
            return parseStatus(body)
        } finally {
            conn.disconnect()
        }
    }

    fun cancelJob(pc: PairedComputer, host: String, stamp: String) {
        val conn = openConnection(
            host = host,
            port = pc.port,
            fingerprintSha256 = pc.fingerprintSha256,
            path = "/v1/jobs/$stamp/cancel",
            method = "POST",
            token = pc.token,
            connectTimeoutMs = 1500,
            readTimeoutMs = 1800,
        )
        try {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.outputStream.close()
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    fun downloadResult(
        pc: PairedComputer, host: String, stamp: String, dest: File,
        variant: Preset? = null, proof: String? = null,
    ) {
        val conn = openConnection(
            host = host,
            port = pc.port,
            fingerprintSha256 = pc.fingerprintSha256,
            path = if (variant == null) "/v1/jobs/$stamp/result" else "/v1/scans/$stamp/${variant.name}",
            method = "GET",
            token = pc.token,
            connectTimeoutMs = 5000,
            readTimeoutMs = 60_000,
        )
        if (proof != null) conn.setRequestProperty("X-Capture", proof)
        try {
            val code = conn.responseCode
            if (code != 200) throw CompanionHttpException(code, "Download failed (HTTP $code)")
            val expectedLen = conn.contentLengthLong
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(dest).buffered().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                }
            }
            if (expectedLen > 0 && total != expectedLen) {
                dest.delete()
                throw IOException("Truncated download ($total of $expectedLen bytes)")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun deleteJob(pc: PairedComputer, host: String, stamp: String) {
        val conn = openConnection(
            host = host,
            port = pc.port,
            fingerprintSha256 = pc.fingerprintSha256,
            path = "/v1/jobs/$stamp",
            method = "DELETE",
            token = pc.token,
            connectTimeoutMs = 2000,
            readTimeoutMs = 3000,
        )
        try {
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseStatus(body: String): RemoteJobStatus {
        val json = JSONObject(body)
        return RemoteJobStatus(
            stamp = json.getString("stamp"),
            preset = Preset.entries.firstOrNull { it.name == json.optString("preset") } ?: Preset.FULL,
            state = json.getString("state"),
            stage = json.optInt("stage", 1),
            step = json.optInt("step", 0),
            totalSteps = json.optInt("total_steps"),
            splats = json.optInt("splats", 0),
            summary = json.optString("summary").ifBlank { null },
            etaSeconds = json.optInt("eta_seconds").takeIf { it > 0 },
            error = json.optString("error").ifBlank { null },
        )
    }

    /** Fast TCP check used only by unit tests or diagnostics. */
    internal fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    }.getOrDefault(false)
}
