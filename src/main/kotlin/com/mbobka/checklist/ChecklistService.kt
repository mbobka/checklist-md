package com.mbobka.checklist

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mbobka.checklist.model.Checklist
import com.mbobka.checklist.model.ChecklistEdits
import com.mbobka.checklist.model.ChecklistParser
import com.mbobka.checklist.model.EditResult
import com.mbobka.checklist.model.Item
import com.mbobka.checklist.model.ItemPlace
import com.mbobka.checklist.model.Section
import com.mbobka.checklist.model.SectionPlace
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Keeps the parsed checklist in sync with the file's document and applies edits to it.
 * The document is the only source of truth: every edit re-parses it first, so a stale tree can never
 * corrupt the file.
 */
@Service(Service.Level.PROJECT)
class ChecklistService(private val project: Project, private val scope: CoroutineScope) : Disposable {

    /** [file] is null when the checklist file does not exist. */
    class Snapshot(val file: VirtualFile?, val checklist: Checklist)

    @Volatile
    var snapshot: Snapshot = Snapshot(null, EMPTY)
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val reloadRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(VirtualFileManager.VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
                override fun after(events: List<VFileEvent>) {
                    if (events.any(::affectsTarget)) reloadRequests.tryEmit(Unit)
                }
            })
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (touchesTarget(file.path)) reloadRequests.tryEmit(Unit)
            }
        }, this)

        scope.launch {
            reloadRequests.collectLatest {
                delay(RELOAD_DELAY_MS)
                reload(refresh = false)
            }
        }
        refresh()
    }

    /** [listener] is called on the EDT whenever [snapshot] changes. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        Disposer.register(parent) { listeners.remove(listener) }
    }

    fun targetPath(): Path? = try {
        val configured = Path.of(ChecklistSettings.getInstance(project).filePath)
        when {
            configured.isAbsolute -> configured.normalize()
            else -> project.basePath?.let { Path.of(it).resolve(configured).normalize() }
        }
    } catch (_: InvalidPathException) {
        null
    }

    /** Re-reads the file from disk, picking up changes the IDE has not noticed yet. */
    fun refresh() {
        scope.launch { reload(refresh = true) }
    }

    fun settingsChanged() = refresh()

    suspend fun reload(refresh: Boolean) {
        if (refresh) {
            val path = targetPath()
            if (path != null) {
                withContext(Dispatchers.IO) {
                    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)?.refresh(false, false)
                }
            }
        }
        val next = readAction { computeSnapshot() }
        withContext(Dispatchers.EDT) { publish(next) }
    }

    @RequiresEdt
    fun toggle(section: Section): Int? = edit(ChecklistBundle.message("command.toggle")) { checklist ->
        checklist.resolve(section)?.let { ChecklistEdits.toggleSection(checklist, it) }
    }

    @RequiresEdt
    fun toggle(item: Item): Int? = edit(ChecklistBundle.message("command.toggle")) { checklist ->
        checklist.resolve(item)?.let(ChecklistEdits::toggle)
    }

    @RequiresEdt
    fun rename(item: Item, text: String): Int? = edit(ChecklistBundle.message("command.rename")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.rename(it, text) }
    }

    @RequiresEdt
    fun delete(item: Item): Int? = edit(ChecklistBundle.message("command.delete")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.delete(checklist, it) }
    }

    @RequiresEdt
    fun addAfter(item: Item, text: String): Int? = edit(ChecklistBundle.message("command.add")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.addAfter(checklist, it, text) }
    }

    @RequiresEdt
    fun addChild(item: Item, text: String): Int? = edit(ChecklistBundle.message("command.add")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.addChild(checklist, it, text) }
    }

    @RequiresEdt
    fun addToSection(section: Section, text: String): Int? = edit(ChecklistBundle.message("command.add")) { checklist ->
        checklist.resolve(section)?.let { ChecklistEdits.addToSection(checklist, it, text) }
    }

    @RequiresEdt
    fun addAtEnd(text: String): Int? = edit(ChecklistBundle.message("command.add")) { checklist ->
        ChecklistEdits.addAtEnd(checklist, text)
    }

    @RequiresEdt
    fun renameSection(section: Section, text: String): Int? = edit(ChecklistBundle.message("command.rename.section")) { checklist ->
        checklist.resolve(section)?.let { ChecklistEdits.renameSection(checklist, it, text) }
    }

    @RequiresEdt
    fun deleteSection(section: Section): Int? = edit(ChecklistBundle.message("command.delete.section")) { checklist ->
        checklist.resolve(section)?.let { ChecklistEdits.deleteSection(checklist, it) }
    }

    /** Adds a heading of [level] after the block of [after], or at the end of the file when [after] is null. */
    @RequiresEdt
    fun addSection(after: Section?, level: Int, title: String): Int? = edit(ChecklistBundle.message("command.add.section")) { checklist ->
        val anchor = if (after == null) null else checklist.resolve(after) ?: return@edit null
        ChecklistEdits.addSection(checklist, anchor, level, title)
    }

    @RequiresEdt
    fun move(item: Item, delta: Int): Int? = edit(ChecklistBundle.message("command.move")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.move(checklist, it, delta) }
    }

    @RequiresEdt
    fun moveItem(item: Item, place: ItemPlace): Int? = edit(ChecklistBundle.message("command.move")) { checklist ->
        val current = checklist.resolve(item) ?: return@edit null
        val target = checklist.resolve(place) ?: return@edit null
        ChecklistEdits.moveItem(checklist, current, target)
    }

    @RequiresEdt
    fun moveSection(section: Section, place: SectionPlace): Int? = edit(ChecklistBundle.message("command.move.section")) { checklist ->
        val current = checklist.resolve(section) ?: return@edit null
        val target = checklist.resolve(place) ?: return@edit null
        ChecklistEdits.moveSection(checklist, current, target)
    }

    @RequiresEdt
    fun indent(item: Item): Int? = edit(ChecklistBundle.message("command.indent")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.indent(checklist, it) }
    }

    @RequiresEdt
    fun outdent(item: Item): Int? = edit(ChecklistBundle.message("command.outdent")) { checklist ->
        checklist.resolve(item)?.let { ChecklistEdits.outdent(checklist, it) }
    }

    @RequiresEdt
    fun itemToSection(item: Item, place: SectionPlace): Int? = edit(ChecklistBundle.message("command.to.section")) { checklist ->
        val current = checklist.resolve(item) ?: return@edit null
        val target = checklist.resolve(place) ?: return@edit null
        ChecklistEdits.itemToSection(checklist, current, target)
    }

    @RequiresEdt
    fun mergeInto(section: Section, target: Section): Int? = edit(ChecklistBundle.message("command.merge.section")) { checklist ->
        val current = checklist.resolve(section) ?: return@edit null
        val into = checklist.resolve(target) ?: return@edit null
        ChecklistEdits.mergeInto(checklist, current, into)
    }

    /** Removes the completed items and sections under [scope], or in the whole file when it is null. */
    @RequiresEdt
    fun removeCompleted(scope: Section?): Int? = edit(ChecklistBundle.message("command.remove.completed")) { checklist ->
        val current = if (scope == null) null else checklist.resolve(scope) ?: return@edit null
        ChecklistEdits.removeCompleted(checklist, current)
    }

    private fun Checklist.resolve(place: ItemPlace): ItemPlace? = when (place) {
        is ItemPlace.Before -> resolve(place.item)?.let { ItemPlace.Before(it) }
        is ItemPlace.After -> resolve(place.item)?.let { ItemPlace.After(it) }
        is ItemPlace.LastChildOf -> resolve(place.item)?.let { ItemPlace.LastChildOf(it) }
        is ItemPlace.SectionStart -> resolve(place.section)?.let { ItemPlace.SectionStart(it) }
    }

    private fun Checklist.resolve(place: SectionPlace): SectionPlace? = when (place) {
        is SectionPlace.Before -> resolve(place.section)?.let { SectionPlace.Before(it) }
        is SectionPlace.After -> resolve(place.section)?.let { SectionPlace.After(it) }
    }

    /** Creates the checklist file if it is missing. Returns an error message on failure. */
    @RequiresEdt
    fun createFile(): String? {
        val path = targetPath() ?: return ChecklistSettings.getInstance(project).filePath
        var error: String? = null
        WriteIntentReadAction.run {
            if (LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) == null) {
                WriteCommandAction.runWriteCommandAction(project, ChecklistBundle.message("command.create"), null, {
                    try {
                        val directory = VfsUtil.createDirectoryIfMissing(path.parent.toString())
                            ?: throw IOException(path.parent.toString())
                        VfsUtil.saveText(directory.createChildData(this, path.fileName.toString()), FILE_TEMPLATE)
                    } catch (e: IOException) {
                        thisLogger().warn(e)
                        error = e.message ?: e.toString()
                    }
                })
            }
            publish(computeSnapshot())
        }
        return error
    }

    /** Opens the checklist file in the editor at [line]. */
    @RequiresEdt
    fun navigate(line: Int) {
        val file = snapshot.file?.takeIf { it.isValid } ?: return
        OpenFileDescriptor(project, file, line.coerceAtLeast(0), 0).navigate(true)
    }

    override fun dispose() = Unit

    /**
     * Runs [compute] against the current document text and applies its edit as one undoable command.
     * Returns the line to focus, or null if nothing was changed (in which case the snapshot is refreshed,
     * since the caller was evidently looking at an outdated tree).
     */
    private fun edit(@NlsContexts.Command name: String, compute: (Checklist) -> EditResult?): Int? =
        // Since 2026.1 input handlers no longer hold the write-intent lock implicitly.
        WriteIntentReadAction.compute(Computable {
            val file = snapshot.file?.takeIf { it.isValid } ?: return@Computable null
            val documents = FileDocumentManager.getInstance()
            val document = documents.getDocument(file) ?: return@Computable null

            val result = compute(ChecklistParser.parse(document.text))
            if (result == null || ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(listOf(file)).hasReadonlyFiles()) {
                publish(computeSnapshot())
                return@Computable null
            }

            WriteCommandAction.runWriteCommandAction(project, name, null, {
                document.replaceString(result.edit.start, result.edit.end, result.edit.replacement)
            })
            // Save right away so that tools outside the IDE see the change.
            documents.saveDocument(document)
            publish(Snapshot(file, ChecklistParser.parse(document.text)))
            result.focusLine
        })

    private fun computeSnapshot(): Snapshot {
        val file = targetPath()
            ?.let { LocalFileSystem.getInstance().findFileByNioFile(it) }
            ?.takeIf { it.isValid && !it.isDirectory }
        val document = file?.let { FileDocumentManager.getInstance().getDocument(it) }
        return if (file == null || document == null) Snapshot(null, EMPTY) else Snapshot(file, ChecklistParser.parse(document.text))
    }

    @RequiresEdt
    private fun publish(next: Snapshot) {
        val previous = snapshot
        if (previous.file == next.file && previous.checklist.text == next.checklist.text) return
        snapshot = next
        listeners.forEach { it() }
    }

    private fun affectsTarget(event: VFileEvent): Boolean = when (event) {
        is VFilePropertyChangeEvent -> touchesTarget(event.oldPath) || touchesTarget(event.newPath)
        is VFileMoveEvent -> touchesTarget(event.oldPath) || touchesTarget(event.newPath)
        else -> touchesTarget(event.path)
    }

    /** True if [path] is the checklist file or one of its parent directories. */
    private fun touchesTarget(path: String): Boolean {
        val target = targetPath()?.let { FileUtil.toSystemIndependentName(it.toString()) } ?: return false
        return FileUtil.pathsEqual(path, target) || FileUtil.isAncestor(path, target, true)
    }

    companion object {
        private const val RELOAD_DELAY_MS = 150L
        private const val FILE_TEMPLATE = "# Checklist\n"
        private val EMPTY = ChecklistParser.parse("")

        fun getInstance(project: Project): ChecklistService = project.service()
    }
}
