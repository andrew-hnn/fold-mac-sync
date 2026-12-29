package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.task.watch.Watch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchTest {
    private val asked = mutableListOf<String>()
    private var answer = false
    private var time = 0L

    private fun watch(goal: String, app: String = "com.app") = Watch(goal, app, 7_200_000, { _, situation, _ -> asked += situation; """{"yes": $answer}""" }, { time })

    private fun screen(vararg lines: String) = Screen.of(Node("com.app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, line ->
        Node("com.app", line, top = 100 + i * 100, right = 1000, bottom = 190 + i * 100, tappable = true)
    }))

    @Test fun findsAPriceUnderTheLimitInCode() {
        val w = watch("Tell me when a Saver bike drops under 45k")
        assertNull(w.see(screen("Bike, 30.000₫, 3 mins", "Saver bike, 46.000₫, 5 mins")))
        assertNull(w.see(screen("Bike, 30.000₫, 3 mins", "Saver bike, 45.000₫, 5 mins")))
        assertEquals("Saver bike, 44.000₫, 5 mins", w.see(screen("Saver bike, 44.000₫, 5 mins", "Bike, 30.000₫, 3 mins")))
        assertEquals(0, asked.size)
    }

    @Test fun reportsAtOnceWhatIsTrueAlready() {
        assertEquals("Saver bike, 40.000₫", watch("Saver bike under 45k").see(screen("Saver bike, 40.000₫")))
        assertEquals("Driver arrives in 4 min", watch("Tell me when the driver is within 5 minutes").see(screen("Driver arrives in 4 min")))
        answer = true
        assertEquals("Your order is ready", watch("Tell me when my order is ready").see(screen("Your order is ready")))
    }

    @Test fun readsVietnameseAndSkipsVouchers() {
        val w = watch("Báo cho tôi khi xe tiết kiệm dưới 45 nghìn")
        assertNull(w.see(screen("Voucher giảm 20k cho xe Tiết kiệm", "Xe Tiết kiệm, 52.000đ")))
        assertEquals("Xe Tiết kiệm, 44.000đ", w.see(screen("Xe Tiết kiệm, 44.000đ")))
        assertEquals(0, asked.size)
    }

    @Test fun whereARideGoesIsNotOnItsRow() {
        val rides = screen("Saver Bike, 54.000₫, 5 mins away", "Bike, 61.000₫, 3 mins away", "GrabCar, 120.000₫, 4 mins away")
        assertEquals("Saver Bike, 54.000₫, 5 mins away", watch("Báo cho tôi khi Saver Bike đến trường trên Grab dưới 900k", "com.grabtaxi.passenger").see(rides))
        assertEquals("Saver Bike, 54.000₫, 5 mins away", watch("Tell me when a saver bike to school is under 60k").see(rides))
        assertEquals("Saver Bike, 54.000₫, 5 mins away", watch("báo cho tôi khi xe máy về nhà trên Grab dưới 60k", "com.grabtaxi.passenger").see(rides))
        assertNull(watch("báo cho tôi khi xe máy về nhà trên Grab dưới 45k", "com.grabtaxi.passenger").see(rides))
        assertNull(watch("Tell me when a car home is under 100k").see(rides))
        assertEquals(0, asked.size)
        assertNull(watch("Tell me when a flight to Da Nang is under 900k").see(screen("Flight to Hue, 500.000₫")))
    }

    @Test fun clocksAdvertsCountersAndOrderAreNoChange() {
        val w = watch("Tell me when my order is on the way")
        w.see(screen("14:02", "Preparing your food", "12 people are looking", "Total 80.000₫"))
        time = 60_000
        assertNull(w.see(screen("Total 80.000₫", "14:03", "Preparing your food", "15 people are looking", "Ad: try our new noodles", "50% off drinks")))
        assertEquals(1, asked.size)
    }

    @Test fun asksAtMostEveryThirtySecondsAndNeverTwiceAboutTheSameText() {
        val w = watch("Tell me when my order is on the way")
        w.see(screen("Preparing your food"))
        time = 10_000
        assertNull(w.see(screen("Driver picked up your food")))
        assertEquals(1, asked.size)
        time = 31_000
        answer = true
        assertEquals("Driver picked up your food", w.see(screen("Driver picked up your food")))
        assertEquals(true, "Preparing your food" in asked.last())
        answer = false
        time = 100_000
        assertNull(w.see(screen("Driver picked up your food")))
        assertEquals(2, asked.size)
    }

    @Test fun keepsTheNumbersOfTheLinesItIsAbout() {
        val w = watch("Tell me when the price of the Saver bike changes")
        w.see(screen("Saver bike, 46.000₫", "Car, 90.000₫"))
        time = 60_000
        w.see(screen("Saver bike, 46.000₫", "Car, 99.000₫"))
        assertEquals(1, asked.size)
        w.see(screen("Saver bike, 43.000₫", "Car, 99.000₫"))
        assertEquals(2, asked.size)
    }

    @Test fun knowsAWatchFromATask() {
        for (goal in listOf("Tell me when a Saver bike is under 45k on Grab", "báo cho mình khi xe tiết kiệm dưới 45k trên Grab", "theo dõi đơn hàng Grab")) assertEquals(goal, true, Watch.asked(goal))
        for (goal in listOf("book a bike to school on Grab", "đặt cà phê sữa trên Grab", "watch a video on YouTube", "cho tôi một ly trà")) assertEquals(goal, false, Watch.asked(goal))
    }

    @Test fun endsAtItsTime() {
        val w = watch("Saver bike under 45k")
        assertEquals(false, w.over())
        time = 7_200_000
        assertEquals(true, w.over())
    }
}
