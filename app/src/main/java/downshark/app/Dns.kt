package downshark.app

import downshark.engine.LocalProxy
import downshark.engine.PrivateDns

object DnsChoice {
    private class Service(val name: String, val address: String, vararg val known: String)

    private val services = linkedMapOf(
        "cloudflare" to Service("Cloudflare", "https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1", "2606:4700:4700::1111"),
        "google" to Service("Google", "https://dns.google/dns-query", "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888"),
        "quad9" to Service("Quad9 (blocks harmful sites)", "https://dns.quad9.net/dns-query", "9.9.9.9", "149.112.112.112", "2620:fe::fe"),
        "adguard" to Service("AdGuard (blocks ads)", "https://dns.adguard-dns.com/dns-query", "94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff"),
    )
    const val OWN = "own"
    val options = listOf("" to "Off") + services.map { it.key to it.value.name } + (OWN to "Other address")

    private var current: Triple<String, PrivateDns, LocalProxy>? = null

    fun make(choice: String, own: String): PrivateDns? = if (choice == OWN) own.trim().takeIf { it.startsWith("https://") }?.let { runCatching { PrivateDns(it) }.getOrNull() }
        else services[choice]?.let { PrivateDns(it.address, it.known.toList()) }

    @Synchronized fun use(choice: String, own: String): Pair<PrivateDns, Int>? {
        val key = if (choice == OWN) own.trim() else choice
        current?.let { (used, dns, proxy) -> if (used == key) return dns to proxy.port; proxy.close(); current = null }
        val dns = make(choice, own) ?: return null
        val proxy = LocalProxy(dns)
        current = Triple(key, dns, proxy)
        return dns to proxy.port
    }
}
