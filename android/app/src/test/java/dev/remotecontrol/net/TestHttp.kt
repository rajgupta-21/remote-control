package dev.remotecontrol.net

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * A client for tests that never asks the real DNS about a made-up address. A failing lookup took up to 10 seconds
 * on a laptop whose DNS was slow, so these tests failed without anything being wrong in the app.
 */
internal fun testHttp(): OkHttpClient = OkHttpClient.Builder().dns(object : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        if (hostname.endsWith(".invalid")) throw UnknownHostException(hostname) else Dns.SYSTEM.lookup(hostname)
}).build()
