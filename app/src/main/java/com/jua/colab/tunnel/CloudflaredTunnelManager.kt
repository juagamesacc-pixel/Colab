package com.jua.colab.tunnel

import android.content.Context
import android.net.ConnectivityManager
import android.util.Base64
import com.jua.colab.domain.model.TunnelState
import com.jua.colab.engine.ColabSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.io.InputStreamReader
import java.security.KeyStore
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.math.min

class CloudflaredTunnelManager(
    private val context: Context,
    private val sessionManager: ColabSessionManager
) {
    companion object {
        private val TRYCLOUDFLARE_REGEX = Regex("""https://[a-z0-9-]+\.trycloudflare\.com""")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var supervisorJob: Job? = null
    private var activeProcess: Process? = null
    @Volatile
    private var shouldRun = false
    private var dnsForwarderSocket: DatagramSocket? = null
    private var dnsForwarderJob: Job? = null

    fun start(localPort: Int = 8765) {
        shouldRun = true
        supervisorJob?.cancel()
        supervisorJob = scope.launch {
            val binary = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
            if (!binary.exists() || !binary.canExecute()) {
                sessionManager.updateTunnelState(
                    TunnelState.BinaryMissing(
                        "Bundle ARM64 libcloudflared.so in app/src/main/jniLibs/arm64-v8a/ for public trycloudflare URLs. Local MCP is live at http://127.0.0.1:$localPort/mcp (adb forward tcp:$localPort tcp:$localPort)."
                    )
                )
                return@launch
            }

            startDnsForwarder(parseDnsUpstreams(resolveActiveDnsServers()))

            var backoffSec = 2
            var attempt = 0
            val workDir = File(context.cacheDir, "cloudflared").apply { mkdirs() }
            val caBundleFile = ensureAndroidCaBundle(workDir)
            while (isActive && shouldRun) {
                sessionManager.updateTunnelState(TunnelState.Starting)
                try {
                    val dnsServers = resolveActiveDnsServers()
                    val protocol = if (attempt % 2 == 0) "http2" else "auto"
                    attempt++

                    val pb = ProcessBuilder(
                        binary.absolutePath,
                        "tunnel",
                        "--no-autoupdate",
                        "--protocol",
                        protocol,
                        "--metrics",
                        "127.0.0.1:0",
                        "--url",
                        "http://127.0.0.1:$localPort"
                    ).apply {
                        directory(workDir)
                        redirectErrorStream(true)
                        environment()["HOME"] = workDir.absolutePath
                        environment()["TMPDIR"] = workDir.absolutePath
                        environment()["XDG_CONFIG_HOME"] = workDir.absolutePath
                        environment()["GODEBUG"] = "netdns=go"
                        environment()["CLOUDFLARED_DNS_SERVERS"] = dnsServers
                        if (caBundleFile != null) {
                            environment()["SSL_CERT_FILE"] = caBundleFile.absolutePath
                        }
                        environment()["SSL_CERT_DIR"] = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts"
                    }

                    val proc = pb.start()
                    writeResolvConf(workDir, dnsServers)
                    activeProcess = proc
                    val tailLogs = ArrayDeque<String>(25)

                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (isActive && shouldRun) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isNotEmpty()) {
                                if (tailLogs.size >= 25) tailLogs.removeFirst()
                                tailLogs.addLast(trimmed)
                            }
                            val match = TRYCLOUDFLARE_REGEX.find(line)
                            if (match != null) {
                                backoffSec = 2
                                sessionManager.updateTunnelState(TunnelState.Connected("${match.value}/mcp"))
                            }
                        }
                    }

                    val exitCode = proc.waitFor()
                    if (shouldRun) {
                        val detail = extractErrorDetail(tailLogs)
                        val msg = if (detail != null) {
                            "cloudflared exited (code $exitCode): $detail"
                        } else {
                            "cloudflared exited (code $exitCode)"
                        }
                        sessionManager.updateTunnelState(
                            TunnelState.Error(
                                message = msg,
                                retryInSec = backoffSec
                            )
                        )
                        delay(backoffSec * 1000L)
                        backoffSec = min(backoffSec * 2, 30)
                    }
                } catch (t: Throwable) {
                    if (shouldRun) {
                        sessionManager.updateTunnelState(
                            TunnelState.Error(
                                message = t.message ?: "Tunnel launch failed",
                                retryInSec = backoffSec
                            )
                        )
                        delay(backoffSec * 1000L)
                        backoffSec = min(backoffSec * 2, 30)
                    }
                } finally {
                    activeProcess?.destroyForcibly()
                    activeProcess = null
                }
            }
        }
    }

    fun restart(localPort: Int = 8765) {
        stop()
        start(localPort)
    }

    fun stop() {
        shouldRun = false
        stopDnsForwarder()
        supervisorJob?.cancel()
        supervisorJob = null
        activeProcess?.destroyForcibly()
        activeProcess = null
        sessionManager.updateTunnelState(TunnelState.Stopped)
    }

    private fun ensureAndroidCaBundle(workDir: File): File? {
        return runCatching {
            val caFile = File(workDir, "ca-certificates.crt")
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val x509Tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: return null
            val issuers = x509Tm.acceptedIssuers
            if (issuers.isNullOrEmpty()) return null
            caFile.bufferedWriter().use { writer ->
                for (cert in issuers) {
                    val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
                    writer.write("-----BEGIN CERTIFICATE-----\n")
                    for (line in b64.chunked(64)) {
                        writer.write(line)
                        writer.write("\n")
                    }
                    writer.write("-----END CERTIFICATE-----\n")
                }
            }
            caFile.takeIf { it.exists() && it.length() > 0L }
        }.getOrNull()
    }

    private fun extractErrorDetail(logs: ArrayDeque<String>): String? {
        if (logs.isEmpty()) return null
        val priority = logs.lastOrNull { line ->
            line.contains(" ERR ", ignoreCase = false) ||
                line.contains("error", ignoreCase = true) ||
                line.contains("failed", ignoreCase = true) ||
                line.contains("fatal", ignoreCase = true) ||
                line.contains("refused", ignoreCase = true) ||
                line.contains("lookup ", ignoreCase = true)
        }
        return (priority ?: logs.lastOrNull())
            ?.replace(Regex("""^\d{4}-\d{2}-\d{2}T[\d:.]+Z\s+"""), "")
            ?.take(240)
    }

    /**
     * Drops a resolv.conf into the tunnel HOME/workdir with the filtered
     * resolver list (no loopback stubs). Harmless where ignored, and helps
     * resolvers that look beside $HOME instead of /etc — Android has no
     * usable /etc/resolv.conf, which is how the [::1]:53 failure arises.
     */
    private fun writeResolvConf(workDir: File, dnsServers: String) {
        runCatching {
            val lines = dnsServers.split(',')
                .map { it.trim().removeSuffix(":53").removeSurrounding("[", "]") }
                .filter { it.isNotBlank() }
                .joinToString("\n") { "nameserver $it" }
            if (lines.isNotBlank()) {
                File(workDir, "resolv.conf").writeText(lines + "\n")
            }
        }
    }

    /**
     * Local DNS forwarder on 127.0.0.1:53.
     *
     * cloudflared's Go resolver reads /etc/resolv.conf, which Android apps
     * cannot provide; with nothing there it falls back to loopback DNS
     * ([127.0.0.1]:53 / [::1]:53) and every SRV/A lookup dies with
     * "lookup … on [::1]:53: connection refused". Serving those queries
     * ourselves — relaying each packet verbatim to the real resolvers
     * (network DNS, then 1.1.1.1/8.8.8.8) — fixes resolution without
     * needing cloudflared's run-only --dns-resolver-addrs flag (quick
     * tunnels reject it) or any env var (quick mode ignores them all;
     * verified against the bundled binary). If binding :53 is denied,
     * we silently fall back to today's behaviour.
     */
    private fun startDnsForwarder(upstreams: List<Pair<String, Int>>) {
        if (dnsForwarderSocket?.isClosed == false || upstreams.isEmpty()) return
        val socket = runCatching {
            DatagramSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 53))
            }
        }.getOrNull() ?: return
        dnsForwarderSocket = socket
        dnsForwarderJob = scope.launch {
            val buffer = ByteArray(4096)
            while (isActive && !socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                var receiveFailed = false
                try {
                    socket.receive(packet)
                } catch (e: Exception) {
                    if (socket.isClosed) break
                    receiveFailed = true
                }
                if (receiveFailed) continue
                val query = packet.data.copyOf(packet.length)
                val clientAddress = packet.address
                val clientPort = packet.port
                launch {
                    for ((host, port) in upstreams) {
                        val upstreamSocket = runCatching { DatagramSocket() }.getOrNull() ?: continue
                        try {
                            upstreamSocket.soTimeout = 2500
                            upstreamSocket.connect(InetAddress.getByName(host), port)
                            upstreamSocket.send(DatagramPacket(query, query.size))
                            val respBuffer = ByteArray(4096)
                            val resp = DatagramPacket(respBuffer, respBuffer.size)
                            upstreamSocket.receive(resp)
                            runCatching {
                                socket.send(DatagramPacket(respBuffer, resp.length, clientAddress, clientPort))
                            }
                            break
                        } catch (e: Exception) {
                            // Try the next upstream resolver.
                        } finally {
                            upstreamSocket.close()
                        }
                    }
                }
            }
        }
    }

    private fun stopDnsForwarder() {
        dnsForwarderJob?.cancel()
        dnsForwarderJob = null
        runCatching { dnsForwarderSocket?.close() }
        dnsForwarderSocket = null
    }

    private fun parseDnsUpstreams(dnsServers: String): List<Pair<String, Int>> =
        dnsServers.split(',').mapNotNull { raw ->
            val entry = raw.trim()
            if (entry.isBlank()) {
                null
            } else if (entry.startsWith("[")) {
                val close = entry.indexOf(']')
                if (close < 0) {
                    null
                } else {
                    val host = entry.substring(1, close)
                    val port = entry.substringAfter("]:", "53").toIntOrNull() ?: 53
                    host to port
                }
            } else {
                val idx = entry.lastIndexOf(':')
                if (idx < 0) entry to 53
                else entry.substring(0, idx) to (entry.substring(idx + 1).toIntOrNull() ?: 53)
            }
        }

    private fun resolveActiveDnsServers(): String {
        val defaults = listOf("1.1.1.1:53", "8.8.8.8:53")
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val props = cm.getLinkProperties(network)
            val formatted = props?.dnsServers
                ?.mapNotNull { it.hostAddress?.substringBefore('%')?.trim() }
                ?.filter { addr ->
                    val lower = addr.lowercase()
                    lower.isNotBlank() &&
                        !lower.startsWith("fe80:", ignoreCase = true) &&
                        // Loopback stubs ([::1] / 127.0.0.1) make cloudflared's
                        // Go resolver fail SRV lookups with "connection refused"
                        // ("lookup … on [::1]:53") — never offer them; the
                        // public defaults appended below take over instead.
                        lower != "::1" && lower != "127.0.0.1" &&
                        lower != "0.0.0.0" && lower != "::"
                }
                ?.sortedBy { if (it.contains(":")) 1 else 0 } // prefer IPv4 DNS first on dual-stack mobile
                ?.map { addr -> if (addr.contains(":")) "[$addr]:53" else "$addr:53" }
                .orEmpty()
            (formatted + defaults).distinct().joinToString(",")
        }.getOrDefault(defaults.joinToString(","))
    }
}
