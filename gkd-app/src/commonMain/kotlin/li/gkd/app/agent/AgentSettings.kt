package li.gkd.app.agent

import kotlinx.serialization.Serializable

/** The key is never a field in a request, progress snapshot or serialized preferences. */
@Serializable
data class AgentSettings(
    val baseUrl: String,
    val model: String,
    val allowedPackages: Set<String>,
    val capability: AgentCapability = AgentCapability.INTERACT,
    val jsonOutput: Boolean = true,
    val consent: Boolean = false,
) {
    fun permits(request: AgentRequest): Boolean =
        allowedPackages.containsAll(request.allowedPackages) && request.capability <= capability
}

interface AgentHost {
    val runs: AgentRuns

    suspend fun load(): AgentSettings?

    suspend fun save(settings: AgentSettings, apiKey: String)

    suspend fun testConnection(): Boolean
}
