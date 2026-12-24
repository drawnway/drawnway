package app.drawnway.region

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException

private const val HTTP_OK = 200
private const val HTTP_NOTHING = 204

/** A day. The map library keeps what it was given for this long before it asks again. */
private const val KEEP = "max-age=86400"

/** Five minutes, for what stands in for an answer of the network: it may be back by then. */
private const val KEEP_FOR_NOW = "max-age=300"
private val TILE_PATH = Regex("""/(\d{1,2})/(\d{1,7})/(\d{1,7})\.pbf$""")
private val BYTES = "application/octet-stream".toMediaType()

/** The letters every place needs, in the pieces the map asks for them: Latin with its accents, and signs. */
private val LETTERS = listOf("0-255", "256-511", "512-767", "768-1023", "7680-7935", "8192-8447")

/**
 * What the map needs beside its tiles: where the tiles are, and the letters. Both are the same
 * for every region, and are fetched with the first one.
 */
internal class MapBasics(
    private val folder: File,
    /** The address that says where the tiles are, as the map style names it. */
    val tilesUrl: String,
    /** The address of the letters, with `{fontstack}` and `{range}`. */
    lettersUrl: String,
    font: String,
) {
    private val letters = LETTERS.map { lettersUrl.replace("{fontstack}", font).replace("{range}", it) }

    /** Everything to fetch, each as an address. */
    val urls: List<String> = letters + tilesUrl

    fun isLetters(url: String): Boolean = url.endsWith(".pbf") && "/fonts/" in url

    fun kept(url: String): ByteArray? =
        try {
            fileOf(url).takeIf(File::isFile)?.readBytes()
        } catch (_: IOException) {
            null
        }

    fun keep(
        url: String,
        bytes: ByteArray,
    ) {
        folder.mkdirs()
        val next = File(folder, "new")
        next.writeBytes(bytes)
        if (!next.renameTo(fileOf(url))) throw IOException("a file of the map could not be kept")
    }

    /** The map writes the space in the name of the letters as `%20`. */
    private fun fileOf(url: String): File =
        File(folder, url.substringAfter("://").replace("%20", " ").replace(Regex("[^A-Za-z0-9.-]+"), "_"))
}

/**
 * Stands between the map and the network. A tile that lies inside a region kept on the device
 * comes from there and is never asked of the server. With no network, so does everything the
 * device has, even a tile the region covers only in part.
 */
internal class PhoneMap(
    private val regions: ReadyRegions,
    private val basics: MapBasics,
) : Interceptor {
    private val tilesHost = basics.tilesUrl.toHttpUrl().host

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (regions.isEmpty) return chain.proceed(request)
        (lettersOf(request) ?: tileOf(request, whole = true))?.let { return request.answeredWith(it, KEEP) }
        return try {
            chain.proceed(request)
        } catch (e: IOException) {
            request.answeredWith(fromDevice(request) ?: throw e, KEEP_FOR_NOW)
        }
    }

    /** The letters never change, so those kept are never asked for again. */
    private fun lettersOf(request: Request): ByteArray? =
        request.url
            .toString()
            .takeIf(basics::isLetters)
            ?.let(basics::kept)

    private fun fromDevice(request: Request): ByteArray? {
        val url = request.url.toString()
        val basic = basics.kept(url)
        return when {
            basic != null -> basic

            // Letters the device does not have are left out of a name. Refused, the whole tile would have no names.
            basics.isLetters(url) -> ByteArray(0)

            else -> tileOf(request, whole = false)
        }
    }

    /** Only for the map the regions are cut from. A style may bring tiles of its own from elsewhere. */
    private fun tileOf(
        request: Request,
        whole: Boolean,
    ): ByteArray? {
        val path =
            request.url
                .takeIf { it.host == tilesHost }
                ?.encodedPath
                .orEmpty()
        val (zoom, column, row) = TILE_PATH.find(path)?.destructured ?: return null
        return regions.tile(zoom.toInt(), column.toInt(), row.toInt(), whole)
    }

    private fun Request.answeredWith(
        bytes: ByteArray,
        keep: String,
    ): Response =
        Response
            .Builder()
            .request(this)
            .protocol(Protocol.HTTP_1_1)
            .code(if (bytes.isEmpty() && !basics.isLetters(url.toString())) HTTP_NOTHING else HTTP_OK)
            .message("")
            .header("Cache-Control", keep)
            .body(bytes.toResponseBody(BYTES))
            .build()
}
