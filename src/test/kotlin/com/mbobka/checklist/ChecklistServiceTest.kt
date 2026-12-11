package com.mbobka.checklist

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.runBlocking
import com.mbobka.checklist.model.Item
import java.nio.file.Files
import java.nio.file.Path

class ChecklistServiceTest : BasePlatformTestCase() {
    private lateinit var file: Path
    private lateinit var service: ChecklistService

    // The service hops to the EDT itself, so the test body must not occupy it.
    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        super.setUp()
        file = FileUtil.createTempDirectory("checklist", null).toPath().resolve("CHECKLIST.md")
        ChecklistSettings.getInstance(project).filePath = file.toString()
        service = ChecklistService.getInstance(project)
    }

    override fun tearDown() {
        try {
            ChecklistSettings.getInstance(project).filePath = ChecklistSettings.DEFAULT_FILE
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun load(text: String) {
        Files.writeString(file, text)
        reload()
    }

    private fun reload() = runBlocking { service.reload(refresh = true) }

    private fun item(text: String): Item = service.snapshot.checklist.items.single { it.text == text }

    private fun onDisk(): String = service.readFromDisk(file)

    /** Reloads until [condition] holds: the IDE picks up external changes asynchronously. */
    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; snapshot text:\n${service.snapshot.checklist.text}" }
            runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }
            reload()
            Thread.sleep(50)
        }
    }

    fun testMissingFileGivesEmptySnapshot() {
        reload()
        assertNull(service.snapshot.file)
        assertEquals(0, service.snapshot.checklist.total)
    }

    fun testLoadsFile() {
        load("# T\n- [ ] a\n- [x] b\n")
        assertNotNull(service.snapshot.file)
        assertEquals(2, service.snapshot.checklist.total)
        assertEquals(1, service.snapshot.checklist.done)
    }

    fun testToggleWritesToDiskAndUpdatesSnapshot() {
        load("# T\n- [ ] a\n- [x] b\n")
        val line = runInEdtAndGet { service.toggle(item("a")) }
        assertEquals(1, line)
        assertEquals("# T\n- [x] a\n- [x] b\n", onDisk())
        assertTrue(item("a").checked)
    }

    fun testEditsChain() {
        load("# T\n- [ ] a\n")
        runInEdtAndWait {
            assertEquals(2, service.addAfter(item("a"), "b"))
            assertEquals(2, service.addChild(item("a"), "a1"))
            assertEquals(1, service.move(item("b"), -1))
            assertEquals(2, service.rename(item("a"), "first"))
            assertEquals(3, service.delete(item("a1")))
        }
        assertEquals("# T\n- [ ] b\n- [ ] first\n", onDisk())
    }

    fun testStaleItemIsRejected() {
        load("- [ ] a\n- [ ] b\n")
        val stale = item("a")
        runInEdtAndWait {
            val document = FileDocumentManager.getInstance().getDocument(service.snapshot.file!!)!!
            WriteCommandAction.runWriteCommandAction(project, Runnable { document.insertString(0, "- [ ] new\n") })
            assertNull(service.toggle(stale))
            assertEquals("- [ ] new\n- [ ] a\n- [ ] b\n", document.text)
            // The failed edit must have brought the snapshot up to date.
            assertEquals(3, service.snapshot.checklist.total)
        }
    }

    fun testNotifiesListeners() {
        load("- [ ] a\n")
        var calls = 0
        service.addListener(testRootDisposable) { calls++ }
        runInEdtAndWait { service.toggle(item("a")) }
        assertEquals(1, calls)
    }

    fun testExternalChangeIsPickedUp() {
        load("- [ ] a\n")
        Files.writeString(file, "- [x] a\n- [ ] b\n")
        waitFor { service.snapshot.checklist.total == 2 }
        assertTrue(item("a").checked)
    }

    fun testCreateFile() {
        reload()
        assertNull(service.snapshot.file)
        assertNull(runInEdtAndGet { service.createFile() })
        assertTrue(Files.exists(file))
        assertNotNull(service.snapshot.file)
        runInEdtAndWait { service.addAtEnd("first") }
        assertEquals("# Checklist\n\n- [ ] first\n", onDisk())
    }
}
