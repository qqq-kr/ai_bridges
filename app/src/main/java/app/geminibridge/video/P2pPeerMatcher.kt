package app.geminibridge.video

object P2pPeerMatcher {
    private val KNOWN_PREFIXES = listOf(
        "CYAN", "AIMB-", "M08", "W610", "GLASS", "O_", "Q_",
    )

    fun matchesPairedPeer(
        peerName: String?,
        peerAddress: String?,
        pairedName: String?,
        pairedMac: String?,
    ): Boolean {
        val candidate = peerName?.trim().orEmpty()
        val macNoColon = pairedMac?.replace(":", "")?.uppercase().orEmpty()

        if (candidate.isNotBlank() && macNoColon.length == 12 &&
            candidate.uppercase().endsWith(macNoColon)
        ) {
            return true
        }
        if (!pairedName.isNullOrBlank() && candidate.equals(pairedName.trim(), ignoreCase = true)) {
            return true
        }
        if (!pairedMac.isNullOrBlank() && peerAddress.equals(pairedMac, ignoreCase = true)) {
            return true
        }
        val shortSuffix = macNoColon.takeLast(4)
        if (shortSuffix.length == 4 && candidate.uppercase().endsWith("_$shortSuffix")) {
            return true
        }
        val upper = candidate.uppercase()
        return KNOWN_PREFIXES.any { upper.startsWith(it) || upper.contains(it) }
    }

    fun subnetPrefix(ip: String): String? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}."
    }

    fun isVerifiedP2pInterface(
        interfaceName: String,
        addresses: List<String>,
        glassesIp: String,
    ): Boolean {
        val lowerIf = interfaceName.lowercase()
        val isP2pIf = lowerIf.contains("p2p")
        val prefix = subnetPrefix(glassesIp)
        val matchesSubnet = prefix != null && addresses.any { it.startsWith(prefix) }
        return isP2pIf || matchesSubnet
    }
}
