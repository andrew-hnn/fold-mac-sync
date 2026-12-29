package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.Command.Control
import io.github.andrewhnn.agent.Command.OpenApp
import io.github.andrewhnn.agent.Command.Play
import io.github.andrewhnn.agent.Command.Volume
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicTest {
    private val apps = listOf("Cider", "Apple Music", "YouTube", "Play Store", "Google Chrome", "Zalo", "Grab", "Candy Crush", "Samsung Music", "Gallery", "Đồng hồ", "Settings")

    private fun check(vararg cases: Pair<String, Command?>) =
        cases.forEach { (text, want) -> assertEquals(text, want, Commands.match(text, apps)) }

    @Test fun songs() = check(
        "play Shape of You" to Play("Shape of You"),
        "Play Rumours by Fleetwood Mac." to Play("Rumours by Fleetwood Mac"),
        "phát Lạc Trôi" to Play("Lạc Trôi"),
        "mở bài Lạc Trôi" to Play("Lạc Trôi", Tune.SONG),
        "mở bài hát Lạc Trôi giúp mình nhé" to Play("Lạc Trôi", Tune.SONG),
        "mở bài Chạy Ngay Đi" to Play("Chạy Ngay Đi", Tune.SONG),
        "phát Chạy ngay đi" to Play("Chạy ngay đi"),
        "phát Sơn Tùng đi" to Play("Sơn Tùng"),
        "cho mình nghe Sơn Tùng M-TP" to Play("Sơn Tùng M-TP"),
        "cho tôi nghe bài Ba Kể Con Nghe" to Play("Ba Kể Con Nghe", Tune.SONG),
        "play bài Em Của Ngày Hôm Qua" to Play("Em Của Ngày Hôm Qua", Tune.SONG),
        "bật Lạc Trôi trên Apple Music" to Play("Lạc Trôi", on = "Apple Music"),
        "can you play Please Please Please" to Play("Please Please Please"),
        "play the song Yellow please" to Play("Yellow", Tune.SONG),
        "I want to listen to Taylor Swift" to Play("Taylor Swift"),
        "I'd like to hear Adele" to Play("Adele"),
        "play Song 2" to Play("Song 2"),
        "play 24K Magic" to Play("24K Magic"),
        "play Hey Jude" to Play("Hey Jude"),
        "play Rock and Roll" to Play("Rock and Roll"),
        "play Set Fire to the Rain" to Play("Set Fire to the Rain"),
        "play When I Was Your Man" to Play("When I Was Your Man"),
        "play Can You Feel the Love Tonight" to Play("Can You Feel the Love Tonight"),
        "play Dancing on My Own" to Play("Dancing on My Own"),
        "play Rolling in the Deep" to Play("Rolling in the Deep"),
        "play Radio Ga Ga" to Play("Radio Ga Ga"),
    )

    /** From the pull request's edge cases. */
    @Test fun edgeCases() = check(
        "play Video Games by Lana Del Rey" to Play("Video Games by Lana Del Rey"),
        "phát video Gangnam Style" to Play("Gangnam Style", on = "YouTube"),
        "phát Lạc Trôi tắt đèn phòng khách" to null,
        "play Hello turn on the flashlight" to null,
        "play Hello and then Someone Like You" to null,
        "phát Lạc Trôi rồi Nơi Này Có Anh" to null,
        "phát Em Lớn Rồi" to Play("Em Lớn Rồi"),
        "play Turn Down for What" to Play("Turn Down for What"),
        "phát Yêu Được Không" to Play("Yêu Được Không"),
        "phát Lạc Trôi được không" to Play("Lạc Trôi"),
        "phát bài Về Đi" to Play("Về Đi", Tune.SONG),
        "phát Buông Đi" to Play("Buông Đi"),
        "phát buông đi" to Play("buông đi"),
        "phát Adele đi" to Play("Adele"),
        "phát sơn tùng đi" to Play("sơn tùng"),
        "mở nhạc chuông" to null,
        "bật nhạc chuông" to null,
        "phát Lạc Trôi trên Nhạc Của Tui" to null,
        "phát bài gì" to null,
    )

    @Test fun kinds() = check(
        "play songs by Adele" to Play("Adele", Tune.ARTIST),
        "play something by Adele" to Play("Adele", Tune.ARTIST),
        "mở nhạc của Trịnh Công Sơn" to Play("Trịnh Công Sơn", Tune.ARTIST),
        "mở nhạc Sơn Tùng" to Play("Sơn Tùng"),
        "bật nhạc lofi" to Play("nhạc lofi"),
        "mở nhạc không lời đi" to Play("nhạc không lời"),
        "play some Taylor Swift" to Play("Taylor Swift"),
        "play my workout playlist" to Play("workout", Tune.PLAYLIST),
        "mở playlist Chill" to Play("Chill", Tune.PLAYLIST),
        "phát danh sách phát Tập gym" to Play("Tập gym", Tune.PLAYLIST),
        "play the album Rumours" to Play("Rumours", Tune.ALBUM),
        "play Taylor Swift radio" to Play("Taylor Swift", Tune.STATION),
    )

    @Test fun places() = check(
        "play Lạc Trôi on YouTube" to Play("Lạc Trôi", on = "YouTube"),
        "mở bài Lạc Trôi trên YouTube đi" to Play("Lạc Trôi", Tune.SONG, "YouTube"),
        "xem Running Man trên youtube" to Play("Running Man", on = "YouTube"),
        "play lofi with Cider" to Play("lofi", on = "Cider"),
        "play Hello on Samsung Music" to Play("Hello", on = "Samsung Music"),
        "play music on Apple Music" to Play("", on = "Apple Music"),
        "play the video Gangnam Style" to Play("Gangnam Style", on = "YouTube"),
        "play Hello on Spotify" to null,
        "phát Lạc Trôi trên loa phòng khách" to null,
        "play Hello on my Mac" to null,
    )

    @Test fun notMusic() = check(
        "mở Zalo" to OpenApp("Zalo"),
        "open YouTube" to OpenApp("YouTube"),
        "play YouTube" to OpenApp("YouTube"),
        "play Candy Crush" to OpenApp("Candy Crush"),
        "open play store" to OpenApp("Play Store"),
        "mở bài tập toán" to null, "mở bài giảng hôm qua" to null, "mở album ảnh" to null, "open my vacation album" to null,
        "bật đèn phòng khách" to null, "phát wifi" to null, "nghe điện thoại" to null, "phát âm từ này" to null, "chơi game" to null, "chơi bài" to null, "play a game" to null,
        "play my voicemail" to null, "play it" to null, "play that again" to null, "phát bài này" to null, "play something like this" to null,
        "nghe nói mai mưa" to null, "nghe nhạc ở đâu" to null, "nghe gì bây giờ" to null, "đừng phát nhạc" to null, "don't play music" to null, "who plays Iron Man" to null,
        "put on dark mode" to null, "bật chế độ tối trên YouTube" to null, "open settings on YouTube" to null, "watch the news" to null,
    )

    @Test fun longerRequests() = check(
        "play Hey Jude and turn on the flashlight" to null,
        "phát Lạc Trôi rồi tắt đèn" to null,
        "play lofi at 10 pm" to null,
        "play lofi for 30 minutes" to null,
        "phát nhạc lofi lúc 7 giờ tối" to null,
        "phát nhạc lofi trong 30 phút" to null,
        "pause the music at ten" to null,
        "tắt nhạc sau 10 phút" to null,
        "play Hello when I get home" to null,
        "play Hello on repeat" to null,
        "play Hello tomorrow morning" to null,
        "skip this song and turn it up" to null,
        "tăng âm lượng khi tôi ra ngoài" to null,
    )

    @Test fun controls() {
        fun all(media: Media, vararg texts: String) = texts.forEach { assertEquals(it, Control(media), Commands.match(it, apps)) }
        all(Media.PAUSE, "pause", "Pause the music", "stop the music please", "tắt nhạc đi", "tạm dừng", "dừng nhạc", "pause nhạc", "turn off the music", "turn the music off", "pause youtube")
        all(Media.RESUME, "play", "resume", "resume the music", "tiếp tục phát nhạc", "phát tiếp", "mở nhạc tiếp đi", "play the video")
        for (text in listOf("play music", "play some music", "phát nhạc", "mở nhạc đi", "bật nhạc lên", "cho mình nghe nhạc", "mở nhạc gì đó đi")) assertEquals(text, Play(""), Commands.match(text, apps))
        all(Media.NEXT, "next song", "skip this song", "play the next song", "bài tiếp theo", "chuyển bài", "qua bài khác đi", "next bài", "skip bài này", "chuyển sang bài tiếp theo", "phát bài kế tiếp")
        all(Media.PREVIOUS, "previous song", "play the previous track", "bài trước", "quay lại bài trước", "go back a song", "phát lại bài vừa rồi")
        all(Media.PLAYING, "what's playing?", "What song is this?", "what song is playing", "đang phát bài gì vậy", "bài gì đang phát", "đây là bài gì", "bài này tên gì", "who sings this", "ai hát bài này vậy", "tên bài hát này là gì")
        all(Media.MUTE, "mute", "tắt tiếng", "turn off the sound", "mute the music")
        all(Media.UNMUTE, "unmute", "bật tiếng lên")
    }

    @Test fun loudness() {
        val up = Volume(by = 10)
        val down = Volume(by = -10)
        check(
            "volume up" to up, "turn up the volume" to up, "turn the music up a bit" to up, "tăng âm lượng" to up, "tăng volume lên" to up, "to lên" to up, "mở to lên đi" to up, "vặn nhạc to hơn chút" to up, "louder" to up,
            "volume down" to down, "turn down the music" to down, "giảm âm lượng xuống" to down, "nhỏ lại" to down, "vặn nhỏ nhạc" to null, "cho nhạc nhỏ xuống" to down,
            "set the volume to 50%" to Volume(to = 50), "âm lượng 30" to Volume(to = 30), "chỉnh âm lượng xuống 20 phần trăm" to Volume(to = 20), "tăng âm lượng lên năm mươi" to Volume(to = 50), "volume 0" to Volume(to = 0),
            "tăng âm lượng thêm 20" to Volume(by = 20), "turn the volume down by 30 percent" to Volume(by = -30), "max volume" to Volume(to = 100), "âm lượng tối đa" to Volume(to = 100),
            "volume 300" to null, "turn it up" to null,
        )
        assertEquals(8, level(Volume(to = 50), 3, 15))
        assertEquals(1, level(Volume(to = 1), 3, 15))
        assertEquals(0, level(Volume(to = 0), 3, 15))
        assertEquals(5, level(Volume(by = 10), 3, 15))
        assertEquals(4, level(Volume(by = 1), 3, 15))
        assertEquals(0, level(Volume(by = -30), 3, 15))
        assertEquals(15, level(up, 15, 15))
    }

    @Test fun listeners() {
        fun ears(vararg heard: List<String>): Command? {
            val found = heard.toList().flatten().firstNotNullOf { t -> Commands.match(t, apps)?.let { Heard(t, it) } }
            return Ears.music(found, heard.toList(), apps).command
        }
        assertEquals(Play("Lạc Trôi"), ears(listOf("fat luck joy"), listOf("phát Lạc Trôi")))
        assertEquals(Play("Shape of You"), ears(listOf("play Shape of You"), listOf("play shape of you")))
        // Two different names: nobody can tell which language was spoken.
        assertNull(ears(listOf("play lock toy"), listOf("play Lạc Trôi")))
        // One of them lost the name.
        assertEquals(Play("Lạc Trôi"), ears(listOf("play"), listOf("play Lạc Trôi")))
        assertEquals(Play("Lạc Trôi"), ears(listOf("play music"), listOf("play Lạc Trôi")))
        assertNull(ears(listOf("play"), listOf("lây lạc trôi")))
        assertEquals(Play(""), ears(listOf("play music"), listOf("lây miu dịch")))
        // One of them lost the time.
        assertNull(ears(listOf("pause the music"), listOf("pause the music at 10 pm")))
        assertEquals(Control(Media.PAUSE), ears(listOf("pause the music"), listOf("bo do miu dịch")))
    }

    @Test fun cider() {
        fun sent(wish: Play) = JSONObject(arguments(wish)).let { all -> all.keys().asSequence().associateWith { all.getString(it) } }
        assertEquals(mapOf("query" to "Hello"), sent(Play("Hello")))
        assertEquals(mapOf("query" to "Chill", "playlist" to "Chill"), sent(Play("Chill", Tune.PLAYLIST)))
        assertEquals("Playing \"Blue Monday\".", spoken("""{"androidAppfunctionsReturnValue":["Playing \"Blue Monday\"."]}"""))
        assertEquals("", spoken("{}"))
    }

    @Test fun players() {
        fun one(user: Int, app: String, active: Boolean, state: String, metadata: String) = """
            tag $app/tag/1 (userId=$user)
              SUMMARY package=$app, uid=1, controllers=2, active=$active
              ownerPid=12, ownerUid=10123, userId=$user
              package=$app
              launchIntent=null
              active=$active
              flags=3
              state=$state
              volumeType=LOCAL, controlType=2, max=0, current=0
              metadata: $metadata"""
        fun state(name: String) = "PlaybackState {state=$name, position=5, buffered position=0, speed=1.0, custom actions=[], active item id=-1, error=null}"
        val dump = "MEDIA SESSION SERVICE (dumpsys media_session)\n" + one(0, "com.android.server.telecom", false, "null", "null") +
            one(0, "a.paused", true, state("PAUSED(2)"), "size=3, description=Old, Someone, Album") +
            one(0, "b.plays", true, state("PLAYING(3)"), "size=3, description=Hello, Adele, 25") +
            one(10, "c.work", true, state("PLAYING(3)"), "size=3, description=Secret, Work, X") +
            one(0, "d.commas", true, state("PAUSED(2)"), "size=3, description=Me, Myself & I, Someone, null")
        assertEquals(listOf(Session("b.plays", true, "Hello by Adele"), Session("a.paused", false, "Old by Someone"), Session("d.commas", false, "Me, Myself & I, Someone")), Session.parse(dump))
        assertEquals(emptyList<Session>(), Session.parse("Sessions Stack - have 0 sessions:"))
    }
}
