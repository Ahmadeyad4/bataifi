package com.bataifi

import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef

/** Whatever could be read from a card. Empty fields stay for manual entry. */
data class NfcResult(
    var number: String = "",
    var holder: String = "",
    var expiry: String = "",
    var issuer: String = "",
    var uid: String = "",
    var notes: String = "",
    var isBankCard: Boolean = false,
    var message: String = ""
)

/**
 * Reads a tapped NFC tag. For bank cards it speaks EMV over IsoDep
 * (PPSE -> SELECT AID -> GET PROCESSING OPTIONS -> READ RECORD) and
 * pulls PAN / expiry / holder / label out of the TLV records.
 * PIN, CVV and balance are never exposed by a card over NFC.
 * Any failure just leaves fields empty; this never throws.
 */
object NfcCardReader {

    fun read(tag: Tag): NfcResult {
        val result = NfcResult()
        result.uid = tag.id?.joinToString("") { "%02X".format(it) } ?: ""
        val techs = tag.techList.joinToString("، ") { it.substringAfterLast('.') }

        val isoDep = IsoDep.get(tag)
        if (isoDep != null) {
            try {
                readEmv(isoDep, result)
            } catch (e: Exception) {
                // Not a readable bank card; fall through to generic info.
            } finally {
                try { isoDep.close() } catch (e: Exception) { /* ignore */ }
            }
        }

        if (result.number.isEmpty()) {
            readNdef(tag, result)
        }

        result.message = when {
            result.isBankCard && result.number.isNotEmpty() ->
                "انقرأت البطاقة. كمّل الرمز وCVV يدوياً، فهما لا يظهران عبر NFC."
            result.isBankCard ->
                "هذه بطاقة مصرفية لكن المصرف أخفى بياناتها. املأ المعلومات يدوياً."
            result.notes.isNotEmpty() ->
                "انقرأ ما هو متاح من البطاقة. كمّل الباقي يدوياً."
            else ->
                "هذه البطاقة مشفرة، ظهر منها المعرّف فقط ($techs). املأ المعلومات يدوياً."
        }
        return result
    }

    // ---------- EMV ----------

    private fun readEmv(isoDep: IsoDep, result: NfcResult) {
        isoDep.timeout = 5000
        isoDep.connect()

        // 1) PPSE directory to learn which payment applications exist.
        var aids = mutableListOf<ByteArray>()
        val ppse = transceive(isoDep, selectByName("2PAY.SYS.DDF01".toByteArray(Charsets.US_ASCII)))
        if (ppse != null) {
            val tags = mutableMapOf<String, MutableList<ByteArray>>()
            parseTlv(ppse, tags)
            tags["4F"]?.let { aids.addAll(it) }
        }
        if (aids.isEmpty()) {
            // Some cards skip PPSE; try the common AIDs directly.
            aids = COMMON_AIDS.map { hexToBytes(it) }.toMutableList()
        }

        for (aid in aids) {
            val aidHex = aid.joinToString("") { "%02X".format(it) }
            val selectResp = transceive(isoDep, selectByName(aid)) ?: continue
            result.isBankCard = true
            val selectTags = mutableMapOf<String, MutableList<ByteArray>>()
            parseTlv(selectResp, selectTags)
            labelFrom(selectTags)?.let { if (result.issuer.isEmpty()) result.issuer = it }
            brandFromAid(aidHex)?.let { brand ->
                result.issuer = if (result.issuer.isEmpty()) brand
                else if (result.issuer.contains(brand, ignoreCase = true)) result.issuer
                else "$brand - ${result.issuer}"
            }

            // 2) GET PROCESSING OPTIONS, PDOL answered with zeros.
            val pdol = selectTags["9F38"]?.firstOrNull()
            val gpoData = buildGpoData(pdol)
            val gpoResp = transceive(
                isoDep,
                byteArrayOf(0x80.toByte(), 0xA8.toByte(), 0x00, 0x00,
                    gpoData.size.toByte()) + gpoData + byteArrayOf(0x00)
            ) ?: continue

            val afl = extractAfl(gpoResp) ?: continue

            // 3) READ RECORD for every record the AFL points at.
            val recordTags = mutableMapOf<String, MutableList<ByteArray>>()
            var i = 0
            while (i + 4 <= afl.size) {
                val sfi = (afl[i].toInt() and 0xFF) shr 3
                val first = afl[i + 1].toInt() and 0xFF
                val last = afl[i + 2].toInt() and 0xFF
                for (rec in first..last) {
                    if (sfi == 0 || rec == 0) continue
                    val resp = transceive(
                        isoDep,
                        byteArrayOf(0x00, 0xB2.toByte(), rec.toByte(),
                            ((sfi shl 3) or 0x04).toByte(), 0x00)
                    ) ?: continue
                    parseTlv(resp, recordTags)
                }
                i += 4
            }

            fillFromRecords(recordTags, result)
            if (result.number.isNotEmpty()) return
        }
    }

    private fun fillFromRecords(
        tags: Map<String, MutableList<ByteArray>>,
        result: NfcResult
    ) {
        tags["5A"]?.firstOrNull()?.let { pan ->
            val digits = bcdToDigits(pan)
            if (digits.length >= 12) result.number = digits
        }
        tags["57"]?.firstOrNull()?.let { track2 ->
            val hex = track2.joinToString("") { "%02X".format(it) }
            val sep = hex.indexOf('D')
            if (sep > 0) {
                if (result.number.isEmpty()) {
                    val pan = hex.substring(0, sep).trimEnd('F')
                    if (pan.length >= 12) result.number = pan
                }
                if (result.expiry.isEmpty() && hex.length >= sep + 5) {
                    val yy = hex.substring(sep + 1, sep + 3)
                    val mm = hex.substring(sep + 3, sep + 5)
                    result.expiry = "$mm/$yy"
                }
            }
        }
        tags["5F24"]?.firstOrNull()?.let { exp ->
            val digits = bcdToDigits(exp)
            if (result.expiry.isEmpty() && digits.length >= 4) {
                result.expiry = digits.substring(2, 4) + "/" + digits.substring(0, 2)
            }
        }
        tags["5F20"]?.firstOrNull()?.let { name ->
            val holder = String(name, Charsets.US_ASCII).trim().trim('/')
            if (holder.isNotEmpty()) result.holder = holder
        }
        if (result.issuer.isEmpty()) labelFrom(tags)?.let { result.issuer = it }
    }

    private fun labelFrom(tags: Map<String, MutableList<ByteArray>>): String? {
        for (tag in listOf("50", "9F12")) {
            tags[tag]?.firstOrNull()?.let { v ->
                val s = String(v, Charsets.US_ASCII).trim()
                if (s.isNotEmpty()) return s
            }
        }
        return null
    }

    private fun brandFromAid(aidHex: String): String? = when {
        aidHex.startsWith("A000000003") -> "Visa"
        aidHex.startsWith("A000000004") -> "Mastercard"
        aidHex.startsWith("A000000025") -> "Amex"
        aidHex.startsWith("A000000228") -> "mada"
        aidHex.startsWith("A000000065") -> "JCB"
        aidHex.startsWith("A000000333") -> "UnionPay"
        aidHex.startsWith("A000000324") -> "Discover"
        else -> null
    }

    private val COMMON_AIDS = listOf(
        "A0000000031010", // Visa credit/debit
        "A0000000032010", // Visa Electron
        "A0000000041010", // Mastercard
        "A0000000043060", // Maestro
        "A000000025010801", // Amex
        "A0000002281010", // mada
        "A000000333010101" // UnionPay
    )

    private fun selectByName(name: ByteArray): ByteArray =
        byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, name.size.toByte()) +
            name + byteArrayOf(0x00)

    /** PDOL is a list of tag+length; answer every requested field with zeros. */
    private fun buildGpoData(pdol: ByteArray?): ByteArray {
        if (pdol == null || pdol.isEmpty()) return byteArrayOf(0x83.toByte(), 0x00)
        var total = 0
        var i = 0
        while (i < pdol.size) {
            val first = pdol[i].toInt() and 0xFF
            i++
            if (first and 0x1F == 0x1F) {
                while (i < pdol.size) {
                    val b = pdol[i].toInt() and 0xFF
                    i++
                    if (b and 0x80 == 0) break
                }
            }
            if (i >= pdol.size) break
            total += pdol[i].toInt() and 0xFF
            i++
        }
        return byteArrayOf(0x83.toByte(), total.toByte()) + ByteArray(total)
    }

    private fun extractAfl(gpoResp: ByteArray): ByteArray? {
        if (gpoResp.isEmpty()) return null
        return when (gpoResp[0].toInt() and 0xFF) {
            0x80 -> {
                // Format 1: length, AIP (2 bytes), then AFL.
                if (gpoResp.size < 4) null
                else gpoResp.copyOfRange(4, gpoResp.size)
            }
            else -> {
                val tags = mutableMapOf<String, MutableList<ByteArray>>()
                parseTlv(gpoResp, tags)
                tags["94"]?.firstOrNull()
            }
        }
    }

    /** Sends an APDU; returns the payload only on status 9000, else null. */
    private fun transceive(isoDep: IsoDep, apdu: ByteArray): ByteArray? {
        val resp = try {
            isoDep.transceive(apdu)
        } catch (e: Exception) {
            return null
        }
        if (resp.size < 2) return null
        val sw1 = resp[resp.size - 2].toInt() and 0xFF
        val sw2 = resp[resp.size - 1].toInt() and 0xFF
        if (sw1 != 0x90 || sw2 != 0x00) return null
        return resp.copyOfRange(0, resp.size - 2)
    }

    // ---------- TLV ----------

    /** Parses BER-TLV, recursing into constructed templates. */
    private fun parseTlv(data: ByteArray, out: MutableMap<String, MutableList<ByteArray>>) {
        var i = 0
        while (i < data.size) {
            val first = data[i].toInt() and 0xFF
            if (first == 0x00 || first == 0xFF) { i++; continue }
            val tagStart = i
            i++
            if (first and 0x1F == 0x1F) {
                while (i < data.size) {
                    val b = data[i].toInt() and 0xFF
                    i++
                    if (b and 0x80 == 0) break
                }
            }
            if (i >= data.size) break
            val tag = data.copyOfRange(tagStart, i)
                .joinToString("") { "%02X".format(it) }
            var len = data[i].toInt() and 0xFF
            i++
            when {
                len == 0x81 -> {
                    if (i >= data.size) break
                    len = data[i].toInt() and 0xFF
                    i++
                }
                len == 0x82 -> {
                    if (i + 1 >= data.size) break
                    len = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
                    i += 2
                }
                len and 0x80 != 0 -> break // indefinite/other long forms: stop safely
            }
            if (len < 0 || i + len > data.size) break
            val value = data.copyOfRange(i, i + len)
            out.getOrPut(tag) { mutableListOf() }.add(value)
            if (first and 0x20 != 0) parseTlv(value, out) // constructed template
            i += len
        }
    }

    private fun bcdToDigits(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it) }.trimEnd('F')

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    // ---------- NDEF (non-bank cards) ----------

    private fun readNdef(tag: Tag, result: NfcResult) {
        val ndef = Ndef.get(tag) ?: return
        try {
            ndef.connect()
            val message = ndef.cachedNdefMessage ?: ndef.ndefMessage ?: return
            for (record in message.records) {
                val text = recordText(record) ?: continue
                if (text.isBlank()) continue
                val digitsOnly = text.filter { it.isDigit() }
                if (result.number.isEmpty() && digitsOnly.length == text.trim().length &&
                    digitsOnly.length >= 6
                ) {
                    result.number = digitsOnly
                } else if (!result.notes.contains(text)) {
                    result.notes = if (result.notes.isEmpty()) text
                    else result.notes + "\n" + text
                }
            }
        } catch (e: Exception) {
            // Unreadable NDEF: UID alone is still useful.
        } finally {
            try { ndef.close() } catch (e: Exception) { /* ignore */ }
        }
    }

    private fun recordText(record: NdefRecord): String? {
        if (record.tnf != NdefRecord.TNF_WELL_KNOWN) return null
        return when {
            record.type.contentEquals(NdefRecord.RTD_TEXT) -> {
                val payload = record.payload
                if (payload.isEmpty()) null
                else {
                    val langLen = payload[0].toInt() and 0x3F
                    if (1 + langLen > payload.size) null
                    else String(
                        payload, 1 + langLen, payload.size - 1 - langLen,
                        Charsets.UTF_8
                    )
                }
            }
            record.type.contentEquals(NdefRecord.RTD_URI) -> {
                val payload = record.payload
                if (payload.isEmpty()) null
                else {
                    val prefix = URI_PREFIXES.getOrElse(payload[0].toInt() and 0xFF) { "" }
                    prefix + String(payload, 1, payload.size - 1, Charsets.UTF_8)
                }
            }
            else -> null
        }
    }

    private val URI_PREFIXES = arrayOf(
        "", "http://www.", "https://www.", "http://", "https://",
        "tel:", "mailto:", "ftp://anonymous:anonymous@", "ftp://ftp.",
        "ftps://", "sftp://", "smb://", "nfs://", "ftp://", "dav://",
        "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:",
        "sip:", "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://",
        "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
        "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:",
        "urn:nfc:"
    )
}
