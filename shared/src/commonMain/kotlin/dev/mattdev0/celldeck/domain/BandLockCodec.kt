package dev.mattdev0.celldeck.domain

import dev.mattdev0.celldeck.model.BandLockState
import dev.mattdev0.celldeck.model.CellLockEntry
import dev.mattdev0.celldeck.model.CellLockState
import dev.mattdev0.celldeck.net.ZltProtocol
import dev.mattdev0.celldeck.net.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Encodes/decodes ZLT cmd 161 hex band bitmasks and cmd 160 physical cell lock records.
 */
object BandLockCodec {

    fun parseBandMaskHex(hexMask: String): Set<Int> {
        val clean = hexMask.trim()
        if (clean.isEmpty() || clean.all { it == '0' }) return emptySet()
        val bitsMsb = buildString(clean.length * 4) {
            for (ch in clean) {
                val nibble = ch.digitToIntOrNull(16) ?: continue
                append(nibble.toString(2).padStart(4, '0'))
            }
        }
        val bitsLsbFirst = bitsMsb.reversed()
        val bands = linkedSetOf<Int>()
        for (i in bitsLsbFirst.indices) {
            if (bitsLsbFirst[i] == '1') {
                bands.add(i + 1)
            }
        }
        return bands
    }

    fun encodeBandMaskHex(bands: Set<Int>): String {
        if (bands.isEmpty()) return "0"
        val maxBand = bands.max()
        val bitCount = ((maxBand + 3) / 4) * 4
        val bitsLsb = CharArray(bitCount) { '0' }
        for (band in bands) {
            if (band in 1..bitCount) {
                bitsLsb[band - 1] = '1'
            }
        }
        val bitsMsb = bitsLsb.reversed().joinToString("")
        val hex = StringBuilder(bitsMsb.length / 4)
        for (i in bitsMsb.indices step 4) {
            val nibble = bitsMsb.substring(i, i + 4).toInt(2)
            hex.append(nibble.toString(16))
        }
        return hex.toString().trimStart('0').ifEmpty { "0" }
    }

    fun parseCmd161(obj: JsonObject): BandLockState {
        if (ZltProtocol.isLimitedAccess(obj)) {
            return BandLockState(restricted = true)
        }
        val supported4gHex = obj.str("custom_band_4g_mask")
            .takeIf { it.isNotBlank() && it != "0" }
            ?: obj.str("all_band_4g")
        val supported5gHex = obj.str("custom_band_5g_mask")
            .takeIf { it.isNotBlank() && it != "0" }
            ?: obj.str("all_band_5g")

        val supported4g = parseBandMaskHex(supported4gHex).sorted()
        val supported5g = parseBandMaskHex(supported5gHex).sorted()
        val hasAnyBandData = supported4g.isNotEmpty() || supported5g.isNotEmpty()

        return BandLockState(
            band4gEnabled = obj.str("band_4g_switch") == "1",
            supported4gBands = supported4g,
            locked4gBands = parseBandMaskHex(obj.str("band_4g_mask")),
            band5gEnabled = obj.str("band_5g_switch") == "1",
            supported5gBands = supported5g,
            locked5gBands = parseBandMaskHex(obj.str("band_5g_mask")),
            restricted = !hasAnyBandData,
        )
    }

    fun buildCmd161Payload(state: BandLockState): Map<String, JsonElement> = buildMap {
        put("band4gRadio", JsonPrimitive(if (state.band4gEnabled) "1" else "0"))
        put("lock4gBand", JsonPrimitive(encodeBandMaskHex(state.locked4gBands)))
        put("band5gRadio", JsonPrimitive(if (state.band5gEnabled) "1" else "0"))
        put("lock5gBand", JsonPrimitive(encodeBandMaskHex(state.locked5gBands)))
    }

    fun parseCmd160(obj: JsonObject): CellLockState {
        if (ZltProtocol.isLimitedAccess(obj)) {
            return CellLockState(restricted = true)
        }
        val lteFreqs = obj.str("lte_lock_freq").splitCsv()
        val ltePcis = obj.str("lte_lock_pci").splitCsv()
        val lteEntries = lteFreqs.indices.map { i ->
            CellLockEntry(freq = lteFreqs[i], pci = ltePcis.getOrElse(i) { "" })
        }

        val nrBands = obj.str("nr_lock_cell_band").splitCsv()
        val nrFreqs = obj.str("nr_lock_freq").splitCsv()
        val nrPcis = obj.str("nr_lock_pci").splitCsv()
        val nrCount = maxOf(nrBands.size, nrFreqs.size, nrPcis.size)
        val nrEntries = (0 until nrCount).mapNotNull { i ->
            val freq = nrFreqs.getOrElse(i) { "" }
            val pci = nrPcis.getOrElse(i) { "" }
            val band = nrBands.getOrElse(i) { "" }
            if (freq.isBlank() && pci.isBlank() && band.isBlank()) null
            else CellLockEntry(band = band, freq = freq, pci = pci)
        }

        return CellLockState(
            lteLockEnabled = obj.str("lte_lock_sw") == "1",
            lteStatus = lockStatusLabel(obj.str("lock_4g_flag")),
            lteEntries = lteEntries,
            nrLockEnabled = obj.str("nr_lock_sw") == "1",
            nrStatus = lockStatusLabel(obj.str("lock_5g_flag")),
            nrEntries = nrEntries,
            currentLteFreq = obj.str("FREQ"),
            currentLtePci = obj.str("PCI"),
            currentNrBand = obj.str("current_band_5g"),
            currentNrFreq = obj.str("FREQ_5G"),
            currentNrPci = obj.str("PCI_5G"),
            requiresReboot = obj.str("lockPhy_isRest") == "1",
            restricted = false,
        )
    }

    private fun lockStatusLabel(flag: String): String = when (flag) {
        "1" -> "Locked"
        "-1" -> "Lock Failed"
        else -> "Unlocked"
    }

    private fun String.splitCsv(): List<String> =
        if (isBlank()) emptyList() else split(",").map { it.trim() }.filter { it.isNotEmpty() }
}
