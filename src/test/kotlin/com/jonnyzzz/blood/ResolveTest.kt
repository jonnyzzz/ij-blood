package com.jonnyzzz.blood

import com.intellij.openapi.application.runWriteAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jonnyzzz.blood.psi.ReferenceElement
import com.jonnyzzz.blood.psi.targets

/** Each case is a small project, where the name behind `<use>` has to lead to the one behind `<def>`, and to nothing else. */
class ResolveTest : BasePlatformTestCase() {
    private var count = 0

    private fun check(vararg texts: String) {
        val root = "p${count++}"
        var definition: Pair<PsiFile, Int>? = null
        var use: Pair<PsiFile, Int>? = null
        for ((i, text) in texts.withIndex()) {
            val def = text.replace("<use>", "").indexOf("<def>")
            val from = text.replace("<def>", "").indexOf("<use>")
            val file = myFixture.addFileToProject("$root/f$i.blood", text.replace("<def>", "").replace("<use>", ""))
            if (def >= 0) definition = file to def
            if (from >= 0) use = file to from
        }
        val (file, offset) = use!!
        fun show(file: PsiFile, offset: Int) = "${file.name}: ${file.text.substring(offset).lineSequence().first()}"
        val mention = file.findElementAt(offset)!!.parent as? ReferenceElement ?: throw AssertionError("No mention: ${texts.first { "<use>" in it }}")
        val found = targets(mention).map { show(it.containingFile, it.textOffset) }
        assertEquals(texts.first { "<use>" in it }, listOfNotNull(definition?.let { show(it.first, it.second) }), found)
        // The next case mustn't see this one
        runWriteAction { myFixture.findFileInTempDir(root).delete(this) }
    }

    /** So many types with members of these names that guessing by the name alone can't find the right one. */
    private fun others(vararg names: String) = (1..20).joinToString("\n") { i ->
        "namespace other$i\n" + names.joinToString("\n") { "pub struct T$i$it { $it: u8 }\nfn T$i$it.$it(t: T$i$it) {}\nfn $it() {}\nenum E$i$it { $it }" }
    }

    private val library = """
        namespace std;
        @prelude pub enum std.Option<T> { None, Some { value: T } }
        @prelude pub enum std.Result<T, E> { Ok { value: T }, Err { error: E } }
        @prelude pub struct std.Vec<T> { priv items: buf<T> }
        pub fn std.Vec.new<T>() -> Vec<T> {}
        pub fn std.Vec.first<T>(v: Vec<T>) -> Option<T> {}
        pub fn std.Vec.map<T, U>(v: Vec<T>, f: |T| -> U) -> Vec<U> {}
        pub fn std.text.trim(s: str) -> str {}
        pub fn std.slice.fill<T>(s: [T], x: T) {}
        @prelude pub trait std.Show { fn show(x: Self) -> str; }
    """.trimIndent()

    // Variables

    fun testVariables() {
        check("fn f(<def>a: u8) { <use>a }")
        check("fn f(a: u8) { let <def>a = a\n <use>a }")
        check("fn f(<def>a: u8) { let a = <use>a }")
        check("fn f(<def>a: u8) { if true { let a = 1 }\n <use>a }")
        check("fn f() { let (b, <def>a) = c\n g(<use>a) }")
        check("fn f() { let <def>a: u8 = 1\n \"x \$<use>a\" }")
        check("fn f() { let <def>a: u8 = 1\n \"x \${1 + <use>a}\" }")
        check("fn f() { let r#<def>fn = 1\n <use>r#fn }".replace("r#<def>fn", "<def>r#fn"))
        check("test \"a\" (<def>n: u8) { assert <use>n == n }")
        check("fn f() { <use>a\n let a = 1 }")
    }

    /** `a < b` compares, and `a<b>()` calls. */
    fun testFieldAndFunction() {
        check("struct S { <def>size: u64 }\nfn S.size(s: S) -> u64 { s.<use>size }")
        check("struct S { size: u64 }\nfn S.<def>size(s: S) -> u64 { s.<use>size() }")
        check("struct S { size: u64 }\nfn S.<def>size(s: S) -> u64 { S.<use>size(s) }")
        check("struct S { <def>size: u64 }\nfn S.size(s: S) -> u64 { if s.<use>size < 3 { 1 } else { 2 } }")
        check("struct S { size: u64 }\nfn S.<def>size<T>(s: S) -> u64 { s.<use>size<u8>() }")
    }

    fun testLists() {
        check("enum A { Json }\nenum B { <def>Json }\nfn f() { let a: [B] = [.Json, .<use>Json] }")
        check("enum A { Json }\nenum B { <def>Json }\nfn g(a: [[B]]) {}\nfn f() { g([[.<use>Json]]) }")
    }

    fun testControl() {
        check("fn f() { for <def>a in b { <use>a } }")
        check("fn f(<def>a: u8) { for a in <use>a {} }")
        check("fn f() { loop (<def>i: u64 = 0, n: u64 = 1) { continue(<use>i + 1, n) } }")
        check("fn f() { if a is .Some(<def>x) && <use>x > 0 { x } }")
        check("fn f() { if a is .Some(<def>x) { <use>x } }")
        check("fn f(<def>x: u8) { if a is .Some(x) { x }\n <use>x }")
        check("fn f() { while a is Point { <def>x, .. } && b { <use>x } }")
        check("fn f() { match a { .Rect { w: <def>x, h } => <use>x, x => x } }")
        check("fn f() { match a { x => x\n .A(<def>x) if <use>x > 1 => x } }")
        check("fn f() { g()? catch { <def>e => <use>e } }")
        check("fn f() { [<use>x for <def>x in xs if x > 1] }")
        check("fn f() { [x for <def>x in xs if <use>x > 1] }")
        check("fn f(<def>x: u8) { [x for x in <use>x] }")
    }

    fun testClosures() {
        check("fn f() { a.map { <def>x => <use>x } }")
        check("fn f() { a.fold(0) { x, <def>y => x + <use>y } }")
        check("fn f() { a.map { (<def>x: u8) -> u8 => <use>x } }")
        check("fn f() { a.map(|<def>x| <use>x + 1) }")
        check("fn f(b: u8) -> u8 ensures { <def>r => <use>r > b } { b }")
        // Blocks aren't closures
        check("fn f(<def>x: u8) { if a { <use>x } }")
    }

    fun testTypeParameters() {
        check("fn f<<def>T: Eq>(a: <use>T) {}")
        check("fn f<M: Model<<use>S>, <def>S>(a: M) {}")
        check("struct A<<def>T> { a: Vec<<use>T> }")
        check("impl<<def>T> Eq for A<<use>T> { }")
    }

    // Declarations

    fun testNamespaces() {
        check("namespace a.b\nfn f() { <use>g() }", "namespace a.b\npub fn <def>g() {}", "namespace c\nfn g() {}", others("g"))
        check("namespace a.b\nfn f() { <use>g() }", "namespace a\npub fn <def>g() {}", others("g"))
        check("namespace a.b\nfn f() { c.d.<use>g() }", "namespace c.d\npub fn <def>g() {}", others("g"))
        check("namespace a\nfn f() { b.<use>g() }", "namespace a.b\npub fn <def>g() {}", others("g"))
        check("namespace a\nfn f() { <use>g() }\nnamespace b\nfn g() {}", others("g"))
        check("namespace a\nfn f() { <use>LIMIT }\nconst <def>LIMIT: u8 = 1")
    }

    fun testLibrary() {
        check("namespace a\nfn f(v: <use>Vec<u8>) {}", library.replace("struct std.Vec", "struct std.<def>Vec"), others("Vec"))
        check("namespace a\nfn f() { Vec<u8>.<use>new() }", library.replace("Vec.new", "Vec.<def>new"), others("new"))
        check("namespace a\nfn f() { std.text.<use>trim(\"a\") }", library.replace("text.trim", "text.<def>trim"), others("trim"))
        check("namespace a\nfn f(s: str) { s.<use>trim() }", library.replace("text.trim", "text.<def>trim"), others("trim"))
        check("namespace a\nfn f(s: [u8]) { s.<use>fill(0) }", library.replace("slice.fill", "slice.<def>fill"), others("fill"))
    }

    fun testOwners() {
        check("namespace a\nstruct <def>Line { a: u8 }\nfn <use>Line.total(l: Line) {}", others("Line"))
        check("namespace a\nstruct Line { a: u8 }\nfn Line.<def>total(l: Line) {}\nfn f() { Line.<use>total(l) }", others("total"))
        check("namespace a\nfn f(l: b.Line) { l.<use>total() }", "namespace b\nstruct Line {}\nfn Line.<def>total(l: Line) {}", others("total"))
    }

    // Members

    fun testMembers() {
        val type = "namespace a\nstruct P { <def>x: u8, q: Q }\nstruct Q { p: P }\nfn Q.of() -> Q {}\nfn Q.next(q: Q) -> Option<Q> {}\n"
        check(type + "fn f(p: P) { p.<use>x }", others("x"))
        check(type + "fn f(p: P) { p.q.p.<use>x }", others("x"))
        check(type + "fn f() { let q = Q.of()\n q.p.<use>x }", others("x"))
        check(type + "fn f() { let p = P { x: 1, q: q }\n p.<use>x }", others("x"))
        check(type + "fn f() { P { <use>x: 1 } }", others("x"))
        check(type + "fn f(all: [P]) { for p in all { p.<use>x } }", others("x"))
        check(type + "fn f(all: [P]) { all[0].<use>x }", others("x"))
        check(type + "fn f(q: Q) { q.next()?.p.<use>x }", library, others("x"))
        check(type + "fn f(q: Q) { match q.next() { .Some(q) => q.p.<use>x, .None => 0 } }", library, others("x"))
        check(type + "fn f(q: Q) { if q.next() is .Some { value } { value.p.<use>x } }", library, others("x"))
        check(type + "fn P.g(self) { self.<use>x }", others("x"))
        check(type + "type R = P\nfn f(r: R) { r.<use>x }", others("x"))
    }

    fun testGenerics() {
        val type = "namespace a\nstruct P { <def>x: u8 }\n"
        check(type + "fn f(all: Vec<P>) { all.first()?.<use>x }", library, others("x"))
        check(type + "fn f(all: Vec<P>) { all.map { p => p.<use>x } }", library, others("x"))
        check(type + "struct B<T> { item: T }\nfn f(b: B<P>) { b.item.<use>x }", others("x"))
        check(type + "fn id<T>(x: T) -> T { x }\nfn f(p: P) { id<P>(p).<use>x }", others("x"))
    }

    fun testVariants() {
        val type = "namespace a\nenum Shape { <def>Circle { r: u8 }, Empty }\nstruct S { shape: Shape }\nfn area(s: Shape) {}\n"
        check(type + "fn f(s: Shape) { match s { .<use>Circle(r) => r } }", others("Circle"))
        check(type + "fn f() { Shape.<use>Circle { r: 1 } }", others("Circle"))
        check(type + "fn f() { area(.<use>Circle { r: 1 }) }", others("Circle"))
        check(type + "fn f() { let s: Shape = .<use>Circle { r: 1 } }", others("Circle"))
        check(type + "fn f(s: S) { s.shape == .<use>Circle { r: 1 } }", others("Circle"))
        check(type + "fn f() { S { shape: .<use>Circle { r: 1 } } }", others("Circle"))
        check(type + "fn f() -> Shape { .<use>Circle { r: 1 } }", others("Circle"))
        check(type + "fn f() fails { Shape } { fail .<use>Circle { r: 1 } }", others("Circle"))
        check("namespace a\nenum Shape {\n    Empty\n    <def>Circle(u8)\n}\nfn f(s: Shape) { s is .<use>Circle(1) }", others("Circle"))
    }

    fun testTraitsAndServices() {
        check("namespace a\ntrait T { fn <def>go(x: Self); }\nfn f<A: T>(a: A) { a.<use>go() }", others("go"))
        check("namespace a\nstruct A {}\nimpl T for A { fn <def>go(x: Self) {} }\nfn f(a: A) { a.<use>go() }", others("go"))
        check("namespace a\nservice S { fn <def>go(); }\nfn f() needs { S } { S.<use>go() }", others("go"))
        check("namespace a\nservice <def>S { }\nlayer S.Impl: <use>S { }")
    }

    fun testNamedArguments() {
        // All labels together are the last argument, and each is a field of it
        check("namespace a\nstruct Opts { <def>x: u8 }\nfn move_to(x: u8, opts: Opts) {}\nfn f() { move_to(1, <use>x: 2) }", others("x"))
        check("namespace a\nfn move_to(x: u8) {}\nfn f() { move_to(<use>x: 1) }", others("x"))
        check("fn f(<def>x: u8) { P { a: <use>x } }")
    }

    /** Both sides of an operator have one type, and Blood takes a number for a `u64` or an `f64` if nothing says more. */
    fun testOperators() {
        fun to8(vararg declared: String) = "namespace std\n" + listOf("u8", "u16", "u32", "u64", "i64", "f64", "bool").joinToString("\n") { "pub fn std.$it.to_u8(x: $it) -> u8 {}" }
            .let { all -> declared.fold(all) { text, type -> text.replace("fn std.$type.to_u8", "fn std.$type.<def>to_u8") } }
        for ((type, code) in listOf(
            "u32" to "(a + 1).<use>to_u8()", "u32" to "(1 + a).<use>to_u8()", "u32" to "(a >> 3 & 0xff).<use>to_u8()", "u32" to "((a - 1) * 2).<use>to_u8()", "u32" to "(-a).<use>to_u8()",
            "u64" to "(1 + 2).<use>to_u8()", "u64" to "(1 << 3).<use>to_u8()", "f64" to "(1.5 * 2.0).<use>to_u8()", "i64" to "(1i64 + 2).<use>to_u8()", "u64" to "(0xfe + 1).<use>to_u8()",
            "bool" to "(a > 1).<use>to_u8()", "bool" to "(a == 1 && a < 3).<use>to_u8()", "bool" to "(!(a == 1)).<use>to_u8()", "bool" to "(o is .None).<use>to_u8()",
            "u32" to "let b = a + 1\n b.<use>to_u8()", "bool" to "let b = a < 1\n b.<use>to_u8()",
            "u64" to "for i in 0..40 { i.<use>to_u8() }", "u32" to "for i in 0..a { i.<use>to_u8() }", "u32" to "for i in 1..a - 1 { (i * 3).<use>to_u8() }", "i64" to "for i in 1i64..=9 { i.<use>to_u8() }", "u32" to "[i.<use>to_u8() for i in 0..a]",
            "u32" to "(if a > 1 { a } else { 2 }).<use>to_u8()", "u32" to "let b = if a > 1 { 2 } else { let c = 1\n a }\n b.<use>to_u8()", "u32" to "let b = if a > 1 { return } else if a > 2 { a } else { 1 }\n b.<use>to_u8()",
            "u32" to "let b = match a { 1 => a, _ => 2 }\n b.<use>to_u8()", "u32" to "let b = match a { 1 => { let c = 1\n a } _ => 2 }\n b.<use>to_u8()",
            "u32" to "(o ?? 0).<use>to_u8()", "u32" to "let t = (1u8, a)\n t.1.<use>to_u8()", "u32" to "let l = [a, 2]\n l[0].<use>to_u8()", "u32" to "let l = [a; 9]\n for i in l { i.<use>to_u8() }", "u32" to "let l = [a + 1 for i in 0..3]\n l[0].<use>to_u8()",
            "u8" to "b\"abc\"[0].<use>to_u8()", "u64" to "'a'.<use>to_u8()",
            "u32" to "pick(1, a).<use>to_u8()", "u32" to "pick<u32>(1, 2).<use>to_u8()", "u8" to "pair(a, 1u8).<use>to_u8()",
        )) check(to8(type), "namespace a\nfn pick<T>(a: T, b: T) -> T {}\nfn pair<A, B>(a: A, b: B) -> B {}\nfn f(a: u32, o: Option<u32>) { $code }", library, others("to_u8"))
        // Later code may give these another type
        for (code in listOf("let b = 5\n b.<use>to_u8()", "let b = (5)\n b.<use>to_u8()", "let b = 5\n (b + 1).<use>to_u8()")) check(to8(), "namespace a\nfn f() { $code }", library, others("to_u8"))
    }

    fun testVectors() {
        val simd = "namespace std\npub fn std.simd.f32x4.<def>sum(v: simd<f32, 4>) -> f32 {}\npub fn std.bool.sum(v: bool) {}"
        check(simd, "namespace a\nfn f(v: simd<f32, 4>) { (v * v).<use>sum() }", others("sum"))
        check("namespace std\npub fn std.bool.sum(v: bool) {}", "namespace a\nfn f(v: simd<f32, 4>) { (v < v).<use>sum() }", others("sum"))
    }

    /** `try f()` is a `Result` if there is one type of errors, and a `?` takes these first. */
    fun testFailures() {
        val may = "namespace a\nstruct Bad { <def>why: u8 }\nstruct P { why: u8 }\nfn may() -> P fails { Bad } {}\n"
        val good = may.replace("<def>", "").replace("P { why", "P { <def>why")
        check(library, may + "fn f() { if (try may()) is .Err(e) { e.<use>why } }", others("why"))
        check(library, may + "fn f() { let r = try { may()? }\n if r is .Err(e) { e.<use>why } }", others("why"))
        check(library, good + "fn f() { let r = try { let p = may()?\n g()\n p }\n if r is .Ok(p) { p.<use>why } }", others("why"))
        check(library, good + "fn f() { let .Ok(p) = try may() else { return }\n p.<use>why }", others("why"))
        check(library, good + "fn f() { let p = match (try may()) { .Ok(p) => p, .Err(_) => return }\n p.<use>why }", others("why"))
        check(library, good + "fn f() { let p = try { may()? } catch { _ => return }\n p.<use>why }", others("why"))
        check(library.replace("fn std.Vec.first", "fn std.Option.<def>why<T>(o: Option<T>) {}\npub fn std.Vec.first"), "namespace a\nstruct Bad {}\nfn may() -> Option<u8> fails { Bad } {}\nfn f() { may()?.<use>why() }", others("why"))
    }

    fun testTaggedTexts() {
        val html = "namespace html\npub struct Html { <def>raw: u8 }\npub struct Maker {}\n@interpolator pub fn begin(holes: u64) -> Maker {}\npub fn Maker.finish(m: Maker) -> Html {}"
        check(html, "namespace a\nfn f() { html\"<p>\".<use>raw }", others("raw"))
        check(html, "namespace a\nfn f() { let h = html\"<p>\"\n h.<use>raw }", others("raw"))
    }

    /** The compiler makes it, so another type's function isn't meant. */
    fun testClone() {
        check("namespace a\nfn f(m: Missing) { m.<use>clone() }", "namespace b\nstruct Q {}\nfn Q.clone(q: Q) -> str {}".replace("Q.clone", "Q.cloned"))
        check("namespace a\nstruct P { <def>x: u8 }\nfn f(p: P) { p.clone().<use>x }", others("x"))
    }

    /** The comma in `<K, V>` doesn't end an arm. */
    fun testTypesInArms() {
        check("namespace a\nfn f(<def>n: u8) { match n { 1 => g<u8, Vec<u8>>(<use>n), _ => 1 } }")
        check("namespace a\nfn f(<def>n: u8) { match n { 1 => g<u8, u8>(n), _ => <use>n } }")
        check("namespace a\nfn f(n: u8) { match n { 1 => n < 3, <def>k => <use>k } }")
        check("namespace a\nfn f(n: u8) { match n { 1 => n < 3, (<def>k) => <use>k > (2) } }")
    }

    /** What isn't here leads to nothing, and not to something else with its name. */
    fun testUnknown() {
        check("namespace a\nfn f() { <use>g() }", "namespace b\nfn g() {}")
        check("namespace a\nstruct P {}\nfn f(p: P) { p.<use>x }", others("x"))
        check("namespace a\nfn f(p: Missing) { p.<use>x }", others("x"))
    }

    /** Many programs in one repository may have a `main` in the same namespace. */
    fun testNearest() {
        myFixture.addFileToProject("one/a.blood", "namespace app\nfn run() {}")
        myFixture.addFileToProject("two/a.blood", "namespace app\nfn run() {}")
        val file = myFixture.addFileToProject("two/b.blood", "namespace app\nfn main() { run() }")
        val found = targets(file.findElementAt(file.text.indexOf("run()"))!!.parent).single()
        assertEquals("two", found.containingFile.virtualFile.parent.name)
    }

    /** Two types may have the same name, and only one of them the trait. */
    fun testImplementationsOfOtherTypes() {
        val other = "namespace a\nstruct Item {}\nimpl Read for Item { fn go(x: Self) {} }"
        check("namespace b\nstruct Item {}\nfn f(i: Item) { i.<use>go() }", other)
        check("namespace a.c\nimpl Eq for Item { fn <def>same(x: Self) {} }\nfn f(i: Item) { i.<use>same() }", other)
    }

    fun testGenericFieldTypes() {
        check("struct H { a: Pair<u8, <use>T>, b: u8 }\nstruct <def>T {}")
        check("struct H { a: Map<u8, Vec<u8>>, <def>b: u8 }\nfn f(h: H) { h.<use>b }", others("b"))
    }
}
