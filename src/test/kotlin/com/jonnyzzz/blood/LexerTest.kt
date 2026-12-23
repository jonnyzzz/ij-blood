package com.jonnyzzz.blood

import org.junit.Assert.assertEquals
import org.junit.Test

class LexerTest {
    private fun tokens(text: String): String {
        val lexer = BloodLexer()
        lexer.start(text)
        return buildList {
            while (true) {
                val type = lexer.tokenType ?: break
                if (type !== com.intellij.psi.TokenType.WHITE_SPACE) add("${type.toString().removePrefix("Blood:")}'${lexer.tokenText}'")
                lexer.advance()
            }
        }.joinToString(" ")
    }

    @Test
    fun strings() {
        assertEquals("STRING_START'\"' STRING'a' STRING_END'\"'", tokens("\"a\""))
        assertEquals("STRING_START'\"' STRING'hi ' \$'$' IDENTIFIER'name' STRING'!' STRING_END'\"'", tokens("\"hi \$name!\""))
        assertEquals("STRING_START'\"' ESCAPE'$$' STRING'5 $ 6' STRING_END'\"'", tokens("\"$$5 $ 6\""))
        assertEquals("STRING_START'\"' ESCAPE'\\n' ESCAPE'\\u{1F600}' ESCAPE'\\x41' ESCAPE'\\\"' STRING_END'\"'", tokens("\"\\n\\u{1F600}\\x41\\\"\""))
    }

    /** Code in a hole has braces and strings of its own. */
    @Test
    fun holes() {
        assertEquals(
            "STRING_START'\"' \${'\${' IDENTIFIER'f' ('(' STRING_START'\"' STRING'a' \${'\${' IDENTIFIER'b' HOLE_CLOSE'}' STRING_END'\"' )')' {'{' IDENTIFIER'x' }'}' HOLE_CLOSE'}' STRING_END'\"' ;';'",
            tokens("\"\${f(\"a\${b}\"){x}}\";"),
        )
        // The rest of the line isn't a comment
        assertEquals("STRING_START'\"' \${'\${' IDENTIFIER'a' OPERATOR'/' OPERATOR'/' IDENTIFIER'b' HOLE_CLOSE'}' STRING_END'\"'", tokens("\"\${a // b}\""))
    }

    @Test
    fun otherStrings() {
        assertEquals("STRING_START'\"\"\"' STRING'\n a \"b\" ' \$'$' IDENTIFIER'c' STRING'\n ' STRING_END'\"\"\"' IDENTIFIER'd'", tokens("\"\"\"\n a \"b\" \$c\n \"\"\" d"))
        assertEquals("STRING'r\"\\\"' IDENTIFIER'a'", tokens("r\"\\\" a"))
        assertEquals("STRING'r#\"a \" \$b\"#' IDENTIFIER'c'", tokens("r#\"a \" \$b\"# c"))
        assertEquals("STRING'b\"\\\"\$a\"' STRING'c\"x\"' CHAR''b''", tokens("b\"\\\"\$a\" c\"x\" 'b'"))
        assertEquals("CHAR''a'' CHAR''\\n'' CHAR''\\u{41}''", tokens("'a' '\\n' '\\u{41}'"))
    }

    @Test
    fun words() {
        assertEquals("KEYWORD'fn' IDENTIFIER'r#fn' IDENTIFIER'r' IDENTIFIER'service' _'_' IDENTIFIER'_a'", tokens("fn r#fn r service _ _a"))
        // Behind a dot, each word is a name, but not behind a range
        assertEquals("IDENTIFIER'std' .'.' IDENTIFIER'test' NUMBER'0' OPERATOR'..' KEYWORD'self'", tokens("std.test 0..self"))
    }

    @Test
    fun numbers() {
        assertEquals("NUMBER'0xff_u8' NUMBER'1_000' NUMBER'1.5e-3f64' NUMBER'1' OPERATOR'..' NUMBER'5' NUMBER'2' .'.' IDENTIFIER'max'", tokens("0xff_u8 1_000 1.5e-3f64 1..5 2.max"))
        assertEquals("IDENTIFIER'pair' .'.' NUMBER'0' .'.' NUMBER'1'", tokens("pair.0.1"))
    }

    @Test
    fun signs() {
        assertEquals("OPERATOR'??' ?'?' OPERATOR'..=' OPERATOR'...' OPERATOR'>>=' >>'>>' ->'->' =>'=>' OPERATOR'||' |'|' PIN'@#1f' @'@'", tokens("?? ? ..= ... >>= >> -> => || | @#1f @"))
        assertEquals("LINE_COMMENT'#!/usr/bin/env blood' DOC_COMMENT'/// a' LINE_COMMENT'// b'", tokens("#!/usr/bin/env blood\n/// a\n// b"))
    }

    @Test
    fun unfinished() {
        assertEquals("STRING_START'\"' STRING'a'", tokens("\"a"))
        assertEquals("STRING_START'\"' \${'\${' IDENTIFIER'a'", tokens("\"\${a"))
        assertEquals("BAD_CHARACTER''' IDENTIFIER'a'", tokens("'a"))
        assertEquals("STRING'r#\"a\"'", tokens("r#\"a\""))
        assertEquals("STRING'b\"a\\'", tokens("b\"a\\"))
        assertEquals("BAD_CHARACTER'#' BAD_CHARACTER'😀'", tokens(" # 😀"))
    }
}
