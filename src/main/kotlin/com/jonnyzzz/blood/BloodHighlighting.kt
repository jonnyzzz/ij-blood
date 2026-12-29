package com.jonnyzzz.blood

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors as Defaults
import com.intellij.openapi.editor.HighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.elementType
import com.jonnyzzz.blood.psi.BloodScope
import com.jonnyzzz.blood.psi.Kind
import com.jonnyzzz.blood.psi.NamedElement
import com.jonnyzzz.blood.psi.back
import com.jonnyzzz.blood.psi.next
import com.jonnyzzz.blood.psi.plainName
import javax.swing.Icon

object BloodColors {
    @JvmField val LINE_COMMENT = createTextAttributesKey("BLOOD_LINE_COMMENT", Defaults.LINE_COMMENT)
    @JvmField val DOC_COMMENT = createTextAttributesKey("BLOOD_DOC_COMMENT", Defaults.DOC_COMMENT)
    @JvmField val KEYWORD = createTextAttributesKey("BLOOD_KEYWORD", Defaults.KEYWORD)
    @JvmField val EFFECT = createTextAttributesKey("BLOOD_EFFECT", KEYWORD)
    @JvmField val IDENTIFIER = createTextAttributesKey("BLOOD_IDENTIFIER", Defaults.IDENTIFIER)
    @JvmField val FUNCTION = createTextAttributesKey("BLOOD_FUNCTION", Defaults.FUNCTION_DECLARATION)
    @JvmField val FUNCTION_CALL = createTextAttributesKey("BLOOD_FUNCTION_CALL", Defaults.FUNCTION_CALL)
    @JvmField val TYPE = createTextAttributesKey("BLOOD_TYPE", Defaults.CLASS_NAME)
    @JvmField val TYPE_PARAMETER = createTextAttributesKey("BLOOD_TYPE_PARAMETER", TYPE)
    @JvmField val PRIMITIVE_TYPE = createTextAttributesKey("BLOOD_PRIMITIVE_TYPE", KEYWORD)
    @JvmField val VARIABLE = createTextAttributesKey("BLOOD_VARIABLE", Defaults.LOCAL_VARIABLE)
    @JvmField val PARAMETER = createTextAttributesKey("BLOOD_PARAMETER", Defaults.PARAMETER)
    @JvmField val FIELD = createTextAttributesKey("BLOOD_FIELD", Defaults.INSTANCE_FIELD)
    @JvmField val CONSTANT = createTextAttributesKey("BLOOD_CONSTANT", Defaults.CONSTANT)
    @JvmField val VARIANT = createTextAttributesKey("BLOOD_VARIANT", CONSTANT)
    @JvmField val ATTRIBUTE = createTextAttributesKey("BLOOD_ATTRIBUTE", Defaults.METADATA)
    @JvmField val STRING = createTextAttributesKey("BLOOD_STRING", Defaults.STRING)
    @JvmField val ESCAPE = createTextAttributesKey("BLOOD_ESCAPE", Defaults.VALID_STRING_ESCAPE)
    @JvmField val NUMBER = createTextAttributesKey("BLOOD_NUMBER", Defaults.NUMBER)
    @JvmField val OPERATOR = createTextAttributesKey("BLOOD_OPERATOR", Defaults.OPERATION_SIGN)
    @JvmField val BRACES = createTextAttributesKey("BLOOD_BRACES", Defaults.BRACES)
    @JvmField val PARENTHESES = createTextAttributesKey("BLOOD_PARENTHESES", Defaults.PARENTHESES)
    @JvmField val BRACKETS = createTextAttributesKey("BLOOD_BRACKETS", Defaults.BRACKETS)
    @JvmField val COMMA = createTextAttributesKey("BLOOD_COMMA", Defaults.COMMA)
    @JvmField val SEMICOLON = createTextAttributesKey("BLOOD_SEMICOLON", Defaults.SEMICOLON)
    @JvmField val DOT = createTextAttributesKey("BLOOD_DOT", Defaults.DOT)
}

class BloodSyntaxHighlighter : SyntaxHighlighterBase() {
    override fun getHighlightingLexer(): Lexer = BloodLexer()

    override fun getTokenHighlights(type: IElementType): Array<TextAttributesKey> = pack(
        when (type) {
            BloodTokens.LINE_COMMENT -> BloodColors.LINE_COMMENT
            BloodTokens.DOC_COMMENT -> BloodColors.DOC_COMMENT
            BloodTokens.KEYWORD, BloodTokens.UNDERSCORE -> BloodColors.KEYWORD
            BloodTokens.IDENTIFIER -> BloodColors.IDENTIFIER
            BloodTokens.STRING, BloodTokens.STRING_START, BloodTokens.STRING_END, BloodTokens.CHAR -> BloodColors.STRING
            BloodTokens.ESCAPE, BloodTokens.HOLE_NAME, BloodTokens.HOLE_OPEN, BloodTokens.HOLE_CLOSE -> BloodColors.ESCAPE
            BloodTokens.NUMBER -> BloodColors.NUMBER
            BloodTokens.AT, BloodTokens.PIN -> BloodColors.ATTRIBUTE
            BloodTokens.LBRACE, BloodTokens.RBRACE -> BloodColors.BRACES
            BloodTokens.LPAREN, BloodTokens.RPAREN -> BloodColors.PARENTHESES
            BloodTokens.LBRACKET, BloodTokens.RBRACKET -> BloodColors.BRACKETS
            BloodTokens.COMMA -> BloodColors.COMMA
            BloodTokens.SEMICOLON -> BloodColors.SEMICOLON
            BloodTokens.DOT -> BloodColors.DOT
            TokenType.BAD_CHARACTER -> HighlighterColors.BAD_CHARACTER
            TokenType.WHITE_SPACE -> null
            else -> BloodColors.OPERATOR
        }
    )
}

class BloodSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, file: VirtualFile?): SyntaxHighlighter = BloodSyntaxHighlighter()
}

/** Colors names by what they stand for, as far as the file itself tells. */
class BloodAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val key = when (element.elementType) {
            BloodTokens.IDENTIFIER -> identifierColor(element)
            // Those that are names elsewhere, such as `service` and `is`
            BloodTokens.KEYWORD -> if (element.text in BloodWords.KEYWORDS) null else if (element.text == "needs" || element.text == "fails") BloodColors.EFFECT else BloodColors.KEYWORD
            else -> null
        } ?: return
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION).textAttributes(key).create()
    }

    private fun identifierColor(name: PsiElement): TextAttributesKey? {
        val parent = name.parent
        if (parent is NamedElement) return variableColor(parent) ?: when (parent.kind) {
            Kind.FUNCTION -> BloodColors.FUNCTION
            Kind.FIELD -> BloodColors.FIELD
            Kind.VARIANT -> BloodColors.VARIANT
            Kind.CONSTANT -> BloodColors.CONSTANT
            Kind.NAMESPACE -> null
            else -> BloodColors.TYPE
        }
        if (parent.parent.elementType === BloodElements.ATTRIBUTE) return BloodColors.ATTRIBUTE

        val text = plainName(name.text)
        if (text.isEmpty()) return null
        val sign = next(parent)
        val before = back(parent)
        val isCalled = sign.elementType === BloodElements.BLOCK && sign?.firstChild.elementType === BloodTokens.LPAREN && parent.nextSibling === sign
        if (before.elementType === BloodTokens.DOT) return when {
            BloodScope.isLeading(before!!) -> BloodColors.VARIANT
            isCalled -> BloodColors.FUNCTION_CALL
            text[0].isUpperCase() -> nameColor(text, false)
            // The `text` of `std.text.trim`
            sign.elementType === BloodTokens.DOT -> null
            else -> BloodColors.FIELD
        }
        if (sign.elementType === BloodTokens.COLON && text[0].isLowerCase()) return BloodColors.FIELD
        return BloodScope.variable(parent, text)?.let(::variableColor) ?: nameColor(text, isCalled)
    }

    private fun nameColor(text: String, isCalled: Boolean): TextAttributesKey? = when {
        text in BloodWords.PRIMITIVES || text == "buf" || text == "simd" -> BloodColors.PRIMITIVE_TYPE
        // `Vec` and `T`, but not `MAX_LEN`
        text[0].isUpperCase() -> if (text.length == 1 || text.any { it.isLowerCase() }) BloodColors.TYPE else BloodColors.CONSTANT
        isCalled -> BloodColors.FUNCTION_CALL
        else -> null
    }

    private fun variableColor(variable: NamedElement): TextAttributesKey? = when (variable.kind) {
        Kind.TYPE_PARAMETER -> BloodColors.TYPE_PARAMETER
        Kind.BINDING -> if (isParameter(variable)) BloodColors.PARAMETER else BloodColors.VARIABLE
        else -> null
    }

    private fun isParameter(variable: PsiElement): Boolean {
        val pattern = generateSequence(variable.parent) { it.parent }.firstOrNull { it.elementType === BloodElements.PATTERN } ?: return false
        return pattern.parent.elementType === BloodElements.PARAMETERS && pattern.parent.parent.elementType !== BloodElements.CONTROL
            // `{ x => .. }`
            || pattern.parent.elementType === BloodElements.BLOCK && back(pattern).elementType.let { it === BloodTokens.LBRACE || it === BloodTokens.COMMA || it === BloodTokens.PIPE }
    }
}

class BloodColorSettingsPage : ColorSettingsPage {
    override fun getDisplayName(): String = "Blood"
    override fun getIcon(): Icon = BloodIcons.BLOOD
    override fun getHighlighter(): SyntaxHighlighter = BloodSyntaxHighlighter()
    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = DESCRIPTORS
    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY
    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> = TAGS

    override fun getDemoText(): String = """
        /// Shapes, and what they cover.
        namespace shapes

        const <const>MAX_SIDE</const>: <prim>u64</prim> = 0xff

        <attr>@derive</attr>(<type>Copy</type>, std.<type>Eq</type>)
        pub enum <type>Shape</type> {
            <variant>Circle</variant> { <field>r</field>: <prim>u64</prim> },
            <variant>Rect</variant> { <field>w</field>: <prim>u64</prim>, <field>h</field>: <prim>u64</prim> },
        }

        pub fn <type>Shape</type>.<fn>area</fn>(<param>s</param>: <type>Shape</type>) -> <prim>u64</prim> {
            match <param>s</param> {
                .<variant>Circle</variant>(<var>r</var>) => 3 * <var>r</var> * <var>r</var>, // roughly
                .<variant>Rect</variant> { <var>w</var>, <var>h</var> } => <var>w</var> * <var>h</var>,
            }
        }

        pub fn <fn>largest</fn><<tp>T</tp>: std.<type>Ord</type>>(<param>all</param>: <type>Vec</type><<tp>T</tp>>) -> <tp>T</tp> <effect>needs</effect> { std.sys.<type>Fs</type> } <effect>fails</effect> { <type>NotFound</type> } {
            let <var>sorted</var> = <param>all</param>.<call>sorted</call>()
            <var>sorted</var>.<call>last</call>()?
        }

        test "a circle" {
            let <var>c</var> = <type>Shape</type>.<variant>Circle</variant> { <field>r</field>: 2 }
            <kw>assert</kw> <var>c</var>.<call>area</call>() == 12
            <call>print</call>("area:\t${'$'}{<var>c</var>.<call>area</call>()} of ${'$'}<var>c</var>, or '${'$'}${'$'}'")
        }
    """.trimIndent()

    private companion object {
        val TAGS = mapOf(
            "attr" to BloodColors.ATTRIBUTE, "type" to BloodColors.TYPE, "fn" to BloodColors.FUNCTION, "tp" to BloodColors.TYPE_PARAMETER,
            "prim" to BloodColors.PRIMITIVE_TYPE, "call" to BloodColors.FUNCTION_CALL, "var" to BloodColors.VARIABLE, "param" to BloodColors.PARAMETER,
            "field" to BloodColors.FIELD, "const" to BloodColors.CONSTANT, "variant" to BloodColors.VARIANT, "kw" to BloodColors.KEYWORD, "effect" to BloodColors.EFFECT,
        )
        val DESCRIPTORS = arrayOf(
            AttributesDescriptor("Comments//Line comment", BloodColors.LINE_COMMENT),
            AttributesDescriptor("Comments//Documentation", BloodColors.DOC_COMMENT),
            AttributesDescriptor("Keyword", BloodColors.KEYWORD),
            AttributesDescriptor("Keyword needs or fails", BloodColors.EFFECT),
            AttributesDescriptor("Identifier", BloodColors.IDENTIFIER),
            AttributesDescriptor("Function declaration", BloodColors.FUNCTION),
            AttributesDescriptor("Function call", BloodColors.FUNCTION_CALL),
            AttributesDescriptor("Type name", BloodColors.TYPE),
            AttributesDescriptor("Type parameter", BloodColors.TYPE_PARAMETER),
            AttributesDescriptor("Primitive type", BloodColors.PRIMITIVE_TYPE),
            AttributesDescriptor("Variables//Variable", BloodColors.VARIABLE),
            AttributesDescriptor("Variables//Parameter", BloodColors.PARAMETER),
            AttributesDescriptor("Variables//Field", BloodColors.FIELD),
            AttributesDescriptor("Constant", BloodColors.CONSTANT),
            AttributesDescriptor("Variant", BloodColors.VARIANT),
            AttributesDescriptor("Attribute", BloodColors.ATTRIBUTE),
            AttributesDescriptor("String//Text", BloodColors.STRING),
            AttributesDescriptor("String//Escape and hole", BloodColors.ESCAPE),
            AttributesDescriptor("Number", BloodColors.NUMBER),
            AttributesDescriptor("Braces and operators//Operator", BloodColors.OPERATOR),
            AttributesDescriptor("Braces and operators//Braces", BloodColors.BRACES),
            AttributesDescriptor("Braces and operators//Parentheses", BloodColors.PARENTHESES),
            AttributesDescriptor("Braces and operators//Brackets", BloodColors.BRACKETS),
            AttributesDescriptor("Braces and operators//Comma", BloodColors.COMMA),
            AttributesDescriptor("Braces and operators//Semicolon", BloodColors.SEMICOLON),
            AttributesDescriptor("Braces and operators//Dot", BloodColors.DOT),
        )
    }
}
