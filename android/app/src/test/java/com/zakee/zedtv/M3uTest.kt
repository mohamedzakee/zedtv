package com.zakee.zedtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3uTest {
    private val sample = """
        #EXTM3U
        #EXTINF:-1 tvg-id="StarVijay.in" tvg-logo="https://x/vijay.png" group-title="Tamil" tile-color="#F2561D" low-kbps="896" top-kbps="2628",Star Vijay (720p)
        https://a.example/vijay/index.m3u8
        #EXTINF:-1 tvg-id="StarVijay.in" tvg-logo="https://x/vijay.png" group-title="Tamil",Star Vijay (576p) [Not 24/7]
        #EXTVLCOPT:http-user-agent=TestAgent/1.0
        #EXTVLCOPT:http-referrer=https://ref.example/
        http://b.example/vijay
        #EXTINF:-1 tvg-id="PBSKids.us@SD" tvg-logo="" group-title="Kids (English)",PBS Kids, East
        https://c.example/pbs.m3u8
    """.trimIndent()

    @Test fun groupsBackupStreamsUnderOneChannel() {
        val list = M3u.parse(sample)
        assertEquals(2, list.size)
        assertEquals(2, list[0].streams.size)
        assertEquals("Star Vijay", list[0].name)
    }

    @Test fun readsHeadersAndNumbersChannelsInOrder() {
        val (vijay, pbs) = M3u.parse(sample)
        assertEquals("TestAgent/1.0", vijay.streams[1].userAgent)
        assertEquals("https://ref.example/", vijay.streams[1].referrer)
        assertNull(vijay.streams[0].userAgent)
        assertEquals(1, vijay.number)
        assertEquals(2, pbs.number)
    }

    @Test fun stripsFeedFromIdAndHandlesCommasAndEmptyLogo() {
        val pbs = M3u.parse(sample)[1]
        assertEquals("PBSKids.us", pbs.id)
        assertEquals("PBS Kids, East", pbs.name)
        assertNull(pbs.logo)
        assertEquals("Kids (English)", pbs.group)
    }

    @Test fun ignoresJunk() {
        assertEquals(0, M3u.parse("").size)
        assertEquals(0, M3u.parse("#EXTM3U\nhttp://orphan-url-without-info").size)
    }

    @Test fun readsTheSpeedAStreamNeeds() {
        val (vijay, pbs) = M3u.parse(sample)
        assertEquals(896, vijay.streams[0].lowKbps)
        assertEquals(2628, vijay.streams[0].topKbps)
        assertEquals(0, pbs.streams[0].lowKbps)
    }

    @Test fun readsTileColourAndFallsBack() {
        val (vijay, pbs) = M3u.parse(sample)
        assertEquals(0xFFF2561D.toInt(), vijay.color)
        assertEquals(Channel.DEFAULT_COLOR, pbs.color)
    }
}
