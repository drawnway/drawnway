package app.drawnway

import java.net.URLEncoder

/*
 * What a bug report is filled with. Only the build and the phone model go in: nothing here takes
 * a place, a position or a route, so none can reach a public issue by way of the app.
 */

/** The build the driver has. */
internal data class AppBuild(
    val version: String,
    val code: Int,
    val commit: String,
) {
    val line: String get() = "$version ($code) $commit"
}

/** The phone it runs on. */
internal data class Phone(
    val android: String,
    val manufacturer: String,
    val model: String,
) {
    val line: String get() = "Android $android, $manufacturer $model"
}

/** The form of the public repository, and the ids of the two fields it is opened with. */
private const val BUG_FORM = "https://github.com/drawnway/drawnway/issues/new?template=bug_report.yml"

internal fun bugReportText(
    build: AppBuild,
    phone: Phone,
): String = "Drawnway version: ${build.line}\nDevice and Android version: ${phone.line}"

internal fun bugReportUrl(
    build: AppBuild,
    phone: Phone,
): String = "$BUG_FORM&version=${encoded(build.line)}&device=${encoded(phone.line)}"

private fun encoded(text: String) = URLEncoder.encode(text, Charsets.UTF_8.name())
