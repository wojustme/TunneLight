package app.tunnelight.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

object Crypto {
    fun seal(text: String, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(text.toByteArray())
    }

    fun open(data: ByteArray, key: SecretKey): String {
        require(data.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8)
    }

    private fun derive(password: String, salt: ByteArray): SecretKey {
        require(password.length >= 8 && salt.size == 16)
        val spec = PBEKeySpec(password.toCharArray(), salt, 210000, 256)
        return try {
            SecretKeySpec(
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded,
                "AES",
            )
        } finally {
            spec.clearPassword()
        }
    }

    fun export(profile: Profile, password: String): String {
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val data = seal(profile.encode(), derive(password, salt))
        return obj(
                "format" to "TunneLight/1",
                "salt" to Base64.getEncoder().encodeToString(salt),
                "ciphertext" to Base64.getEncoder().encodeToString(data),
            )
            .toString()
    }

    fun restore(text: String, password: String): Profile {
        val json = JSONObject(text)
        require(json.getString("format") == "TunneLight/1")
        val key = derive(password, Base64.getDecoder().decode(json.getString("salt")))
        return Profile.decode(open(Base64.getDecoder().decode(json.getString("ciphertext")), key))
    }
}
