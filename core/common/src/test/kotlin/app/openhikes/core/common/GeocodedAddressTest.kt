package app.openhikes.core.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The addresses are public buildings', and unless a test says otherwise, field for field what
 * Google's geocoder answered for them on 2026-12-25.
 */
class GeocodedAddressTest {
    private val german = GeocodedAddress(
        featureName = "7",
        street = "Hanielstraße",
        houseNumber = "7",
        town = "Berchtesgaden",
        region = "Bayern",
        postalCode = "83471",
        addressLine = "Hanielstraße 7, 83471 Berchtesgaden, Germany"
    )
    private val hungarian = GeocodedAddress(
        featureName = "14-16",
        street = "Múzeum körút",
        houseNumber = "14-16",
        town = "Budapest",
        postalCode = "1088",
        addressLine = "Budapest, Múzeum krt. 14-16, 1088 Hungary"
    )
    private val american = GeocodedAddress(
        featureName = "1071",
        street = "5th Avenue",
        houseNumber = "1071",
        town = "New York",
        region = "New York",
        postalCode = "10128",
        addressLine = "1071 5th Ave, New York, NY 10128, USA"
    )

    @Test
    fun theNumberStandsWhereTheCountryPutsIt() {
        assertThat(german.name()).isEqualTo("Hanielstraße 7")
        assertThat(hungarian.name()).isEqualTo("Múzeum körút 14-16")
        assertThat(american.name()).isEqualTo("1071 5th Avenue")

        assertThat(german.nameWithTown()).isEqualTo("Hanielstraße 7, Berchtesgaden")
        assertThat(hungarian.nameWithTown()).isEqualTo("Múzeum körút 14-16, Budapest")
        assertThat(american.nameWithTown()).isEqualTo("1071 5th Avenue, New York")
    }

    @Test
    fun aStreetTheLineShortensOrSetsOffWithACommaIsStillFound() {
        val expected = mapOf(
            address("Via Brera", "28", "Via Brera, 28, 20121 Milano MI, Italy") to "Via Brera, 28",
            address("Paseo del Prado", "8", "P.º del Prado, 8, Centro, 28014 Madrid, Spain") to "Paseo del Prado, 8",
            address("Krupówki", "10", "Krupówki 10, 34-500 Zakopane, Poland") to "Krupówki 10",
            address("Place de l'Église", "38", "38 Pl. de l'Église, 74400 Chamonix-Mont-Blanc, France") to
                "38 Place de l'Église",
            address("Downing Street", "10", "10 Downing St, London SW1A 2AA, UK") to "10 Downing Street",
            address("Rathausplatz", "1", "Rathauspl. 1, 83471 Berchtesgaden-Anzenbach, Germany") to "Rathausplatz 1",
            address("Avenida Paulista", "1578", "Av. Paulista, 1578 - Bela Vista, São Paulo - SP, 01310-200, Brazil") to
                "Avenida Paulista, 1578",
            address("Ayasofya Meydanı", "1", "Sultan Ahmet, Ayasofya Meydanı No:1, 34122 Fatih/İstanbul, Türkiye") to
                "Ayasofya Meydanı No:1",
            address("вулиця Хрещатик", "36", "вулиця Хрещатик, 36, Київ, Україна, 01044") to "вулиця Хрещатик, 36"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aNumberWithALetterARangeOrAStaircaseIsKeptWhole() {
        val expected = mapOf(
            address("Baker Street", "221B", "221B Baker St, London W1U 6QQ, UK") to "221B Baker Street",
            address("Kildare Street", "7-8", "7-8, 7-8 Kildare St, Dublin 2, D02 P638, Ireland") to
                "7-8 Kildare Street",
            address("Városház utca", "9 11", "Budapest, Városház u. 9 11, 1052 Hungary") to "Városház utca 9 11",
            address("Calle 28", "# 13A-15", "Cl. 28 # 13A-15, Santa Fé, Bogotá, D.C., Colombia") to
                "Calle 28 # 13A-15",
            // The feature is the staircase here: “5”.
            address("Museumsplatz", "1", "Museumsplatz 1/5, 1070 Wien, Austria", feature = "5") to "Museumsplatz 1/5",
            // Czech and Slovak houses have two numbers, of which the geocoder may give the second alone.
            address("Dominikánské náměstí", "1", "Dominikánské nám. 196/1, 601 67 Brno-střed, Česko") to
                "Dominikánské náměstí 196/1",
            // Made up: other ways to write a number that Google's answers did not show.
            address("Museumstraße", "12a", "Museumstraße 12 a, 83471 Berchtesgaden") to "Museumstraße 12 a",
            address("Museumstraße", "12–14", "Museumstraße 12–14, 83471 Berchtesgaden") to "Museumstraße 12–14",
            address("Museumstraße", "12/B", "Museumstraße 12/B, 83471 Berchtesgaden") to "Museumstraße 12/B",
            address("Fő utca", "12", "Budapest, Fő u. 12., 1011 Hungary") to "Fő utca 12.",
            address("Main Street", "12½", "12½ Main St, Anytown, USA") to "12½ Main Street",
            address("Museumstraße", "12²", "Museumstraße 12², 83471 Berchtesgaden") to "Museumstraße 12²",
            address("Rua do Museu", "５", "Rua do Museu, nº 5, 1000-001 Lisboa, Portugal") to "Rua do Museu, nº 5"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aNumberInTheStreetsOwnNameIsNotTakenForTheHouses() {
        val expected = mapOf(
            address("Straße des 17. Juni", "135", "Str. des 17. Juni 135, 10623 Berlin, Germany") to
                "Straße des 17. Juni 135",
            address("Avenida 9 de Julio", "1925", "Av. 9 de Julio 1925, C1073ABA Buenos Aires, Argentina") to
                "Avenida 9 de Julio 1925",
            address("C 5", "2", "C 5 2, 68159 Mannheim, Germany") to "C 5 2",
            address("E5", "228", "E5 228, 68159 Mannheim-Quadrate, Germany") to "E5 228",
            // Made up: the house has the number that is in the street's name.
            address("Straße des 17. Juni", "17", "Str. des 17. Juni 17, 10623 Berlin, Germany") to
                "Straße des 17. Juni 17",
            address("5th Avenue", "5", "5 5th Ave, New York, NY 10003, USA") to "5 5th Avenue"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aPostcodeIsNotTakenForTheHousesNumber() {
        val expected = mapOf(
            // Made up: a line without the number, and a town that begins as the street does.
            address("Poznańska", "60", "60-848 Poznań, Poland").copy(postalCode = "60-848") to "Poznańska",
            // The house has the number of the postcode.
            address("Strada Minert", "39046", "Str. Minert, 39046, 39046 Ortisei BZ, Italia")
                .copy(postalCode = "39046") to "Strada Minert, 39046",
            address("Kleine Scheidegg", "3823", "Kleine Scheidegg 3823, 3823 Lauterbrunnen, Switzerland")
                .copy(postalCode = "3823") to "Kleine Scheidegg 3823"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aBuildingNamedAfterItsStreetDoesNotTakeTheNumber() {
        val expected = mapOf(
            address(
                "Rockefeller Plaza",
                "30",
                "Rockefeller Plaza, 30 Rockefeller Plaza, New York, NY 10112, USA",
                feature = "Rockefeller Plaza"
            ) to "30 Rockefeller Plaza",
            // Made up: Google gives this house without the building's name in front.
            address("Wall Street", "1", "One Wall Street, 1 Wall St, New York, NY 10005, USA") to "1 Wall Street",
            // Made up: no postcode parts the number from a town that begins as the street does.
            address("Krakowska", "31", "Krakowska 31, Kraków, Poland") to "Krakowska 31"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aStreetWithoutANumberIsItsOwnName() {
        val street = american.copy(
            featureName = "5th Avenue",
            houseNumber = null,
            addressLine = "5th Ave, New York, NY, USA"
        )

        assertThat(street.name()).isEqualTo("5th Avenue")
        assertThat(street.nameWithTown()).isEqualTo("5th Avenue, New York")
        assertThat(address("Straße des 17. Juni", null, "Str. des 17. Juni, Berlin", "Straße des 17. Juni").name())
            .isEqualTo("Straße des 17. Juni")
    }

    @Test
    fun theStreetStandsAloneWhereTheLineTellsNoOrder() {
        assertThat(german.copy(addressLine = null).name()).isEqualTo("Hanielstraße")
        assertThat(german.copy(addressLine = "83471 Berchtesgaden, Germany").name()).isEqualTo("Hanielstraße")
        // In Chinese the number runs into the street's name and has a word of its own behind it.
        assertThat(address("至善路二段", "221", "111台灣臺北市士林區至善路二段221號").nameWithTown()).isEqualTo("至善路二段")
    }

    @Test
    fun aNameThatIsNoNumberStays() {
        val statue = hungarian.copy(
            featureName = "Arany János szobor",
            addressLine = "Budapest, Arany János szobor, Múzeum krt. 14-16, 1088 Hungary"
        )
        val hut = GeocodedAddress(
            featureName = "Kehlsteinhaus",
            town = "Berchtesgaden",
            region = "Bayern",
            postalCode = "83471",
            addressLine = "Kehlsteinhaus, 83471 Berchtesgaden, Germany"
        )
        val summit = GeocodedAddress(featureName = "Zugspitze", addressLine = "Zugspitze")
        val numbered = listOf(
            address("信義路五段", "7", "Taipei 101, No. 7信義路五段西村里信義區臺北市台灣 110", feature = "Taipei 101"),
            address("Old Broad Street", "25", "Tower 42, 25 Old Broad St, London EC2N 1HN, UK", feature = "Tower 42"),
            address("11th Avenue", "25", "Pier 57, 25 11th Ave, New York, NY 10011, USA", feature = "Pier 57"),
            address(
                "Innsbrucker Bundesstraße",
                "105",
                "Terminal 1, Innsbrucker Bundesstraße 105, 5020 Salzburg, Österreich",
                feature = "Terminal 1"
            )
        )

        assertThat(statue.name()).isEqualTo("Arany János szobor")
        assertThat(statue.nameWithTown()).isEqualTo("Arany János szobor, Budapest")
        assertThat(hut.nameWithTown()).isEqualTo("Kehlsteinhaus, Berchtesgaden")
        assertThat(summit.nameWithTown()).isEqualTo("Zugspitze")
        assertThat(numbered.map { it.name() }).isEqualTo(listOf("Taipei 101", "Tower 42", "Pier 57", "Terminal 1"))
        // Made up: a geocoder that names the building beside its bare postal address.
        assertThat(german.copy(featureName = "Haus der Berge").name()).isEqualTo("Haus der Berge")
    }

    @Test
    fun aSuiteOrAFloorIsNoNameForTheBuilding() {
        val expected = mapOf(
            address("5th Avenue South", "700", "700 5th Ave S #100, Seattle, WA 98104, USA", feature = "100") to
                "700 5th Avenue South",
            address("5th Avenue South", "700", "700 5th Ave S a, Seattle, WA 98104, USA", feature = "a") to
                "700 5th Avenue South",
            address("Wall Street", "48", "48 Wall St 11th floor, New York, NY 10005, USA", feature = "11th floor") to
                "48 Wall Street",
            address(
                "Rue de Rivoli",
                "99",
                "Westfield Carrousel Louvre, 99 Rue de Rivoli Ét 0, 75001 Paris, France",
                feature = "Étage 0"
            ) to "99 Rue de Rivoli",
            address(
                "Pershing Drive",
                "1504",
                "1504 Pershing Dr Apt E, San Francisco, CA 94129, USA",
                feature = "Apartment E"
            ) to "1504 Pershing Drive"
        )

        assertThat(expected.keys.associateWith { it.name() }).isEqualTo(expected)
    }

    @Test
    fun aHouseInAVillageWithoutStreetNamesGoesByTheVillage() {
        val harrachov = GeocodedAddress(
            featureName = "213",
            town = "Harrachov",
            postalCode = "512 46",
            addressLine = "Harrachov 213, 512 46 Harrachov, Czechia"
        )
        val strbskePleso = GeocodedAddress(
            featureName = "4033",
            town = "Vysoké Tatry",
            postalCode = "059 38",
            addressLine = "Štrbské Pleso 4033, 059 38 Vysoké Tatry, Slovakia"
        )

        assertThat(harrachov.name()).isEqualTo("Harrachov 213")
        assertThat(harrachov.nameWithTown()).isEqualTo("Harrachov 213")
        assertThat(strbskePleso.nameWithTown()).isEqualTo("Štrbské Pleso 4033, Vysoké Tatry")
        // Made up: with the marks for a house's and for a cabin's number.
        assertThat(harrachov.copy(addressLine = "Harrachov č. p. 213, 512 46 Harrachov").nameWithTown())
            .isEqualTo("Harrachov č. p. 213")
        assertThat(harrachov.copy(addressLine = "Harrachov č.ev. 213, 512 46 Harrachov").nameWithTown())
            .isEqualTo("Harrachov č.ev. 213")
        // A phone in Japanese is told the number in full-width digits, and the line in plain ones.
        assertThat(strbskePleso.copy(featureName = "４０３３").name()).isEqualTo("Štrbské Pleso 4033")
    }

    @Test
    fun theTownIsSaidOnceOnlyWhereItIsTheVillageOfTheHouse() {
        val malaUpa = GeocodedAddress(
            featureName = "136",
            town = "Malá Úpa",
            postalCode = "542 27",
            addressLine = "Horní Malá Úpa 136, 542 27 Malá Úpa-Pec pod Sněžkou 1, Česko"
        )
        // Here the geocoder gives the village as the street too.
        val koetschach = address("Kötschach", "390", "Kötschach 390, 9640 Kötschach, Austria")
            .copy(town = "Kötschach", postalCode = "9640")
        val station = address(
            "Bayerstraße",
            "10A",
            "München Hauptbahnhof, Bayerstraße 10A, 80335 München, Deutschland",
            feature = "München Hauptbahnhof"
        ).copy(town = "München", postalCode = "80335")

        assertThat(malaUpa.nameWithTown()).isEqualTo("Horní Malá Úpa 136, Malá Úpa")
        // Made up: a town that is only the first letters of the village's name.
        assertThat(malaUpa.copy(town = "Horn").nameWithTown()).isEqualTo("Horní Malá Úpa 136, Horn")
        assertThat(koetschach.nameWithTown()).isEqualTo("Kötschach 390")
        assertThat(station.nameWithTown()).isEqualTo("München Hauptbahnhof, München")
        assertThat(station.copy(street = null, houseNumber = null).nameWithTown())
            .isEqualTo("München Hauptbahnhof, München")
    }

    @Test
    fun aNumberWithNothingToPutItToIsNoName() {
        val tokyo = GeocodedAddress(
            featureName = "４８８",
            town = "京都市",
            postalCode = "604-0925",
            addressLine = "日本、〒604-0925 京都府京都市中京区寺町通御池上る上本能寺前町４８８"
        )

        assertThat(tokyo.name()).isNull()
        assertThat(tokyo.nameWithTown()).isNull()
        assertThat(german.copy(street = null, addressLine = "7, 83471 Berchtesgaden").name()).isNull()
        assertThat(GeocodedAddress().name()).isNull()
    }

    @Test
    fun anAreaIsNoNameForASpotInIt() {
        val area = GeocodedAddress(
            featureName = "83471",
            town = "Berchtesgaden",
            region = "Bayern",
            postalCode = "83471",
            addressLine = "83471 Berchtesgaden, Germany"
        )

        assertThat(area.nameWithTown()).isNull()
        assertThat(area.copy(featureName = "Berchtesgaden").nameWithTown()).isNull()
        assertThat(area.copy(featureName = "Bayern").nameWithTown()).isNull()
        // Searched for, it is the place itself.
        assertThat(area.name()).isEqualTo("83471")
        // A street in it still names the spot.
        assertThat(german.copy(featureName = "Berchtesgaden").nameWithTown())
            .isEqualTo("Hanielstraße 7, Berchtesgaden")
    }

    @Test
    fun aNameKeepsTheBoundsOfATitle() {
        val long = german.copy(street = "Straße".repeat(100), houseNumber = null, featureName = null)

        assertThat(long.name()).hasLength(HikeTitle.MAXIMUM_CHARACTERS)
        assertThat(long.nameWithTown()).hasLength(HikeTitle.MAXIMUM_CHARACTERS)
    }

    private fun address(street: String, number: String?, line: String, feature: String? = number) =
        GeocodedAddress(featureName = feature, street = street, houseNumber = number, addressLine = line)
}
