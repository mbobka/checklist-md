package com.mbobka.checklist.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.ui.content.ContentFactory
import com.mbobka.checklist.ChecklistBundle.message

class ChecklistToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ChecklistPanel(project, toolWindow.disposable)
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(panel, null, false))
        // The count goes into the title rather than into a content name, which the IDE would draw as a tab.
        val title = message("toolwindow.stripe.CHECKLIST.md")
        panel.onCountChanged = { count -> toolWindow.stripeTitle = if (count.isEmpty()) title else "$title  $count" }
        // Header buttons: Hide Completed and Remove; the rest goes under ⋮.
        toolWindow.setTitleActions(panel.titleActions)
        (toolWindow as? ToolWindowEx)?.setAdditionalGearActions(panel.gearActions)
    }
}
