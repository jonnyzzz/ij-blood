package com.jonnyzzz.blood

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** `|` is where the caret is. */
class CompletionTest : BasePlatformTestCase() {
    private val library = """
        namespace std;
        @prelude pub enum std.Option<T> { None, Some { value: T } }
        @prelude pub struct std.Vec<T> { priv items: buf<T> }
        pub fn std.Vec.new<T>() -> Vec<T> {}
        pub fn std.Vec.push<T>(mut v: Vec<T>, x: T) {}
        pub fn std.Vec.first<T>(v: Vec<T>) -> Option<T> {}
        pub fn std.text.trim(s: str) -> str {}
    """.trimIndent()

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("std/std.blood", library)
        myFixture.addFileToProject("shapes.blood", "namespace shapes\nenum Shape { Circle { r: u8 }, Empty }\nstruct Box { width: u8, height: u8 }\nfn Box.area(b: Box) -> u8 {}\nfn Box.unit() -> Box {}\nfn draw(s: Shape) {}\n")
    }

    private fun offered(code: String): List<String> {
        myFixture.configureByText("a.blood", "namespace app\n" + code.replace("|", "<caret>"))
        myFixture.completeBasic()
        return myFixture.lookupElementStrings ?: listOf("inserted: " + myFixture.editor.document.text.substringAfter('\n'))
    }

    private fun check(code: String, vararg expected: String) = assertSameElements(offered(code), *expected)

    fun testMembers() {
        check("fn f(b: shapes.Box) { b.| }", "width", "height", "area")
        check("fn f(v: Vec<u8>) { v.| }", "items", "push", "first")
        check("fn f() { Vec.| }", "new", "push", "first")
        check("fn f() { shapes.| }", "Shape", "Box", "draw")
        check("fn f() { shapes.Shape.| }", "Circle", "Empty")
        check("fn f() { std.| }", "Option", "Vec", "text")
    }

    /** What follows on the next line belongs to the `.` only until something is typed there. */
    fun testMembersBeforeOtherCode() {
        for (next in listOf("std.sys.out(\"\${b.width}\")?", "let c = 1", "}", "b.area()")) {
            check("fn f(all: Vec<shapes.Box>) {\n    for b in all {\n        let c = b.|\n        $next\n    }\n}", "width", "height", "area")
        }
    }

    /** The project of the README's pictures. */
    fun testDemo() {
        val demo = java.io.File("docs/screenshots/demo")
        myFixture.addFileToProject("demo/cart.blood", demo.resolve("cart.blood").readText())
        val file = myFixture.addFileToProject("demo/main.blood", demo.resolve("main.blood").readText())
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        myFixture.editor.caretModel.moveToOffset(file.text.indexOf("in lines {") + 10)
        myFixture.type("\nlet cost = line.")
        myFixture.completeBasic()
        assertEquals(myFixture.editor.document.text, listOf("name", "price", "count", "total").sorted(), myFixture.lookupElementStrings?.sorted())
    }

    fun testVariants() {
        check("fn f(s: shapes.Shape) { match s { .| } }", "Circle", "Empty")
        check("fn f() { shapes.draw(.|) }", "Circle", "Empty")
        check("fn f(o: Option<u8>) { if o is .| }", "None", "Some")
    }

    fun testFields() {
        assertContainsElements(offered("fn f() { shapes.Box { | } }"), "width: ", "height: ")
        val left = offered("fn f() { shapes.Box { width: 1, | } }")
        assertTrue("height: " in left && "width: " !in left)
    }

    fun testNames() {
        val offered = offered("const LIMIT: u8 = 1\nfn helper() {}\nfn f(first: u8) { let second = 1\n | }")
        assertContainsElements(offered, "first", "second", "helper", "LIMIT", "Vec", "Option", "shapes", "std", "match", "u8")
        assertDoesntContain(offered, "draw", "area")
    }

    fun testAttributes() {
        assertContainsElements(offered("@|\nstruct A {}"), "derive", "inline")
        assertContainsElements(offered("@derive(|)\nstruct A {}"), "Copy", "Eq")
    }

    fun testInsertedCalls() {
        assertEquals(listOf("inserted: fn f(s: str) { s.trim() }"), offered("fn f(s: str) { s.tr| }"))
        assertEquals(listOf("inserted: fn f(v: Vec<u8>) { v.push() }"), offered("fn f(v: Vec<u8>) { v.pu| }"))
        assertEquals('(', myFixture.editor.document.text[myFixture.caretOffset - 1])
    }

    fun testNothingAtNewNames() {
        for (code in listOf("fn f() { let co| }", "fn f() { let co| = 1 }", "fn f(a: u8) { for co| in a {} }", "fn co|", "struct co|")) assertEmpty(code, offered(code).filterNot { it.startsWith("inserted") })
        assertContainsElements(offered("fn f(count: u8) { let a = co| }"), "count", "const")
    }

    fun testNothingInTexts() {
        for (code in listOf("fn f() { \"a|\" }", "// a|", "fn f() { 'a|' }")) assertDoesntContain(offered(code), "match", "Vec", "std")
        assertContainsElements(offered("fn f(first: u8) { \"\${|}\" }"), "first")
    }

    fun testAliasesOfEachOther() = check("namespace a\ntype A = B\ntype B = C\ntype C = B\nfn f(a: A) { a.<caret> }")

    fun testImplementationsOfOtherTypes() {
        myFixture.addFileToProject("other.blood", "namespace a\nstruct Item {}\nimpl Read for Item { fn go(x: Self) {} }")
        check("namespace b\nstruct Item { size: u8 }\nfn f(i: Item) { i.<caret> }", "size")
    }

    fun testBehindExpressions() {
        myFixture.addFileToProject("num.blood", "namespace std\npub fn std.u32.to_u8(x: u32) -> u8 {}\npub fn std.u32.popcount(x: u32) -> u32 {}\npub fn std.i64.to_i8(x: i64) -> i8 {}")
        for (code in listOf("(a + 1).|", "for i in 0..a { i.| }", "let b = if a == 1 { a } else { 2 }\n b.|")) check("fn f(a: u32) { $code }", "to_u8", "popcount")
    }
}
