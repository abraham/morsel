package fyi.morsel.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LegalDocument(val assetPath: String, val webUrl: String, @param:StringRes val titleRes: Int) {
    PRIVACY_POLICY(
        assetPath = "legal/PRIVACY.md",
        webUrl = "https://morsel.fyi/privacy",
        titleRes = R.string.legal_privacy_policy_title
    ),
    TERMS_OF_SERVICE(
        assetPath = "legal/TERMS.md",
        webUrl = "https://morsel.fyi/terms",
        titleRes = R.string.legal_terms_of_service_title
    )
}

internal sealed interface LegalMarkdownBlock {
    data class Heading(val level: Int, val text: String) : LegalMarkdownBlock
    data class Paragraph(val text: String) : LegalMarkdownBlock
    data class BulletItem(val text: String) : LegalMarkdownBlock
}

internal object LegalMarkdownParser {
    private val HEADING_REGEX = Regex("^(#{1,3})\\s+(.+)$")
    private val BULLET_REGEX = Regex("^[-*]\\s+(.+)$")
    private val INLINE_TOKEN_REGEX = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^\]]+)]\(([^)]+)\)""")

    fun parse(markdown: String): List<LegalMarkdownBlock> {
        val blocks = ArrayList<LegalMarkdownBlock>()
        val paragraphLines = ArrayList<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                blocks += LegalMarkdownBlock.Paragraph(paragraphLines.joinToString("\n"))
                paragraphLines.clear()
            }
        }

        for (rawLine in markdown.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                flushParagraph()
                continue
            }

            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                blocks += LegalMarkdownBlock.Heading(
                    level = headingMatch.groupValues[1].length,
                    text = headingMatch.groupValues[2].trim()
                )
                continue
            }

            val bulletMatch = BULLET_REGEX.matchEntire(trimmed)
            if (bulletMatch != null) {
                flushParagraph()
                blocks += LegalMarkdownBlock.BulletItem(bulletMatch.groupValues[1].trim())
                continue
            }

            paragraphLines += trimmed
        }
        flushParagraph()
        return blocks
    }

    fun formatInline(text: String): AnnotatedString = buildAnnotatedString {
        var cursor = 0
        for (match in INLINE_TOKEN_REGEX.findAll(text)) {
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            val bold = match.groupValues[1]
            val code = match.groupValues[2]
            val linkLabel = match.groupValues[3]
            when {
                bold.isNotEmpty() -> {
                    val start = length
                    append(bold)
                    addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
                }

                code.isNotEmpty() -> {
                    val start = length
                    append(code)
                    addStyle(SpanStyle(fontFamily = FontFamily.Monospace), start, length)
                }

                linkLabel.isNotEmpty() -> {
                    append(linkLabel)
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegalDocumentSheet(document: LegalDocument, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var blocks by remember(document) { mutableStateOf<List<LegalMarkdownBlock>?>(null) }
    var loadError by remember(document) { mutableStateOf(false) }
    var retryAttempt by remember(document) { mutableIntStateOf(0) }

    LaunchedEffect(document, retryAttempt) {
        loadError = false
        blocks = null
        try {
            val rawMarkdown = withContext(Dispatchers.IO) {
                context.assets.open(document.assetPath).bufferedReader().use { it.readText() }
            }
            blocks = LegalMarkdownParser.parse(rawMarkdown)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = true
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(document.titleRes),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.onboarding_action_close))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when {
                loadError -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.legal_load_error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { retryAttempt += 1 },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(text = stringResource(R.string.action_retry))
                        }
                    }
                }

                blocks == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                else -> {
                    val parsedBlocks = blocks.orEmpty()
                    SelectionContainer(modifier = Modifier.weight(1f, fill = false)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            parsedBlocks.forEach { block ->
                                when (block) {
                                    is LegalMarkdownBlock.Heading -> {
                                        // Skip repeating the top-level H1 since the sheet header already shows it.
                                        if (block.level > 1) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = LegalMarkdownParser.formatInline(block.text),
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.semantics { heading() }
                                            )
                                        }
                                    }

                                    is LegalMarkdownBlock.Paragraph -> {
                                        Text(
                                            text = LegalMarkdownParser.formatInline(block.text),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    is LegalMarkdownBlock.BulletItem -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            DisableSelection {
                                                Text(
                                                    text = "•",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Text(
                                                text = LegalMarkdownParser.formatInline(block.text),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = {
                    runCatching { uriHandler.openUri(document.webUrl) }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.legal_open_on_web))
            }
        }
    }
}
