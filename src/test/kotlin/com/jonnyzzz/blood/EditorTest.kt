package com.jonnyzzz.blood

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.gotoByName.GotoClassModel2
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.refactoring.rename.PsiElementRenameHandler
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.features.NewBloodFile
import com.jonnyzzz.blood.features.SourceDocumentation
import com.jonnyzzz.blood.psi.ImplElement
import com.jonnyzzz.blood.psi.NamedElement
import java.io.File

/** What the editor does with code. `|` is where the caret is. */
class EditorTest : BasePlatformTestCase() {
    private fun open(text: String) = myFixture.configureByText("a.blood", text.replace("|", "<caret>"))

    private fun checkTyping(before: String, typed: String, after: String) {
        open(before)
        myFixture.type(typed)
        assertEquals(after, StringBuilder(myFixture.editor.document.text).insert(myFixture.caretOffset, "|").toString())
    }

    // Typing

    fun testBrackets() {
        checkTyping("fn f|", "(", "fn f(|)")
        checkTyping("fn f(|)", ")", "fn f()|")
        checkTyping("fn f() |", "{\n", "fn f() {\n    |\n}")
        checkTyping("fn f() {\n    let a = [|]\n}", "\n", "fn f() {\n    let a = [\n        |\n    ]\n}")
    }

    fun testQuotes() {
        checkTyping("fn f() { | }", "\"", "fn f() { \"|\" }")
        checkTyping("fn f() { \"a|\" }", "\"", "fn f() { \"a\"| }")
        checkTyping("fn f() { \"a |\" }", "\${", "fn f() { \"a \${|}\" }")
        checkTyping("fn f() { \"a \${|}\" }", "b}", "fn f() { \"a \${b}|\" }")
        checkTyping("fn f() { | }", "\$", "fn f() { \$| }")
    }

    /** As Blood has them besides `"`: bytes, a C string, a raw string and a character. */
    fun testOtherQuotes() {
        for (prefix in "bcr") {
            checkTyping("fn f() { $prefix| }", "\"", "fn f() { $prefix\"|\" }")
            checkTyping("fn f() { $prefix| }", "\"a\"", "fn f() { $prefix\"a\"| }")
            checkTyping("fn f() { $prefix\"|\" }", "\b", "fn f() { $prefix| }")
            checkTyping("fn f() { g($prefix|) }\nfn g() { \"x\" }", "\"", "fn f() { g($prefix\"|\") }\nfn g() { \"x\" }")
            checkTyping("fn f() { $prefix|a }", "\"", "fn f() { $prefix\"|a }")
        }
        checkTyping("fn f() { | }", "'", "fn f() { '|' }")
        checkTyping("fn f() { | }", "'a'", "fn f() { 'a'| }")
        checkTyping("fn f() { '|' }", "\b", "fn f() { | }")
        checkTyping("fn f() { \"don|\" }", "'", "fn f() { \"don'|\" }")
        checkTyping("// don|", "'", "// don'|")
        checkTyping("fn f() { \"\"\"b|\"\"\" }", "a\"", "fn f() { \"\"\"ba\"|\"\"\" }")
    }

    fun testIndents() {
        checkTyping("fn f() {\n    a|\n}", "\n", "fn f() {\n    a\n    |\n}")
        checkTyping("fn f() {\n    a.each { x =>|\n    }\n}", "\n", "fn f() {\n    a.each { x =>\n        |\n    }\n}")
        checkTyping("fn f() {\n    g(a,|\n    )\n}", "\n", "fn f() {\n    g(a,\n        |\n    )\n}")
        checkTyping("fn f() {\n    g(a,\n        b)|\n}", "\n", "fn f() {\n    g(a,\n        b)\n    |\n}")
        checkTyping("fn f(\n    a: u8,\n    b: u8) {|\n}", "\n", "fn f(\n    a: u8,\n    b: u8) {\n    |\n}")
        checkTyping("fn f() {\n    g(h({|\n}", "\n", "fn f() {\n    g(h({\n        |\n    }\n}")
        checkTyping("fn f() {\n    a)}]|", "\n", "fn f() {\n    a)}]\n    |")
        checkTyping("fn f() {\n    \"http://a\" // {|\n}", "\n", "fn f() {\n    \"http://a\" // {\n    |\n}")
    }

    fun testEnterInComments() {
        checkTyping("/// a|\nfn f() {}", "\n", "/// a\n/// |\nfn f() {}")
        checkTyping("struct P {\n    /// a| b\n    x: u8\n}", "\n", "struct P {\n    /// a\n    /// |b\n    x: u8\n}")
        checkTyping("fn f() {\n    // a| b\n}", "\n", "fn f() {\n    // a\n    // |b\n}")
        checkTyping("fn f() {\n    // a|\n}", "\n", "fn f() {\n    // a\n    |\n}")
        checkTyping("|/// a\nfn f() {}", "\n", "\n|/// a\nfn f() {}")
        checkTyping("//////|\nfn f() {}", "\n", "//////\n|\nfn f() {}")
        checkTyping("fn f() { \"http:/// a|\" }", "\n", "fn f() { \"http:/// a\n    |\" }")
    }

    fun testNewFile() {
        val names = mapOf(
            "name/a.blood" to "/// A\nnamespace other.name;\n", "name/package.blood" to "Package { name: \"no\" }", "named/package.blood" to "/// P\nPackage {\n    name: \"ui.my-app\"\n}\n",
            "named/in/x.txt" to "", "2 none/x.txt" to "", "broken/a.blood" to "namespace\n",
        )
        for ((path, text) in names) myFixture.addFileToProject(path, text)
        fun namespace(folder: String) = NewBloodFile.namespace(myFixture.findFileInTempDir(folder))
        assertEquals(listOf("other.name", "ui.my_app", "ui.my_app", "_2_none", "broken"), listOf("name", "named", "named/in", "2 none", "broken").map(::namespace))

        val folder = psiManager.findDirectory(myFixture.findFileInTempDir("named/in"))!!
        val template = FileTemplateManager.getInstance(project).getInternalTemplate(NewBloodFile.TEMPLATE)
        val file = NewBloodFile.create("cart", template, folder, false)!!
        assertEquals("cart.blood", file.name)
        assertEquals("namespace ui.my_app", file.text.trim())
        assertNotNull(ActionManager.getInstance().getAction("com.jonnyzzz.blood.NewFile"))
    }

    fun testNewFileWithRawIdentifiers() {
        for (name in listOf("std.r#test", "r#fn.util")) {
            myFixture.addFileToProject("$name/a.blood", "namespace $name;\n")
            assertEquals(name, NewBloodFile.namespace(myFixture.findFileInTempDir(name)))
        }
    }

    fun testComment() {
        open("fn f() {\n    a|\n}")
        myFixture.performEditorAction("CommentByLineComment")
        assertEquals("fn f() {\n    // a\n}", myFixture.editor.document.text)
    }

    /** The IDE parses only what changed, which has to give the tree of the whole text. */
    fun testTypingAll() {
        val code = "/// Doubles\npub fn double(a: Vec<u8>) -> u8 {\n    let b = a.map { x => x * 2 }\n    match b {\n        .Some(c) => \"\${c}!\",\n        _ => [1, 2]\n    }\n}\n"
        open("")
        for ((i, char) in code.withIndex()) {
            // The IDE indents by itself
            if (char == ' ' && code.substring(0, i).substringAfterLast('\n').isBlank()) continue
            val text = myFixture.editor.document.text
            val caret = myFixture.editor.caretModel.offset
            val next = (caret until text.length).firstOrNull { !text[it].isWhitespace() }
            // On the line above the `}` that the IDE has put there, one goes down to it
            if (char == '}' && next != null && text[next] == '}') myFixture.editor.caretModel.moveToOffset(next + 1) else myFixture.type(char)
            // Enter has continued the comment
            if (char == '\n' && code.substring(0, i).substringAfterLast('\n').startsWith("///")) repeat(4) { myFixture.type('\b') }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            val file = myFixture.file
            val fresh = PsiFileFactory.getInstance(project).createFileFromText("a.blood", file.language, file.text)
            assertEquals("typed ${i + 1}", DebugUtil.psiToString(fresh, true, false), DebugUtil.psiToString(file, true, false))
            if (i % 9 == 0) myFixture.doHighlighting()
        }
        assertEquals(code.filterNot(Char::isWhitespace), myFixture.editor.document.text.filterNot(Char::isWhitespace))
        assertEmpty(myFixture.doHighlighting(HighlightSeverity.ERROR))
    }

    // Highlighting

    private fun colors(text: String): Map<String, String> {
        myFixture.configureByText("a.blood", text)
        return myFixture.doHighlighting().filter { it.forcedTextAttributesKey != null }.associate { it.text to it.forcedTextAttributesKey.externalName.removePrefix("BLOOD_") }
    }

    fun testColors() {
        val colors = colors("@derive(Copy)\nstruct Point<T> { left: u8 }\nshareable service S { }\nconst MAX: u8 = 1\nfn go(by: Point) needs { S } {\n    let x = by.left\n    assert x is .Some(_)\n    call(x)\n}\n")
        val expected = mapOf(
            "derive" to "ATTRIBUTE", "Point" to "TYPE", "T" to "TYPE_PARAMETER", "left" to "FIELD", "u8" to "PRIMITIVE_TYPE", "shareable" to "KEYWORD", "service" to "KEYWORD", "needs" to "KEYWORD",
            "MAX" to "CONSTANT", "go" to "FUNCTION", "by" to "PARAMETER", "x" to "VARIABLE", "is" to "KEYWORD", "assert" to "KEYWORD", "Some" to "VARIANT", "call" to "FUNCTION_CALL",
        )
        assertEquals(expected, colors.filterKeys { it in expected })
    }

    /** These words are names, unless what follows says something else. */
    fun testWordsAsNames() {
        val colors = colors("fn f(service: u8, all: u8, test_it: u8) {\n    let scope = service\n    all.fail\n    from = is + scope\n}\n")
        assertEquals(emptyList<String>(), colors.filterValues { it == "KEYWORD" }.keys.toList())
    }

    fun testExamplesHaveNoErrors() {
        for (file in File("src/test/testData/blood").listFiles()!!.filter { it.extension == "blood" }.sorted()) {
            myFixture.configureByText(file.name, file.readText())
            assertEquals(file.name, emptyList<String>(), myFixture.doHighlighting(HighlightSeverity.WARNING).map { "${it.text}: ${it.description}" })
        }
    }

    // Navigation

    fun testGoToDeclaration() {
        open("fn f() { g|() }\nfn g() {}")
        assertEquals("g", (GotoDeclarationAction.findTargetElement(project, myFixture.editor, myFixture.caretOffset) as NamedElement).name)
    }

    fun testGoToImplementation() {
        myFixture.addFileToProject("b.blood", "namespace b\nimpl a.T for Q { fn go(q: Q) {} }\nlayer Real(): a.S { fn read() {} }\nimpl Other for Q { fn go(q: Q) {} }\n")
        fun found(code: String): Set<String> {
            open("namespace a\n$code\nimpl T for P { fn go(p: P) {}\n fn more(p: P) {} }\nfn go() {}\n")
            val target = generateSequence(myFixture.file.findElementAt(myFixture.caretOffset)) { it.parent }.filterIsInstance<NamedElement>().first()
            return DefinitionsScopedSearch.search(target).findAll().mapTo(sortedSetOf()) { (it as NavigationItem).run { "${presentation!!.presentableText} ${presentation!!.locationString}" } }
        }
        assertEquals(setOf("impl T for P a in a.blood", "impl a.T for Q b in b.blood"), found("trait |T { fn go(self)\n fn more(self) }"))
        assertEquals(setOf("go impl T for P in a.blood", "go impl a.T for Q in b.blood"), found("trait T { fn g|o(self)\n fn more(self) }"))
        assertEquals(setOf("Real b in b.blood"), found("trait T {}\nservice |S { fn read() }"))
        assertEquals(setOf("read b in b.blood"), found("trait T {}\nservice S { fn re|ad() }"))
        assertEmpty(found("trait T {}\nstruct |P {}"))
        // The list of the IDE shows the names of elements that have one, and a name isn't there to change
        found("trait |T { fn go(self) }")
        val impl = myFixture.file.children.filterIsInstance<ImplElement>().single()
        assertEquals("impl T for P", (impl as PsiNamedElement).name)
        assertTrue(PsiElementRenameHandler.isVetoed(impl))
    }

    fun testStructure() {
        open("namespace a\nstruct P { x: u8 }\nfn P.sum(p: P) { let y = 1 }\nenum E { A { b: u8 }, C }\nimpl Eq for P { fn eq(a: P) {} }\ntest \"it works\" {}\n")
        val model = (LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(myFixture.file) as TreeBasedStructureViewBuilder).createStructureViewModel(null)
        fun show(element: TreeElement): String = element.presentation.presentableText + element.children.let { if (it.isEmpty()) "" else it.joinToString(prefix = "(", postfix = ")", transform = ::show) }
        assertEquals("a.blood(a, P(x), P.sum, E(A(b), C), impl Eq for P(eq), it works)", show(model.root))
        Disposer.dispose(model)
    }

    fun testBreadcrumbs() {
        open("impl Eq for P {\n    fn eq(a: P) { | }\n}\n")
        assertEquals(listOf("impl Eq for P", "eq"), myFixture.breadcrumbsAtCaret.map { it.text })
    }

    fun testGoToSymbolAndClass() {
        myFixture.addFileToProject("a.blood", "namespace a\nstruct Point { left: u8 }\nfn Point.sum(p: Point) {}\n")
        val symbols = GotoSymbolModel2(project, testRootDisposable)
        assertContainsElements(symbols.getNames(false).toList(), "Point", "left", "sum")
        assertEmpty(symbols.getNames(false).filter { it[0] in "=@+*" && !it.startsWith("@@") })
        assertEquals(1, symbols.getElementsByName("sum", false, "sum").size)
        val classes = GotoClassModel2(project)
        assertEquals(1, classes.getElementsByName("Point", false, "Point").size)
        assertEquals(0, classes.getElementsByName("sum", false, "sum").size)
    }

    fun testFindUsages() {
        myFixture.addFileToProject("b.blood", "namespace a\nfn h() { \"\${g()}\" }\n")
        myFixture.configureByText("a.blood", "namespace a\nfn f() { g(); g() }\nfn <caret>g() {}\n")
        assertEquals(3, myFixture.findUsages(myFixture.elementAtCaret).size)
    }

    // Documentation

    private fun documentation(text: String): String {
        open(text)
        val element = DocumentationManager.getInstance(project).findTargetElement(myFixture.editor, myFixture.file)
        return SourceDocumentation().generateDoc(element, null)!!.replace(Regex("<[^>]+>"), " ").replace("&#32;", " ").replace("&gt;", ">").filterNot(Char::isWhitespace)
    }

    fun testDocumentation() {
        assertEquals(
            "fnhalf(a:u8)->u8requiresa>0Halves[a],seedouble.Nota&lt;b.Declaredinn,a.blood",
            documentation("namespace n\n// Other\n\n/// Halves `[a]`, see [[double]].\n///\n/// Not a < b.\n@inline\nfn half(a: u8) -> u8 requires a > 0 { a / 2 }\nfn f() { ha|lf(1) }"),
        )
        assertEquals("a:u8", documentation("fn f(a: u8) { a| }"))
        assertEquals("b:P", documentation("struct P {}\nfn f() { let b = P {}\n b| }"))
    }

    // Folding

    fun testFolding() {
        val text = "/// a\n/// b\nfn f(\n    a: u8,\n) {\n    let b = \"\"\"\n        c\n        \"\"\"\n}\n"
        myFixture.configureByText("a.blood", text)
        val regions = com.intellij.lang.folding.LanguageFolding.buildFoldingDescriptors(BracketFoldingBuilder(), myFixture.file, myFixture.editor.document, false)
        assertEquals(listOf("///...", "(...)", "{...}", "\"\"\"...\"\"\""), regions.sortedBy { it.range.startOffset }.map { BracketFoldingBuilder().getPlaceholderText(it.element) })
    }
}
