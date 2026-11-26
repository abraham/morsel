package fyi.morsel.ui.common

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegalMarkdownParserTest {
    @Test
    fun parse_splitsHeadingsParagraphsBulletsAndFormatsInlineTokens() {
        val sample = """
            # Privacy Policy

            **Effective date:** November 26, 2026

            ## 1. Overview

            Morsel uses `morsel.db` and links to [morsel.fyi](https://morsel.fyi/privacy).

            - **Encrypted:** All entries stay local.
            - No cloud sync.
        """.trimIndent()

        val blocks = LegalMarkdownParser.parse(sample)
        assertEquals(6, blocks.size)
        assertEquals(LegalMarkdownBlock.Heading(1, "Privacy Policy"), blocks[0])
        assertEquals(LegalMarkdownBlock.Paragraph("**Effective date:** November 26, 2026"), blocks[1])
        assertEquals(LegalMarkdownBlock.Heading(2, "1. Overview"), blocks[2])
        assertTrue(blocks[3] is LegalMarkdownBlock.Paragraph)
        assertEquals(LegalMarkdownBlock.BulletItem("**Encrypted:** All entries stay local."), blocks[4])
        assertEquals(LegalMarkdownBlock.BulletItem("No cloud sync."), blocks[5])

        val formatted = LegalMarkdownParser.formatInline(
            "Morsel uses `morsel.db` and **local keys** at [morsel.fyi](https://morsel.fyi/privacy)."
        )
        assertEquals("Morsel uses morsel.db and local keys at morsel.fyi.", formatted.text)
        assertEquals(2, formatted.spanStyles.size)
    }

    @Test
    fun bundledRepoPrivacyAndTermsMarkdownFiles_existAndParseCleanly() {
        val rootCandidates = listOf(File("."), File(".."))
        val repoRoot = rootCandidates.firstOrNull { File(it, "PRIVACY.md").isFile && File(it, "TERMS.md").isFile }
            ?: error("Could not locate PRIVACY.md and TERMS.md from ${File(".").absolutePath}")

        val privacyBlocks = LegalMarkdownParser.parse(File(repoRoot, "PRIVACY.md").readText())
        val termsBlocks = LegalMarkdownParser.parse(File(repoRoot, "TERMS.md").readText())

        assertTrue(privacyBlocks.any { it is LegalMarkdownBlock.Heading && it.level == 1 })
        assertTrue(privacyBlocks.any { it is LegalMarkdownBlock.BulletItem })
        assertTrue(termsBlocks.any { it is LegalMarkdownBlock.Heading && it.level == 1 })
        assertTrue(termsBlocks.any { it is LegalMarkdownBlock.BulletItem })
        assertEquals("https://morsel.fyi/privacy", LegalDocument.PRIVACY_POLICY.webUrl)
        assertEquals("https://morsel.fyi/terms", LegalDocument.TERMS_OF_SERVICE.webUrl)
    }
}
