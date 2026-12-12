package app.tunnelight.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The UI is the only writer. A successful AtomicFile rename publishes one complete revision. */
class Storage(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "profile.bin"))
    private val key: SecretKey by lazy {
        val alias = "tunnelight-profile-v1"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    fun load() =
        if (file.baseFile.exists()) Profile.decode(Crypto.open(file.readFully(), key))
        else Profile()

    fun save(profile: Profile) {
        val bytes = Crypto.seal(profile.encode(), key)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (ex: Exception) {
            file.failWrite(output)
            throw ex
        }
    }
}
