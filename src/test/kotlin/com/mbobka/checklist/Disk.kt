package com.mbobka.checklist

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.testFramework.runInEdtAndGet
import java.nio.file.Files
import java.nio.file.Path

/**
 * The checklist file as it is on disk. The IDE writes a saved document out asynchronously, so this waits (up to
 * 10 s) until the file holds what the IDE has for it: the text of its document, or of the virtual file.
 */
internal fun ChecklistService.readFromDisk(path: Path): String {
    val expected = runInEdtAndGet {
        snapshot.file?.takeIf { it.isValid }?.let { file ->
            FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)
        }
    }
    val deadline = System.currentTimeMillis() + 10_000
    while (true) {
        val text = Files.readString(path)
        if (expected == null || text == expected || System.currentTimeMillis() > deadline) return text
        Thread.sleep(10)
    }
}
