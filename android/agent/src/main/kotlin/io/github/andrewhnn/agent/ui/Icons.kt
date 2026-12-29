package io.github.andrewhnn.agent.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Agent's icons: 24 dp lines, and [Pointer], the arrow from the app icon that marks what Agent does. */
object Icons {
    val Mic = line("M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3z", "M5 11a7 7 0 0 0 14 0M12 18v3")
    val Check = line("M5 12.5l4.5 4.5L19 7.5")
    val Close = line("M6 6l12 12M18 6L6 18")
    val Back = line("M15 5l-7 7 7 7")
    val Next = line("M9 5l7 7-7 7")
    val Person = line("M12 4a4 4 0 1 0 0 8a4 4 0 1 0 0-8z", "M4 21a8 8 0 0 1 16 0")
    val Setup = line("M4 7h10M18 7h2M4 17h2M10 17h10", "M16 5a2 2 0 1 0 0 4a2 2 0 1 0 0-4z", "M8 15a2 2 0 1 0 0 4a2 2 0 1 0 0-4z")
    val Cloud = line("M7 18a4 4 0 0 1-.5-8A6 6 0 0 1 18 9.500 4.300 4.300 0 0 1 17.500 18z")
    /** A globe. */
    val Web = line("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M3 12h18M12 3c-5 5-5 13 0 18c5-5 5-13 0-18z")
    val Eye = line("M2.500 12s3.500-6.500 9.500-6.500 9.500 6.500 9.500 6.500-3.500 6.500-9.500 6.500S2.500 12 2.500 12z", "M12 9.200a2.800 2.800 0 1 0 0 5.600a2.800 2.800 0 1 0 0-5.600z")
    val Stop = line("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M9.500 9.500h5v5h-5z")
    /** A clock with an arrow back. */
    val Recall = line("M4 12a8 8 0 1 0 2.500-5.800L4 8.500M4 4v4.500h4.500", "M12 8v4.500l3 2")
    val Chat = line("M5 5h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-7l-5 4v-4H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z")
    val Phone = line("M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M11 18h2")
    val Send = line("M12 19V5M6 11l6-6 6 6")
    val New = line("M12 5v14M5 12h14")
    val List = line("M4 7h16M4 12h11M4 17h14")
    val Lock = line("M8 11h8a3 3 0 0 1 3 3v3a3 3 0 0 1-3 3H8a3 3 0 0 1-3-3v-3a3 3 0 0 1 3-3z", "M8 11V8a4 4 0 0 1 8 0v3")
    /** The way out to a page of its own. */
    val Whole = line("M9 5H7a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-2M13 5h6v6M19 5l-8 8")
    /** An app that Agent works in. */
    val App = line("M9 4h6a5 5 0 0 1 5 5v6a5 5 0 0 1-5 5H9a5 5 0 0 1-5-5V9a5 5 0 0 1 5-5z", "M9 12h6M12 9v6")
    /** A phone with its side key. */
    val Side = line("M8 3h6a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M20 8v5")
    val Text = line("M5 6h14M12 6v13")
    val Plug = line("M9 3v5M15 3v5M6 8h12v3a6 6 0 0 1-12 0zM12 17v4")
    val Calendar = line("M7 5h10a3 3 0 0 1 3 3v9a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V8a3 3 0 0 1 3-3z", "M4 10h16M8 3v4M16 3v4")
    val Bike = line("M6 12.500a3.500 3.500 0 1 0 0 7a3.500 3.500 0 1 0 0-7z", "M18 12.500a3.500 3.500 0 1 0 0 7a3.500 3.500 0 1 0 0-7z", "M6 16l4-7h5l3 7M14 5h2l1 4")
    val Bin = line("M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13")
    val Hide = line("M4 4l16 16M9.500 5.500A10 10 0 0 1 12 5c6 0 9.500 7 9.500 7a16 16 0 0 1-3 3.800M6 7.500A16 16 0 0 0 2.500 12S6 19 12 19a9 9 0 0 0 4-1")
    val Alert = line("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M12 7.500v5M12 16.200v.1")

    val Pointer = ImageVector.Builder("pointer", 24.dp, 24.dp, 34f, 34f).addPath(
        addPathNodes("M4 6.500Q3 3 6.500 4.200L28 12.500Q31 14 28 15.700L19.500 19.500L15.700 28Q14 31 12.500 28Z"), fill = SolidColor(Color.Black),
    ).build()

    private fun line(vararg paths: String) = ImageVector.Builder("line", 24.dp, 24.dp, 24f, 24f).apply {
        for (p in paths) addPath(addPathNodes(p), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()
}
