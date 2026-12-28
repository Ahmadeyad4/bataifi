package com.bataifi

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One saved card. Every field is editable by hand at any time. */
data class CardItem(
    var id: Long = System.currentTimeMillis(),
    var name: String = "",
    var type: String = TYPE_BANK,
    var number: String = "",
    var holder: String = "",
    var expiry: String = "",
    var pin: String = "",
    var cvv: String = "",
    var issuer: String = "",
    var notes: String = "",
    var uid: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("type", type)
        put("number", number)
        put("holder", holder)
        put("expiry", expiry)
        put("pin", pin)
        put("cvv", cvv)
        put("issuer", issuer)
        put("notes", notes)
        put("uid", uid)
    }

    companion object {
        const val TYPE_BANK = "مصرفية"
        const val TYPE_ID = "هوية"
        const val TYPE_ACCESS = "دخول"
        const val TYPE_TRANSIT = "نقل"
        const val TYPE_OTHER = "أخرى"
        val TYPES = listOf(TYPE_BANK, TYPE_ID, TYPE_ACCESS, TYPE_TRANSIT, TYPE_OTHER)

        fun fromJson(o: JSONObject): CardItem = CardItem(
            id = o.optLong("id", System.currentTimeMillis()),
            name = o.optString("name"),
            type = o.optString("type", TYPE_BANK),
            number = o.optString("number"),
            holder = o.optString("holder"),
            expiry = o.optString("expiry"),
            pin = o.optString("pin"),
            cvv = o.optString("cvv"),
            issuer = o.optString("issuer"),
            notes = o.optString("notes"),
            uid = o.optString("uid")
        )
    }
}

/**
 * Stores all cards as JSON encrypted with AES-GCM. The key lives in the
 * Android Keystore and never leaves the device; the ciphertext sits in a
 * private app file. Nothing here is ever logged.
 */
class CardStore(context: Context) {

    private val file = File(context.filesDir, "cards.enc")

    fun load(): MutableList<CardItem> {
        if (!file.exists()) return mutableListOf()
        return try {
            val raw = file.readBytes()
            if (raw.size <= IV_LEN) return mutableListOf()
            val iv = raw.copyOfRange(0, IV_LEN)
            val cipherText = raw.copyOfRange(IV_LEN, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = String(cipher.doFinal(cipherText), Charsets.UTF_8)
            val arr = JSONArray(plain)
            val out = mutableListOf<CardItem>()
            for (i in 0 until arr.length()) out.add(CardItem.fromJson(arr.getJSONObject(i)))
            out
        } catch (e: Exception) {
            // Corrupt/unreadable store: start empty rather than crash.
            mutableListOf()
        }
    }

    fun save(cards: List<CardItem>) {
        val arr = JSONArray()
        for (c in cards) arr.put(c.toJson())
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))
        val tmp = File(file.parentFile, "cards.enc.tmp")
        tmp.writeBytes(iv + cipherText)
        if (!tmp.renameTo(file)) {
            file.writeBytes(iv + cipherText)
            tmp.delete()
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "bataifi_store_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_LEN = 12
    }
}
