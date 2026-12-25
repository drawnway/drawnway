package app.drawnway

import app.drawnway.core.OwnAlert
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

private const val NAMESPACE = "https://github.com/drawnway/drawnway/gpx"

/** Far more than the most marks take. A larger file is not one of marks. */
private const val MAX_BYTES = 1 shl 20
private const val MAX_TEXT = 64

/** The marks as GPX waypoints: the name is the kind, and the course is in an extension. */
@Throws(IOException::class)
internal fun writeOwnAlerts(
    alerts: List<OwnAlert>,
    out: OutputStream,
) {
    val writer = out.bufferedWriter()
    writer.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
    writer.appendLine("""<gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1" xmlns:dw="$NAMESPACE">""")
    for (alert in alerts) {
        writer.appendLine(
            """<wpt lat="${alert.lat}" lon="${alert.lng}"><name>${alert.kind.fileName}</name>""" +
                """<extensions><dw:course>${alert.courseDeg}</dw:course>${alert.moreElements()}</extensions></wpt>""",
        )
    }
    writer.appendLine("</gpx>")
    writer.flush()
}

/** The street and the day, in elements an older reader passes over. */
private fun OwnAlert.moreElements(): String {
    val day = madeDay?.let { "<dw:day>$it</dw:day>" }.orEmpty()
    val named = street?.let { "<dw:street>${it.escaped()}</dw:street>" }.orEmpty()
    return day + named
}

private fun String.escaped(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * The marks of a file [writeOwnAlerts] wrote, with no ids yet. Null for any other file: one too large,
 * not XML, with a document type, or with a waypoint that is not a mark.
 */
@Throws(IOException::class)
internal fun readOwnAlerts(input: InputStream): List<OwnAlert>? {
    val bytes = input.readAtMost(MAX_BYTES + 1)
    val text = bytes.decodeToString().removePrefix("\uFEFF")
    // A document type can name other files and grow without bound: none is read.
    if (bytes.size > MAX_BYTES || text.contains("<!DOCTYPE", ignoreCase = true)) return null
    val waypoints = Waypoints()
    return try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(InputSource(StringReader(text)), waypoints)
        waypoints.found.takeIf { it.isNotEmpty() }
    } catch (expected: SAXException) {
        // The refusal is the answer. The message may quote a place, so it is not logged.
        null
    }
}

private fun InputStream.readAtMost(most: Int): ByteArray {
    val bytes = ByteArray(most)
    var size = 0
    while (size < most) {
        val read = read(bytes, size, most - size)
        if (read < 0) break
        size += read
    }
    return bytes.copyOf(size)
}

private class Waypoints : DefaultHandler() {
    val found = mutableListOf<OwnAlert>()
    private val text = StringBuilder()
    private var lat: Double? = null
    private var lng: Double? = null
    private var name = ""
    private var course: Double? = null
    private var street: String? = null
    private var day: Long? = null

    override fun startElement(
        uri: String,
        localName: String,
        qName: String,
        attributes: Attributes,
    ) {
        text.clear()
        if (localName != "wpt") return
        lat = attributes.getValue("lat")?.toDoubleOrNull()
        lng = attributes.getValue("lon")?.toDoubleOrNull()
        name = ""
        course = null
        street = null
        day = null
    }

    override fun characters(
        ch: CharArray,
        start: Int,
        length: Int,
    ) {
        text.append(ch, start, minOf(length, MAX_TEXT - text.length))
    }

    override fun endElement(
        uri: String,
        localName: String,
        qName: String,
    ) {
        when {
            localName == "name" -> name = text.toString().trim()
            localName == "course" && uri == NAMESPACE -> course = text.toString().trim().toDoubleOrNull()
            localName == "street" && uri == NAMESPACE -> street = text.toString()
            localName == "day" && uri == NAMESPACE -> day = text.toString().trim().toLongOrNull()
            localName == "wpt" -> add()
        }
        text.clear()
    }

    private fun add() {
        val alert = ownAlertKind(name)?.let { ownAlertOf(0uL, it, lat, lng, course) }
        if (alert == null || found.size >= MAX_OWN_ALERTS) throw SAXException("not a file of marks")
        found += alert.labelled(street, day)
    }
}
