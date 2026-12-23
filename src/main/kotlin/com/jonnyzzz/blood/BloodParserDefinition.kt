package com.jonnyzzz.blood

import com.intellij.lang.ASTNode
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet
import com.jonnyzzz.blood.psi.createPsi

class BloodElementType(debugName: String) : IElementType(debugName, BloodLanguage)

object BloodElements {
    @JvmField val FILE = IFileElementType(BloodLanguage)

    /** Brackets and all that they hold. */
    @JvmField val BLOCK = BloodElementType("BLOCK")

    /** The parentheses with the parameters of a function, a closure, a test or a layer, or with the state of a `loop`. */
    @JvmField val PARAMETERS = BloodElementType("PARAMETERS")

    /** A string with its quotes and holes. */
    @JvmField val STRING_LITERAL = BloodElementType("STRING_LITERAL")

    /** `@name` or `@name(..)` */
    @JvmField val ATTRIBUTE = BloodElementType("ATTRIBUTE")

    @JvmField val NAMESPACE = BloodElementType("NAMESPACE")
    @JvmField val FUNCTION = BloodElementType("FUNCTION")
    @JvmField val STRUCT = BloodElementType("STRUCT")
    @JvmField val ENUM = BloodElementType("ENUM")
    @JvmField val TRAIT = BloodElementType("TRAIT")
    @JvmField val SERVICE = BloodElementType("SERVICE")
    @JvmField val LAYER = BloodElementType("LAYER")
    @JvmField val BUNDLE = BloodElementType("BUNDLE")
    @JvmField val TYPE_ALIAS = BloodElementType("TYPE_ALIAS")
    @JvmField val CONSTANT = BloodElementType("CONSTANT")
    @JvmField val TEST = BloodElementType("TEST")
    @JvmField val IMPL = BloodElementType("IMPL")
    @JvmField val FIELD = BloodElementType("FIELD")
    @JvmField val VARIANT = BloodElementType("VARIANT")
    @JvmField val TYPE_PARAMETER = BloodElementType("TYPE_PARAMETER")

    /** A name that a pattern binds: a parameter or a variable. */
    @JvmField val BINDING = BloodElementType("BINDING")

    @JvmField val PATTERN = BloodElementType("PATTERN")

    /** A `let` with its value, or the part of a `for` in front of its block. */
    @JvmField val LET = BloodElementType("LET")

    /** An `if`, a `while`, a `for` or a `loop`, whose names end with it. */
    @JvmField val CONTROL = BloodElementType("CONTROL")

    /** The `for x in xs` of `[x for x in xs]`. */
    @JvmField val COMPREHENSION = BloodElementType("COMPREHENSION")
    @JvmField val ARM = BloodElementType("ARM")
    @JvmField val REFERENCE = BloodElementType("REFERENCE")
}

class BloodFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, BloodLanguage) {
    override fun getFileType(): FileType = BloodFileType
}

class BloodParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?): Lexer = BloodLexer()
    override fun createParser(project: Project?): PsiParser = BloodParser()
    override fun getFileNodeType(): IFileElementType = BloodElements.FILE
    override fun getCommentTokens(): TokenSet = BloodTokens.COMMENTS
    override fun getStringLiteralElements(): TokenSet = BloodTokens.STRINGS
    override fun createElement(node: ASTNode): PsiElement = createPsi(node)
    override fun createFile(viewProvider: FileViewProvider): PsiFile = BloodFile(viewProvider)
}
