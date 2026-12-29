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

    private fun addEffects() = myFixture.addFileToProject("sys.blood", "namespace std.sys\npub service Fs { fn read(p: str) -> str fails { IoError } }\npub service Net { fn get() -> str }\npub struct IoError {}\npub fn load(p: str) -> str needs { Fs } fails { IoError } {}\n")

    fun testClauses() {
        assertEquals(listOf("from", "needs", "fails", "requires", "ensures"), offered("pub fn f() -> u8 |"))
        check("fn f() -> u8 needs { X } |", "fails", "requires", "ensures")
        check("fn f() |{}", "from", "needs", "fails", "requires", "ensures")
        assertEquals(listOf("inserted: fn f() -> u8 needs {  } {}"), offered("fn f() -> u8 nee| {}"))
        assertEquals("needs { ", myFixture.editor.document.text.substring(0, myFixture.caretOffset).takeLast(8))
        // The next line may also start another function
        assertContainsElements(offered("fn f() -> u8\n|"), "needs", "fn", "pub")
    }

    fun testServices() {
        addEffects()
        assertEquals(listOf("Fs", "Net"), offered("fn f() needs { | } { std.sys.load(\"\") }").take(2))
        check("fn f() needs { std.sys.| }", "Fs", "Net")
        check("fn f() needs { std.sys.Fs, N| }", "inserted: fn f() needs { std.sys.Fs, std.sys.Net }")
        assertDoesntContain(offered("fn f() needs { std.sys.Fs, | }"), "Fs", "match", "u8")
    }

    /** Each place only gets what Blood takes there. */
    fun testPlaces() {
        val types = "struct Item { price: u64 }\ntrait Show {}\nservice Store {}\nfn helper() {}\n"
        val words = listOf("assert", "let", "defer", "break", "in", "is", "catch", "needs", "struct")
        for (code in listOf("fn f() { let a = | }", "fn f() { helper(|) }", "const A: u64 = |")) {
            val found = offered(types + code)
            assertContainsElements(found, "helper", "true", "if")
            assertDoesntContain(found, words)
        }
        assertContainsElements(offered("fn f() {\n    |\n}"), "let", "assert", "return")
        assertDoesntContain(offered("fn f() {\n    |\n}"), "in", "is", "catch", "else")
        assertContainsElements(offered("fn f() {\n    if true {}\n    |\n}"), "else", "let")
        check("fn f(a: u64) { a | }", "else", "catch", "is", "in", "if", "for")
        assertContainsElements(offered("fn f(a: Option<u64>) { let b = a ?? | }"), "return", "fail", "a")
        check(types + "fn f() { Item { | } }", "price: ")
        assertContainsElements(offered(types + "impl | for Item {}"), "Show")
        assertDoesntContain(offered(types + "impl | for Item {}"), "Item", "Store", "helper", "u64", "let")
        assertEquals(listOf("inserted: impl Show for {}"), offered("impl Show f|{}").map { it.replace("for{", "for {") })
        for (code in listOf("impl Show for | {}", "fn f(a: |) {}", "type A = |")) {
            assertContainsElements(offered(types + code), "Item", "u64")
            assertDoesntContain(offered(types + code), "Show", "Store", "helper", "let")
        }
        for (code in listOf("fn f<T: |>() {}", "fn f<T: ?|>() {}", "fn f<T: Show + |>() {}", "fn f<T: ?app.Show + ?|>() {}")) {
            assertContainsElements(offered(types + code), "Show")
            assertDoesntContain(offered(types + code), "Item", "u64", "helper", "let")
        }
        assertContainsElements(offered(types + "fn f<X>() -> Result<u64, |> {}"), "Item", "X")
        assertDoesntContain(offered(types + "fn f<X>() -> Result<u64, |> {}"), "helper", "needs", "let")
        assertContainsElements(offered("fn f(count: u64) requires count > 1 && | {}"), "count")
        check("fn f(count: u64) requires count > 1 | {}", "ensures")
        assertContainsElements(offered("@inline |"), "pub", "fn")
        assertSameElements(offered("enum Way { Up, Down }\nfn f(w: Way) { match w { | } }"), ".Up", ".Down", "Way", "_")
        assertDoesntContain(offered(types + "fn f(n: Item) fails { Item } { fail | }"), words + "if")
        assertContainsElements(offered(types + "fn f(n: Item) fails { Item } { fail | }"), "Item", "n", "helper")
    }

    /** Those that most signatures have come first. */
    fun testPopular() {
        addEffects()
        myFixture.addFileToProject("many.blood", "namespace many\n" + (1..5).joinToString("") { "fn f$it() needs { std.sys.Net } fails { std.sys.IoError } {}\n" })
        assertEquals(listOf("Net", "Fs"), offered("fn f() needs { | }"))
        assertEquals("IoError", offered("fn f() fails { | }").first())
    }

    fun testErrors() {
        addEffects()
        val offered = offered("struct Bad {}\nstruct Own {}\nfn g() fails { Bad } {}\nfn f() fails { | } { std.sys.load(\"\")? }")
        assertEquals(listOf("IoError", "Bad", "Own"), offered.take(3))
        assertDoesntContain(offered, "match", "u8", "g")
        check("fn f() fails { std.sys.| }", "IoError")
        assertEquals("IoError", offered("struct Own {}\nfn f() needs { std.sys.Fs } fails { | }").first())
        assertEquals("Own", offered("struct Other {}\nstruct Own {}\nfn f() fails { Own } { fail | }").first())
    }

    fun testTypes() {
        for (code in listOf("fn f(a: |) {}", "fn f() -> |", "struct A { a: | }", "fn f() { let a: | = 1 }", "fn f(a: Vec<|>) {}")) {
            assertContainsElements(offered(code), "u8", "Vec", "std")
            assertDoesntContain(offered(code), "match", "fn", "needs", "f")
        }
        assertContainsElements(offered("fn f() { shapes.Box { width: | } }"), "f", "if")
        check("fn f(|) {}", "move", "mut")
    }

    fun testDeclarations() {
        assertContainsElements(offered("|"), "pub", "fn", "struct")
        assertContainsElements(offered("fn a() {}\n|"), "pub", "fn", "struct")
        assertDoesntContain(offered("fn a() {}\n|"), "match", "needs", "u8", "a")
        assertDoesntContain(offered("fn a() {\n    |\n}"), "pub", "struct", "needs")
    }

    fun testArms() {
        assertEquals(listOf(".Circle", ".Empty"), offered("fn f(s: shapes.Shape) { match s { | } }").take(2))
        assertEquals(listOf("inserted: fn f(s: shapes.Shape) { match s { .Circle { r } =>  } }"), offered("fn f(s: shapes.Shape) { match s { .Ci| } }"))
        check("fn f(s: shapes.Shape) { match s {\n .Empty => 1\n .|\n } }", "Circle")
        assertEquals(listOf("inserted: fn f(s: shapes.Shape) { match s { .Empty => 1 } }"), offered("fn f(s: shapes.Shape) { match s { .Em| => 1 } }"))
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
        assertEquals(listOf("inserted: fn f(count: u8) { let a = count }"), offered("fn f(count: u8) { let a = cou| }"))
        assertContainsElements(offered("fn f(count: u8) { co| }"), "count", "continue")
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
