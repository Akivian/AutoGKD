package li.gkd.app.agent

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import li.gkd.app.app.AppCatalogSnapshot
import li.gkd.app.app.AppCatalogState
import li.gkd.app.model.AppInventory
import li.gkd.app.state.Loadable
import li.gkd.app.platform.PlatformResult
import li.gkd.app.ui.home.*

class AgentConfigurationTest {
    private val settings = AgentSettings("https://example.org", "demo", setOf("a", "b"), consent = true)

    @Test
    fun defaultsRespectGrantAndNeverUpgradeObservation() {
        val observe = settings.copy(capability = AgentCapability.OBSERVE)
        assertEquals(AgentCapability.INTERACT, TaskDraft().withinLimit(settings).level)
        assertEquals(AgentCapability.OBSERVE, TaskDraft().withinLimit(observe).level)
        val read = TaskDraft(level = AgentCapability.OBSERVE)
        assertEquals(read, read.withinLimit(settings))
    }

    @Test
    fun failedReadAllowsExplicitReplacement() = runBlocking {
        val host = Host().apply { failRead = true }
        val config = AgentConfiguration(PlatformResult.Success(host), "self", this)
        yield()
        assertEquals(ConfigStatus.LOAD_ERROR, config.state.value.status)
        config.save(settings, "")
        assertNull(host.saved)
        config.save(settings, "replacement")
        yield()
        assertEquals(ConfigStatus.SAVED, config.state.value.status)
        assertEquals(settings, host.saved)
    }

    @Test
    fun catalogRefreshKeepsCandidatesAndSkipsDuplicateInventory() = runBlocking {
        val failure = IllegalStateException()
        val ready = AppCatalogState(snapshot = AppCatalogSnapshot(AppInventory(apps = emptyList())))
        val source = flowOf(
            AppCatalogState(), AppCatalogState(failure = failure), ready,
            ready.copy(refreshing = true), ready.copy(failure = failure),
            AppCatalogState(snapshot = AppCatalogSnapshot(AppInventory(userId = 2, apps = emptyList()))),
        )
        var calls = 0
        val expected = PlatformResult.Success(listOf(AgentAppOption("a", "A")))
        val results = agentCandidates(source) {
            calls++
            if (it.userId == 2) throw failure
            expected
        }.toList()
        assertEquals(2, calls)
        assertEquals(3, results.size)
        assertEquals(Loadable.Loading, results.first())
        assertIs<Loadable.Failure>(results[1])
        assertEquals(expected, results.last().value)
    }

    private class Host : AgentHost, AgentRuns {
        override val runs: AgentRuns get() = this
        override val state = MutableStateFlow<AgentRunState>(AgentRunState.Idle)
        var saved: AgentSettings? = null
        var failRead = false
        var failWrite = false
        var tests = 0
        var starts = 0
        var request: AgentRequest? = null
        override suspend fun load(): AgentSettings? {
            check(!failRead)
            return saved
        }
        override suspend fun save(settings: AgentSettings, apiKey: String) {
            check(!failWrite && apiKey.isNotBlank())
            saved = settings
        }
        override suspend fun testConnection(): Boolean {
            tests++
            return true
        }
        override fun start(request: AgentRequest): AgentStart {
            starts++
            this.request = request
            return AgentStart.Accepted("one")
        }
        override fun stop(runId: String) = Unit
    }

    @Test
    fun missingHostIsUnavailable() = runBlocking {
        val config = AgentConfiguration(PlatformResult.Unsupported, "self", this)
        config.save(settings, "dummy")
        config.test()
        assertEquals(ConfigStatus.UNAVAILABLE, config.state.value.status)
        assertEquals(PlatformResult.Unsupported, config.runs)
    }

    @Test
    fun readRetryAndFailedSaveKeepLastGrant() = runBlocking {
        val host = Host().apply { failRead = true }
        val config = AgentConfiguration(PlatformResult.Success(host), "self", this)
        yield()
        assertEquals(ConfigStatus.LOAD_ERROR, config.state.value.status)
        host.failRead = false
        config.reload()
        yield()
        assertEquals(ConfigStatus.READY, config.state.value.status)
        assertNull(config.state.value.settings)
        config.save(settings, "dummy")
        yield()
        assertEquals(settings, config.state.value.settings)
        host.failWrite = true
        config.save(settings.copy(capability = AgentCapability.FULL), "dummy")
        yield()
        assertEquals(ConfigStatus.SAVE_ERROR, config.state.value.status)
        assertEquals(settings, config.state.value.settings)
        assertEquals(0, host.tests)
        config.test()
        config.test()
        yield()
        assertEquals(1, host.tests)
        assertEquals(ConfigStatus.CONNECTED, config.state.value.status)
    }

    @Test
    fun observeIsNeitherSavedNorStartedNorRaised() = runBlocking {
        val host = Host().apply { saved = settings }
        val config = AgentConfiguration(PlatformResult.Success(host), "self", this)
        yield()
        config.save(settings.copy(capability = AgentCapability.OBSERVE), "dummy")
        yield()
        assertEquals(settings, host.saved)
        val composer = TaskComposer(config.runs) { config.state.value.settings }
        val draft = TaskDraft("read", packages = setOf("a"), level = AgentCapability.OBSERVE)
        composer.edit(draft)
        assertEquals(
            PlatformResult.Success(AgentStart.Rejected(AgentStart.Reason.OUT_OF_SCOPE)),
            composer.submit(),
        )
        assertEquals(draft, composer.draft.value)
        assertEquals(0, host.starts)
        composer.edit(draft.copy(level = AgentCapability.INTERACT))
        composer.submit()
        assertEquals(1, host.starts)
    }

    @Test
    fun savedObserveLimitLoadsUnchangedAndBlocksHigherTask() = runBlocking {
        val observe = settings.copy(capability = AgentCapability.OBSERVE)
        val host = Host().apply { saved = observe }
        val config = AgentConfiguration(PlatformResult.Success(host), "self", this)
        yield()
        assertEquals(observe, config.state.value.settings)
        val composer = TaskComposer(config.runs) { config.state.value.settings }
        composer.edit(TaskDraft("tap", packages = setOf("a")))
        assertEquals(
            PlatformResult.Success(AgentStart.Rejected(AgentStart.Reason.OUT_OF_SCOPE)),
            composer.submit(),
        )
        config.save(settings, "dummy")
        yield()
        composer.submit()
        assertEquals(1, host.starts)
    }

    @Test
    fun dispatchChecksSavedScopeAtSendTime() = runBlocking {
        val host = Host().apply { saved = settings.copy(allowedPackages = setOf("a", "b", "self")) }
        val config = AgentConfiguration(PlatformResult.Success(host), "self", this)
        yield()
        val composer = TaskComposer(config.runs) { config.state.value.settings }
        assertSame(host, composer.runs)
        val draft = TaskDraft("check", packages = setOf("a", "b"))
        fun reject(value: TaskDraft, reason: AgentStart.Reason) {
            composer.edit(value)
            assertEquals(PlatformResult.Success(AgentStart.Rejected(reason)), composer.submit())
            assertEquals(value, composer.draft.value)
        }
        reject(TaskDraft("legacy"), AgentStart.Reason.INVALID_REQUEST)
        reject(draft.copy(packages = setOf("self")), AgentStart.Reason.OUT_OF_SCOPE)
        reject(draft.copy(level = AgentCapability.FULL), AgentStart.Reason.OUT_OF_SCOPE)
        config.save(settings.copy(consent = false), "dummy")
        yield()
        reject(draft, AgentStart.Reason.CONSENT_REQUIRED)
        assertEquals(0, host.starts)
        config.save(settings, "dummy")
        yield()
        composer.submit()
        composer.submit()
        assertEquals(1, host.starts)
        assertEquals(draft.request(), host.request)
        assertEquals(draft, host.request?.editableDraft())
    }
}
