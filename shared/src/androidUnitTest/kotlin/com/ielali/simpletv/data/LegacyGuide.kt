package com.ielali.simpletv.data

import org.xmlpull.v1.XmlPullParser
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * The guide code as the TV ran it before it moved to the shared core (ADR-035), word for word, kept
 * as the reference the parity tests compare the shared code against. Do not change it.
 */

object LegacyXmltvTime {
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    fun parse(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.length < 12) return null
        val digits = s.takeWhile { it.isDigit() }.padEnd(14, '0').take(14)
        val rest = s.drop(s.takeWhile { it.isDigit() }.length).trim()
        val offset = Regex("""^([+-])(\d{2}):?(\d{2})""").find(rest)?.let { m ->
            val sign = if (m.groupValues[1] == "-") -1 else 1
            ZoneOffset.ofHoursMinutes(sign * m.groupValues[2].toInt(), sign * m.groupValues[3].toInt())
        } ?: ZoneOffset.UTC
        return runCatching { LocalDateTime.parse(digits, fmt).toInstant(offset).toEpochMilli() }.getOrNull()
    }
}

object LegacyXmltvReader {
    fun read(
        parser: XmlPullParser,
        from: Long,
        to: Long,
        keep: (String) -> Boolean,
        onChannel: (id: String, names: List<String>) -> Unit,
        onProgramme: (channelId: String, programme: Programme) -> Unit,
        onIcon: (channelId: String, url: String) -> Unit = { _, _ -> },
    ) {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "channel" -> readChannel(parser)?.let { (id, names, icon) -> onChannel(id, names); icon?.let { onIcon(id, it) } }
                    "programme" -> {
                        val channel = parser.getAttributeValue(null, "channel")
                        val start = LegacyXmltvTime.parse(parser.getAttributeValue(null, "start"))
                        val stop = LegacyXmltvTime.parse(parser.getAttributeValue(null, "stop"))
                        if (channel == null || start == null || !keep(channel) || start > to || (stop != null && stop < from)) skip(parser)
                        else readProgramme(parser, start, stop)?.let { onProgramme(channel, it) }
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun readChannel(p: XmlPullParser): Triple<String, List<String>, String?>? {
        val id = p.getAttributeValue(null, "id") ?: return null.also { skip(p) }
        val names = ArrayList<String>()
        var icon: String? = null
        val depth = p.depth
        while (!(p.next() == XmlPullParser.END_TAG && p.depth == depth)) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "display-name") names += p.nextText().trim()
            if (p.eventType == XmlPullParser.START_TAG && p.name == "icon" && icon == null) {
                icon = p.getAttributeValue(null, "src")?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            }
            if (p.eventType == XmlPullParser.END_DOCUMENT) break
        }
        return Triple(id, names.filter { it.isNotEmpty() }, icon)
    }

    private fun readProgramme(p: XmlPullParser, start: Long, stopAttr: Long?): Programme? {
        var title: String? = null; var desc: String? = null; var category: String? = null; var episode: String? = null
        val depth = p.depth
        while (!(p.next() == XmlPullParser.END_TAG && p.depth == depth)) {
            if (p.eventType == XmlPullParser.END_DOCUMENT) break
            if (p.eventType != XmlPullParser.START_TAG) continue
            when (p.name) {
                "title" -> if (title == null) title = p.nextText().trim()
                "desc" -> if (desc == null) desc = p.nextText().trim()
                "category" -> if (category == null) category = p.nextText().trim()
                "episode-num" -> {
                    val system = p.getAttributeValue(null, "system")
                    val text = p.nextText().trim()
                    if (episode == null || system == "onscreen") episode = if (system == "xmltv_ns") episodeNs(text) ?: episode else text
                }
                else -> skip(p)
            }
        }
        val t = TextClean.guideTitle(title) ?: return null
        return Programme(start, stopAttr ?: (start + 30 * 60_000L), t, desc?.takeIf { it.isNotEmpty() }, category, episode)
    }

    /** xmltv_ns counts from zero: "0.3.0/1" is season 1, episode 4. */
    fun episodeNs(s: String): String? {
        val parts = s.split('.')
        val season = parts.getOrNull(0)?.substringBefore('/')?.trim()?.toIntOrNull()
        val ep = parts.getOrNull(1)?.substringBefore('/')?.trim()?.toIntOrNull()
        return when {
            season != null && ep != null -> "S${season + 1} E${ep + 1}"
            ep != null -> "E${ep + 1}"
            else -> null
        }
    }

    private fun skip(p: XmlPullParser) {
        if (p.eventType != XmlPullParser.START_TAG) return
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }
}

object LegacyXtreamGuide {
    fun maybeBase64(s: String): String {
        val t = s.trim()
        if (t.isEmpty() || t.length % 4 != 0 || !t.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }) return s
        val bytes = LegacyBase64Lite.decode(t) ?: return s
        val text = runCatching {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrNull() ?: return s
        return if (text.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) s else text
    }
}

object LegacyBase64Lite {
    private val table = IntArray(128) { -1 }.also { t ->
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".forEachIndexed { i, c -> t[c.code] = i }
    }

    fun decode(s: String): ByteArray? {
        val clean = s.trimEnd('=')
        val out = java.io.ByteArrayOutputStream(clean.length * 3 / 4)
        var buf = 0; var bits = 0
        for (c in clean) {
            val v = if (c.code < 128) table[c.code] else -1
            if (v < 0) return null
            buf = (buf shl 6) or v; bits += 6
            if (bits >= 8) { bits -= 8; out.write((buf shr bits) and 0xFF) }
        }
        return out.toByteArray()
    }
}
