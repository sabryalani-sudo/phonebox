package app.lumen.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.lumen.core.hub.HomeStore
import app.lumen.core.model.Credentials
import app.lumen.core.model.HomeConfig
import app.lumen.core.net.LocalNetwork
import app.lumen.ui.theme.ThemeMode
import app.lumen.ui.theme.UiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

/**
 * Lights, rooms and scenes go in a plain JSON file; keys and passwords are encrypted with a key that
 * lives in the Android Keystore and never leaves the phone. Backups are off for the same reason.
 */
class AndroidHomeStore(context: Context) : HomeStore {
    private val dir = context.filesDir
    private val configFile = File(dir, "home.json")
    private val secretFile = File(dir, "credentials.bin")

    override suspend fun loadConfig(): HomeConfig? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(HomeConfig.serializer(), configFile.readText()) }.getOrNull()
    }

    override suspend fun saveConfig(config: HomeConfig) = withContext(Dispatchers.IO) {
        atomicWrite(configFile, json.encodeToString(HomeConfig.serializer(), config).encodeToByteArray())
    }

    override suspend fun loadCredentials(): Credentials = withContext(Dispatchers.IO) {
        runCatching {
            val plain = decrypt(secretFile.readBytes())
            json.decodeFromString(Credentials.serializer(), plain.decodeToString())
        }.getOrDefault(Credentials())
    }

    override suspend fun saveCredentials(credentials: Credentials) = withContext(Dispatchers.IO) {
        atomicWrite(secretFile, encrypt(json.encodeToString(Credentials.serializer(), credentials).encodeToByteArray()))
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val iv = c.iv
        return byteArrayOf(iv.size.toByte()) + iv + c.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val n = blob[0].toInt()
        val iv = blob.copyOfRange(1, 1 + n)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        return c.doFinal(blob.copyOfRange(1 + n, blob.size))
    }

    private companion object {
        const val ALIAS = "lumen-credentials"
    }
}

/** Wi-Fi details for discovery: the subnet's broadcast address, and the multicast lock Govee needs. */
class AndroidNetwork(context: Context) : LocalNetwork {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun broadcastAddress(): String {
        // Prefer the Wi-Fi network even when a VPN owns the default route.
        val networks = connectivity.allNetworks.sortedByDescending {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        for (n in networks) {
            val caps = connectivity.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val link = connectivity.getLinkProperties(n) ?: continue
            val v4 = link.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress } ?: continue
            val addr = v4.address.address
            val ip = ((addr[0].toInt() and 0xff) shl 24) or ((addr[1].toInt() and 0xff) shl 16) or ((addr[2].toInt() and 0xff) shl 8) or (addr[3].toInt() and 0xff)
            val mask = if (v4.prefixLength == 0) 0 else -1 shl (32 - v4.prefixLength)
            val b = ip or mask.inv()
            return "${(b ushr 24) and 0xff}.${(b ushr 16) and 0xff}.${(b ushr 8) and 0xff}.${b and 0xff}"
        }
        return "255.255.255.255"
    }

    override suspend fun <T> withMulticast(block: suspend () -> T): T {
        val lock = wifi.createMulticastLock("lumen-discovery").apply { setReferenceCounted(true) }
        lock.acquire()
        try {
            return block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }
}

/** Theme choices, which are not secret and fine in plain preferences. */
class UiPrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun load() = UiPrefs(
        themeMode = runCatching { ThemeMode.valueOf(prefs.getString("theme", null) ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
        dynamicColor = prefs.getBoolean("dynamic", true),
    )

    fun save(p: UiPrefs) = prefs.edit().putString("theme", p.themeMode.name).putBoolean("dynamic", p.dynamicColor).apply()
}

