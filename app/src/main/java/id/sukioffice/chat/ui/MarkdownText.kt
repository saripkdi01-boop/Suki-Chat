package id.sukioffice.chat.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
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
}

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

/** Inline **tebal**, *miring*, dan `kode` menjadi AnnotatedString. */
fun inlineSpans(text: String, baseColor: Color, codeBg: Color): AnnotatedString {
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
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
                                text = block.code,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = textColor
                            )
                        }
                    }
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
