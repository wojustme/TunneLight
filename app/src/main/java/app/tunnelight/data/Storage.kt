package app.tunnelight.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.lang.ref.WeakReference
import java.security.KeyStore
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.json.JSONObject

/**
 * A selection belongs to exactly one encrypted snapshot. Crypto.seal prefixes each full save with
 * a fresh 12-byte GCM IV. Binding the selection to that IV also invalidates it on backup restore.
 */
internal data class Selection(val snapshot: String, val selected: String, val revision: Long) {
    fun encode() =
        obj("snapshot" to snapshot, "selected" to selected, "revision" to revision).toString()

    fun applyTo(base: Profile, id: String): Profile {
        if (id != snapshot || revision <= base.revision) return base
        require(selected != AUTO && base.selected != AUTO && base.nodes.any { it.id == selected })
        return base.copy(selected = selected, revision = revision)
    }

    companion object {
        fun decode(json: String) =
            with(JSONObject(json)) {
                Selection(getString("snapshot"), getString("selected"), getLong("revision"))
            }

        fun between(previous: Profile, next: Profile, id: String): Selection? {
            if (
                previous.selected == AUTO ||
                    next.selected == AUTO ||
                    previous.selected == next.selected ||
                    next.revision != previous.revision + 1 ||
                    next.current == null ||
                    previous.copy(selected = next.selected, revision = next.revision) != next
            ) return null
            return Selection(id, next.selected, next.revision)
        }
    }
}

/** The UI is the only writer. Each change atomically replaces just one encrypted file. */
class Storage(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "profile.bin"))
    private val selection = AtomicFile(File(context.noBackupFilesDir, "selection.bin"))
    private var snapshot = ""
    // Reuse a profile already held by the UI/service, without retaining nodes after disconnect.
    private var last = WeakReference<Profile>(null)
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

    private fun snapshotId(iv: ByteArray) = Base64.getEncoder().encodeToString(iv)

    // A reader in :vpn must not let AtomicFile.openRead clean up a concurrent writer's .new file.
    // Android 10 still needs AtomicFile's legacy backup recovery.
    private fun AtomicFile.publishedBytes() =
        if (Build.VERSION.SDK_INT >= 30) baseFile.readBytes() else readFully()

    fun load(): Profile {
        if (!file.baseFile.exists()) return Profile()
        val update =
            try {
                if (selection.baseFile.exists()) selection.publishedBytes() else null
            } catch (_: FileNotFoundException) {
                // A full save published a new snapshot and removed the old selection.
                null
            }
        val cached = last.get()
        if (cached != null && update != null) {
            val iv = ByteArray(12)
            DataInputStream(file.baseFile.inputStream()).use { it.readFully(iv) }
            if (snapshotId(iv) == snapshot) return withSelection(cached, snapshot, update)
        }
        val bytes = file.publishedBytes()
        val base = Profile.decode(Crypto.open(bytes, key))
        return withSelection(base, snapshotId(bytes.copyOf(12)), update)
    }

    private fun withSelection(base: Profile, id: String, update: ByteArray?): Profile {
        val profile = update?.let { Selection.decode(Crypto.open(it, key)).applyTo(base, id) } ?: base
        snapshot = id
        last = WeakReference(profile)
        return profile
    }

    fun save(profile: Profile) {
        val change = last.get()?.let { Selection.between(it, profile, snapshot) }
        if (change != null) {
            selection.replace(Crypto.seal(change.encode(), key))
        } else {
            val bytes = Crypto.seal(profile.encode(), key)
            file.replace(bytes)
            snapshot = snapshotId(bytes.copyOf(12))
            // A crash before cleanup is harmless because the previous IV no longer matches.
            selection.delete()
        }
        last = WeakReference(profile)
    }

    private fun AtomicFile.replace(bytes: ByteArray) {
        val output = startWrite()
        try {
            output.write(bytes)
            finishWrite(output)
        } catch (ex: Exception) {
            failWrite(output)
            throw ex
        }
    }
}
