package li.gkd.app.agent

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import li.gkd.app.agent.AgentAction.Type
import li.gkd.app.agent.harness.*
import li.gkd.app.app
import li.gkd.app.app.applicationScope
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.settings.SettingsRepository

@Serializable
private class Profile(val settings: AgentSettings, val token: String) {
    fun client() =
        OpenAiCompatibleClient(
            settings.baseUrl,
            token,
            settings.model,
            MutableStateFlow(settings.consent),
            settings.jsonOutput,
        )
}

// Rotate between two Keystore entries. Never replace the key backing the committed file.
private object Profiles {
    private val file
        get() = AtomicFile(app.noBackupFilesDir.resolve("agent-profile"))

    private fun alias(slot: Int) = "autogkd.profile.$slot"

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun read(): Profile? {
        val record = file
        if (!record.baseFile.exists()) return null
        val data = record.readFully()
        require(data.size >= 29 && data[0].toInt() in 0..1)
        val key = store().getKey(alias(data[0].toInt()), null) as SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 1, 12))
        return Json.decodeFromString<Profile>(
            cipher.doFinal(data, 13, data.size - 13).decodeToString(),
        )
    }

    fun write(value: Profile) {
        val record = file
        val slot =
            if (record.baseFile.exists() && record.openRead().use { it.read() } == 0) 1 else 0
        val spec =
            KeyGenParameterSpec.Builder(
                    alias(slot),
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        val key =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply { init(spec) }
                .generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val data = cipher.doFinal(Json.encodeToString(value).encodeToByteArray())
        check(cipher.iv.size == 12)
        val output = record.startWrite()
        try {
            output.write(slot)
            output.write(cipher.iv)
            output.write(data)
            output.fd.sync()
            record.finishWrite(output)
        } catch (error: Throwable) {
            record.failWrite(output)
            throw error
        }
    }
}

private class MatchingStarted : Exception()

object AndroidAgentHost : AgentHost {
    private val mutex = Mutex()
    @Volatile private var profile: Profile? = null
    private var admitted: Profile? = null
    override val runs: AgentRuns = AgentRunController(applicationScope(), ::reject, ::runTask)

    override suspend fun load(): AgentSettings? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val value = Profiles.read()
                profile = value
                value?.settings?.let { it.copy(allowedPackages = it.allowedPackages.toSet()) }
            }
        }

    override suspend fun save(settings: AgentSettings, apiKey: String) =
        withContext(Dispatchers.IO) {
            require(
                app.packageName !in settings.allowedPackages &&
                    settings.allowedPackages.none { it.isBlank() },
            )
            val next =
                Profile(
                    settings.copy(allowedPackages = settings.allowedPackages.toSet()),
                    apiKey.trim(),
                )
            next.client().close()
            mutex.withLock {
                check(
                    runs.state.value !is AgentRunState.Running &&
                        runs.state.value !is AgentRunState.Stopping,
                )
                Profiles.write(next)
                profile = next
            }
        }

    override suspend fun testConnection(): Boolean =
        withContext(Dispatchers.IO) {
            val saved = profile ?: return@withContext false
            if (!saved.settings.consent) return@withContext false
            saved.client().use {
                val reply = it.request("Reply with a JSON object.", "Return {\"ok\":true}")
                reply.error == null && reply.content.isNotBlank()
            }
        }

    private fun reject(request: AgentRequest): AgentStart.Reason? {
        val saved = profile ?: return AgentStart.Reason.MODEL_UNCONFIGURED
        return when {
            mutex.isLocked -> AgentStart.Reason.MODEL_UNCONFIGURED
            !saved.settings.consent -> AgentStart.Reason.CONSENT_REQUIRED
            app.packageName in request.allowedPackages || !saved.settings.permits(request) ->
                AgentStart.Reason.OUT_OF_SCOPE
            SettingsRepository.settings.value.enableMatch -> AgentStart.Reason.MATCH_ENABLED
            AndroidAutomationSessions.service == null -> AgentStart.Reason.SERVICE_UNAVAILABLE
            else -> {
                admitted = saved
                null
            }
        }
    }

    private suspend fun runTask(
        request: AgentRequest,
        report: (AgentProgress) -> Unit,
    ): AgentOutcome {
        val saved = checkNotNull(admitted)
        admitted = null
        val task = request.deviceTask()
        return try {
            withContext(Dispatchers.IO) {
                val monitor = launch {
                    SettingsRepository.settings.first { it.enableMatch }
                    throw MatchingStarted()
                }
                try {
                    saved.client().use { client ->
                        AndroidAgentSession(task).use { session ->
                            val guarded = DecisionModel { system, user ->
                                if (!session.canSend() || profile?.settings != saved.settings)
                                    ModelReply("", error = "Session changed")
                                else client.request(system, user)
                            }
                            val progress = RunProgress(report)
                            val entry = session.enter(guarded, progress)
                            entry
                                ?: AgentRunner(guarded, progress)
                                    .run(task, session, report)
                                    .toOutcome()
                        }
                    }
                } finally {
                    monitor.cancel()
                }
            }
        } catch (_: MatchingStarted) {
            AgentOutcome(AgentEnd.MATCH_ENABLED)
        }
    }
}

fun AgentRequest.deviceTask(): AgentTask {
    val actions = mutableSetOf(Type.WAIT)
    if (capability >= AgentCapability.INTERACT) {
        actions.addAll(listOf(Type.CLICK, Type.SWIPE, Type.BACK, Type.OPEN_APP))
    }
    if (capability >= AgentCapability.FULL) {
        actions.addAll(listOf(Type.INPUT, Type.LONG_PRESS))
    }
    return AgentTask(goal, allowedPackages, actions, maxSteps, timeoutMillis, 10)
}
