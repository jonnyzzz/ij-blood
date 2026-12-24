// Adapted from https://github.com/mhartington/idea-blood
// Copyright (c) 2026 Mike Hartington, under the MIT License: see NOTICE.md
package com.jonnyzzz.blood.features

import com.intellij.ide.actions.CreateFileFromTemplateAction
import com.intellij.ide.actions.CreateFileFromTemplateDialog
import com.intellij.ide.fileTemplates.FileTemplate
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.jonnyzzz.blood.BloodFileType
import com.jonnyzzz.blood.BloodIcons

/** **New | Blood File**, which starts with the namespace. */
class NewBloodFile : CreateFileFromTemplateAction("Blood File", "Create a Blood source file", BloodIcons.BLOOD), DumbAware {
    override fun buildDialog(project: Project, directory: PsiDirectory, builder: CreateFileFromTemplateDialog.Builder) {
        builder.setTitle("New Blood File").addKind("Blood file", BloodIcons.BLOOD, TEMPLATE)
    }

    override fun getActionName(directory: PsiDirectory?, newName: String, templateName: String?): String = "Create Blood File $newName"

    override fun createFileFromTemplate(name: String, template: FileTemplate, directory: PsiDirectory): PsiFile? = create(name, template, directory, true)

    companion object {
        const val TEMPLATE = "Blood File"
        private const val MAX_FILES = 10
        private const val MAX_TEXT = 100_000
        private const val IDENTIFIER = """(?:r#)?[A-Za-z_]\w*"""
        private val NAMESPACE = Regex("""^namespace\s+($IDENTIFIER(?:\.$IDENTIFIER)*+)""", RegexOption.MULTILINE)
        private val PACKAGE_NAME = Regex("""^\s*(?:Package\s*\{\s*)?name\s*:\s*"([^"]+)"""", RegexOption.MULTILINE)

        fun create(name: String, template: FileTemplate, directory: PsiDirectory, isOpened: Boolean): PsiFile? =
            // The first map is only for live templates
            createFileFromTemplate(name, template, directory, null, isOpened, emptyMap(), mapOf("NAMESPACE" to namespace(directory.virtualFile)))

        /** That of the files in [folder], or else the name of the package, or else of the folder. */
        fun namespace(folder: VirtualFile): String {
            val files = folder.children.filter { it.fileType === BloodFileType && it.name != "package.blood" }.sortedBy { it.name }
            files.take(MAX_FILES).firstNotNullOfOrNull { find(NAMESPACE, it) }?.let { return it }
            val manifest = generateSequence(folder) { it.parent }.firstNotNullOfOrNull { it.findChild("package.blood") }
            // The name of a package may have dots, as a namespace has
            val parts = manifest?.let { find(PACKAGE_NAME, it) }?.split('.') ?: listOf(folder.name)
            return parts.joinToString(".") { part ->
                val name = part.replace(Regex("[^A-Za-z0-9_]"), "_")
                if (name.isEmpty() || name[0].isDigit()) "_$name" else name
            }
        }

        private fun find(regex: Regex, file: VirtualFile): String? = regex.find(VfsUtilCore.loadText(file, MAX_TEXT))?.groupValues?.get(1)
    }
}
