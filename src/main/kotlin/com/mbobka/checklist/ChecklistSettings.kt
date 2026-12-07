package com.mbobka.checklist

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel

@Service(Service.Level.PROJECT)
@State(name = "ChecklistSettings", storages = [Storage("checklist.xml")])
class ChecklistSettings : SimplePersistentStateComponent<ChecklistSettings.State>(State()) {
    class State : BaseState() {
        var filePath by string(DEFAULT_FILE)
    }

    /** Path of the checklist file: relative to the project directory, or absolute. */
    var filePath: String
        get() = state.filePath?.takeIf { it.isNotBlank() } ?: DEFAULT_FILE
        set(value) {
            state.filePath = value.trim().ifEmpty { DEFAULT_FILE }
        }

    companion object {
        const val DEFAULT_FILE = "CHECKLIST.md"

        fun getInstance(project: Project): ChecklistSettings = project.service()
    }
}

class ChecklistConfigurable(private val project: Project) :
    BoundConfigurable(ChecklistBundle.message("settings.title")) {

    override fun createPanel(): DialogPanel {
        val settings = ChecklistSettings.getInstance(project)
        return panel {
            row(ChecklistBundle.message("settings.file.label")) {
                textField()
                    .columns(COLUMNS_LARGE)
                    .bindText(settings::filePath)
                    .comment(ChecklistBundle.message("settings.file.comment"))
            }
        }
    }

    override fun apply() {
        super.apply()
        ChecklistService.getInstance(project).settingsChanged()
    }
}
