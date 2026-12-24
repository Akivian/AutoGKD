package li.gkd.app.agent

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import li.gkd.app.settings.SettingsStorage
import li.gkd.app.ui.home.TaskDraft
import li.gkd.app.ui.home.TaskLibrary

class TaskLibraryTest {
    @Test
    fun preservesParametersAcrossOwnersAndProtectsUnreadableFile() = runBlocking {
        val files = object : SettingsStorage {
            var data: String? = null
            override fun read(filename: String) = data
            override fun writeAtomically(filename: String, text: String) { data = text }
        }
        val task = TaskDraft("click", "5", "17")
        val library = TaskLibrary { files }
        library.add(task)
        library.add(task)
        val reopened = TaskLibrary { files }
        reopened.load()
        assertEquals(listOf(task), reopened.shortcuts.value)
        reopened.remove(task)
        library.load()
        assertTrue(library.shortcuts.value.isEmpty())
        files.data = """[{"goal":"old","packages":["a"]}]"""
        library.load()
        assertEquals(li.gkd.app.agent.AgentCapability.OBSERVE, library.shortcuts.value.single().level)
        library.add(task)
        reopened.load()
        assertEquals(task, reopened.shortcuts.value.first())
        assertEquals(li.gkd.app.agent.AgentCapability.OBSERVE, reopened.shortcuts.value.last().level)
        files.data = "{"
        library.add(task)
        assertTrue(library.failed.value)
        assertEquals("{", files.data)
    }
}
