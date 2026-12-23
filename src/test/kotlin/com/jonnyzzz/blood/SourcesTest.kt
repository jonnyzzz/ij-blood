package com.jonnyzzz.blood

import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

/** All of Blood's own sources if the build is told where they are, or else the examples here. */
object Sources {
    val files: List<Path> by lazy {
        val root = Path.of(System.getProperty("blood.sources") ?: "src/test/testData/blood")
        Files.walk(root).use { paths -> paths.filter { it.extension == "blood" && Files.isRegularFile(it) }.sorted().toList() }
    }

    /** Blood tests its own syntax errors. */
    fun isBroken(path: String) = Regex("/(broken|invalid|errors?|bad|reject\\w*|corrupt\\w*|malformed)[^/]*(/|\\.blood)").containsMatchIn(path)
}

/** Runs the lexer on Blood's sources. */
class SourcesTest {
    private val brackets = mapOf<IElementType, IElementType>(
        BloodTokens.LBRACE to BloodTokens.RBRACE, BloodTokens.LPAREN to BloodTokens.RPAREN, BloodTokens.LBRACKET to BloodTokens.RBRACKET,
        BloodTokens.STRING_START to BloodTokens.STRING_END, BloodTokens.HOLE_OPEN to BloodTokens.HOLE_CLOSE,
    )

    @Test
    fun lexer() {
        assertTrue("No sources", Sources.files.isNotEmpty())
        val problems = Sources.files.parallelStream().map { file -> problem(file.readText())?.let { "$file: $it" } }.filter { it != null }.toList()
        println("Checked ${Sources.files.size} files with the lexer, ${problems.size} with problems")
        problems.forEach { println("PROBLEM $it") }
        val unexpected = problems.filterNot { Sources.isBroken(it!!) }
        assertEquals(unexpected.joinToString("\n"), 0, unexpected.size)
    }

    private fun problem(text: String): String? {
        val lexer = BloodLexer()
        val open = ArrayDeque<IElementType>()
        var end = 0
        lexer.start(text)
        while (true) {
            val type = lexer.tokenType ?: break
            fun here(what: String) = "$what at line ${text.substring(0, lexer.tokenStart).count { it == '\n' } + 1}: '${lexer.tokenText.take(40)}'"
            if (lexer.tokenStart != end || lexer.tokenEnd <= end) return here("gap or empty token")
            end = lexer.tokenEnd
            if (type == TokenType.BAD_CHARACTER) return here("bad character")
            val closer = brackets[type]
            if (closer != null) open.addLast(closer)
            else if (type in brackets.values && open.removeLastOrNull() != type) return here("unpaired")
            lexer.advance()
        }
        return if (end != text.length) "ends at $end of ${text.length}" else if (open.isNotEmpty()) "${open.last()} missing" else null
    }
}
