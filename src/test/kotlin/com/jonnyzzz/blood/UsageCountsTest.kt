package com.jonnyzzz.blood

import com.intellij.codeInsight.codeVision.settings.PlatformCodeVisionIds
import com.intellij.testFramework.utils.codeVision.CodeVisionTestCase

class UsageCountsTest : CodeVisionTestCase() {
    /** A line of the code ends with what the editor shows behind it or above it, such as `# 3 usages`. */
    fun testCounts() {
        val marked = """
            fn twice(x: u8) -> u8 { x } # 2 usages
            fn main() { twice(twice(1)) }
            /// A point
            @derive(Copy) # 3 usages
            struct Point { left: u8 }
            fn Point.sum(p: Point) -> u8 { p.left } # 1 usage
            fn use_it(p: Point) { p.sum() }
        """.trimIndent().replace(Regex("(?m) # (.*usages?)$")) { "/*<# [${it.groupValues[1]}] #>*/" }
        testProviders(marked, "a.blood", PlatformCodeVisionIds.USAGES.key)
    }

    override fun configureFile(fileName: String, sourceText: String) {
        myFixture.openFileInEditor(myFixture.addFileToProject(fileName, sourceText).virtualFile)
    }
}
