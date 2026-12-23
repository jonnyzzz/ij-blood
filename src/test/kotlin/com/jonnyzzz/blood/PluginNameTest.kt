package com.jonnyzzz.blood

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** What JetBrains Marketplace asks of a name. The build may change what `plugin.xml` says, so this reads the built plugin. */
class PluginNameTest : BasePlatformTestCase() {
    fun testNames() {
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("com.jonnyzzz.blood"))!!
        assertEquals("Blood Language", plugin.name)
        assertEquals("jonnyzzz.com", plugin.vendor)
        assertTrue(plugin.name.length <= 30)
        assertTrue(plugin.description!!.contains("https://github.com/jonnyzzz/ij-blood"))
        for (word in listOf("IntelliJ", "IDEA", "JetBrains", "Plugin")) {
            assertFalse(word, plugin.name.contains(word, ignoreCase = true) || plugin.pluginId.idString.contains(word, ignoreCase = true))
        }
    }
}
