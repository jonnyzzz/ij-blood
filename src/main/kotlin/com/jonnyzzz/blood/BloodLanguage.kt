package com.jonnyzzz.blood

import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

object BloodLanguage : Language("Blood") {
    private fun readResolve(): Any = BloodLanguage
}

object BloodFileType : LanguageFileType(BloodLanguage) {
    override fun getName(): String = "Blood"
    override fun getDescription(): String = "Blood source file"
    override fun getDefaultExtension(): String = "blood"
    override fun getIcon(): Icon = BloodIcons.BLOOD
}

object BloodIcons {
    @JvmField val BLOOD: Icon = IconLoader.getIcon("/icons/blood.svg", BloodIcons::class.java)
}
