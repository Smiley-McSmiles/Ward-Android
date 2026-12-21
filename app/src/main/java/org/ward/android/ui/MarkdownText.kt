package org.ward.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ward.android.util.AppLockStore
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class TaskItem(val checked: Boolean, val text: String, val index: Int, val indent: Int)

internal sealed class Block {
    data class Paragraph(val text: String) : Block()
    data class Heading(val level: Int, val text: String) : Block()
    data object Rule : Block()
    data class Code(val lang: String, val text: String) : Block()
    data class Math(val tex: String) : Block()
    data class Quote(val lines: List<String>) : Block()
    data class Bullet(val items: List<String>) : Block()
    data class TaskList(val items: List<TaskItem>) : Block()
    data class Table(val rows: List<List<String>>) : Block()
}

private val TASK_LINE_RE = Regex("^(\\s*(?:[-*+]|\\d+[.)])\\s+\\[)([ xX])(\\]\\s+)(.*)$")

fun toggleTaskInMarkdown(text: String, taskIndex: Int): String? {
    if (taskIndex < 0) return null
    val crlf = text.contains("\r\n")
    val lines = text.replace("\r\n", "\n").split('\n').toMutableList()
    var inFence = false
    var seen = 0
    for (i in lines.indices) {
        val trimmed = lines[i].trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence
            continue
        }
        if (inFence) continue
        val m = TASK_LINE_RE.matchEntire(lines[i]) ?: continue
        if (seen == taskIndex) {
            val toggled = if (m.groupValues[2].equals("x", ignoreCase = true)) " " else "x"
            lines[i] = "${m.groupValues[1]}$toggled${m.groupValues[3]}${m.groupValues[4]}"
            return lines.joinToString(if (crlf) "\r\n" else "\n")
        }
        seen++
    }
    return null
}

private fun tableToCsv(rows: List<List<String>>): String =
    rows.joinToString("\n") { row ->
        row.joinToString(",") { cell ->
            if (cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                "\"${cell.replace("\"", "\"\"")}\""
            } else {
                cell
            }
        }
    }

private val CODE_EXTENSIONS = mapOf(
    "python" to "py", "py" to "py", "python3" to "py",
    "bash" to "sh", "sh" to "sh", "shell" to "sh", "zsh" to "sh", "fish" to "sh",
    "javascript" to "js", "js" to "js", "mjs" to "js", "cjs" to "js",
    "typescript" to "ts", "ts" to "ts", "mts" to "ts",
    "tsx" to "tsx", "jsx" to "jsx",
    "kotlin" to "kt", "kt" to "kt", "kts" to "kts",
    "java" to "java",
    "c" to "c", "h" to "h",
    "cpp" to "cpp", "c++" to "cpp", "cc" to "cpp", "cxx" to "cpp", "hpp" to "hpp",
    "csharp" to "cs", "cs" to "cs", "c#" to "cs",
    "go" to "go", "golang" to "go",
    "rust" to "rs", "rs" to "rs",
    "ruby" to "rb", "rb" to "rb",
    "php" to "php",
    "swift" to "swift",
    "dart" to "dart",
    "scala" to "scala",
    "lua" to "lua",
    "perl" to "pl", "pl" to "pl",
    "r" to "r",
    "sql" to "sql",
    "html" to "html", "htm" to "html",
    "css" to "css", "scss" to "scss", "sass" to "sass",
    "xml" to "xml", "svg" to "svg",
    "json" to "json", "jsonc" to "json",
    "yaml" to "yaml", "yml" to "yaml",
    "toml" to "toml",
    "ini" to "ini", "conf" to "conf", "cfg" to "cfg",
    "markdown" to "md", "md" to "md",
    "diff" to "diff", "patch" to "patch",
    "powershell" to "ps1", "ps1" to "ps1", "pwsh" to "ps1",
    "bat" to "bat", "batch" to "bat", "cmd" to "bat",
    "zig" to "zig",
    "nix" to "nix",
    "haskell" to "hs", "hs" to "hs",
    "elixir" to "ex", "ex" to "ex", "exs" to "exs",
    "clojure" to "clj", "clj" to "clj",
    "proto" to "proto", "protobuf" to "proto",
    "graphql" to "graphql", "gql" to "graphql",
    "csv" to "csv",
    "txt" to "txt", "text" to "txt", "plaintext" to "txt",
)

fun codeFilename(language: String): String {
    val token = language.trim().lowercase().substringBefore(' ').substringBefore('{').trim()
    return when (token) {
        "dockerfile", "docker" -> "Dockerfile"
        "makefile", "make" -> "Makefile"
        else -> "snippet.${CODE_EXTENSIONS[token] ?: "txt"}"
    }
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface,
                 largeEmoji: Boolean = true, onLongPress: (() -> Unit)? = null,
                 onToggleTask: ((Int) -> Unit)? = null) {
    val blocks = remember(text) { parseBlocks(text) }
    val hasSaveable = remember(blocks) { blocks.any { it is Block.Code || it is Block.Table || it is Block.Math } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingSave by remember { mutableStateOf<String?>(null) }
    val saveLauncher = if (hasSaveable) {
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            AppLockStore.endExternalActivity()
            val payload = pendingSave
            pendingSave = null
            if (uri == null || payload == null) return@rememberLauncherForActivityResult
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(payload.toByteArray(Charsets.UTF_8))
                        } != null
                    }.getOrDefault(false)
                }
                android.widget.Toast.makeText(
                    context,
                    if (ok) "File saved" else "Could not save file",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    } else null
    Column(modifier) {
        for (b in blocks) {
            when (b) {
                is Block.Code -> {
                    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val palette = remember(dark) { highlightPalette(dark) }
                    val code = b.text.trimEnd()
                    val highlighted = remember(code, b.lang, dark) { highlightCode(code, b.lang, palette) }
                    val language = b.lang.trim().substringBefore(' ').substringBefore('{').ifBlank { "code" }
                    var wrapped by remember(b.text) { mutableStateOf(false) }
                    val highlightedLines = remember(highlighted) {
                        val out = mutableListOf<AnnotatedString>()
                        val s = highlighted.text
                        var start = 0
                        while (start <= s.length) {
                            val nl = s.indexOf('\n', start)
                            if (nl < 0) {
                                out.add(highlighted.subSequence(start, s.length))
                                break
                            }
                            out.add(highlighted.subSequence(start, nl))
                            start = nl + 1
                        }
                        out
                    }
                    val lineCount = highlightedLines.size.coerceAtLeast(1)
                    val gutterWidth = ((lineCount.toString().length * 9) + 12).dp
                    val gutterColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(language.uppercase(), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    modifier = Modifier.weight(1f).padding(top = 4.dp))
                                IconButton(onClick = { wrapped = !wrapped }) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.WrapText,
                                        "Toggle word wrap",
                                        tint = if (wrapped) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                    )
                                }
                                IconButton(onClick = {
                                    pendingSave = code
                                    AppLockStore.beginExternalActivity()
                                    saveLauncher?.launch(codeFilename(b.lang))
                                }) { Icon(Icons.Filled.Download, "Save code") }
                                IconButton(onClick = {
                                    context.copyText(code)
                                    android.widget.Toast.makeText(context, "Code copied", android.widget.Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Filled.ContentCopy, "Copy code") }
                            }
                            if (wrapped) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 6.dp)
                                        .bubbleLongPress(onLongPress)
                                ) {
                                    highlightedLines.forEachIndexed { idx, lineText ->
                                        Row(Modifier.fillMaxWidth()) {
                                            Text(
                                                "${idx + 1}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp,
                                                color = gutterColor,
                                                modifier = Modifier.width(gutterWidth).padding(end = 8.dp)
                                            )
                                            Text(
                                                lineText,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 13.sp,
                                                color = palette.plain,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 6.dp)
                                        .bubbleLongPress(onLongPress)
                                ) {
                                    Text(
                                        (1..lineCount).joinToString("\n"),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        color = gutterColor,
                                        modifier = Modifier.width(gutterWidth).padding(end = 8.dp)
                                    )
                                    Text(
                                        highlighted,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        color = palette.plain,
                                        softWrap = false,
                                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())
                                    )
                                }
                            }
                        }
                    }
                }
                is Block.Math -> DisplayMathBlock(
                    tex = b.tex,
                    color = color,
                    onLongPress = onLongPress,
                    onSave = {
                        pendingSave = b.tex
                        AppLockStore.beginExternalActivity()
                        saveLauncher?.launch("formula.tex")
                    }
                )
                is Block.Quote -> Row(Modifier.padding(vertical = 2.dp)) {
                    Box(Modifier.width(3.dp).heightIn(min = 18.dp).background(MaterialTheme.colorScheme.primary))
                    Spacer(Modifier.width(8.dp))
                    Text(b.lines.joinToString("\n"), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.bubbleLongPress(onLongPress))
                }
                is Block.Bullet -> Column(Modifier.padding(vertical = 2.dp)) {
                    b.items.forEach { item ->
                        Row {
                            Text("•  ", color = color, modifier = Modifier.bubbleLongPress(onLongPress))
                            InlineMarkdown(item, color, onLongPress = onLongPress)
                        }
                    }
                }
                is Block.TaskList -> Column(Modifier.padding(vertical = 2.dp)) {
                    b.items.forEach { item ->
                        val startPad = ((item.indent / 2).coerceAtMost(4) * 14).dp
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = startPad, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            val boxModifier = Modifier
                                .padding(end = 8.dp)
                                .pointerInput(item.index, onToggleTask, onLongPress) {
                                    detectTapGestures(
                                        onTap = { onToggleTask?.invoke(item.index) },
                                        onLongPress = { onLongPress?.invoke() }
                                    )
                                }
                                .padding(top = 2.dp, bottom = 2.dp, end = 2.dp)
                            Box(boxModifier) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .background(
                                            if (item.checked) MaterialTheme.colorScheme.primary else Color.Transparent,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .border(
                                            width = 1.5.dp,
                                            color = if (item.checked) MaterialTheme.colorScheme.primary
                                            else color.copy(alpha = 0.55f),
                                            shape = RoundedCornerShape(4.dp)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (item.checked) {
                                        Icon(
                                            Icons.Filled.Done,
                                            contentDescription = "Checked",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                            InlineMarkdown(
                                item.text,
                                color = if (item.checked) color.copy(alpha = 0.72f) else color,
                                modifier = Modifier.weight(1f),
                                onLongPress = onLongPress
                            )
                        }
                    }
                }
                is Block.Table -> {
                    val csv = remember(b.rows) { tableToCsv(b.rows) }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                            Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("TABLE", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                    modifier = Modifier.weight(1f))
                                IconButton(onClick = {
                                    pendingSave = csv
                                    AppLockStore.beginExternalActivity()
                                    saveLauncher?.launch("table.csv")
                                }) { Icon(Icons.Filled.Download, "Save table as CSV") }
                                IconButton(onClick = {
                                    context.copyText(csv)
                                    android.widget.Toast.makeText(context, "Table copied as CSV",
                                        android.widget.Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Filled.ContentCopy, "Copy table as CSV") }
                            }
                            HorizontalDivider()
                            b.rows.forEachIndexed { i, row ->
                                val rowBg = when {
                                    i == 0 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                    i % 2 == 0 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                                    else -> Color.Transparent
                                }
                                Row(Modifier.fillMaxWidth().background(rowBg).padding(horizontal = 6.dp)) {
                                    row.forEach { cell ->
                                        // Cells go through the inline parser too, so **bold**, *italic* and `code`
                                        // work inside a table instead of showing their markers.
                                        InlineMarkdown(cell, color,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal),
                                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 5.dp),
                                            onLongPress = onLongPress)
                                    }
                                }
                                if (i == 0) HorizontalDivider()
                            }
                        }
                    }
                }
                is Block.Rule -> {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp),
                        color = MaterialTheme.colorScheme.outlineVariant)
                }
                is Block.Heading -> {
                    val style = when (b.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleLarge
                        3 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    InlineMarkdown(b.text, color, style,
                        Modifier.padding(top = if (b.level == 1) 8.dp else 6.dp, bottom = 2.dp), onLongPress)
                }
                is Block.Paragraph -> {
                    if (b.text.isNotBlank()) {
                        val emojiOnly = largeEmoji && b.text.length <= 12 && b.text.none { it.isLetterOrDigit() }
                        if (emojiOnly) Text(b.text, fontSize = 42.sp,
                            modifier = Modifier.padding(vertical = 2.dp).bubbleLongPress(onLongPress))
                        else InlineMarkdown(b.text, color, onLongPress = onLongPress)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineMarkdown(text: String, color: Color,
                          style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge,
                          modifier: Modifier = Modifier,
                          onLongPress: (() -> Unit)? = null) {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, color, primaryColor) { inline(text, color, primaryColor) }
    var layout by remember(annotated) { mutableStateOf<TextLayoutResult?>(null) }
    Text(annotated, modifier = modifier.pointerInput(annotated, onLongPress) {
        detectTapGestures(
            onTap = { pos ->
                val offset = layout?.getOffsetForPosition(pos) ?: return@detectTapGestures
                val at = offset.coerceIn(0, (annotated.length - 1).coerceAtLeast(0))
                val code = annotated.getStringAnnotations("CODE", at, at).firstOrNull()
                if (code != null) {
                    context.copyText(code.item)
                    android.widget.Toast.makeText(context, "Code copied", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    annotated.getStringAnnotations("URL", at, at).firstOrNull()?.let { a ->
                        runCatching { uri.openUri(a.item) }
                    }
                }
            },
            onLongPress = { onLongPress?.invoke() }
        )
    }, style = style.copy(color = color), color = color, onTextLayout = { layout = it })
}

/** Long-press support for text that is not rendered through InlineMarkdown. */
private fun Modifier.bubbleLongPress(onLongPress: (() -> Unit)?): Modifier =
    if (onLongPress == null) this else pointerInput(onLongPress) {
        detectTapGestures(onLongPress = { onLongPress() })
    }

private fun headingMatch(line: String): Pair<Int, String>? {
    val m = Regex("^\\s{0,3}(#{1,6})\\s+(.+?)\\s*$").find(line) ?: return null
    val level = m.groupValues[1].length
    val body = m.groupValues[2].replace(Regex("\\s+#+\\s*$"), "").trim()
    return if (body.isBlank()) null else level to body
}

private fun isRule(line: String): Boolean =
    line.trim().matches(Regex("^(?:-{3,}|\\*{3,}|_{3,})$"))

internal fun parseBlocks(text: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = text.replace("\r\n", "\n").split('\n')
    var i = 0
    var taskIndex = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.trimStart().startsWith("```") || line.trimStart().startsWith("~~~")) {
            val fence = if (line.trimStart().startsWith("~~~")) "~~~" else "```"
            val lang = line.trim().removePrefix(fence)
            i++
            val code = mutableListOf<String>()
            while (i < lines.size && !lines[i].trimStart().startsWith(fence)) { code.add(lines[i]); i++ }
            i++
            out.add(Block.Code(lang, code.joinToString("\n")))
        } else if (line.trimStart().startsWith("$$") || line.trimStart().startsWith("\\[")) {
            val trimmed = line.trimStart()
            val opener = if (trimmed.startsWith("$$")) "$$" else "\\["
            val closer = if (opener == "$$") "$$" else "\\]"
            val firstRest = trimmed.removePrefix(opener)
            val endIdx = firstRest.indexOf(closer)
            if (endIdx >= 0 && firstRest.substring(endIdx + 2).isBlank()) {
                val tex = firstRest.substring(0, endIdx).trim()
                if (tex.isNotEmpty()) out.add(Block.Math(tex))
                i++
            } else {
                val mathLines = mutableListOf<String>()
                if (firstRest.isNotBlank()) mathLines.add(firstRest)
                var j = i + 1
                var found = false
                while (j < lines.size) {
                    val cIdx = lines[j].indexOf(closer)
                    if (cIdx >= 0 && lines[j].substring(cIdx + 2).isBlank()) {
                        val before = lines[j].substring(0, cIdx)
                        if (before.isNotBlank()) mathLines.add(before)
                        found = true
                        j++
                        break
                    }
                    mathLines.add(lines[j])
                    j++
                }
                if (found && mathLines.isNotEmpty()) {
                    out.add(Block.Math(mathLines.joinToString("\n").trim()))
                    i = j
                } else {
                    out.add(Block.Paragraph(line))
                    i++
                }
            }
        } else if (line.trimStart().startsWith(">")) {
            val q = mutableListOf<String>()
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                q.add(lines[i].trimStart().removePrefix(">").removePrefix(" ")); i++
            }
            out.add(Block.Quote(q))
        } else if (line.trimStart().startsWith("|") && i + 1 < lines.size && lines[i + 1].contains("---")) {
            val rows = mutableListOf<List<String>>()
            rows.add(line.trim().trim('|').split('|').map { it.trim() })
            i += 2
            while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                rows.add(lines[i].trim().trim('|').split('|').map { it.trim() }); i++
            }
            out.add(Block.Table(rows))
        } else if (TASK_LINE_RE.matches(line)) {
            val items = mutableListOf<TaskItem>()
            while (i < lines.size) {
                val m = TASK_LINE_RE.matchEntire(lines[i]) ?: break
                val indent = lines[i].length - lines[i].trimStart().length
                val checked = m.groupValues[2].equals("x", ignoreCase = true)
                items.add(TaskItem(checked, m.groupValues[4], taskIndex++, indent))
                i++
            }
            out.add(Block.TaskList(items))
        } else if (line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") ||
            line.trimStart().matches(Regex("^\\d+[.)] .*"))) {
            val items = mutableListOf<String>()
            while (i < lines.size && !TASK_LINE_RE.matches(lines[i]) &&
                (lines[i].trimStart().startsWith("- ") || lines[i].trimStart().startsWith("* ") ||
                    lines[i].trimStart().matches(Regex("^\\d+[.)] .*")))) {
                items.add(lines[i].trimStart().replaceFirst(Regex("^([-*]|\\d+[.)]) "), "")); i++
            }
            out.add(Block.Bullet(items))
        } else if (line.isBlank()) {
            i++
        } else if (isRule(line)) {
            out.add(Block.Rule)
            i++
        } else if (headingMatch(line) != null) {
            val (level, heading) = headingMatch(line)!!
            out.add(Block.Heading(level, heading))
            i++
        } else {
            val p = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && !lines[i].trimStart().startsWith("```") &&
                !lines[i].trimStart().startsWith("~~~") &&
                !lines[i].trimStart().startsWith("$$") && !lines[i].trimStart().startsWith("\\[") &&
                !lines[i].trimStart().startsWith(">") && !lines[i].trimStart().startsWith("|") &&
                !TASK_LINE_RE.matches(lines[i]) &&
                !lines[i].trimStart().startsWith("- ") && !lines[i].trimStart().startsWith("* ") &&
                headingMatch(lines[i]) == null && !isRule(lines[i])) {
                p.add(lines[i]); i++
            }
            out.add(Block.Paragraph(p.joinToString("\n")))
        }
    }
    return out
}

internal fun inline(text: String, color: Color, linkColor: Color): AnnotatedString {
    val b = AnnotatedString.Builder()
    appendInline(b, text, null, color, linkColor)
    return b.toAnnotatedString()
}

private fun merge(base: SpanStyle?, style: SpanStyle): SpanStyle =
    base?.merge(style) ?: style

private fun appendInline(
    b: AnnotatedString.Builder,
    src: String,
    base: SpanStyle?,
    color: Color,
    linkColor: Color,
    depth: Int = 0,
) {
    val codeStyle = SpanStyle(fontFamily = FontFamily.Monospace, background = color.copy(alpha = 0.08f))
    val bold = SpanStyle(fontWeight = FontWeight.Bold)
    val italic = SpanStyle(fontStyle = FontStyle.Italic)
    val strike = SpanStyle(textDecoration = TextDecoration.LineThrough)
    fun append(text: String, style: SpanStyle?) {
        if (text.isEmpty()) return
        val start = b.length
        b.append(text)
        if (style != null) b.addStyle(style, start, b.length)
    }
    if (depth >= 16) {
        append(src, base)
        return
    }
    var i = 0
    while (i < src.length) {
        val c = src[i]
        // Inline LaTeX \( ... \)
        if (c == '\\' && i + 1 < src.length && src[i + 1] == '(') {
            val end = src.indexOf("\\)", i + 2)
            if (end > i + 2) {
                val inner = src.substring(i + 2, end).trim()
                if (inner.isNotEmpty()) {
                    appendLatexInline(b, inner, base)
                    i = end + 2; continue
                }
            }
        }
        // Backslash escapes the next punctuation character.
        if (c == '\\' && i + 1 < src.length) {
            append(src[i + 1].toString(), base); i += 2; continue
        }
        // Inline code wins over every other inline rule, and its content is literal.
        if (c == '`') {
            val end = src.indexOf('`', i + 1)
            if (end > i + 1) {
                val inner = src.substring(i + 1, end)
                val start = b.length
                append(inner, merge(base, codeStyle))
                b.addStringAnnotation("CODE", inner, start, b.length)
                i = end + 1; continue
            }
        }
        // Inline $$ ... $$ (or literal unmatched $$ without letting the second $ open single-$ math)
        if (c == '$' && i + 1 < src.length && src[i + 1] == '$') {
            val end = src.indexOf("$$", i + 2)
            if (end > i + 2) {
                val inner = src.substring(i + 2, end).trim()
                if (inner.isNotEmpty()) {
                    appendLatexInline(b, inner, base)
                    i = end + 2; continue
                }
            }
            append("$$", base)
            i += 2; continue
        }
        // Inline LaTeX $ ... $ (strict rules to avoid currency like $5/$100 or shell vars like $HOME/$USER)
        if (c == '$') {
            val closeIdx = findInlineDollarMathEnd(src, i)
            if (closeIdx > i + 1) {
                val inner = src.substring(i + 1, closeIdx)
                appendLatexInline(b, inner, base)
                i = closeIdx + 1; continue
            }
        }
        // [label](url)
        if (c == '[') {
            val close = src.indexOf(']', i + 1)
            if (close > i && close + 1 < src.length && src[close + 1] == '(') {
                val end = src.indexOf(')', close + 2)
                if (end > close + 2) {
                    val label = src.substring(i + 1, close)
                    val url = src.substring(close + 2, end).trim()
                    val allowed = url.startsWith("https://", ignoreCase = true) ||
                        url.startsWith("http://", ignoreCase = true) ||
                        url.startsWith("xmpp:", ignoreCase = true) ||
                        url.startsWith("matrix:", ignoreCase = true) ||
                        url.startsWith("mailto:", ignoreCase = true)
                    val start = b.length
                    if (allowed) {
                        appendInline(
                            b,
                            label,
                            merge(base, SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                            color,
                            linkColor,
                            depth + 1,
                        )
                        b.addStringAnnotation("URL", url, start, b.length)
                        i = end + 1; continue
                    }
                    // Disallowed scheme or plain bracketed text like [foo](bar): fall through
                    // and emit '[' literally so parsing advances without recursing on the same slice.
                }
            }
        }
        // Bare URLs.
        if (c == 'h' && (src.startsWith("http://", i) || src.startsWith("https://", i))) {
            var end = i
            while (end < src.length && !src[end].isWhitespace() && src[end] !in ")]}") end++
            append(src.substring(i, end), merge(base, SpanStyle(color = linkColor,
                textDecoration = TextDecoration.Underline)))
            b.addStringAnnotation("URL", src.substring(i, end), b.length - (end - i), b.length)
            i = end; continue
        }
        // Strong and emphasis. The longer delimiters must be tested first.
        if (src.startsWith("***", i)) {
            val end = src.indexOf("***", i + 3)
            if (end > i + 3) {
                appendInline(b, src.substring(i + 3, end), merge(merge(base, bold), italic), color, linkColor, depth + 1)
                i = end + 3; continue
            }
        }
        if (src.startsWith("**", i) || src.startsWith("__", i)) {
            val delim = src.substring(i, i + 2)
            val end = src.indexOf(delim, i + 2)
            if (end > i + 2) {
                appendInline(b, src.substring(i + 2, end), merge(base, bold), color, linkColor, depth + 1)
                i = end + 2; continue
            }
        }
        if (src.startsWith("~~", i)) {
            val end = src.indexOf("~~", i + 2)
            if (end > i + 2) {
                appendInline(b, src.substring(i + 2, end), merge(base, strike), color, linkColor, depth + 1)
                i = end + 2; continue
            }
        }
        if (c == '*' || c == '_') {
            val end = src.indexOf(c, i + 1)
            val prev = if (i > 0) src[i - 1] else ' '
            val next = if (end >= 0 && end + 1 < src.length) src[end + 1] else ' '
            // Underscores inside words (foo_bar_baz) are not emphasis.
            val wordBoundary = c != '_' || (!prev.isLetterOrDigit() && !next.isLetterOrDigit())
            if (end > i + 1 && wordBoundary) {
                appendInline(b, src.substring(i + 1, end), merge(base, italic), color, linkColor, depth + 1)
                i = end + 1; continue
            }
        }
        append(c.toString(), base)
        i++
    }
}


private fun highlightPalette(dark: Boolean): HighlightPalette = if (dark) HighlightPalette(
    plain = Color(0xFFE6E1E5),
    keyword = Color(0xFFC9B6F5),
    string = Color(0xFFA6E6A0),
    comment = Color(0xFF9A94A4),
    number = Color(0xFFF4BE86),
    function = Color(0xFFA8C7FA),
    type = Color(0xFF9DE0D2),
    tag = Color(0xFFF2A6A0),
    attribute = Color(0xFFF2D06B),
    punctuation = Color(0xFFCAC4D0)
) else HighlightPalette(
    plain = Color(0xFF1A1B20),
    keyword = Color(0xFF7B3FA0),
    string = Color(0xFF1E7A3C),
    comment = Color(0xFF6E6A75),
    number = Color(0xFFA65D00),
    function = Color(0xFF1A5FB4),
    type = Color(0xFF006A60),
    tag = Color(0xFFB3261E),
    attribute = Color(0xFF8A5A00),
    punctuation = Color(0xFF46464F)
)
