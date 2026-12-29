package io.github.andrewhnn.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyTest {
    private fun command(text: String) = Reply.parse(text, listOf("Spotify", "Grab"))?.command

    /** On the Fold Gemma E2B heard this right but answered 20 minutes. */
    @Test fun trustsTheWordsOverTheDetails() =
        assertEquals(Command.Timer(4800), command("""{"heard":"hẹn giờ 1 tiếng 20 phút","action":"set_timer","args":{"minutes":20}}"""))

    @Test fun readsDetails() {
        assertEquals(Command.Timer(600), command("""{"heard":"time ten please","action":"set_timer","args":{"minutes":"10"}}"""))
        assertEquals(Command.Timer(600), command("""{"heard":"time ten please","action":"set_timer","args":"10 minutes"}"""))
        assertEquals(Command.OpenApp("Spotify"), command("""```json
            {"heard":"play some Spotify","action":"open_app","args":"spotify"}```"""))
        assertEquals(Command.Alarm(6, 30, tomorrow = true), command("""{"heard":"get me up 6 30 tomorrow","action":"set_alarm","args":{"time":"06:30"}}"""))
        assertEquals(Command.Call("Mom"), command("""{"heard":"get Mom on the phone","action":"call","args":{"name":"Mom"}}"""))
    }

    @Test fun leavesTheRest() {
        assertNull(command("""{"heard":"nhắn cho Minh","action":"send_message","args":{"name":"Minh"}}"""))
        assertNull(command("""{"heard":"...","action":"unknown","args":{}}"""))
        assertNull(Reply.parse("""{"heard":"tìm phở","action":"search","args":"query":"phở"}""", emptyList()))
        assertNull(Reply.parse("no idea", emptyList()))
    }
}
