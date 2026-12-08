package sk.libreta.app

import kotlin.math.cos
import kotlin.math.sin

/** One shipment read from a courier's delivery sheet (nákladný list), e.g. "P/15580/LKOS/2026 → Kostolná 133/4, 044 13 Valaliky". */
data class ScannedStop(
    /** Shipment number "P/15580/LKOS/2026" – recognises a sheet scanned twice. */
    val ref: String,
    /** Street and number, "Kostolná 133/4". */
    val street: String,
    /** "044 13" or empty. */
    val zip: String,
    val city: String,
    /** "+421904125881" or empty. */
    val phone: String,
    /** "8:00–12:00" or empty. */
    val window: String = "",
    /** Delivery window in minutes since midnight, for the route; null when not on the sheet. */
    val windowFrom: Int? = null,
    val windowTo: Int? = null,
    val items: Int? = null,
    /** "221,32" (kg) as printed. */
    val weight: String = "",
    /** The customer's ID ("ID: 68398453"). */
    val customerId: String = "",
    /** "Poznámky": "IKEA Curbside · NO,volat hodinu pred dorucenim;Valalíky". */
    val notes: String = "",
) {
    /** "Kostolná 133/4, 044 13 Valaliky" – the place for navigation. */
    val address: String
        get() = listOf(street, listOf(zip, city).filter { it.isNotBlank() }.joinToString(" ")).filter { it.isNotBlank() }.joinToString(", ")

    /** "Valaliky · 8:00–12:00" – the delivery's title. */
    val title: String
        get() = listOf(city.ifBlank { street }, window).filter { it.isNotBlank() }.joinToString(" · ")

    /** "P/15580/LKOS/2026 · ID 68398453 · 37 ks · 221,32 kg · IKEA Curbside …" */
    val note: String
        get() = listOfNotNull(
            ref.ifBlank { null },
            customerId.ifBlank { null }?.let { "ID $it" },
            items?.let { "$it ks" },
            weight.ifBlank { null }?.let { "$it kg" },
            notes.ifBlank { null },
        ).joinToString(" · ")
}

/**
 * Reads the shipments from the text of a photographed delivery sheet (the IKEA / No Limit layout: per shipment a row
 * "P/…/LKOS/2026  LCD/…  8:00 - 12:00  City", "Odosielateľ: …", "Príjemca: street SK zip city +421…", "Počet položiek …
 * Hmotnosť …", "Poznámky …" and a free note line). OCR text is noisy, so every field is optional except the address.
 */
object ShippingSheet {

    /** A line of recognised text with its box in the photo (pixels) and its slope in degrees. */
    data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val angle: Float = 0f)

    /**
     * Puts OCR lines that lie on the same printed row together, left to right (the recogniser often cuts a row into
     * pieces – "Príjemca: …" and the phone number after the dotted leader). The photo is usually a bit rotated, so the
     * rows are found after turning the points back by the lines' median angle.
     */
    fun rows(lines: List<OcrLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val angle = Math.toRadians(-lines.map { it.angle.toDouble() }.sorted()[lines.size / 2])
        val c = cos(angle)
        val s = sin(angle)
        data class P(val line: OcrLine, val x: Double, val y: Double, val h: Double)
        val points = lines.map { l ->
            val cx = (l.left + l.right) / 2.0
            val cy = (l.top + l.bottom) / 2.0
            P(l, cx * c - cy * s, cx * s + cy * c, (l.bottom - l.top).toDouble().coerceAtLeast(1.0))
        }.sortedBy { it.y }
        val height = points.map { it.h }.sorted()[points.size / 2]
        val rows = mutableListOf<MutableList<P>>()
        for (p in points) {
            val row = rows.lastOrNull()
            if (row != null && kotlin.math.abs(row.map { it.y }.average() - p.y) < height * 0.55) row += p else rows += mutableListOf(p)
        }
        return rows.map { row -> row.sortedBy { it.x }.joinToString(" ") { it.line.text.trim() } }
    }

    /**
     * "P/15580/LKOS/2026"; the recogniser sometimes reads digits as letters ("1558O", "I5580") or a slash as "|" / "l",
     * so those are accepted and put right in [ref].
     */
    private val SHIPMENT = Regex("""\b[PР]\s?[/|lI]\s?([\dOoBIl]{3,7})\s?[/|lI]\s?([A-Z0-9]{2,6})\s?[/|lI]\s?([\dOo]{4})""")
    /** The second number of a shipment's row ("LCD/498824177") – starts a shipment when its P-number is unreadable. */
    private val LCD = Regex("""\bL[CG]D\s?[/|lI]\s?(\d{6,})""")
    private val WINDOW = Regex("""(\d{1,2})[:.,](\d{2})\s*[-–—~]*\s*(\d{1,2})[:.,](\d{2})""")
    /** "Príjemca:", also misread ("Prijemca", "Pnjemca", "Príiemca"…). */
    private val RECIPIENT = Regex("""(?i)\bp\S{0,4}emca\s*[:;.,]?\s*(.*)""")
    private val SENDER = Regex("""(?i)odosiela""")
    private val PHONE = Regex("""(\+\s?\d{3}\s?\d{3}\s?\d{3}\s?\d{3,4}|\b0\d{3}\s?\d{3}\s?\d{3})\b""")
    private val ZIP_CITY = Regex("""^(.*?)[\s,]+(?:SK|CZ|5K|S K)?[\s-]*(\d{3}\s?\d{2})\s+(.+)$""")
    private val ITEMS = Regex("""(?i)po\S{0,2}et\s+polo\S{0,3}iek\s*[:;.]?\s*(\d+)""")
    private val WEIGHT = Regex("""(?i)hmotnos\S?\s*[:;.]?\s*(\d+(?:[.,]\d+)?)""")
    private val CUSTOMER_ID = Regex("""\bI[DO]\s*[:;.]?\s*(\d{6,10})\b""")
    private val NOTES = Regex("""(?i)^pozn\S*\s*(.*)""")
    /** Leaders and underlines ("_ _ _ _", "- - -", "....") left from the sheet's dotted lines. */
    private val LEADERS = Regex("""(\s*[_\-–—.·•|]\s*){2,}""")

    private fun isHead(row: String) = SHIPMENT.containsMatchIn(row) || LCD.containsMatchIn(row)

    private fun isRecipient(row: String) = RECIPIENT.containsMatchIn(row) && !SENDER.containsMatchIn(row)

    /**
     * A shipment starts at its number's row – or, when that row was misread, at a second "Príjemca" in the same
     * block, so two shipments are never merged into one (the second one used to get lost).
     */
    fun parse(rows: List<String>): List<ScannedStop> {
        val blocks = mutableListOf<MutableList<String>>()
        for (raw in rows) {
            val row = raw.replace(LEADERS, " ").replace(Regex("\\s+"), " ").trim()
            if (row.isEmpty()) continue
            val block = blocks.lastOrNull()
            when {
                isHead(row) -> blocks += mutableListOf(row)
                isRecipient(row) && block != null && block.any(::isRecipient) -> blocks += mutableListOf(row)
                else -> block?.add(row)
            }
        }
        return blocks.mapNotNull(::parseBlock)
    }

    /** Letters the recogniser puts in place of digits. */
    private fun digits(text: String) = text.map { c ->
        when (c) {
            'O', 'o' -> '0'
            'B' -> '8'
            'I', 'l' -> '1'
            else -> c
        }
    }.joinToString("")

    private fun parseBlock(rows: List<String>): ScannedStop? {
        val head = rows.first().takeIf(::isHead).orEmpty()
        val shipment = SHIPMENT.find(head)
        val ref = when {
            shipment != null -> "P/${digits(shipment.groupValues[1])}/${shipment.groupValues[2]}/${digits(shipment.groupValues[3])}"
            else -> LCD.find(head)?.let { "LCD/${it.groupValues[1]}" }.orEmpty()
        }
        val window = WINDOW.find(head)
        val headCity = window?.let { head.substring(it.range.last + 1) }.orEmpty().let(::cleanCity)

        val recipientIndex = rows.indexOfFirst(::isRecipient)
        // No readable recipient: keep the shipment with the town from its row, the driver fixes the street in the list.
        if (recipientIndex < 0) {
            if (ref.isEmpty() && headCity.isEmpty()) return null
            return ScannedStop(
                ref = ref, street = "", zip = "", city = headCity, phone = "",
                window = window?.let(::windowText).orEmpty(),
                windowFrom = window?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() },
                windowTo = window?.let { it.groupValues[3].toInt() * 60 + it.groupValues[4].toInt() },
            )
        }
        var text = RECIPIENT.find(rows[recipientIndex])!!.groupValues[1]
        // The customer's ID may stand on the same printed row, right of the recipient.
        text = CUSTOMER_ID.replace(text, " ")
        var phone = PHONE.find(text)?.let { m -> text = text.removeRange(m.range); normalizePhone(m.value) }
        if (phone == null) {
            // Cut off to the next row: take a number from the rows before "Počet položiek".
            phone = rows.drop(recipientIndex + 1).takeWhile { !ITEMS.containsMatchIn(it) }
                .firstNotNullOfOrNull { PHONE.find(it)?.value }?.let(::normalizePhone)
        }
        text = text.trim(' ', ',', ';', '-', '_')

        val zipCity = ZIP_CITY.find(text)
        var street: String
        val zip: String
        var city: String
        if (zipCity != null) {
            street = zipCity.groupValues[1].trim(' ', ',')
            zip = zipCity.groupValues[2].filter { it.isDigit() }.let { if (it.length == 5) "${it.take(3)} ${it.drop(3)}" else it }
            city = cleanCity(zipCity.groupValues[3])
        } else {
            street = text
            zip = ""
            city = ""
        }
        if (city.isBlank()) city = headCity
        // The sheet repeats the town after the street ("Kostolná 133/4 Valaliky SK 04413 Valaliky").
        street = street.removeSuffix(" $city").takeIf { it.isNotBlank() && it != street && it.any(Char::isDigit) } ?: street
        if (street.isBlank() && city.isBlank()) return null

        val all = rows.joinToString("\n")
        val notesIndex = rows.indexOfFirst { NOTES.containsMatchIn(it) }
        val notes = if (notesIndex < 0) "" else {
            (listOf(NOTES.find(rows[notesIndex])!!.groupValues[1]) + rows.drop(notesIndex + 1))
                .map { it.trim() }
                // Handwritten stop numbers end up as lone digits.
                .filter { it.isNotBlank() && !it.matches(Regex("\\d{1,2}")) }
                .joinToString(" · ")
        }
        return ScannedStop(
            ref = ref,
            street = street,
            zip = zip,
            city = city,
            phone = phone.orEmpty(),
            window = window?.let(::windowText).orEmpty(),
            windowFrom = window?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() },
            windowTo = window?.let { it.groupValues[3].toInt() * 60 + it.groupValues[4].toInt() },
            items = ITEMS.find(all)?.groupValues?.get(1)?.toIntOrNull(),
            weight = WEIGHT.find(all)?.groupValues?.get(1)?.replace('.', ',').orEmpty(),
            customerId = CUSTOMER_ID.find(all)?.groupValues?.get(1).orEmpty(),
            notes = notes.take(300),
        )
    }

    private fun windowText(m: MatchResult) =
        "${m.groupValues[1].toInt()}:${m.groupValues[2]}–${m.groupValues[3].toInt()}:${m.groupValues[4]}"

    /** "Valaliky", without leftovers of the leaders or a handwritten number after it. */
    private fun cleanCity(text: String): String =
        text.replace(PHONE, " ").replace(CUSTOMER_ID, " ").replace(Regex("""\s\d{1,2}$"""), "")
            .trim(' ', ',', ';', '-', '_', '.', '|')

    /** "+421 904 125 881" → "+421904125881"; "0904 125 881" stays a Slovak number "0904125881". */
    fun normalizePhone(text: String): String = text.filter { it.isDigit() || it == '+' }
}
