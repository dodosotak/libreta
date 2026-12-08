package sk.libreta.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ShippingSheetTest {

    /** Rows as the recogniser gives them for the IKEA / No Limit sheet (with leaders and handwritten numbers). */
    private val sheet = listOf(
        "No Limit Logistika s. r. o.",
        "Mlynské nivy 16, 821 09 Bratislava",
        "Nákladný list WY/2195/IKKOS/2026 2026-12-05",
        "Odosielateľ: Hodina nakládky: 7:15",
        "Vodič: Humeňaj Samuel",
        "Tel. Tel.:+421944128261",
        "Číslo zásielky Hodina dodania Mesto",
        "P/15580/LKOS/2026 LCD/498824177 8:00 - 12:00 _ _ _ _ Valalíky",
        "Odosielateľ: IKEA BRATISLAVA Ivanská cesta 18 SK 821 04 BRATISLAVA ID: 68398453 2",
        "Príjemca: Kostolná 133/4 Valaliky SK 04413 Valaliky +421904125881 _ _ _ _ _",
        "Počet položiek: 37 Číslo:1.00 Hmotnosť: 221,32 Objem: 0,54",
        "Poznámky IKEA Curbside",
        "NO,volat hodinu pred dorucenim;Valalíky",
        "P/15553/LKOS/2026 LCD/498646296 8:00 - 16:00 Drnava",
        "Odosielateľ: IKEA BRATISLAVA Ivanská cesta 18 SK 821 04 BRATISLAVA",
        "ID: 68372988 3",
        "Prijemca: Drnava 13 SK 04942 Drnava +421948415171 - - - - - -",
        "Počet položiek: 10 Číslo:1.00 Hmotnosť: 67,16 Objem: 0,18",
        "Poznámky IKEA Curbside ROD 03.12 - 11.12",
        "NO,NA;",
        "P/15263/LKOS/2026 LCD/497297003 8:00 - 16:00 Revúca",
        "Príjemca: J.Bottu 1141/11 SK 05001 Revúca +420736443887",
        "Počet položiek: 34 Číslo:1.00 Hmotnosť: 101,76 Objem: 0,21",
        "P/15557/LKOS/2026 LCD/497693126 8:00 - 12:00 Slanec",
        "Príjemca: Južná 172/37 SK 04417 Slanec",
        "+421949300706",
        "Počet položiek: 5 Číslo:1.00 Hmotnosť: 278,80 Objem: 1,85",
        "Poznámky IKEA Standard",
        "stavba,NA,0,NA;",
    )

    @Test
    fun readsAllShipments() {
        val stops = ShippingSheet.parse(sheet)
        assertEquals(listOf("P/15580/LKOS/2026", "P/15553/LKOS/2026", "P/15263/LKOS/2026", "P/15557/LKOS/2026"), stops.map { it.ref })
    }

    @Test
    fun readsAddressPhoneAndWindow() {
        val first = ShippingSheet.parse(sheet).first()
        assertEquals("Kostolná 133/4", first.street)
        assertEquals("044 13", first.zip)
        assertEquals("Valaliky", first.city)
        assertEquals("+421904125881", first.phone)
        assertEquals("8:00–12:00", first.window)
        assertEquals(8 * 60, first.windowFrom)
        assertEquals(12 * 60, first.windowTo)
        assertEquals(37, first.items)
        assertEquals("221,32", first.weight)
        assertEquals("68398453", first.customerId)
        assertEquals("IKEA Curbside · NO,volat hodinu pred dorucenim;Valalíky", first.notes)
        assertEquals("Kostolná 133/4, 044 13 Valaliky", first.address)
        assertEquals("Valaliky · 8:00–12:00", first.title)
    }

    @Test
    fun handlesOcrVariants() {
        val stops = ShippingSheet.parse(sheet)
        // "Prijemca" without the accent, leaders after the phone.
        assertEquals("Drnava 13", stops[1].street)
        assertEquals("+421948415171", stops[1].phone)
        assertEquals("68372988", stops[1].customerId)
        // A Czech number.
        assertEquals("+420736443887", stops[2].phone)
        assertEquals("J.Bottu 1141/11", stops[2].street)
        // The phone cut off to the next row.
        assertEquals("+421949300706", stops[3].phone)
        assertEquals("Slanec", stops[3].city)
    }

    @Test
    fun keepsShipmentsWithMisreadNumbersOrRecipient() {
        val stops = ShippingSheet.parse(
            listOf(
                // Digits read as letters and a slash as "|".
                "P/1551B|LKOS/2O26 LCD/498501811 8:00 - 16:00 Betliar",
                "Príjemca: Nám.J.Pavlíka 199 SK 04921 Betliar +421904633307",
                "Počet položiek: 52 Číslo:2.00 Hmotnosť: 112,45",
                // The P-number unreadable, the LCD number still there.
                "P/ 15 LKOS LCD/498877395 8:00 - 12:00 Revúca",
                "Pnjemca: Andreja Hlinku 1030/2 SK 05001 Revúca +421903531926",
                // No number row at all: the second recipient starts a shipment of its own.
                "Príjemca: Južná 172/37 SK 04417 Slanec +421949300706",
                // The recipient row unreadable: the town from the number's row.
                "P/15553/LKOS/2026 LCD/498646296 8:00 - 16:00 Drnava",
                "Počet položiek: 10",
            )
        )
        assertEquals(listOf("P/15518/LKOS/2026", "LCD/498877395", "", "P/15553/LKOS/2026"), stops.map { it.ref })
        assertEquals("Nám.J.Pavlíka 199", stops[0].street)
        assertEquals("Andreja Hlinku 1030/2", stops[1].street)
        assertEquals("Južná 172/37", stops[2].street)
        assertEquals("Drnava", stops[3].city)
        assertEquals("", stops[3].street)
    }

    @Test
    fun noShipmentsInOtherText() {
        assertEquals(emptyList<ScannedStop>(), ShippingSheet.parse(listOf("Nákupný zoznam", "mlieko, chlieb")))
    }

    @Test
    fun groupsPiecesOfARowInATiltedPhoto() {
        // The phone number stands apart from the recipient and the photo is turned by ~2°, so it sits 30 px lower.
        val lines = listOf(
            ShippingSheet.OcrLine("Príjemca: Drnava 13 SK 04942 Drnava", 100, 1000, 900, 1040, 2f),
            ShippingSheet.OcrLine("+421948415171", 1000, 1028, 1300, 1068, 2f),
            ShippingSheet.OcrLine("Počet položiek: 10", 100, 1060, 500, 1100, 2f),
        )
        assertEquals(
            listOf("Príjemca: Drnava 13 SK 04942 Drnava +421948415171", "Počet položiek: 10"),
            ShippingSheet.rows(lines),
        )
    }
}
