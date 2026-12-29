package io.github.andrewhnn.agent

import java.text.Normalizer

/** What [Command.Play] is asked to play. [ANY] is a name that can be a song, an artist or a kind of music. */
enum class Tune { ANY, SONG, ARTIST, ALBUM, PLAYLIST, STATION }

/** What can be done with the player that runs. */
enum class Media { PAUSE, RESUME, NEXT, PREVIOUS, PLAYING, MUTE, UNMUTE }

/**
 * Finds requests about music, in Vietnamese, English or both. As in [Commands], a request counts as a whole: one with a time, a condition or a
 * second wish is left to the models. What to play keeps the user's own spelling, because "Ba Kể Con Nghe" isn't "3 kể con nghe".
 */
object Music {
    const val YOUTUBE = "YouTube"
    const val APPLE = "Apple Music"
    const val CIDER = "Cider"

    /** What people say, for the speech recognisers. */
    val HINTS = listOf("phát nhạc", "mở nhạc", "bật nhạc", "tạm dừng", "bài tiếp theo", "chuyển bài", "tăng âm lượng", "đang phát bài gì", "play", "pause the music", "next song", "what's playing", "trên YouTube", "on YouTube")

    /** [said] is [text] as [Commands.normalize] gives it. */
    fun match(text: String, said: String, apps: Collection<String>): Command? =
        // "Play Please Please Please" is no polite "play", and "chơi bài" is a game of cards.
        (if (TITLE.containsMatchIn(text) || CARDS.matches(said)) null else control(said)) ?: volume(said) ?: play(text, apps)

    private val TITLE = Regex("(?i)please[ ,]+please")
    private val CARDS = Regex("chơi bài(?! hát| nhạc)(?: .*)?")

    // The player that runs

    private const val SONG = "(?:music|songs?|tracks?|playback|tunes?|nhạc|bài hát|bài nhạc|bài)"
    private const val SO = "(?: (?:vậy|thế|đó|đấy|đây|nhỉ|này|now|right now))*"
    private val PAUSE = Regex("(?:pause|tạm dừng|pause (?:it|this)|stop playing|stop playback|dừng phát|ngừng phát|tạm dừng phát)" +
        "|(?:pause|stop|stop playing|turn off|shut off|tạm dừng|tạm ngưng|dừng|ngừng|ngưng|dừng phát|ngừng phát|tắt)(?: (?:the|my|this))? $SONG(?: (?:này|đang phát|lại|now))*" +
        "|(?:pause|tạm dừng)(?: the| this)? (?:video|podcast|youtube|cider|apple music)|turn (?:the |my )?(?:music|song) off")
    /** Goes on with what was heard last, whatever that was. */
    private val RESUME = Regex("play|resume|unpause|phát tiếp|(?:resume|unpause|continue|continue playing|keep playing|phát lại|phát tiếp|tiếp tục|tiếp tục phát|nghe tiếp|mở lại|bật lại)(?: (?:the|my|this))? $SONG(?: (?:này|tiếp|lên|again))*" +
        "|(?:phát|mở|bật|nghe) $SONG tiếp|(?:resume|continue|play)(?: the)? (?:video|podcast)|turn (?:the |my )?music back on")
    /** Wants music, and not the video that was paused last. */
    private val ANYTHING = Regex("(?:play|put on|turn on|start|phát|chơi|nghe|mở|bật|(?:cho )?(?:tôi|mình) (?:muốn )?nghe)(?: me)?(?: (?:the|my|some|a|1|ít|chút))? $SONG(?: (?:lên|lại|again|gì đó|nào đó|bất kỳ|bất kì|gì cũng được|nào cũng được))*" +
        "|play (?:something|anything)|turn (?:the |my )?music on")
    private val NEXT = Regex("(?:(?:play|skip to|go to|jump to|phát|mở|bật|nghe|chuyển|chuyển sang|qua|sang) )?(?:the )?next $SONG|(?:play|skip to|go to) the next (?:1|video)" +
        "|skip(?: to)?(?: (?:the|this|current))* (?:$SONG|1)(?: này)?|skip this|skip bài này|(?:chuyển|chuyển sang|qua|bỏ qua|đổi)(?: 1)? bài(?: hát)?(?: (?:này|khác|mới))?" +
        "|(?:(?:phát|mở|bật|nghe|chuyển|chuyển sang|chuyển qua|qua|sang|tới|đến|skip) )?bài(?: hát)? (?:tiếp|tiếp theo|kế|kế tiếp|sau|khác)")
    private val PREVIOUS = Regex("(?:(?:play|go back to|back to|skip back to|go to|phát|mở|bật|chuyển) )?(?:the )?(?:previous|last) (?:song|track|bài|bài hát)|go back (?:a|1) (?:song|track)|lùi(?: lại)? 1 bài" +
        "|(?:(?:phát|phát lại|mở|mở lại|bật|bật lại|nghe|nghe lại|chuyển|chuyển về|chuyển lại|quay lại|quay về|trở lại|về|lùi|lùi về) )?bài(?: hát)? (?:trước|trước đó|vừa rồi|lúc nãy|hồi nãy)")
    private val PLAYING = Regex("what(?: s| is) (?:(?:currently|now) )?playing$SO|(?:what|which) (?:song|track|music)(?: is| s) (?:this|that|it|playing|on)$SO" +
        "|what(?: s| is) (?:this|that|the) (?:song|track|music)(?: called| playing| s name)?$SO|what(?: s| is) the name of (?:this|the) song|what (?:am i|are we) listening to$SO|who (?:sings|is singing) (?:this|it|this song)$SO" +
        "|(?:(?:tôi|mình|máy|điện thoại) )?đang (?:phát|nghe|mở|chơi|bật)(?: (?:bài|nhạc))?(?: hát)? (?:gì|nào)$SO|(?:bài|nhạc)(?: hát)? (?:gì|nào) (?:đang (?:phát|chạy|mở|chơi)|đây|vậy|thế)$SO" +
        "|(?:đây|bài này|bài hát này|nhạc này|bài đang phát|bài hát đang phát)(?: (?:là|tên|tên là))? (?:bài |nhạc )?(?:hát )?(?:gì|nào)$SO|tên(?: của)? bài(?: hát)? (?:này|đang phát)(?: là gì)?|ai (?:đang )?hát(?: (?:bài|bài hát))?(?: này)?$SO|bài(?: hát)? này(?: là)? của ai$SO")

    private fun control(s: String): Command? = when {
        PAUSE.matches(s) -> Media.PAUSE
        RESUME.matches(s) -> Media.RESUME
        NEXT.matches(s) -> Media.NEXT
        PREVIOUS.matches(s) -> Media.PREVIOUS
        PLAYING.matches(s) -> Media.PLAYING
        MUTE.matches(s) -> Media.MUTE
        UNMUTE.matches(s) -> Media.UNMUTE
        else -> null
    }?.let { Command.Control(it) } ?: if (ANYTHING.matches(s)) Command.Play("") else null

    // How loud it is

    private const val LEVEL = "(?:(?:the|my) )?(?:(?:music|media|media s) )?(?:volume|sound|âm lượng|âm thanh)(?: (?:nhạc|media))?"
    private const val LOUD = "(?:$LEVEL|(?:the )?music|nhạc|tiếng|loa)"
    private const val BIT = "(?: (?:lên|hơn|thêm|nữa|xuống|lại|bớt|a bit|a little|1 chút|1 xíu|1 tí|1 ít|chút|tí|xíu))*"
    private val MUTE = Regex("mute(?: (?:(?:the|my) )?(?:music|sound|volume|media|audio))?|(?:tắt|turn off) (?:tiếng|âm|$LEVEL)|turn $LEVEL off")
    private val UNMUTE = Regex("unmute(?: (?:(?:the|my) )?(?:music|sound|volume|media|audio))?|(?:bật|mở|bật lại|mở lại|turn on) (?:tiếng|âm|$LEVEL)(?: (?:lên|lại))*|turn $LEVEL (?:back )?on")
    private val UP = Regex("(?:turn )?$LOUD up$BIT|turn up $LOUD$BIT|(?:increase|raise) $LEVEL$BIT|(?:make (?:it|the music) )?louder|(?:tăng|nâng) $LOUD$BIT" +
        "|(?:(?:vặn|mở|cho|bật|chỉnh|để) )?(?:$LOUD )?(?:to|lớn)(?: tiếng)?(?: (?:lên|hơn|thêm|nữa))+$BIT")
    private val DOWN = Regex("(?:turn )?$LOUD down$BIT|turn down $LOUD$BIT|(?:decrease|lower|reduce) $LEVEL$BIT|(?:make (?:it|the music) )?quieter|(?:giảm|hạ) $LOUD$BIT" +
        "|(?:(?:vặn|mở|cho|bật|chỉnh|để) )?(?:$LOUD )?nhỏ(?: tiếng)?(?: (?:xuống|lại|hơn|bớt|thêm))+$BIT")
    private const val PERCENT = "(\\d{1,3})(?: (?:percent|per cent|phần trăm))?"
    private val EXACT = Regex("(?:(?:set|put|change|đặt|chỉnh|để|cho|vặn|mở|bật) )?$LEVEL(?: (?:to|at|lên|xuống|còn|ở|mức|ở mức|thành|đến|tới|là))* $PERCENT" +
        "|(?:turn|increase|decrease|raise|lower|reduce|tăng|nâng|giảm|hạ) (?:up |down )?$LEVEL (?:(?:up|down) )?(?:to|lên|xuống|còn|đến|tới|lên đến|lên tới|xuống còn)(?: mức)? $PERCENT")
    private val MORE = Regex("(?:turn (?:up )?|increase |raise |tăng |nâng )$LEVEL (?:up )?(?:by |thêm )?$PERCENT")
    private val LESS = Regex("(?:turn (?:down )?|decrease |lower |reduce |giảm |hạ )$LEVEL (?:down )?(?:by |bớt |đi )?$PERCENT")
    private val FULL = Regex("(?:max|maximum|full) volume|(?:(?:set|put|turn|tăng|chỉnh|mở|để|vặn|đặt|bật) )?$LEVEL (?:(?:up )?to |lên )?(?:the )?(?:max|maximum|full|tối đa|to nhất|lớn nhất|cao nhất|hết cỡ)|turn $LEVEL all the way up")
    private const val STEP = 10

    private fun volume(s: String): Command? {
        fun percent(m: MatchResult) = m.groupValues.drop(1).first { it.isNotEmpty() }.toInt().takeIf { it <= 100 }
        if (FULL.matches(s)) return Command.Volume(to = 100)
        // Before the exact ones: "turn the volume up 10" is a step.
        MORE.matchEntire(s)?.let { m -> return percent(m)?.let { Command.Volume(by = it) } }
        LESS.matchEntire(s)?.let { m -> return percent(m)?.let { Command.Volume(by = -it) } }
        EXACT.matchEntire(s)?.let { m -> return percent(m)?.let { Command.Volume(to = it) } }
        return if (UP.matches(s)) Command.Volume(by = STEP) else if (DOWN.matches(s)) Command.Volume(by = -STEP) else null
    }

    // Something new

    private fun any(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val ME = "(?:tôi|mình|em|anh|tui|tớ)"
    /** These are about music, unless [OTHER] says what else. */
    private val PLAY = any("(?:play(?: me| us)?|listen to|i (?:want|would like|d like|wanna)(?: to)? (?:hear|listen to|play)|let me hear|(?:phát|nghe)(?: (?:cho|giúp) $ME)?|(?:cho $ME|$ME (?:muốn|cần)|muốn) nghe) (.+)")
    /** These open many things, so the request has to name a kind of music or a player too. */
    private val OPEN = any("(open|start|put on|turn on|mở|bật|chơi|xem|watch)(?: (?:cho|giúp) $ME)? (.+)")
    private val POLITE_START = any("(?:hey|ok|okay|agent|ơi|please|can you|could you|hãy|làm ơn|giúp $ME|bạn)[ ,]+")
    private val POLITE_END = any("[ ,]+(?:please|for me|nhé|nhá|nha|với|ạ|(?:giúp|cho) $ME)$")

    private val YOUTUBES = setOf("youtube", "you tube", "yt")
    /** Other things that music can play on. Agent has no way to them, so these requests aren't for it. */
    private const val ELSEWHERE = "spotify|soundcloud|nhạc của tui|zing mp3|mp3 zing|amazon music|pandora|iphone|tablet|sound cloud|zing|zing mp3|nhaccuatui|nct|tiktok|facebook|netflix|deezer|tidal|vlc|youtube music|yt music|(?:the |my |cái )?(?:tv|tivi|ti vi|television|loa|speakers?|mac|macbook|computer|laptop|pc|watch|ipad|máy tính|đồng hồ|xe|car|headphones|tai nghe)(?: .*)?"
    private val WHERE = any("(.*?) ?(?<!\\S)(?:on|in|from|with|using|via|through|trên|bằng|từ|ở|qua|trong|vào) (?:the |app |ứng dụng )?(\\S+(?: \\S+){0,3}?)(?: app)?")

    private const val CALLED = "(?: (?:called|named|tên là|tên|có tên là))?"
    private const val FEW = "(?:(?:the|a|an|my|some|một|mấy|vài|những|các) )*"
    private val BY = any("$FEW(?:songs?|music|something|anything|tracks?|nhạc|bài hát|bài)(?: (?:nào|gì) đó)? (?:by|from|của) (.+)")
    private val KINDS = listOf(
        any("$FEW(?:bài hát|bài nhạc|bài|ca khúc|bản nhạc|songs?|track)$CALLED (.+)") to Tune.SONG,
        any("$FEW(?:playlist|danh sách phát|danh sách nhạc)$CALLED (.+)") to Tune.PLAYLIST,
        any("$FEW(?:album|đĩa nhạc)$CALLED (.+)") to Tune.ALBUM,
        any("$FEW(?:station|đài)$CALLED (.+)") to Tune.STATION,
    )
    private val LAST = listOf(any("(?:(?:the|my) )?(.+) playlist") to Tune.PLAYLIST, any("(?:the )?(.+) album") to Tune.ALBUM, any("(?:the )?(.+)(?<! the)(?<! a)(?<! my) (?:radio|station)") to Tune.STATION)
    private val SOUND = any("$FEW(?:nhạc|music) (.+)")
    /** "Nhạc trẻ" is a kind of music, and "trẻ" alone isn't. */
    private val GENRE = any("\\S+|(?:không lời|thiếu nhi|giáng sinh|cổ điển|cách mạng|tiền chiến|trữ tình|nhẹ nhàng|thư giãn|tập gym|hàn quốc|âu mỹ|việt nam|quê hương|đồng quê|sôi động).*")
    private val SOME = any("some (?!nights|kind|one|day|might|things?|like|guys|say|people)(.+)")
    private val VIDEO = any("(?:(?:the |a |the music |a music |music )video(?: (?:of|called|for))?|video (?:of|called)) (.+)")
    /** "Play Video Games" is a song, and "phát video X" isn't. */
    private val CLIP = any("(?:cái |1 |một )?(?:video|clip|mv)(?: (?:của|về|bài))? (.+)")

    /** "Mở bài tập" opens homework, and a "photo album" is no music. */
    private val HOMEWORK = any("(?:tập|giảng|viết|báo|kiểm tra|thi|học|đăng|post|làm|toán|văn|luận|đọc|test|thuyết trình|trình bày)(?: .*)?")
    private const val MINE = "(?:(?:the|a|my|last|latest|new|this|that|voice|audio|cái|đoạn|những|các) )*"
    private val OTHER = any("(?:nhạc (?:chuông|chờ|báo thức)|(?:the |my )?ringtones?|wi ?-?fi|hotspot|điểm phát sóng|sóng|trực tiếp|hiện|âm|biểu|triển|sinh|minh|tin nhắn|tin tức|thư thoại|đoạn ghi âm|ghi âm|bản ghi|sách nói|sách|cuộc gọi|máy|điện thoại|nói|đồn|bảo|thấy|hay|được|có vẻ|không|game|trò chơi|store|services|protect|cards?|chess|bóng|" +
        "$MINE(?:messages?|voicemails?|recordings?|podcasts?|episodes?|games?|audiobooks?|movies?|news|videos))(?: .*)?|my video(?: .*)?")
    private val PAGE = any("(?:the |my )?(?:cài đặt|settings?|lịch sử|history|subscriptions?|kênh|channels?|shorts|thông báo|notifications?|trang|page|chế độ|dark mode|playlists|thư viện|library)(?: .*)?")
    /** Only this chat or this screen knows what these are. */
    private val POINTS = any("(?:play )?(?:it|that|this|them|these|those|again|on|next|nó|lại|tiếp|gì|cái (?:này|đó|kia)|(?:(?:this|that|these|those|the same) (?:$SONG|1|one|video|album|playlist|artist))|(?:$SONG|album|playlist|danh sách|video) (?:này|đó|kia|ấy|đấy|nãy)|(?:the |a |my )?(?:album|playlist|station|radio|video))(?: (?:again|now|lại|đi|tiếp|one))*")
    private val LIKE = any("(?:.* )?(?:something |anything |songs? |music )?(?:like|similar to) (?:this|that|it)(?: .*)?|something similar|(?:.* )?(?:giống|tương tự)(?: .*)?")
    private val VIETNAMESE = any("(?:phát|nghe|cho|muốn|mở|bật|chơi|xem|$ME) .*")
    private val COULD = Regex("(\\S+ .+) (?:được|đc) (?:không|ko)")
    private val WHICH = any("(?:$SONG |playlist |album )?(?:gì|nào|ở đâu)(?: (?:bây giờ|giờ|đây|nhỉ|vậy|thế|hả))*|$SONG (?:được không|đâu)")
    private val ASKS = any(".*(?<!\\p{L})(?:gì|đâu|chưa|nào|được không|bao nhiêu|thế nào)(?: (?:bây giờ|giờ|đây|nhỉ|vậy|thế|hả))*")

    private const val ACT = "(?:turn|set|open|call|play|pause|stop|skip|text|send|remind|close|lower|raise|start|tell|show|navigate|take me|tắt|bật|mở|đặt|gọi|phát|gửi|nhắn|nhắc|dừng|tạm dừng|tăng|giảm|chỉnh|chuyển|hẹn|tìm|để|cho tôi|cho mình)"
    private const val UNIT = "(?:am|pm|h|giờ|phút|tiếng|giây|hours?|minutes?|seconds?|o clock|sáng|trưa|tối|chiều|đêm|rưỡi|in the morning|in the evening|tonight)"
    private val LATER = Regex(".* (?:and|then|rồi|và|xong|sau đó|but|nhưng)(?: (?:then|rồi|also|sau đó|thì))* $ACT(?: .*)?" +
        // Another song, or a wish without a word between them, because recognisers drop the pause.
        "|.* (?:then|after that|followed by|rồi|xong|sau đó|tiếp theo là) .+|.* (?:turn (?:on|off|up|down)|switch (?:on|off)|set (?:a|an|the|1) (?:timer|alarm)|remind me|tắt|bật|đặt (?:báo thức|hẹn giờ)|hẹn giờ|nhắc (?:tôi|mình)|gọi cho|nhắn tin|gửi) .+" +
        "|.* (?:at|by|until|till|for|in|after|lúc|vào|đến|tới|trong|sau|trước|khoảng)(?: (?:about|lúc|khoảng))? (?:\\d{1,3}(?: h)?(?: \\d{1,2})?|half an|half 1|nửa) $UNIT(?: .*)?|.* (?:at|until|till|lúc|đến) (?:\\d{1,2}(?: h)?(?: \\d{2})?|noon|midnight)" +
        "|.* (?:when|if|until|before|after|while|once) (?:i|we|the|my|it)(?: .*)?|.* (?:khi|nếu|đến khi|trước khi|sau khi|trong khi) (?:tôi|mình|nào|em|anh|tui|về|đến|đi|xong|hết)(?: .*)?|.* (?:every|mỗi) (?:day|morning|evening|night|ngày|sáng|tối|đêm|khi)(?: .*)?" +
        "|.* (?:tomorrow(?: (?:morning|afternoon|evening|night))?|later|ngày mai|(?:sáng|trưa|chiều|tối) (?:mai|nay)|lát nữa|chút nữa)" +
        "|.* (?:on (?:repeat|loop|shuffle)|shuffled|\\d+ (?:times|lần)|twice|lặp lại|liên tục|ngẫu nhiên|trộn bài|phát ngẫu nhiên|at (?:full|max|low|half) volume|(?:thật )?(?:to|nhỏ) (?:lên|xuống|thôi)|in the background)")

    /** Whether [text] asks for more than music now: a time, a condition or a second wish. One recogniser can lose it, and another hears it. */
    fun later(text: String) = own(text).let { said ->
        // "Play When I Was Your Man" has its "when" in the name.
        val what = PLAY.matchEntire(said)?.groupValues?.get(1) ?: OPEN.matchEntire(said)?.groupValues?.get(2) ?: said
        LATER.matches(Commands.normalize(what))
    }

    private val ONE = Regex("(?=\\S*[^\\x00-\\x7F])\\S+ đi")
    private const val LONGEST = 14
    /** The words of [text] in the user's own spelling, without the polite ones around them. */
    private fun own(text: String): String {
        var s = Normalizer.normalize(text, Normalizer.Form.NFC).replace('’', '\'').replace(Regex("[\"“”«»]"), "").replace(Regex("\\s+"), " ").trim(' ', '.', ',', '!', '?', '…')
        while (true) s = s.substring((POLITE_START.matchAt(s, 0) ?: break).range.last + 1)
        while (true) {
            val short = POLITE_END.find(s)?.let { s.substring(0, it.range.first) } ?: break
            // "Please Please Please" is a song.
            if (any(".*\\bplease") .matches(short)) break
            s = short
        }
        return s.replace(any("^i'd like"), "I d like").trim(' ', '.', ',', '!', '?')
    }

    private fun play(text: String, apps: Collection<String>): Command? {
        val said = own(text)
        val strong = PLAY.matchEntire(said)
        val open = if (strong == null) OPEN.matchEntire(said) else null
        val verb = open?.groupValues?.get(1)?.lowercase()
        var what = (strong?.groupValues?.get(1) ?: open?.groupValues?.get(2) ?: return null).trim()
        if (later(text)) return null
        fun same(a: String, b: String) = Commands.plain(a).filter(Char::isLetterOrDigit) == Commands.plain(b).filter(Char::isLetterOrDigit)

        // Where it plays
        var on: String? = null
        WHERE.matchEntire(what.replace(any(" (?:đi|luôn)$"), ""))?.let { m ->
            val (before, place) = m.destructured
            val name = place.lowercase()
            on = when {
                name in YOUTUBES -> YOUTUBE
                name == "apple music" -> APPLE
                name == "cider" -> CIDER
                else -> apps.firstOrNull { same(it, place) }
            }
            if (on == null && any(ELSEWHERE).matches(place)) return null
            if (on != null) what = before.trim()
        }
        (VIDEO.matchEntire(what) ?: CLIP.matchEntire(what)?.takeIf { VIETNAMESE.matches(said) || verb == "watch" })?.takeIf { strong != null || on != null || verb == "xem" || verb == "watch" }?.let { if (on == null) on = YOUTUBE; what = it.groupValues[1] }
        // "Play music on Apple Music"
        if (on != null && any("(?:$FEW$SONG|something|anything|)(?: (?:gì|nào) đó)?").matches(what)) return if (verb == "xem" || verb == "watch") null else Command.Play("", on = on)
        if (POINTS.matches(what) || LIKE.matches(what) || OTHER.matches(what)) return null
        if (strong == null && on == null && (verb == "xem" || verb == "watch")) return null
        // "Phát Lạc Trôi được không" is a polite order, and "Yêu Được Không" a song.
        if (VIETNAMESE.matches(said)) COULD.matchEntire(what)?.let { what = it.groupValues[1] }
        if (any("nghe .*").matches(said) && ASKS.matches(what) || WHICH.matches(what)) return null

        // What kind of thing it is
        var tune = Tune.ANY
        var named = false
        fun take(m: MatchResult?, kind: Tune): Boolean {
            // "Song 2" is a song.
            val name = m?.groupValues?.get(1)?.trim()?.takeIf { n -> n.any(Char::isLetter) } ?: return false
            what = name; tune = kind; named = true
            return true
        }
        if (CARDS.matches(Commands.normalize(text))) return null
        val found = take(BY.matchEntire(what)?.takeIf { !any("(?:the |một )?(?:bài|bài hát|song) .*").matches(what) || any("(?:a |một |some )?(?:bài|bài hát|songs?)(?: nào đó| gì đó)? (?:by|của|from) .*").matches(what) }, Tune.ARTIST) ||
            KINDS.any { (pattern, kind) -> take(pattern.matchEntire(what), kind) } || LAST.any { (pattern, kind) -> take(pattern.matchEntire(what), kind) }
        if (!found) SOUND.matchEntire(what)?.let { m -> named = true; if (!GENRE.matches(m.groupValues[1])) what = m.groupValues[1] else what = what.replace(any("^$FEW"), "") }
        if (tune == Tune.SONG && HOMEWORK.matches(what)) return null
        // "Turn on dark mode in Grab" and "open settings on YouTube" are something else.
        if (strong == null && !named && (on !in setOf(YOUTUBE, APPLE, CIDER) || verb == "open" || verb == "start" || PAGE.matches(what))) return null
        if (strong == null && on == null && (!named || tune == Tune.ALBUM && verb !in setOf("bật", "put on"))) return null
        if (tune == Tune.ALBUM && any("(?:ảnh|hình|photo)s?(?: .*)?").matches(what)) return null
        if (!named) SOME.matchEntire(what)?.let { what = it.groupValues[1] }
        // "Mở Sơn Tùng đi" is an order, and "Chạy Ngay Đi" a song.
        // So a capital, a "ngay" or a single Vietnamese word in front of it keeps it.
        if (tune != Tune.SONG && !any(".* ngay đi").matches(what) && !ONE.matches(what)) what = what.replace(Regex(" (?:đi|luôn)$"), "")
        what = what.trim(' ', '.', ',', '!', '?')
        if (what.isEmpty() || POINTS.matches(what) || LIKE.matches(what) || what.split(' ').size > LONGEST) return null
        // "Play YouTube" and "play Candy Crush" want the app.
        if (!named && on == null) apps.distinct().filter { same(it, what) }.let { if (it.isNotEmpty()) return it.singleOrNull()?.let(Command::OpenApp) }
        return Command.Play(what, tune, on)
    }
}
