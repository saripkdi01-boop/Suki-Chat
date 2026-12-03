package id.sukioffice.chat.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * Bubble chat dengan Markdown ringan (tanpa dependensi baru) — seperti chat
 * di sini: blok kode dengan tombol salin, tabel yang tampil rapi dan bisa
 * disalin isinya, dan teks biasa bisa disalin dengan tekan lama.
 *
 * Didukung: blok kode pagar (```), tabel (| a | b |), judul (#), daftar
 * bullet (- ), serta inline **tebal**, *miring*, dan `kode`.
 */

/** Blok Markdown hasil parse baris-per-baris. */
sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class BulletList(val items: List<String>) : MdBlock
    data class Image(val url: String, val alt: String) : MdBlock
}

/** Baris yang isinya satu gambar Markdown: ![alt](https://...). */
private val IMAGE_LINE_RE = Regex("^!\\[([^\\]]*)\\]\\((https?://\\S+)\\)$")

fun parseMarkdown(text: String): List<MdBlock> {
    val lines = text.lines()
    val out = ArrayList<MdBlock>()
    var i = 0
    fun splitCells(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }
    fun isTableSeparator(line: String): Boolean {
        val cells = splitCells(line)
        return cells.isNotEmpty() && cells.all { it.matches(Regex(":?-{3,}:?")) }
    }
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                val lang = trimmed.drop(3).trim()
                val buf = StringBuilder()
                i += 1
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(lines[i])
                    i += 1
                }
                i += 1 // lewati pagar penutup bila ada
                out.add(MdBlock.Code(lang, buf.toString()))
            }
            trimmed.startsWith("#") -> {
                val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 3)
                val title = trimmed.drop(level).trim()
                if (title.isNotEmpty()) out.add(MdBlock.Heading(level, title))
                i += 1
            }
            IMAGE_LINE_RE.matches(trimmed) -> {
                val m = IMAGE_LINE_RE.matchEntire(trimmed)!!
                out.add(MdBlock.Image(m.groupValues[2], m.groupValues[1]))
                i += 1
            }
            trimmed.startsWith("|") && i + 1 < lines.size && isTableSeparator(lines[i + 1]) -> {
                val header = splitCells(trimmed)
                val rows = ArrayList<List<String>>()
                i += 2 // lewati header + garis pemisah
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    rows.add(splitCells(lines[i]))
                    i += 1
                }
                out.add(MdBlock.Table(header, rows))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                val items = ArrayList<String>()
                while (i < lines.size) {
                    val t = lines[i].trim()
                    if (t.startsWith("- ") || t.startsWith("* ")) {
                        items.add(t.drop(2).trim())
                        i += 1
                    } else break
                }
                out.add(MdBlock.BulletList(items))
            }
            trimmed.isEmpty() -> {
                i += 1
            }
            else -> {
                val buf = StringBuilder()
                while (i < lines.size) {
                    val t = lines[i]
                    val tt = t.trim()
                    if (tt.isEmpty() || tt.startsWith("```") || tt.startsWith("#") ||
                        tt.startsWith("- ") || tt.startsWith("* ") ||
                        IMAGE_LINE_RE.matches(tt) ||
                        (tt.startsWith("|") && i + 1 < lines.size && isTableSeparator(lines[i + 1]))
                    ) break
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(t)
                    i += 1
                }
                out.add(MdBlock.Paragraph(buf.toString()))
            }
        }
    }
    return out
}

/** Inline **tebal**, *miring*, `kode`, dan tautan [teks](url) + URL mentah. */
fun inlineSpans(text: String, baseColor: Color, codeBg: Color): AnnotatedString {
    return buildAnnotatedString {
        var i = 0
        fun linkStyle(): SpanStyle = SpanStyle(
            textDecoration = TextDecoration.Underline,
            fontWeight = FontWeight.Bold,
            color = baseColor
        )
        while (i < text.length) {
            when {
                // Tautan Markdown: [teks](https://...)
                text.startsWith("[", i) -> {
                    val closeBracket = text.indexOf(']', i + 1)
                    val openParen = if (closeBracket != -1) closeBracket + 1 else -1
                    val closeParen = if (openParen != -1 && openParen < text.length &&
                        text[openParen] == '('
                    ) {
                        text.indexOf(')', openParen + 1)
                    } else -1
                    if (closeBracket != -1 && closeParen != -1) {
                        val label = text.substring(i + 1, closeBracket)
                        val url = text.substring(openParen + 1, closeParen)
                        if (url.startsWith("http")) {
                            withLink(LinkAnnotation.Url(url)) {
                                withStyle(linkStyle()) { append(label) }
                            }
                            i = closeParen + 1
                        } else {
                            append(text[i].toString())
                            i += 1
                        }
                    } else {
                        append(text[i].toString())
                        i += 1
                    }
                }
                // URL mentah: https://... sampai spasi / tanda tutup.
                text.startsWith("http://", i) || text.startsWith("https://", i) -> {
                    var end = i
                    while (end < text.length && !text[end].isWhitespace() &&
                        text[end] != ')' && text[end] != ']' && text[end] != '"'
                    ) end += 1
                    val url = text.substring(i, end)
                    withLink(LinkAnnotation.Url(url)) {
                        withStyle(linkStyle()) { append(url) }
                    }
                    i = end
                }
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end == -1) {
                        append(text.substring(i))
                        i = text.length
                    } else {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = baseColor)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    }
                }
                text.startsWith("`", i) -> {
                    val end = text.indexOf('`', i + 1)
                    if (end == -1) {
                        append(text.substring(i))
                        i = text.length
                    } else {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = codeBg,
                                color = baseColor
                            )
                        ) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    }
                }
                text.startsWith("*", i) -> {
                    val end = text.indexOf('*', i + 1)
                    if (end == -1) {
                        append(text.substring(i))
                        i = text.length
                    } else {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = baseColor)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    }
                }
                else -> {
                    append(text[i].toString())
                    i += 1
                }
            }
        }
    }
}

/** Pewarnaan sintaks ringan untuk blok kode (bahasa apa pun): kata kunci,
 * string, komentar (//, #, block comment), dan angka. Tanpa dependensi baru —
 * pemindai karakter sederhana, bukan parser bahasa. */
private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "if", "else", "when",
    "for", "while", "do", "return", "import", "package", "public", "private",
    "protected", "internal", "true", "false", "null", "this", "super", "in",
    "is", "as", "try", "catch", "finally", "throw", "new", "static", "void",
    "int", "long", "float", "double", "boolean", "def", "function", "const",
    "let", "await", "async", "from", "print", "switch", "case", "break",
    "continue", "struct", "enum", "extends", "implements", "echo", "require",
    "include", "select", "where", "insert", "update", "delete", "create",
    "table", "typeof", "instanceof", "yield", "lambda", "data", "sealed",
    "override", "open", "abstract", "companion", "by", "lazy", "suspend"
)

fun highlightCode(code: String): AnnotatedString {
    val keywordColor = Color(0xFF7C4DFF)
    val stringColor = Color(0xFF2E7D32)
    val commentColor = Color(0xFF757575)
    val numberColor = Color(0xFFEF6C00)
    return buildAnnotatedString {
        var i = 0
        var atLineStart = true
        fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'
        while (i < code.length) {
            val c = code[i]
            when {
                // Komentar baris // ...
                c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                    val end = code.indexOf('\n', i).let { if (it == -1) code.length else it }
                    withStyle(SpanStyle(color = commentColor)) { append(code.substring(i, end)) }
                    i = end
                }
                // Komentar blok /* ... */
                c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it == -1) code.length else it + 2 }
                    withStyle(SpanStyle(color = commentColor)) { append(code.substring(i, end)) }
                    i = end
                }
                // Komentar # ... (hanya di awal baris — Python/shell).
                c == '#' && atLineStart -> {
                    val end = code.indexOf('\n', i).let { if (it == -1) code.length else it }
                    withStyle(SpanStyle(color = commentColor)) { append(code.substring(i, end)) }
                    i = end
                }
                // String "...", '...', `...` (hormati escape \).
                c == '"' || c == '\'' || c == '`' -> {
                    var end = i + 1
                    while (end < code.length) {
                        if (code[end] == '\\' && end + 1 < code.length) {
                            end += 2
                        } else if (code[end] == c) {
                            end += 1
                            break
                        } else end += 1
                    }
                    withStyle(SpanStyle(color = stringColor)) { append(code.substring(i, end)) }
                    i = end
                }
                // Angka (termasuk 0x1F, 3.14, 1e10).
                c.isDigit() -> {
                    var end = i
                    while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '.' || code[end] == '_')) end += 1
                    withStyle(SpanStyle(color = numberColor)) { append(code.substring(i, end)) }
                    i = end
                }
                // Kata kunci.
                isIdentChar(c) -> {
                    var end = i
                    while (end < code.length && isIdentChar(code[end])) end += 1
                    val word = code.substring(i, end)
                    if (word in CODE_KEYWORDS) {
                        withStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Bold)) { append(word) }
                    } else {
                        append(word)
                    }
                    i = end
                }
                else -> {
                    append(c.toString())
                    i += 1
                }
            }
            atLineStart = c == '\n' || (atLineStart && (c == ' ' || c == '\t'))
        }
    }
}

/** Isi bubble pesan dengan Markdown + salin (tombol salin / tekan lama). */
@Composable
fun MarkdownMessage(text: String, textColor: Color) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val codeBg = textColor.copy(alpha = 0.15f)
    fun copy(value: String, label: String) {
        clipboard.setText(AnnotatedString(value))
        Toast.makeText(context, "$label disalin", Toast.LENGTH_SHORT).show()
    }
    val blocks = remember(text) { parseMarkdown(text) }
    // Gambar yang sedang dibuka layar penuh (satu state untuk semua blok).
    var fullImageUrl by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Paragraph -> {
                    // Tekan lama ditangani di level bubble (menu Salin/Pin),
                    // bukan di teks ini, supaya tidak bentrok.
                    Text(
                        text = inlineSpans(block.text, textColor, codeBg),
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor
                    )
                }
                is MdBlock.Heading -> {
                    Text(
                        text = inlineSpans(block.text, textColor, codeBg),
                        style = if (block.level == 1) {
                            MaterialTheme.typography.titleMedium
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                }
                is MdBlock.BulletList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (item in block.items) {
                            Row {
                                Text(
                                    text = "•  ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor
                                )
                                Text(
                                    text = inlineSpans(item, textColor, codeBg),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
                is MdBlock.Code -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = codeBg),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = block.lang.ifBlank { "kode" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textColor.copy(alpha = 0.8f)
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                IconButton(
                                    onClick = { copy(block.code, "Kode") },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = "Salin kode",
                                        tint = textColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                text = highlightCode(block.code),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = textColor
                            )
                        }
                    }
                }
                is MdBlock.Image -> {
                    // Gambar Markdown ![alt](url): tampil di bubble, ketuk
                    // untuk lihat besar.
                    NetworkImage(
                        url = block.url,
                        contentDescription = block.alt.ifBlank { "Gambar" },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp),
                        contentScale = ContentScale.Crop,
                        onClick = { fullImageUrl = block.url }
                    )
                }
                is MdBlock.Table -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = codeBg),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            TableRow(block.header, textColor, codeBg, bold = true)
                            HorizontalDivider(color = textColor.copy(alpha = 0.3f))
                            for (row in block.rows) {
                                TableRow(row, textColor, codeBg, bold = false)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                IconButton(
                                    onClick = {
                                        val tsv = (listOf(block.header) + block.rows)
                                            .joinToString("\n") { it.joinToString("\t") }
                                        copy(tsv, "Tabel")
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = "Salin tabel",
                                        tint = textColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    fullImageUrl?.let { url ->
        FullScreenImageDialog(url = url, onDismiss = { fullImageUrl = null })
    }
}

@Composable
private fun TableRow(
    cells: List<String>,
    textColor: Color,
    codeBg: Color,
    bold: Boolean
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        for (cell in cells) {
            Text(
                text = inlineSpans(cell, textColor, codeBg),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                color = textColor,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}
