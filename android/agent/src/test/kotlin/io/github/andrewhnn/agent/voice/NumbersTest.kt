package io.github.andrewhnn.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class NumbersTest {
    private fun vi(line: String, said: String) = assertEquals(said, Numbers.words(line, true))
    private fun en(line: String, said: String) = assertEquals(said, Numbers.words(line, false))

    @Test fun vietnamese() {
        vi("Lớp Toán bắt đầu lúc 9 giờ 30, học phí 1.250.000 đồng.", "Lớp Toán bắt đầu lúc chín giờ ba mươi, học phí một triệu hai trăm năm mươi nghìn đồng.")
        vi("Còn 35% pin", "Còn ba mươi lăm phần trăm pin")
        vi("Landmark 81", "Landmark tám mươi mốt")
        vi("Trời 21°C, gió 12,5 km/h", "Trời hai mươi mốt độ C, gió mười hai phẩy năm ki lô mét trên giờ")
        vi("105, 1005, 15, 10, 0", "một trăm lẻ năm, một nghìn không trăm lẻ năm, mười lăm, mười, không")
        vi("Giá 45k, 1,5tr hay 30.000đ", "Giá bốn mươi lăm nghìn, một phẩy năm triệu hay ba mươi nghìn đồng")
        vi("Họp lúc 15:05 ngày 25/12/2026", "Họp lúc mười lăm giờ năm ngày hai mươi lăm tháng mười hai năm hai nghìn không trăm hai mươi sáu")
        vi("Lúc 7h, 9h30", "Lúc bảy giờ, chín giờ ba mươi")
        vi("Gọi 0912 345 678", "Gọi không chín một hai ba bốn năm sáu bảy tám")
        vi("Từ 5-10 phút, -3 độ", "Từ năm đến mười phút, âm ba độ")
        vi("2.000.000.000 người", "hai tỷ người")
    }

    @Test fun english() {
        en("The meeting is at 7:45 AM and it is 21°C.", "The meeting is at seven forty-five AM and it is twenty-one degrees Celsius.")
        en("At 7:00, 7:05 pm or 9 a.m.", "At seven o'clock, seven oh five PM or nine a.m.")
        en("It costs $1,250.50, or $5.2M", "It costs one thousand two hundred fifty point five zero dollars, or five point two million dollars")
        en("In 2026, on the 3rd and 25th", "In twenty twenty-six, on the third and twenty-fifth")
        en("Due 25/12/2026", "Due the twenty-fifth of December twenty twenty-six")
        en("Android 17, version 1.6.4, 4G", "Android seventeen, version one point six point four, four G")
        en("It is 1.250.000 or 30.000 VND", "It is one million two hundred fifty thousand or thirty thousand dong")
        en("Open 24/7, 3-5 days", "Open twenty-four seven, three to five days")
        en("Code 007", "Code zero zero seven")
        en("12345678901234567890", "one two three four five six seven eight nine zero one two three four five six seven eight nine zero")
        en("No numbers here", "No numbers here")
    }
}
