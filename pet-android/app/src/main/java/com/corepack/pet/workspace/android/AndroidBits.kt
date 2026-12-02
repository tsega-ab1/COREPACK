package com.corepack.pet.workspace

import android.content.res.AssetManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

// The files in this folder need the Android SDK, so the JVM test script does not compile them.
// Everything else in the workspace package is plain Kotlin and is tested on the JVM.

/** Reads the workspace contract (components, schemas, the app's own sources) from app/src/main/assets/workspace. */
class AssetContractFiles(private val assets: AssetManager, private val base: String = "workspace") : ContractFiles {
    override fun read(path: String): String? = try {
        assets.open("$base/$path").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (e: FileNotFoundException) {
        null
    }

    override fun list(dir: String): List<String> = (assets.list("$base/$dir") ?: emptyArray()).sorted()
}

/** The vault key lives in the Android Keystore: it cannot be read out of the phone, only used by this app. */
object AndroidKeystoreKey {
    private const val ALIAS = "cp_workspace_vault"

    fun getOrCreate(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}
