package id.sukioffice.chat.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Hash PIN Owner: SHA-256 dengan salt acak per perangkat.
 * PIN mentah tidak pernah disimpan. Ini kunci lokal perangkat, BUKAN
 * autentikasi server — relay belum memverifikasi identitas Owner
 * (perubahan relay di repo menunggu deploy dengan persetujuan terpisah).
 */
object PinHasher {
    fun newSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun hash(pin: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verify(pin: String, salt: String, expectedHash: String): Boolean =
        MessageDigest.isEqual(
            hash(pin, salt).toByteArray(Charsets.UTF_8),
            expectedHash.toByteArray(Charsets.UTF_8)
        )

    fun isValidPin(pin: String): Boolean = pin.length in 4..12 && pin.all { it.isDigit() }
}

/**
 * Akun Owner/pengendali lokal: satu akun untuk Piras di perangkat ini.
 * Nama + hash PIN + status sesi disimpan di EncryptedSharedPreferences
 * (kunci AES-256 di Android Keystore, sama seperti SecureStore).
 * Sesi bertahan antar buka aplikasi sampai logout eksplisit.
 */
class OwnerStore(context: Context) {

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        FILE_NAME,
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    val isRegistered: Boolean get() = prefs.getString(KEY_PIN_HASH, null) != null
    val isLoggedIn: Boolean get() = isRegistered && prefs.getBoolean(KEY_SESSION, false)
    val ownerName: String get() = prefs.getString(KEY_NAME, DEFAULT_NAME) ?: DEFAULT_NAME

    /** Daftarkan Owner pertama kali. False bila PIN tidak valid. */
    fun register(name: String, pin: String): Boolean {
        if (!PinHasher.isValidPin(pin)) return false
        val salt = PinHasher.newSalt()
        prefs.edit()
            .putString(KEY_NAME, name.trim().ifBlank { DEFAULT_NAME })
            .putString(KEY_SALT, salt)
            .putString(KEY_PIN_HASH, PinHasher.hash(pin, salt))
            .putBoolean(KEY_SESSION, true)
            .apply()
        return true
    }

    /** Login dengan PIN. False bila PIN salah/belum terdaftar. */
    fun login(pin: String): Boolean {
        val salt = prefs.getString(KEY_SALT, null) ?: return false
        val expected = prefs.getString(KEY_PIN_HASH, null) ?: return false
        if (!PinHasher.verify(pin, salt, expected)) return false
        prefs.edit().putBoolean(KEY_SESSION, true).apply()
        return true
    }

    fun logout() {
        prefs.edit().putBoolean(KEY_SESSION, false).apply()
    }

    companion object {
        private const val FILE_NAME = "suki_owner"
        private const val KEY_NAME = "owner_name"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_SESSION = "session_active"
        const val DEFAULT_NAME = "Piras"
    }
}
