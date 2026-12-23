package com.jonnyzzz.blood

import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet

class BloodTokenType(debugName: String) : IElementType(debugName, BloodLanguage) {
    override fun toString(): String = "Blood:" + super.toString()
}

object BloodTokens {
    @JvmField val LINE_COMMENT = BloodTokenType("LINE_COMMENT")
    @JvmField val DOC_COMMENT = BloodTokenType("DOC_COMMENT")

    /** Also a word such as `service` or `is` where the parser finds that it isn't a name. */
    @JvmField val KEYWORD = BloodTokenType("KEYWORD")
    @JvmField val IDENTIFIER = BloodTokenType("IDENTIFIER")
    @JvmField val UNDERSCORE = BloodTokenType("_")
    @JvmField val NUMBER = BloodTokenType("NUMBER")
    @JvmField val CHAR = BloodTokenType("CHAR")

    /** Text in a string with holes, or all of a string without them, such as `r"..."` and `b"..."`. */
    @JvmField val STRING = BloodTokenType("STRING")
    @JvmField val STRING_START = BloodTokenType("STRING_START")
    @JvmField val STRING_END = BloodTokenType("STRING_END")
    @JvmField val ESCAPE = BloodTokenType("ESCAPE")

    /** The `$` of `"$name"`. */
    @JvmField val HOLE_NAME = BloodTokenType("$")
    @JvmField val HOLE_OPEN = BloodTokenType("\${")
    @JvmField val HOLE_CLOSE = BloodTokenType("HOLE_CLOSE")

    @JvmField val LBRACE = BloodTokenType("{")
    @JvmField val RBRACE = BloodTokenType("}")
    @JvmField val LPAREN = BloodTokenType("(")
    @JvmField val RPAREN = BloodTokenType(")")
    @JvmField val LBRACKET = BloodTokenType("[")
    @JvmField val RBRACKET = BloodTokenType("]")

    @JvmField val AT = BloodTokenType("@")

    /** Such as `@#1f`. */
    @JvmField val PIN = BloodTokenType("PIN")
    @JvmField val COLON = BloodTokenType(":")
    @JvmField val COMMA = BloodTokenType(",")
    @JvmField val DOT = BloodTokenType(".")
    @JvmField val SEMICOLON = BloodTokenType(";")
    @JvmField val EQ = BloodTokenType("=")
    @JvmField val ARROW = BloodTokenType("->")
    @JvmField val FAT_ARROW = BloodTokenType("=>")
    @JvmField val LT = BloodTokenType("<")
    @JvmField val GT = BloodTokenType(">")

    /** A `>>`, which may also close two lists of type arguments. */
    @JvmField val GT_GT = BloodTokenType(">>")
    @JvmField val PIPE = BloodTokenType("|")
    @JvmField val QUESTION = BloodTokenType("?")
    @JvmField val OPERATOR = BloodTokenType("OPERATOR")

    @JvmField val COMMENTS: TokenSet = TokenSet.create(LINE_COMMENT, DOC_COMMENT)
    @JvmField val STRINGS: TokenSet = TokenSet.create(STRING, CHAR, STRING_START, STRING_END, ESCAPE)
}

object BloodWords {
    /** Those that can't be a name without `r#`. */
    val KEYWORDS = setOf(
        "namespace", "pub", "priv", "fn", "struct", "enum", "const", "test", "requires", "ensures", "mut", "move", "let", "if", "else", "match",
        "loop", "for", "recur", "continue", "while", "return", "break", "region", "self", "Self", "true", "false",
    )
    val PRIMITIVES = setOf("bool", "str", "u8", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "f16", "f32", "f64")
}
