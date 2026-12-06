package app.tether.helper

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The Magisk module that lets the client's voice into calls on a Qualcomm phone whose audio configuration has no
 * `afe-proxy-playback` mixer path ([UplinkRoutes.afeProxyMissing]; first seen on a Xiaomi Mi 8, sdm845, custom
 * Android 13), built on the phone from its own vendor files.
 *
 * The HAL opens every stream to Telephony Tx (the interception API's uplink track, and `telephony_tx`) as the
 * `afe-proxy-playback` use case and plays it on a bare AFE proxy port, so the far end hears only the phone's own
 * microphone. The module overlays two files, each the phone's own with one change:
 * - `mixer_paths*.xml`: an `afe-proxy-playback` path with the controls of the phone's own `incall_music_uplink` (and
 *   `incall_music_uplink2`, the second SIM), so that stream goes into the call's uplink through the in-call music mixer;
 * - `audio_platform_info*.xml`: `USECASE_AUDIO_PLAYBACK_AFE_PROXY` plays on that mixer's front end PCM device (read by
 *   the HAL only when it starts: hence a module and a reboot, never a change at run time).
 * Verified on the Mi 8 (2026-12-05): the far end hears the iPhone, via `intercept`.
 */
object IncallMusicModule {
    const val ID = "tether-incall-music"
    const val VERSION = 2

    /** Built: the overlaid files (path under `/`, e.g. `vendor/etc/mixer_paths_tavil.xml`) and what was changed. */
    data class Built(val files: Map<String, String>, val notes: List<String>)

    /** Not built, and why (the phone does not need it, or its files are not the kind this module is for). */
    class NotFor(why: String) : Exception(why)

    private val comment = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val afeProxyPath = Regex("""<path\s+name="afe-proxy-playback[ "]""")
    private val usecase = Regex("""(<usecase\s+name="USECASE_AUDIO_PLAYBACK_AFE_PROXY"\s+type="out"\s+id=")(-?\d+)(")""")

    /**
     * [mixer] and [platform]: the phone's `mixer_paths*.xml` and `audio_platform_info*.xml` by path; [pcm]:
     * `/proc/asound/pcm` (readable as root only). Throws [NotFor].
     */
    fun build(mixer: Map<String, String>, platform: Map<String, String>, pcm: String): Built {
        if (mixer.isEmpty() || platform.isEmpty()) throw NotFor("no audio_platform_info / mixer_paths under /vendor/etc")
        // PCM devices by front-end name: "00-01: MultiMedia2 (*) : ..." → MultiMedia2 = 1.
        val devices = Regex("""^\d+-(\d+): ([^(:]+)""", RegexOption.MULTILINE).findAll(pcm)
            .associate { it.groupValues[2].trim() to it.groupValues[1].toInt() }
        val files = LinkedHashMap<String, String>(); val notes = ArrayList<String>()
        var fe: String? = null
        for ((path, text) in mixer.toSortedMap()) {
            val bare = comment.replace(text, "")
            if (afeProxyPath.containsMatchIn(bare)) throw NotFor("$path already has an afe-proxy-playback path: this phone does not need it")
            val ctls = ctls(bare, "incall_music_uplink").toMutableList()
            if (ctls.isEmpty()) continue
            ctls += ctls(bare, "incall_music_uplink2").filter { it !in ctls }
            val fes = ctls.mapNotNull { Regex("""Audio Mixer (\S+)$""").find(it)?.groupValues?.get(1) }.toSet()
            if (fes.size != 1) throw NotFor("$path: in-call music uses ${fes.sorted().ifEmpty { listOf("no") }} front end(s), expected one")
            fe = fes.single()
            val anchor = Regex("""(?m)^[ \t]*<path\s+name="incall_music_uplink">""").find(text) ?: throw NotFor("$path: incall_music_uplink is commented out")
            val block = "    <!-- Tether (IncallMusicModule): the AFE proxy playback, Android's call uplink injection to\n" +
                "         Telephony Tx, into the call's uplink through the in-call music mixer -->\n" +
                "    <path name=\"afe-proxy-playback\">\n" + ctls.joinToString("") { "        <ctl name=\"$it\" value=\"1\" />\n" } +
                "    </path>\n\n" +
                "    <path name=\"afe-proxy-playback afe-proxy\">\n        <path name=\"afe-proxy-playback\" />\n    </path>\n\n"
            files[path] = parses(text.substring(0, anchor.range.first) + block + text.substring(anchor.range.first), path)
            notes += "$path: added afe-proxy-playback (${ctls.joinToString()})"
        }
        val front = fe ?: throw NotFor("no incall_music_uplink mixer path: not a phone this module is for")
        val id = devices[front] ?: throw NotFor("the in-call music front end $front is not in /proc/asound/pcm")
        for ((path, original) in platform.toSortedMap()) {
            val text = when {
                usecase.containsMatchIn(original) -> original.replaceRange(usecase.find(original)!!.groups[2]!!.range, id.toString())
                "</pcm_ids>" in original -> original.replaceFirst("</pcm_ids>",
                    "    <usecase name=\"USECASE_AUDIO_PLAYBACK_AFE_PROXY\" type=\"out\" id=\"$id\"/>\n    </pcm_ids>")
                else -> continue
            }
            files[path] = parses(text, path)
            notes += "$path: USECASE_AUDIO_PLAYBACK_AFE_PROXY on PCM device $id ($front)"
        }
        if (files.keys.none { it in platform }) throw NotFor("no audio_platform_info with a pcm_ids section")
        return Built(files, notes)
    }

    /** The controls a path switches on (`value="1"`). */
    private fun ctls(bare: String, name: String): List<String> {
        val body = Regex("""<path\s+name="${Regex.escape(name)}">(.*?)</path>""", RegexOption.DOT_MATCHES_ALL).find(bare)?.groupValues?.get(1)
            ?: return emptyList()
        return Regex("""<ctl\s+name="([^"]+)"\s+value="1"\s*/>""").findAll(body).map { it.groupValues[1] }.toList()
    }

    /** [text] when it is still well-formed XML (the HAL would start with no audio at all on a broken file). */
    private fun parses(text: String, path: String): String {
        runCatching { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(text.byteInputStream()) }
            .onFailure { throw NotFor("$path would not parse after the change: ${it.message}") }
        return text
    }

    /** The module zip Magisk installs: `module.prop` and the files under `system/` (Magisk maps `system/vendor` to `/vendor`). */
    fun zip(built: Built): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { z ->
            z.putNextEntry(ZipEntry("module.prop")); z.write(prop().toByteArray()); z.closeEntry()
            for ((path, text) in built.files) { z.putNextEntry(ZipEntry("system/" + path.trimStart('/'))); z.write(text.toByteArray()); z.closeEntry() }
        }
    }.toByteArray()

    fun prop(): String = "id=$ID\nname=Tether: call uplink through in-call music\nversion=$VERSION\nversionCode=$VERSION\nauthor=Tether\n" +
        "description=Routes Android's call uplink injection (the AFE proxy playback) into the call through the in-call music " +
        "mixer, so the iPhone's voice reaches the far end. Built by the Tether app from this phone's own files; remove it to restore them.\n"
}
