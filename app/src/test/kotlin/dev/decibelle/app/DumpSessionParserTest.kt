package dev.decibelle.app

import dev.decibelle.app.audio.DumpSessionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DumpSessionParserTest {

    private val modernDump = """
        |Audio event log: focus commands as seen by MediaFocusControl
        |
        |Audio Focus stack entries (last is top of stack):
        |  source:android.os.BinderProxy@1a2b3c -- pack: com.spotify.music -- client: android.media.AudioManager@4d5e6f -- gain: GAIN -- flags:  -- loss: none -- notified: true -- uid: 10123 -- attr: AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null -- sdk:34
        |
        |  playback activity as reported through PlayerBase:
        |  AudioPlaybackConfiguration piid:15 deviceId:3 type:android.media.AudioTrack u/pid:10123/4567 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null sessionId:1234
        |  AudioPlaybackConfiguration piid:23 deviceId:3 type:android.media.MediaPlayer u/pid:10200/7788 state:paused attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE flags=0x0 tags= bundle=null sessionId:2345
        |  AudioPlaybackConfiguration piid:31 deviceId:0 type:android.media.SoundPool u/pid:1000/900 state:released attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x0 tags= bundle=null sessionId:3456
        |  AudioPlaybackConfiguration piid:40 deviceId:3 type:android.media.AudioTrack u/pid:10300/1200 state:idle attr:AudioAttributes: usage=USAGE_GAME content=CONTENT_TYPE_UNKNOWN flags=0x0 tags= bundle=null sessionId:4567
        |  AudioPlaybackConfiguration piid:41 deviceId:3 type:android.media.AudioTrack u/pid:1041/300 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x0 tags= bundle=null sessionId:0
        |
        |  RecordActivityMonitor dump time: 10:00:00.000
        |  session:9876 -- source client=MIC -- uid:10123 -- patch:12 -- pack:com.spotify.music -- format client=16bit
    """.trimMargin()

    @Test
    fun startedPlaybackSessionIsExtractedWithPackageResolvedViaUid() {
        val sessions = DumpSessionParser.parse(modernDump)
        assertEquals(listOf(1234), sessions.map { it.sessionId })
        val session = sessions.single()
        assertEquals("com.spotify.music", session.packageName)
        assertEquals(10123, session.uid)
        assertEquals("started", session.state)
    }

    @Test
    fun pausedSessionsAreOnlyIncludedWhenRequested() {
        val withPaused = DumpSessionParser.parse(modernDump, includePaused = true).map { it.sessionId }
        assertEquals(listOf(1234, 2345), withPaused)
        val paused = DumpSessionParser.parse(modernDump, includePaused = true).first { it.sessionId == 2345 }
        assertNull(paused.packageName)
        assertEquals(10200, paused.uid)
    }

    @Test
    fun releasedIdleAndRecordingSessionsAreIgnored() {
        val ids = DumpSessionParser.parse(modernDump, includePaused = true).map { it.sessionId }.toSet()
        assertTrue(3456 !in ids)
        assertTrue(4567 !in ids)
        assertTrue(9876 !in ids)
    }

    @Test
    fun sessionZeroAndNegativeSessionsAreFiltered() {
        val dump = """
            |  ID:1 -- type:android.media.AudioTrack -- u/pid:10123/4567 -- state:started -- attr:AudioAttributes: usage=USAGE_MEDIA -- session:0
            |  ID:2 -- type:android.media.AudioTrack -- u/pid:10123/4567 -- state:started -- attr:AudioAttributes: usage=USAGE_MEDIA -- session:-1
            |  ID:3 -- type:android.media.AudioTrack -- u/pid:10123/4567 -- state:started -- attr:AudioAttributes: usage=USAGE_MEDIA -- session:777
        """.trimMargin()
        assertEquals(listOf(777), DumpSessionParser.parse(dump).map { it.sessionId })
    }

    @Test
    fun legacyPieFormatWithExplicitPackageIsParsed() {
        val dump = """
            |  ID:15 -- type:android.media.AudioTrack -- u/pid:10155/3210 -- state:started -- attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null -- package:org.videolan.vlc -- session:5001
        """.trimMargin()
        val session = DumpSessionParser.parse(dump).single()
        assertEquals(5001, session.sessionId)
        assertEquals("org.videolan.vlc", session.packageName)
    }

    @Test
    fun duplicateSessionsAreMergedPreferringResolvedPackage() {
        val dump = """
            |  AudioPlaybackConfiguration piid:50 deviceId:3 type:android.media.AudioTrack u/pid:10400/100 state:started attr:AudioAttributes: usage=USAGE_MEDIA sessionId:8080
            |  AudioPlaybackConfiguration piid:51 deviceId:3 type:android.media.AudioTrack u/pid:10400/100 state:started attr:AudioAttributes: usage=USAGE_MEDIA package=com.example.player sessionId:8080
            |  AudioPlaybackConfiguration piid:52 deviceId:3 type:android.media.AudioTrack u/pid:10400/100 state:started attr:AudioAttributes: usage=USAGE_MEDIA sessionId:8080
        """.trimMargin()
        val sessions = DumpSessionParser.parse(dump)
        assertEquals(1, sessions.size)
        assertEquals(8080, sessions[0].sessionId)
        assertEquals("com.example.player", sessions[0].packageName)
    }

    @Test
    fun startedStateWinsWhenSameSessionAppearsPausedAndStarted() {
        val dump = """
            |  AudioPlaybackConfiguration piid:60 deviceId:3 type:android.media.AudioTrack u/pid:10500/1 state:paused attr:AudioAttributes: usage=USAGE_MEDIA sessionId:9090
            |  AudioPlaybackConfiguration piid:61 deviceId:3 type:android.media.AudioTrack u/pid:10500/1 state:started attr:AudioAttributes: usage=USAGE_MEDIA sessionId:9090
        """.trimMargin()
        val session = DumpSessionParser.parse(dump, includePaused = true).single()
        assertEquals("started", session.state)
    }

    @Test
    fun audioFlingerGlobalSessionRefsAreParsed() {
        val dump = """
            |Global session refs:
            |  session  cnt     pid    uid  name
            |     1234    1    4567  10123  com.spotify.music
            |        0    2     900   1041
            |     4321    1    5555  10777
            |
            |Some other section
            |     9999    1    1111   2222
        """.trimMargin()
        val map = DumpSessionParser.parseSessionMap(dump)
        assertEquals(setOf(1234, 4321), map.keys)
        assertEquals("com.spotify.music", map[1234])
        assertNull(map[4321])
    }

    @Test
    fun emptyBlankAndNullInputsYieldNoSessions() {
        assertTrue(DumpSessionParser.parse(null).isEmpty())
        assertTrue(DumpSessionParser.parse("").isEmpty())
        assertTrue(DumpSessionParser.parse("   \n\t\n").isEmpty())
        assertTrue(DumpSessionParser.parseSessionMap(null).isEmpty())
    }

    @Test
    fun malformedLinesNeverThrowAndAreIgnored() {
        val dump = """
            |Permission Denial: can't dump audio from pid=1234, uid=10123
            |state:started session:
            |state:started sessionId:abc
            |sessionId:99999999999999999999 state:started
            |state: sessionId:12
            |u/pid:/ state:started sessionId:
            |${"x".repeat(10_000)} state:started sessionId:31337
        """.trimMargin()
        assertTrue(DumpSessionParser.parse(dump).isEmpty())
    }

    @Test
    fun linesWithoutPlayerStateAreNotTreatedAsPlayback() {
        val dump = """
            |  mSessionId: 4242
            |  Effect session:5150 -- type:Equalizer
        """.trimMargin()
        assertTrue(DumpSessionParser.parse(dump).isEmpty())
    }
}
