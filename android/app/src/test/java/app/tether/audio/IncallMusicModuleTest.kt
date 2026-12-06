package app.tether.audio

import app.tether.helper.IncallMusicModule
import app.tether.helper.IncallMusicModule.NotFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** The call-audio module the app builds from the phone's own files (Xiaomi Mi 8, custom Android 13; made-up trims). */
class IncallMusicModuleTest {
    private val mixer = """
        <mixer>
            <ctl name="Incall_Music Audio Mixer MultiMedia2" value="0" />
            <path name="deep-buffer-playback afe-proxy"><ctl name="AFE_PCM_RX Audio Mixer MultiMedia1" value="1" /></path>
            <!-- <path name="afe-proxy-playback afe-proxy"><path name="afe-proxy-playback" /></path> -->
            <path name="incall_music_uplink">
                <ctl name="Incall_Music Audio Mixer MultiMedia2" value="1" />
            </path>
            <path name="incall_music_uplink2">
                <ctl name="Incall_Music_2 Audio Mixer MultiMedia2" value="1" />
            </path>
        </mixer>
    """.trimIndent()
    private val overlay = """<mixer><path name="handset"><ctl name="RX INT0_1 MIX1 INP0" value="RX0" /></path></mixer>"""
    private val platform = """
        <audio_platform_info>
            <pcm_ids>
                <usecase name="USECASE_AUDIO_PLAYBACK_LOW_LATENCY" type="out" id="13"/>
            </pcm_ids>
        </audio_platform_info>
    """.trimIndent()
    private val pcm = "00-00: MultiMedia1 (*) :  : playback 1 : capture 1\n00-01: MultiMedia2 (*) :  : playback 1 : capture 1\n" +
        "00-06: AFE-PROXY RX (*) :  : playback 1\n"
    private val m = mapOf("vendor/etc/mixer_paths_tavil.xml" to mixer, "vendor/etc/mixer_paths_overlay_static.xml" to overlay)
    private val p = mapOf("vendor/etc/audio_platform_info.xml" to platform)

    @Test fun theMi8GetsTheAfeProxyPathThroughInCallMusicOnItsFrontEnd() {
        val b = IncallMusicModule.build(m, p, pcm)
        assertEquals("the overlay without in-call music is left alone", setOf("vendor/etc/mixer_paths_tavil.xml", "vendor/etc/audio_platform_info.xml"), b.files.keys)
        val mx = b.files.getValue("vendor/etc/mixer_paths_tavil.xml")
        assertTrue(mx, mx.contains("<path name=\"afe-proxy-playback\">\n        <ctl name=\"Incall_Music Audio Mixer MultiMedia2\" value=\"1\" />\n" +
            "        <ctl name=\"Incall_Music_2 Audio Mixer MultiMedia2\" value=\"1\" />\n    </path>"))
        assertTrue(mx.contains("<path name=\"afe-proxy-playback afe-proxy\">\n        <path name=\"afe-proxy-playback\" />"))
        assertTrue("before incall_music_uplink", mx.indexOf("afe-proxy-playback\">") < mx.indexOf("<path name=\"incall_music_uplink\">"))
        assertTrue("the rest unchanged", mx.contains("<path name=\"incall_music_uplink2\">"))
        val pf = b.files.getValue("vendor/etc/audio_platform_info.xml")
        assertTrue(pf, pf.contains("<usecase name=\"USECASE_AUDIO_PLAYBACK_AFE_PROXY\" type=\"out\" id=\"1\"/>\n    </pcm_ids>"))
        assertTrue(b.notes.joinToString(), b.notes.any { it.contains("PCM device 1 (MultiMedia2)") })
    }

    @Test fun anExistingAfeProxyUseCaseIsMovedNotDoubled() {
        val withId = platform.replace("</pcm_ids>", "    <usecase name=\"USECASE_AUDIO_PLAYBACK_AFE_PROXY\" type=\"out\" id=\"6\"/>\n            </pcm_ids>")
        val pf = IncallMusicModule.build(m, mapOf("vendor/etc/audio_platform_info.xml" to withId), pcm).files.getValue("vendor/etc/audio_platform_info.xml")
        assertTrue(pf, pf.contains("USECASE_AUDIO_PLAYBACK_AFE_PROXY\" type=\"out\" id=\"1\"/>"))
        assertEquals(1, Regex("USECASE_AUDIO_PLAYBACK_AFE_PROXY").findAll(pf).count())
        assertFalse(pf.contains("id=\"6\""))
    }

    @Test fun phonesItIsNotForAreRefused() {
        val wired = mixer.replace("<!-- <path name=\"afe-proxy-playback afe-proxy\"><path name=\"afe-proxy-playback\" /></path> -->",
            "<path name=\"afe-proxy-playback afe-proxy\"><path name=\"afe-proxy-playback\" /></path>")
        assertTrue(assertThrows(NotFor::class.java) { IncallMusicModule.build(mapOf("a.xml" to wired), p, pcm) }.message!!.contains("does not need it"))
        assertThrows("no in-call music path", NotFor::class.java) { IncallMusicModule.build(mapOf("a.xml" to overlay), p, pcm) }
        assertThrows("front end not a PCM device", NotFor::class.java) { IncallMusicModule.build(m, p, "00-00: MultiMedia1 (*) :") }
        assertThrows("no pcm_ids", NotFor::class.java) { IncallMusicModule.build(m, mapOf("b.xml" to "<x/>"), pcm) }
        val twoFes = mixer.replace("Incall_Music_2 Audio Mixer MultiMedia2", "Incall_Music_2 Audio Mixer MultiMedia9")
        assertThrows("two front ends", NotFor::class.java) { IncallMusicModule.build(mapOf("a.xml" to twoFes), p, pcm) }
        assertThrows("a broken file is never written", NotFor::class.java) { IncallMusicModule.build(mapOf("a.xml" to mixer.replace("</mixer>", "")), p, pcm) }
        assertThrows(NotFor::class.java) { IncallMusicModule.build(emptyMap(), p, pcm) }
    }

    @Test fun theZipIsAMagiskModule() {
        val names = ArrayList<String>(); var prop = ""
        ZipInputStream(ByteArrayInputStream(IncallMusicModule.zip(IncallMusicModule.build(m, p, pcm)))).use { z ->
            while (true) { val e = z.nextEntry ?: break; names += e.name; if (e.name == "module.prop") prop = z.readBytes().decodeToString() }
        }
        assertEquals(listOf("module.prop", "system/vendor/etc/mixer_paths_tavil.xml", "system/vendor/etc/audio_platform_info.xml"), names)
        assertTrue(prop, prop.startsWith("id=tether-incall-music\n"))
    }

    @Test fun theModuleStateForTheSettingsCard() {
        fun st(root: Boolean = true, magisk: Boolean = true, update: Boolean = false, installed: Boolean = false, remove: Boolean = false,
               disable: Boolean = false, missing: Boolean = true, err: String? = null) =
            app.tether.helper.MagiskModule.stateOf(root, magisk, update, installed, remove, disable, missing, err).first
        assertEquals("available", st())
        assertEquals("not-needed", st(missing = false))
        assertEquals("not-needed", st(root = false, missing = false))
        assertEquals("no-root", st(root = false))
        assertEquals("no-magisk", st(magisk = false))
        assertEquals("not-needed", st(magisk = false, missing = false))
        assertEquals("not-for", st(err = "two front ends"))
        assertEquals("pending", st(update = true))
        assertEquals("active", st(installed = true, missing = false))
        assertEquals("inactive", st(installed = true, missing = true))
        assertEquals("inactive", st(installed = true, disable = true, missing = true))
        assertEquals("removing", st(installed = true, remove = true, missing = false))
    }
}
