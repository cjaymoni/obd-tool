package com.obdreader.app

/**
 * Makes and their common models for the add / edit car pickers. Built in rather than fetched: the
 * form is often filled in the car, offline or on the adapter's Wi-Fi. Not complete on purpose:
 * anything missing can be typed in the picker.
 */
object CarModels {
    private val MODELS: Map<String, List<String>> = mapOf(
        "Acura" to listOf("ILX", "Integra", "MDX", "RDX", "RSX", "TL", "TLX", "TSX"),
        "Alfa Romeo" to listOf("147", "156", "159", "Giulia", "Giulietta", "MiTo", "Stelvio", "Tonale"),
        "Audi" to listOf("A1", "A3", "A4", "A5", "A6", "A7", "A8", "Q2", "Q3", "Q5", "Q7", "Q8", "TT", "e-tron"),
        "Bajaj" to listOf("Boxer", "CT 100", "Discover", "Pulsar", "RE (three-wheeler)"),
        "BMW" to listOf("1 Series", "2 Series", "3 Series", "4 Series", "5 Series", "6 Series", "7 Series",
            "X1", "X2", "X3", "X4", "X5", "X6", "X7", "Z4", "i3"),
        "Buick" to listOf("Enclave", "Encore", "Envision", "LaCrosse", "Lucerne", "Regal", "Verano"),
        "BYD" to listOf("Atto 3", "Dolphin", "F3", "Han", "Seal", "Song", "Tang"),
        "Cadillac" to listOf("ATS", "CT4", "CT5", "CTS", "Escalade", "SRX", "XT4", "XT5", "XT6"),
        "Changan" to listOf("Alsvin", "CS15", "CS35", "CS55", "CS75", "CS95", "Eado"),
        "Chery" to listOf("Arrizo 5", "QQ", "Tiggo 2", "Tiggo 4", "Tiggo 7", "Tiggo 8"),
        "Chevrolet" to listOf("Aveo", "Camaro", "Captiva", "Colorado", "Cruze", "Equinox", "Express", "Impala",
            "Malibu", "Silverado", "Sonic", "Spark", "Suburban", "Tahoe", "Trailblazer", "Traverse", "Trax"),
        "Chrysler" to listOf("200", "300", "Pacifica", "PT Cruiser", "Sebring", "Town & Country", "Voyager"),
        "Citroën" to listOf("Berlingo", "C1", "C3", "C3 Aircross", "C4", "C5", "C5 Aircross", "Xsara Picasso"),
        "Dacia" to listOf("Duster", "Logan", "Sandero", "Jogger", "Spring"),
        "Daewoo" to listOf("Lacetti", "Lanos", "Matiz", "Nexia", "Nubira"),
        "Daihatsu" to listOf("Charade", "Cuore", "Mira", "Rocky", "Sirion", "Terios"),
        "Dodge" to listOf("Caliber", "Caravan", "Challenger", "Charger", "Dakota", "Durango", "Grand Caravan",
            "Journey", "Neon", "Nitro", "Ram"),
        "Ducati" to listOf("Monster", "Multistrada", "Panigale", "Scrambler"),
        "Fiat" to listOf("500", "500X", "Doblo", "Ducato", "Grande Punto", "Panda", "Punto", "Tipo"),
        "Ford" to listOf("EcoSport", "Edge", "Escape", "Everest", "Expedition", "Explorer", "F-150", "F-250",
            "Fiesta", "Focus", "Fusion", "Galaxy", "Ka", "Kuga", "Mondeo", "Mustang", "Ranger", "S-Max", "Transit"),
        "Geely" to listOf("Coolray", "Emgrand", "Okavango", "Tugella"),
        "Genesis" to listOf("G70", "G80", "G90", "GV70", "GV80"),
        "GMC" to listOf("Acadia", "Canyon", "Savana", "Sierra", "Terrain", "Yukon"),
        "Great Wall" to listOf("Poer", "Steed", "Wingle"),
        "Harley-Davidson" to listOf("Fat Boy", "Road King", "Sportster", "Street Glide"),
        "Haval" to listOf("H2", "H6", "H9", "Jolion"),
        "Honda" to listOf("Accord", "City", "Civic", "CR-V", "Element", "Fit", "HR-V", "Insight", "Jazz",
            "Odyssey", "Pilot", "Ridgeline", "Stream"),
        "Hyundai" to listOf("Accent", "Creta", "Elantra", "Getz", "Grand i10", "H-1", "i10", "i20", "i30",
            "Ioniq", "Kona", "Palisade", "Santa Fe", "Sonata", "Tucson", "Venue"),
        "Infiniti" to listOf("EX35", "FX35", "G35", "G37", "Q50", "Q60", "QX50", "QX56", "QX60", "QX80"),
        "Isuzu" to listOf("D-Max", "MU-X", "NPR", "Trooper"),
        "Jaguar" to listOf("E-Pace", "F-Pace", "F-Type", "XE", "XF", "XJ"),
        "Jeep" to listOf("Cherokee", "Commander", "Compass", "Gladiator", "Grand Cherokee", "Liberty",
            "Patriot", "Renegade", "Wrangler"),
        "Kawasaki" to listOf("Ninja", "Versys", "Vulcan", "Z650", "Z900"),
        "Kia" to listOf("Carens", "Carnival", "Cerato", "Forte", "Niro", "Optima", "Picanto", "Rio", "Seltos",
            "Sorento", "Soul", "Sportage", "Stinger"),
        "KTM" to listOf("Duke", "Adventure", "RC"),
        "Land Rover" to listOf("Defender", "Discovery", "Discovery Sport", "Freelander", "Range Rover",
            "Range Rover Evoque", "Range Rover Sport", "Range Rover Velar"),
        "Lexus" to listOf("CT", "ES", "GS", "GX", "IS", "LS", "LX", "NX", "RX", "UX"),
        "Lincoln" to listOf("Aviator", "Continental", "MKC", "MKX", "MKZ", "Navigator", "Nautilus", "Town Car"),
        "Mahindra" to listOf("Bolero", "Pik Up", "Scorpio", "Thar", "XUV300", "XUV500", "XUV700"),
        "Mazda" to listOf("2", "3", "5", "6", "BT-50", "CX-3", "CX-30", "CX-5", "CX-7", "CX-9", "MX-5",
            "Premacy", "Tribute"),
        "Mercedes-Benz" to listOf("A-Class", "B-Class", "C-Class", "CLA", "CLS", "E-Class", "G-Class", "GLA",
            "GLB", "GLC", "GLE", "GLS", "ML", "S-Class", "Sprinter", "Vito"),
        "MG" to listOf("3", "5", "HS", "MG4", "RX5", "ZS"),
        "Mini" to listOf("Clubman", "Cooper", "Countryman", "Paceman"),
        "Mitsubishi" to listOf("ASX", "Eclipse Cross", "Galant", "L200", "Lancer", "Mirage", "Montero",
            "Outlander", "Pajero", "Pajero Sport", "Triton"),
        "Nissan" to listOf("Almera", "Altima", "Frontier", "Juke", "Kicks", "Leaf", "Maxima", "Micra", "Murano",
            "Navara", "Note", "Pathfinder", "Patrol", "Qashqai", "Rogue", "Sentra", "Sunny", "Tiida", "Versa", "X-Trail"),
        "Opel" to listOf("Astra", "Corsa", "Crossland", "Grandland", "Insignia", "Meriva", "Mokka", "Vectra", "Zafira"),
        "Peugeot" to listOf("106", "206", "207", "208", "306", "307", "308", "406", "407", "508", "2008", "3008",
            "5008", "Partner"),
        "Porsche" to listOf("911", "Boxster", "Cayenne", "Cayman", "Macan", "Panamera", "Taycan"),
        "Ram" to listOf("1500", "2500", "3500", "ProMaster"),
        "Renault" to listOf("Captur", "Clio", "Duster", "Kadjar", "Kangoo", "Koleos", "Laguna", "Logan",
            "Megane", "Scenic", "Symbol", "Twingo"),
        "Royal Enfield" to listOf("Bullet", "Classic", "Himalayan", "Interceptor", "Meteor"),
        "SEAT" to listOf("Arona", "Ateca", "Ibiza", "Leon", "Tarraco"),
        "Škoda" to listOf("Fabia", "Kamiq", "Karoq", "Kodiaq", "Octavia", "Rapid", "Scala", "Superb"),
        "SsangYong" to listOf("Actyon", "Korando", "Musso", "Rexton", "Tivoli"),
        "Subaru" to listOf("BRZ", "Crosstrek", "Forester", "Impreza", "Legacy", "Outback", "WRX", "XV"),
        "Suzuki" to listOf("Alto", "Baleno", "Celerio", "Dzire", "Ertiga", "Grand Vitara", "Ignis", "Jimny",
            "S-Presso", "Swift", "SX4", "Vitara"),
        "Tata" to listOf("Indica", "Nexon", "Punch", "Safari", "Tiago", "Xenon"),
        "Toyota" to listOf("4Runner", "Avalon", "Avensis", "Aygo", "C-HR", "Camry", "Corolla", "Corolla Cross",
            "Fortuner", "Highlander", "Hiace", "Hilux", "Land Cruiser", "Land Cruiser Prado", "Matrix", "Prius",
            "RAV4", "Rush", "Sequoia", "Sienna", "Tacoma", "Tundra", "Venza", "Vitz", "Yaris"),
        "TVS" to listOf("Apache", "Jupiter", "King (three-wheeler)", "Star"),
        "Vauxhall" to listOf("Astra", "Corsa", "Crossland", "Grandland", "Insignia", "Mokka", "Zafira"),
        "Volkswagen" to listOf("Amarok", "Arteon", "Beetle", "Caddy", "Golf", "Jetta", "Passat", "Polo",
            "T-Cross", "T-Roc", "Tiguan", "Touareg", "Touran", "Transporter", "Up"),
        "Volvo" to listOf("S40", "S60", "S80", "S90", "V40", "V60", "V70", "XC40", "XC60", "XC70", "XC90"),
        "Yamaha" to listOf("Crux", "FZ", "MT-07", "MT-09", "NMAX", "R1", "R15", "YBR 125"),
    )

    /** Every make, A to Z (accents ignored, so Škoda sits with the S's). */
    val makes: List<String> = MODELS.keys.sortedBy { fold(it) }

    /** The make as the list spells it ("toyota" → "Toyota"), or null when it isn't in the list. */
    fun known(make: String): String? = makes.firstOrNull { fold(it) == fold(make) }

    /** The make's models A to Z; empty for a make that isn't in the list. */
    fun models(make: String): List<String> = known(make)?.let { MODELS.getValue(it) }.orEmpty().sortedBy { fold(it) }

    /** Makes named in a label like the VIN's "Toyota/Lexus" or "GM (Chevrolet, GMC, Buick, Cadillac)". */
    fun named(label: String?): List<String> {
        val words = label?.split('/', '(', ')', ',')?.map { fold(it) }?.filter { it.isNotEmpty() }.orEmpty()
        return makes.filter { fold(it) in words }
    }

    /** For matching what was typed: no case, accents, spaces or dashes ("cr v" finds "CR-V"). */
    fun fold(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .filter { it.isLetterOrDigit() }.lowercase()
}
