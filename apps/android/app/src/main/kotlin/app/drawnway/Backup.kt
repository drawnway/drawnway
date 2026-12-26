package app.drawnway

import app.drawnway.core.OwnAlert
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val SETTINGS_ENTRY = "settings.tsv"
private const val NAMES_ENTRY = "routes.tsv"
private const val FOLDERS_ENTRY = "folders.tsv"
private const val PLACES_ENTRY = "places.tsv"
private const val MARKS_ENTRY = "marks.tsv"
private const val TRIPS_ENTRY = "trips.tsv"
private const val REFUSED_ENTRY = "refused.txt"
private const val OWN_ALERTS_ENTRY = "own-alerts.gpx"
private const val PLANS_ENTRY = "plans.tsv"
private const val ANSWERS_ENTRY = "answers.tsv"
private const val ROUTE_PREFIX = "routes/"
private const val VOICE_PREFIX = "voices/"

/** No more recorded voices than this go into a backup or come out of one. */
internal const val BACKUP_MAX_VOICES = 50

/** A backup holds at most this many routes, and a reader looks at no more entries than this. */
internal const val BACKUP_MAX_ROUTES = 500
private const val MAX_ENTRIES = BACKUP_MAX_ROUTES + BACKUP_MAX_VOICES + 16
private const val TABLE_MAX_BYTES = 256 * 1024
private const val TABLE_MAX_LINES = 2 * BACKUP_MAX_ROUTES
private const val CHUNK_BYTES = 64 * 1024

/** All a backup may unpack to, whatever its entries are called. A zip of a few bytes can claim far more. */
internal const val BACKUP_MAX_BYTES = 512L * 1024 * 1024

/** The settings, names, folders, places, marks, trips and plans. */
private const val SMALL_ENTRIES = 7

/** What is refused, the driver's own alerts and the answers about routes, each as long as a route may be. */
private const val LARGE_ENTRIES = 3

/** What the routes of one backup may add up to, so that the reader's own limit lets all of them back in. */
internal const val BACKUP_ROUTE_BYTES = BACKUP_MAX_BYTES - SMALL_ENTRIES * TABLE_MAX_BYTES - LARGE_ENTRIES * MAX_ROUTE_BYTES

/** What the driver answered about one route, in one direction. [number] is the route's in the backup. */
internal class RouteAnswers(
    val number: Int,
    val reversed: Boolean,
    val kept: KeptAsDrawn,
)

/** One thing read from a backup. */
internal sealed interface BackupItem {
    class Settings(
        val values: Map<String, String>,
    ) : BackupItem

    class Route(
        val name: String?,
        val bytes: ByteArray,
        val folder: InFolder? = null,
        /** What the plans and the answers of the same backup call it. */
        val number: Int = 0,
    ) : BackupItem

    /** The holes, bumps and cameras the driver marked. */
    class OwnAlerts(
        val alerts: List<OwnAlert>,
    ) : BackupItem

    /** The drives planned. The route of one is the number the route has in the backup. */
    class Plans(
        val plans: List<PlannedDrive>,
    ) : BackupItem

    /** What the driver chose to drive as drawn on the routes of the backup. */
    class Answers(
        val answers: List<RouteAnswers>,
    ) : BackupItem

    class Places(
        val places: List<PlacePin>,
        /** Which of them were home and work, by their id. */
        val marks: Map<PlaceMark, String> = emptyMap(),
    ) : BackupItem

    class Trips(
        val trips: List<TripEntry>,
    ) : BackupItem

    /** The places routes stay away from, in the form the core keeps them in. */
    class Refused(
        val text: String,
    ) : BackupItem

    /** A recorded voice, read from the backup as it is taken in and gone at the next item. */
    class Voice(
        val id: String,
        val archive: InputStream,
    ) : BackupItem
}

/**
 * Writes a backup: a zip with the choices, the names of the routes, then the route files as
 * they were imported. The names go first so a reader has them before the routes.
 */
internal class BackupWriter(
    output: OutputStream,
) : Closeable {
    private val zip = ZipOutputStream(output)

    @Throws(IOException::class)
    fun settings(values: Map<String, String>) = table(SETTINGS_ENTRY, values)

    /**
     * The saved places, as [encodePlaces] writes them, after which of them are home and work.
     * The marks go first so a reader has them before the places, and in an entry of their own,
     * which a version from before the marks passes over.
     */
    @Throws(IOException::class)
    fun places(
        places: List<PlacePin>,
        marks: Map<PlaceMark, String> = emptyMap(),
    ) {
        if (marks.isNotEmpty()) table(MARKS_ENTRY, marks.mapKeys { it.key.key })
        entry(PLACES_ENTRY, encodePlaces(places).toByteArray())
    }

    /** The names by the number each route is written under. A route with no name has no line. */
    @Throws(IOException::class)
    fun names(names: Map<Int, String>) = table(NAMES_ENTRY, names.mapKeys { it.key.toString() })

    /** The folders by the number of each route, in an entry a version from before them passes over. */
    @Throws(IOException::class)
    fun folders(folders: Map<Int, InFolder>) {
        if (folders.isNotEmpty()) {
            table(
                FOLDERS_ENTRY,
                folders.entries.associate { "${it.key}" to "${it.value.stage ?: ""}\t${it.value.name}" },
            )
        }
    }

    @Throws(IOException::class)
    fun route(
        number: Int,
        bytes: ByteArray,
    ) = entry("$ROUTE_PREFIX$number", bytes)

    @Throws(IOException::class)
    fun trips(trips: List<TripEntry>) = entry(TRIPS_ENTRY, encodeTrips(trips).toByteArray())

    @Throws(IOException::class)
    fun refused(text: String) = entry(REFUSED_ENTRY, text.toByteArray())

    @Throws(IOException::class)
    fun ownAlerts(alerts: List<OwnAlert>) =
        entry(OWN_ALERTS_ENTRY, ByteArrayOutputStream().also { writeOwnAlerts(alerts, it) }.toByteArray())

    /** After the routes, whose numbers the plans hold in the place of their ids. */
    @Throws(IOException::class)
    fun plans(plans: List<PlannedDrive>) = entry(PLANS_ENTRY, encodePlans(plans).toByteArray())

    /** After the routes, in one entry for all: a version from before them passes over it. */
    @Throws(IOException::class)
    fun answers(answers: List<RouteAnswers>) =
        entry(
            ANSWERS_ENTRY,
            answers
                .joinToString("\n") {
                    // The rules of the map are asked for again, and would make this large.
                    val text = Base64.getEncoder().encodeToString(it.kept.copy(rules = null).encode())
                    "${it.number}\t${it.reversed}\t$text"
                }.toByteArray(),
        )

    /** A recorded voice, written by [write] as the archive it is shared as. */
    @Throws(IOException::class)
    fun voice(
        id: String,
        write: (OutputStream) -> Unit,
    ) {
        zip.putNextEntry(ZipEntry("$VOICE_PREFIX$id"))
        // The archive inside is closed by its writer, which must not close the backup.
        write(
            object : FilterOutputStream(zip) {
                override fun write(
                    bytes: ByteArray,
                    offset: Int,
                    length: Int,
                ) = zip.write(bytes, offset, length)

                override fun close() = flush()
            },
        )
        zip.closeEntry()
    }

    private fun table(
        name: String,
        values: Map<String, String>,
    ) = entry(name, values.entries.joinToString("\n") { "${it.key}\t${it.value}" }.toByteArray())

    private fun entry(
        name: String,
        bytes: ByteArray,
    ) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    override fun close() = zip.close()
}

/**
 * Reads a backup one item at a time, so a large one is never held in memory whole. The file
 * comes from outside the app: every size and count is bounded, entries it does not know are
 * skipped, and each route still has to pass the core before it is kept.
 */
internal class BackupReader(
    input: InputStream,
) : Closeable {
    private val zip = ZipInputStream(input)
    private var names = emptyMap<Int, String>()
    private var folders = emptyMap<Int, InFolder>()
    private var marks = emptyMap<PlaceMark, String>()
    private var seen = 0
    private var voices = 0
    private var unpacked = 0L

    /** The voice handed over last, which may not have been read to its end. */
    private var left: InputStream? = null

    /** The next item, or null at the end. Throws when the file is not a backup this app reads. */
    @Throws(IOException::class)
    fun next(): BackupItem? {
        // What was not read of a voice is read here, inside the limit: moving on would unpack it without one.
        left?.skipToEnd()
        left = null
        var item: BackupItem? = null
        var entry = nextEntry()
        while (entry != null && item == null) {
            item = read(entry.name)
            if (item == null) entry = nextEntry()
        }
        return item
    }

    private fun nextEntry(): ZipEntry? =
        try {
            zip.nextEntry
        } catch (unreadable: IllegalArgumentException) {
            // What the zip throws for a name that is no text.
            throw IOException("the backup is damaged", unreadable)
        }

    /** Reads the entry the zip is at, inside the size left for the whole backup. */
    private fun take(limit: Int): ByteArray {
        val room = minOf(limit.toLong(), BACKUP_MAX_BYTES - unpacked).toInt()
        return zip.readCapped(room).also { unpacked += it.size }
    }

    /** The entry the zip is at, as it is read. What it unpacks to counts like the rest. */
    private inner class Entry : InputStream() {
        override fun read(): Int = zip.read().also { if (it >= 0) count(1) }

        override fun read(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ): Int = zip.read(bytes, offset, length).also { if (it > 0) count(it) }

        private fun count(more: Int) {
            unpacked += more
            if (unpacked > BACKUP_MAX_BYTES) throw IOException("the backup is too large")
        }

        // The entry ends with the next one, and the backup with its reader.
        override fun close() = Unit
    }

    private fun read(name: String): BackupItem? {
        seen += 1
        if (seen > MAX_ENTRIES) throw IOException("too many entries")
        val number = routeNumber(name)
        return when {
            name == SETTINGS_ENTRY -> {
                val values = settingsOf(take(TABLE_MAX_BYTES))
                BackupItem.Settings(values.filterKeys { it in PREFERENCE_KEYS })
            }

            readTable(name) -> {
                null
            }

            name in LISTS -> {
                readList(name)
            }

            name.startsWith(VOICE_PREFIX) -> {
                voices += 1
                if (voices > BACKUP_MAX_VOICES) throw IOException("too many voices")
                val entry = Entry()
                left = entry
                BackupItem.Voice(name.removePrefix(VOICE_PREFIX), entry)
            }

            number != null -> {
                BackupItem.Route(names[number]?.let(::cleanName), take(MAX_ROUTE_BYTES), folders[number], number)
            }

            else -> {
                // Read to its end here, inside the limit: moving on would unpack it without one.
                take(MAX_ROUTE_BYTES)
                null
            }
        }
    }

    /** The entries that are a list of their own. Null for an empty one. */
    private fun readList(name: String): BackupItem? =
        when (name) {
            PLACES_ENTRY -> decodePlaces(text(TABLE_MAX_BYTES)).takeIf { it.isNotEmpty() }?.let { BackupItem.Places(it, marks) }
            TRIPS_ENTRY -> decodeTrips(text(TABLE_MAX_BYTES)).takeIf { it.isNotEmpty() }?.let(BackupItem::Trips)
            REFUSED_ENTRY -> BackupItem.Refused(text(MAX_ROUTE_BYTES))
            OWN_ALERTS_ENTRY -> readOwnAlerts(ByteArrayInputStream(take(MAX_ROUTE_BYTES)))?.let(BackupItem::OwnAlerts)
            PLANS_ENTRY -> decodePlans(text(TABLE_MAX_BYTES)).takeIf { it.isNotEmpty() }?.let(BackupItem::Plans)
            else -> answersOf(text(MAX_ROUTE_BYTES)).takeIf { it.isNotEmpty() }?.let(BackupItem::Answers)
        }

    private fun text(limit: Int) = String(take(limit), Charsets.UTF_8)

    /** Keeps an entry that only says something of the ones after it. False for any other, left unread. */
    private fun readTable(name: String): Boolean {
        when (name) {
            NAMES_ENTRY -> {
                names =
                    table(take(TABLE_MAX_BYTES)).mapNotNull { (key, value) -> key.toIntOrNull()?.let { it to value } }.toMap()
            }

            FOLDERS_ENTRY -> {
                folders = foldersOf(table(take(TABLE_MAX_BYTES)))
            }

            MARKS_ENTRY -> {
                marks = marksOf(table(take(TABLE_MAX_BYTES)))
            }

            else -> {
                return false
            }
        }
        return true
    }

    override fun close() = zip.close()
}

private val LISTS = setOf(PLACES_ENTRY, TRIPS_ENTRY, REFUSED_ENTRY, OWN_ALERTS_ENTRY, PLANS_ENTRY, ANSWERS_ENTRY)

/** The answers of a backup, without the damaged lines: at worst the driver is asked once more. */
private fun answersOf(text: String): List<RouteAnswers> =
    text
        .lineSequence()
        .take(TABLE_MAX_LINES)
        .mapNotNull { line ->
            val fields = line.split('\t')
            val number = fields.firstOrNull()?.toIntOrNull()
            val kept = fields.getOrNull(2)?.let(::unpacked)?.let(KeptAsDrawn::decode)
            if (number == null || kept == null) null else RouteAnswers(number, fields[1] == "true", kept)
        }.toList()

private fun unpacked(text: String): ByteArray? =
    try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }

/** The choices of a backup, refused when this version of the app cannot tell what they mean. */
private fun settingsOf(bytes: ByteArray): Map<String, String> {
    val values = table(bytes)
    // No version means the entry is damaged: restoring it would reset every choice.
    val version = values[KEY_VERSION]?.toIntOrNull() ?: throw IOException("settings without a version")
    if (version > SETTINGS_VERSION) throw IOException("backup from a newer version")
    return values
}

/** The marks of a backup: only the ones this app knows, each on an id of a possible length. */
private fun marksOf(values: Map<String, String>): Map<PlaceMark, String> =
    PlaceMark.entries.mapNotNull { mark -> values[mark.key]?.takeIf { it.isNotBlank() && it.length <= MAX_ID }?.let { mark to it } }.toMap()

private fun foldersOf(values: Map<String, String>): Map<Int, InFolder> =
    values.entries
        .mapNotNull { (key, value) ->
            val name = cleanName(value.substringAfter('\t', ""))
            key.toIntOrNull()?.takeIf { name != null }?.to(InFolder(name.orEmpty(), value.substringBefore('\t').toIntOrNull()))
        }.toMap()

private fun routeNumber(entry: String): Int? =
    entry
        .takeIf { it.startsWith(ROUTE_PREFIX) }
        ?.removePrefix(ROUTE_PREFIX)
        ?.toIntOrNull()
        ?.takeIf { it in 0 until BACKUP_MAX_ROUTES }

private fun table(bytes: ByteArray): Map<String, String> =
    String(bytes, Charsets.UTF_8)
        .lineSequence()
        .take(TABLE_MAX_LINES)
        .mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        .toMap()

/** Reads the current entry, and gives up when it unpacks to more than [limit] bytes. */
private fun InputStream.readCapped(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(CHUNK_BYTES)
    while (true) {
        val read = read(chunk)
        if (read < 0) break
        out.write(chunk, 0, read)
        if (out.size() > limit) throw IOException("entry too large")
    }
    return out.toByteArray()
}

private fun InputStream.skipToEnd() {
    val chunk = ByteArray(CHUNK_BYTES)
    do {
        val read = read(chunk)
    } while (read >= 0)
}
