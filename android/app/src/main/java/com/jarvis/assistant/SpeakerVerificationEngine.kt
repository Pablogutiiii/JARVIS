package com.jarvis.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import org.jtransforms.fft.FloatFFT_1D
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

internal class SpeakerVerificationEngine(context: Context) {
    companion object {
        private const val MODEL_URL = "https://raw.githubusercontent.com/Gautham495/react-native-nitro-speaker-id/f1a248869f0d2ecc6160918fede7b2ae6524b570/docs/models/ecapa-body-192.tflite"
        private const val MODEL_BYTES = 83344372L
        private const val MODEL_GIT_BLOB_SHA1 = "2cb7be4d2f12da11571e2337e0b49c39c6cbf4b6"
        private const val PREFS = "jarvis_local_speaker_profile"
        private const val PROFILE_KEY = "encrypted_embedding"
        private const val KEY_ALIAS = "jarvis_speaker_profile_key"
        const val DEFAULT_THRESHOLD = 0.40f
    }

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val modelLock = Any()
    private var model: CompiledModel? = null
    private val mel = MelSpectrogram(16000, 400, 160, 80)

    fun hasProfile(): Boolean = !preferences.getString(PROFILE_KEY, null).isNullOrBlank()

    fun prepareModel() {
        synchronized(modelLock) {
            if (model != null) return
            val folder = File(appContext.filesDir, "speaker-model").apply { mkdirs() }
            val modelFile = File(folder, "ecapa-body-192.tflite")
            if (!modelFile.exists() || modelFile.length() != MODEL_BYTES ||
                gitBlobSha1(modelFile) != MODEL_GIT_BLOB_SHA1
            ) {
                modelFile.delete()
                val temporary = File(folder, "ecapa-body-192.tflite.download")
                temporary.delete()
                downloadModel(temporary)
                if (temporary.length() != MODEL_BYTES ||
                    gitBlobSha1(temporary) != MODEL_GIT_BLOB_SHA1
                ) {
                    temporary.delete()
                    throw IllegalStateException("El modelo descargado no ha superado la comprobación de integridad.")
                }
                if (!temporary.renameTo(modelFile)) {
                    temporary.copyTo(modelFile, overwrite = true)
                    temporary.delete()
                }
            }
            model = CompiledModel.create(modelFile.absolutePath, CompiledModel.Options(Accelerator.CPU))
        }
    }

    private fun downloadModel(destination: File) {
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 120000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "JARVIS-Android")
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("No se pudo descargar el modelo (HTTP \${connection.responseCode}).")
            }
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(1024 * 256)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun gitBlobSha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(("blob " + file.length() + "\u0000").toByteArray(Charsets.UTF_8))
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 256)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun enroll(pcm: ShortArray) {
        prepareModel()
        saveEncryptedProfile(embed(pcm))
    }

    fun verify(pcm: ShortArray): Pair<Boolean, Float> {
        prepareModel()
        val saved = readEncryptedProfile() ?: return false to -1f
        val current = embed(pcm)
        var score = 0f
        for (i in 0 until minOf(saved.size, current.size)) score += saved[i] * current[i]
        return (score >= DEFAULT_THRESHOLD) to score
    }

    private fun embed(pcm: ShortArray): FloatArray {
        val currentModel = model ?: throw IllegalStateException("El modelo de voz no está cargado.")
        if (pcm.size < 16000) throw IllegalArgumentException("La grabación es demasiado corta.")
        val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
        val features = mel.compute(samples)
        if (features.isEmpty()) throw IllegalArgumentException("No se ha detectado audio suficiente.")

        val targetFrames = 150
        val bins = 80
        val frames = features.size / bins
        val fixed = FloatArray(targetFrames * bins)
        if (frames >= targetFrames) {
            val start = (frames - targetFrames) / 2
            System.arraycopy(features, start * bins, fixed, 0, fixed.size)
        } else {
            System.arraycopy(features, 0, fixed, 0, features.size)
        }

        val inputs = currentModel.createInputBuffers()
        val outputs = currentModel.createOutputBuffers()
        try {
            inputs[0].writeFloat(fixed)
            currentModel.run(inputs, outputs)
            val result = outputs[0].readFloat()
            var norm = 0f
            for (value in result) norm += value * value
            norm = sqrt(norm) + 1e-9f
            return FloatArray(result.size) { result[it] / norm }
        } finally {
            inputs.forEach { it.close() }
            outputs.forEach { it.close() }
        }
    }

    private fun saveEncryptedProfile(embedding: FloatArray) {
        val raw = ByteBuffer.allocate(embedding.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        embedding.forEach(raw::putFloat)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(raw.array())
        preferences.edit().putString(
            PROFILE_KEY,
            Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        ).apply()
    }

    private fun readEncryptedProfile(): FloatArray? {
        val encoded = preferences.getString(PROFILE_KEY, null) ?: return null
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= 12) return null
            val iv = combined.copyOfRange(0, 12)
            val ciphertext = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val bytes = cipher.doFinal(ciphertext)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            FloatArray(bytes.size / 4) { buffer.float }
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun deleteProfile() {
        preferences.edit().remove(PROFILE_KEY).apply()
    }

    fun close() {
        synchronized(modelLock) {
            model?.close()
            model = null
        }
    }
}

private class MelSpectrogram(
    private val sampleRate: Int,
    private val nFft: Int,
    private val hopLength: Int,
    private val nMels: Int
) {
    private val paddedN = nFft.nextPowerOfTwo()
    private val halfN = paddedN / 2
    private val window = FloatArray(nFft) { i ->
        0.5f * (1f - cos(2f * PI.toFloat() * i / (nFft - 1)))
    }
    private val filters = buildMelFilterbank()
    private val fft = FloatFFT_1D(paddedN.toLong())

    fun compute(pcm: FloatArray): FloatArray {
        if (pcm.size < nFft) return FloatArray(0)
        val frames = 1 + (pcm.size - nFft) / hopLength
        val result = FloatArray(frames * nMels)
        val fftBuffer = FloatArray(paddedN)
        val power = FloatArray(halfN + 1)

        for (frame in 0 until frames) {
            val start = frame * hopLength
            for (i in 0 until nFft) fftBuffer[i] = pcm[start + i] * window[i]
            for (i in nFft until paddedN) fftBuffer[i] = 0f
            fft.realForward(fftBuffer)
            power[0] = fftBuffer[0] * fftBuffer[0]
            power[halfN] = fftBuffer[1] * fftBuffer[1]
            for (k in 1 until halfN) {
                val re = fftBuffer[2 * k]
                val im = fftBuffer[2 * k + 1]
                power[k] = re * re + im * im
            }
            for (m in 0 until nMels) {
                var energy = 0f
                val filter = filters[m]
                for (k in 0..halfN) energy += power[k] * filter[k]
                result[frame * nMels + m] = 10f * log10(maxOf(energy, 1e-10f))
            }
        }

        var maximum = Float.NEGATIVE_INFINITY
        for (value in result) if (value > maximum) maximum = value
        val floor = maximum - 80f
        for (i in result.indices) if (result[i] < floor) result[i] = floor

        val means = FloatArray(nMels)
        for (t in 0 until frames) for (m in 0 until nMels) means[m] += result[t * nMels + m]
        for (m in 0 until nMels) means[m] /= frames.toFloat()
        for (t in 0 until frames) for (m in 0 until nMels) result[t * nMels + m] -= means[m]
        return result
    }

    private fun buildMelFilterbank(): Array<FloatArray> {
        fun hzToMel(hz: Float) = 2595f * log10(1f + hz / 700f)
        fun melToHz(mel: Float) = 700f * (10f.pow(mel / 2595f) - 1f)
        val melMin = hzToMel(0f)
        val melMax = hzToMel(sampleRate / 2f)
        val melPoints = FloatArray(nMels + 2) { i ->
            melMin + i * (melMax - melMin) / (nMels + 1)
        }
        val hzPoints = FloatArray(nMels + 2) { melToHz(melPoints[it]) }
        val bins = FloatArray(nMels + 2) { i -> hzPoints[i] * halfN / (sampleRate / 2f) }
        return Array(nMels) { m ->
            FloatArray(halfN + 1) { k ->
                val x = k.toFloat()
                when {
                    x < bins[m] || x > bins[m + 2] -> 0f
                    x < bins[m + 1] -> (x - bins[m]) / (bins[m + 1] - bins[m])
                    else -> (bins[m + 2] - x) / (bins[m + 2] - bins[m + 1])
                }
            }
        }
    }
}

private fun Int.nextPowerOfTwo(): Int {
    var value = 1
    while (value < this) value = value shl 1
    return value
}
