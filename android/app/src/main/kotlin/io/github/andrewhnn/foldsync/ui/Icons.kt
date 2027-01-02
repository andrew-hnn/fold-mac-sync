package io.github.andrewhnn.foldsync.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Bridge's icons: 24 dp lines, the same hand as the app icon. */
object Icons {
    val Watch = line("M9 7h6a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z", "M9 7l.6-4h4.800L15 7M9 17l.6 4h4.800l.6-4", "M12 10.500v1.700l1.200 1")
    val Headphones = line("M4 15v-3a8 8 0 0 1 16 0v3", "M4 14h2a1.500 1.500 0 0 1 1.500 1.500v3A1.500 1.500 0 0 1 6 20a2 2 0 0 1-2-2z", "M20 14h-2a1.500 1.500 0 0 0-1.500 1.500v3A1.500 1.500 0 0 0 18 20a2 2 0 0 0 2-2z")
    val Laptop = line("M6.500 5h11A1.500 1.500 0 0 1 19 6.500V15H5V6.500A1.500 1.500 0 0 1 6.500 5z", "M2.500 19h19")
    val Tune = line("M4 7h10M18 7h2M4 17h2M10 17h10", "M16 5a2 2 0 1 0 0 4a2 2 0 1 0 0-4z", "M8 15a2 2 0 1 0 0 4a2 2 0 1 0 0-4z")
    val Lock = line("M8 11h8a2.500 2.500 0 0 1 2.500 2.500v4A2.500 2.500 0 0 1 16 20H8a2.500 2.500 0 0 1-2.500-2.500v-4A2.500 2.500 0 0 1 8 11z", "M8 11V8a4 4 0 0 1 8 0v3")
    val Check = line("M5 12.500l4.500 4.500L19 7.500")
    val Next = line("M9 5l7 7-7 7")
    val Clipboard = line("M9 5H7.500A1.500 1.500 0 0 0 6 6.500v12A1.500 1.500 0 0 0 7.500 20h9a1.500 1.500 0 0 0 1.500-1.500v-12A1.500 1.500 0 0 0 16.500 5H15", "M10 3.500h4a1 1 0 0 1 1 1V7H9V4.500a1 1 0 0 1 1-1z", "M9.500 13.500h5M12.500 11l2.500 2.500-2.500 2.500")
    val Display = line("M5 4.500h14A1.500 1.500 0 0 1 20.500 6v9a1.500 1.500 0 0 1-1.500 1.500H5A1.500 1.500 0 0 1 3.500 15V6A1.500 1.500 0 0 1 5 4.500z", "M9 20h6M12 16.500V20", "M12 8v5M9.500 10.500h5")
    val Phone = line("M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M11 18h2")
    val AirPlay = line("M7 16.500H5.500A1.500 1.500 0 0 1 4 15V6.500A1.500 1.500 0 0 1 5.500 5h13A1.500 1.500 0 0 1 20 6.500V15a1.500 1.500 0 0 1-1.500 1.500H17", "M12 14l4.500 5.500h-9z")
    val Stop = line("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M9.500 9.500h5v5h-5z")
    val Bell = line("M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15z", "M10 20.500h4")
    val BellOff = line("M6 16.500V11a6 6 0 0 1 1-3.300M10 5.400A6 6 0 0 1 18 11v4M16 18H4.500L6 16.500", "M10 20.500h4", "M4 4l16 16")
    val Call = line("M6.500 4h3l1.500 4-2 1.500a11 11 0 0 0 5.500 5.500l1.500-2 4 1.500v3A2.500 2.500 0 0 1 17.500 20 13.500 13.500 0 0 1 4 6.500 2.500 2.500 0 0 1 6.500 4z")
    val Sync = line("M5 11a7 7 0 0 1 12-4l2 2M19 4.500V9h-4.500", "M19 13a7 7 0 0 1-12 4l-2-2M5 19.500V15h4.500")
    val Battery = line("M9 6h6a1.500 1.500 0 0 1 1.500 1.500v11A1.500 1.500 0 0 1 15 20H9a1.500 1.500 0 0 1-1.500-1.500v-11A1.500 1.500 0 0 1 9 6z", "M10.500 3.500h3", "M10.500 16h3")
    val Bluetooth = line("M7.500 8l9 8-4.500 4V4l4.500 4-9 8")
    val Key = line("M8 11.500a3.500 3.500 0 1 0 0 7a3.500 3.500 0 1 0 0-7z", "M10.500 12.500L19 4M15.500 7.500l2.500 2.500")
    val Pin = line("M12 20v-5M8 15h8l-1.500-3V6H16V4H8v2h1.500v6z")
    val Tile = line("M5.500 4h4A1.500 1.500 0 0 1 11 5.500v4A1.500 1.500 0 0 1 9.500 11h-4A1.500 1.500 0 0 1 4 9.500v-4A1.500 1.500 0 0 1 5.500 4z", "M14.500 13h4a1.500 1.500 0 0 1 1.500 1.500v4a1.500 1.500 0 0 1-1.500 1.500h-4a1.500 1.500 0 0 1-1.500-1.500v-4a1.500 1.500 0 0 1 1.500-1.500z", "M16.500 4.500v5M14 7h5M4.500 16.500h6")
    val Ear = line("M7 9.500a5 5 0 0 1 10 0c0 3-3 4-3 7a3 3 0 0 1-5.500 1.500", "M10 9.500a2 2 0 0 1 4 0c0 1.500-1.500 1.800-1.500 3")
    val Page = line("M7.500 4h9A1.500 1.500 0 0 1 18 5.500v13a1.500 1.500 0 0 1-1.500 1.500h-9A1.500 1.500 0 0 1 6 18.500v-13A1.500 1.500 0 0 1 7.500 4z", "M9 8.500h6M9 12h6M9 15.500h3")
    /** Noise control: nothing, a wall around you, and the world coming in. */
    val NoiseOff = line("M12 8a2.500 2.500 0 1 0 0 5a2.500 2.500 0 1 0 0-5z", "M7 19a5 5 0 0 1 10 0", "M4.500 4.500l15 15")
    val NoiseCancel = line("M12 9a2.500 2.500 0 1 0 0 5a2.500 2.500 0 1 0 0-5z", "M8 19a4 4 0 0 1 8 0", "M4.500 17a9 9 0 1 1 15 0")
    val NoiseLet = line("M12 9a2.500 2.500 0 1 0 0 5a2.500 2.500 0 1 0 0-5z", "M8 19a4 4 0 0 1 8 0", "M12 3v.1M6.500 5v.1M17.500 5v.1M3.500 10v.1M20.500 10v.1M4 15.500v.1M20 15.500v.1")

    private fun line(vararg paths: String) = ImageVector.Builder("line", 24.dp, 24.dp, 24f, 24f).apply {
        for (p in paths) addPath(
            addPathNodes(p), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }.build()
}
