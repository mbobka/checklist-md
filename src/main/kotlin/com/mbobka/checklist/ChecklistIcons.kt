package com.mbobka.checklist

import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

object ChecklistIcons {
    @JvmField
    val ToolWindow: Icon = IconLoader.getIcon("/icons/checklist.svg", ChecklistIcons::class.java)
    val MissingFile: Icon = IconLoader.getIcon("/icons/missingFile.svg", ChecklistIcons::class.java)
}
