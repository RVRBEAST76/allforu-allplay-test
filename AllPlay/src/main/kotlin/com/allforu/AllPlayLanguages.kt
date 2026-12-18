package com.allforu

/**
 * Full language catalogue used by AllPlay.
 *
 * The raw table keeps the common ISO-639 languages plus the Indian and
 * regional languages that appear in the AllForU sources.  The same table is
 * used for:
 *  - the language picker in settings,
 *  - matching audio labels returned by MovieBox / installed providers,
 *  - search-engine discovery queries.
 *
 * Format: Name|code|native name|aliases (aliases are separated by ';').
 */
data class AllPlayLanguage(
    val name: String,
    val code: String,
    val nativeName: String = "",
    val aliases: List<String> = emptyList()
) {
    val label: String
        get() = buildString {
            append(name)
            if (nativeName.isNotBlank() && !nativeName.equals(name, true)) {
                append(" · ").append(nativeName)
            }
            if (code.isNotBlank()) append(" (").append(code).append(")")
        }
}

object AllPlayLanguages {
    private val RAW = """
Afar|aa|Qafar
Abkhazian|ab|Аҧсуа
Afrikaans|af|Afrikaans
Akan|ak|Akan
Albanian|sq|Shqip
Amharic|am|አማርኛ
Arabic|ar|العربية|ara
Aragonese|an|Aragonés
Armenian|hy|Հայերեն
Assamese|as|অসমীয়া
Avaric|av|Авар
Aymara|ay|Aymar aru
Azerbaijani|az|Azərbaycanca
Bambara|bm|Bamanankan
Bashkir|ba|Башҡортса
Basque|eu|Euskara
Belarusian|be|Беларуская
Bengali|bn|বাংলা|Bangla
Bhojpuri|bho|भोजपुरी
Bihari|bh|भोजपुरी
Bislama|bi|Bislama
Bodo|brx|बड़ो
Bosnian|bs|Bosanski
Breton|br|Brezhoneg
Bulgarian|bg|Български
Burmese|my|မြန်မာဘာသာ
Catalan|ca|Català
Chamorro|ch|Chamoru
Chechen|ce|Нохчийн
Cherokee|chr|ᏣᎳᎩ
Chichewa|ny|Chichewa
Chinese|zh|中文|Mandarin;Cantonese;Chinese
Chuvash|cv|Чӑвашла
Cornish|kw|Kernewek
Corsican|co|Corsu
Cree|cr|ᓀᐦᐃᔭᐍᐏᐣ
Croatian|hr|Hrvatski
Czech|cs|Čeština
Danish|da|Dansk
Dari|prs|دری
Dhivehi|dv|ދިވެހި|Divehi;Maldivian
Dogri|doi|डोगरी
Dutch|nl|Nederlands
Dzongkha|dz|རྫོང་ཁ
English|en|English
Esperanto|eo|Esperanto
Estonian|et|Eesti
Ewe|ee|Eʋegbe
Faroese|fo|Føroyskt
Fijian|fj|Na Vosa Vakaviti
Filipino|fil|Filipino
Finnish|fi|Suomi
French|fr|Français
Fulah|ff|Fulfulde
Galician|gl|Galego
Georgian|ka|ქართული
German|de|Deutsch
Greek|el|Ελληνικά|Ellinika
Guarani|gn|Avañe'ẽ
Gujarati|gu|ગુજરાતી
Haitian Creole|ht|Kreyòl ayisyen|Kreyol
Hausa|ha|Hausa
Hawaiian|haw|ʻŌlelo Hawaiʻi
Hebrew|he|עברית|Ivrit
Herero|hz|Otjiherero
Hindi|hi|हिन्दी|हिंदी
Hiri Motu|ho|Hiri Motu
Hungarian|hu|Magyar
Icelandic|is|Íslenska
Ido|io|Ido
Igbo|ig|Igbo
Indonesian|id|Bahasa Indonesia
Interlingua|ia|Interlingua
Interlingue|ie|Interlingue
Inuktitut|iu|ᐃᓄᒃᑎᑐᑦ
Inupiaq|ik|Iñupiaq
Irish|ga|Gaeilge
Italian|it|Italiano
Japanese|ja|日本語|Nihongo
Javanese|jv|Basa Jawa
Kannada|kn|ಕನ್ನಡ
Kanuri|kr|Kanuri
Kashmiri|ks|کٲشُر
Kazakh|kk|Қазақ тілі
Khasi|kha|Khasi
Khmer|km|ខ្មែរ
Kikuyu|ki|Gĩkũyũ
Kinyarwanda|rw|Ikinyarwanda
Komi|kv|Коми кыв
Kongo|kg|Kikongo
Konkani|kok|कोंकणी
Korean|ko|한국어|Hangul
Kurdish|ku|Kurdî|Kurmanji;Sorani
Kyrgyz|ky|Кыргызча
Lao|lo|ລາວ
Latin|la|Latina
Latvian|lv|Latviešu
Limburgish|li|Limburgs
Lingala|ln|Lingála
Lithuanian|lt|Lietuvių
Luba-Katanga|lu|Tshiluba
Luxembourgish|lb|Lëtzebuergesch
Macedonian|mk|Македонски
Maithili|mai|मैथिली
Malagasy|mg|Malagasy
Malay|ms|Bahasa Melayu
Malayalam|ml|മലയാളം
Maltese|mt|Malti
Manipuri|mni|ꯃꯤꯇꯩ ꯂꯣꯟ|Meitei
Maori|mi|Te Reo Māori
Marathi|mr|मराठी
Marshallese|mh|Kajin M̧ajeļ
Mizo|lus|Mizo ṭawng
Mongolian|mn|Монгол
Nahuatl|nah|Nāhuatl
Nauru|na|Dorerin Naoero
Navajo|nv|Diné bizaad
Nepali|ne|नेपाली
Newari|new|नेवाः भाय्
North Ndebele|nd|isiNdebele
Northern Sami|se|Davvisámegiella
Norwegian|no|Norsk|Bokmål
Norwegian Bokmål|nb|Norsk bokmål
Norwegian Nynorsk|nn|Norsk nynorsk
Odia|or|ଓଡ଼ିଆ|Oriya
Ojibwe|oj|ᐊᓂᔑᓈᐯᒧᐎᓐ
Oromo|om|Afaan Oromoo
Ossetian|os|Ирон æвзаг
Pali|pi|पालि
Papiamento|pap|Papiamentu
Pashto|ps|پښتو
Persian|fa|فارسی|Farsi
Polish|pl|Polski
Portuguese|pt|Português
Portuguese (Brazil)|pt-BR|Português do Brasil|Brazilian Portuguese
Punjabi|pa|ਪੰਜਾਬੀ
Quechua|qu|Runa Simi
Romanian|ro|Română
Romansh|rm|Rumantsch
Rundi|rn|Ikirundi
Russian|ru|Русский
Samoan|sm|Gagana Samoa
Sango|sg|Sängö
Sanskrit|sa|संस्कृतम्
Santali|sat|ᱥᱟᱱᱛᱟᱲᱤ
Sardinian|sc|Sardu
Scottish Gaelic|gd|Gàidhlig
Serbian|sr|Српски
Shona|sn|chiShona
Sichuan Yi|ii|ꆈꌠꉙ
Sindhi|sd|سنڌي
Sinhala|si|සිංහල
Slovak|sk|Slovenčina
Slovenian|sl|Slovenščina
Somali|so|Soomaali
Sotho|st|Sesotho
South Ndebele|nr|isiNdebele
Spanish|es|Español
Spanish (Latin America)|es-419|Español latino|Latino;LatAm;Spanish Latino
Sranan Tongo|srn|Sranantongo
Sundanese|su|Basa Sunda
Swahili|sw|Kiswahili
Swati|ss|SiSwati
Swedish|sv|Svenska
Tagalog|tl|Tagalog
Tajik|tg|Тоҷикӣ
Tamil|ta|தமிழ்
Tatar|tt|Татарча
Telugu|te|తెలుగు
Thai|th|ไทย
Tibetan|bo|བོད་ཡིག
Tigrinya|ti|ትግርኛ
Tonga|to|Lea faka-Tonga
Tsonga|ts|Xitsonga
Tswana|tn|Setswana
Tulu|tcy|ತುಳು
Turkish|tr|Türkçe
Turkmen|tk|Türkmençe
Twi|tw|Twi
Ukrainian|uk|Українська
Urdu|ur|اردو
Uyghur|ug|ئۇيغۇرچە
Uzbek|uz|Oʻzbekcha
Venda|ve|Tshivenda
Vietnamese|vi|Tiếng Việt
Volapük|vo|Volapük
Walloon|wa|Walon
Welsh|cy|Cymraeg
Western Frisian|fy|Frysk
Wolof|wo|Wolof
Xhosa|xh|isiXhosa
Yiddish|yi|ייִדיש
Yoruba|yo|Yorùbá
Yucatec Maya|yua|Maya
Zhuang|za|Vahcuengh
Zulu|zu|isiZulu
""".trimIndent()

    val all: List<AllPlayLanguage> = RAW.lines()
        .mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isBlank()) return@mapNotNull null
            val parts = trimmed.split('|')
            val name = parts.getOrNull(0)?.trim().orEmpty()
            val code = parts.getOrNull(1)?.trim().orEmpty()
            if (name.isBlank() || code.isBlank()) return@mapNotNull null
            val native = parts.getOrNull(2)?.trim().orEmpty()
            val aliases = parts.getOrNull(3).orEmpty()
                .split(';')
                .map { it.trim() }
                .filter { it.isNotBlank() }
            AllPlayLanguage(name, code, native, aliases)
        }
        .distinctBy { it.name.lowercase() }

    val names: List<String> = all.map { it.name }

    private val byName: Map<String, AllPlayLanguage> =
        all.flatMap { lang ->
            buildList {
                add(lang.name.lowercase() to lang)
                if (lang.nativeName.isNotBlank()) add(lang.nativeName.lowercase() to lang)
                lang.aliases.forEach { add(it.lowercase() to lang) }
                add(lang.code.lowercase() to lang)
            }
        }.toMap()

    private val byCode: Map<String, AllPlayLanguage> =
        all.groupBy { it.code.lowercase() }.mapValues { it.value.first() }

    private val byBaseCode: Map<String, AllPlayLanguage> =
        all.groupBy { it.code.substringBefore('-').substringBefore('_').lowercase() }
            .mapValues { it.value.first() }

    private val detectionEntries: List<Pair<String, AllPlayLanguage>> =
        all.flatMap { lang ->
            // Short two-letter ISO codes (to, is, it, no, or, as, be, my...)
            // are ordinary English words.  Never scan free text for them;
            // strict matching / exact-code detection handle them safely.
            val keys = buildList {
                add(lang.name)
                add(lang.nativeName)
                addAll(lang.aliases)
                if (lang.code.length >= 3) add(lang.code)
            }
            keys.map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }
                .map { it.lowercase() to lang }
        }.sortedByDescending { it.first.length }

    fun info(value: String): AllPlayLanguage? {
        val key = value.trim().lowercase()
        if (key.isBlank()) return null
        return byName[key] ?: byCode[key]
    }

    fun nameOfCode(code: String?): String? {
        if (code.isNullOrBlank()) return null
        val key = code.trim().lowercase()
        return byCode[key]?.name
            ?: byBaseCode[key.substringBefore('-').substringBefore('_')]?.name
    }

    fun codeOf(value: String): String? = info(value)?.code

    fun labelFor(value: String): String = info(value)?.label ?: value

    /**
     * Returns every language that is explicitly named in [text].
     * Used for provider link labels and scraped pages.
     */
    fun detect(text: String): List<String> {
        val lower = text.lowercase()
        if (lower.isBlank()) return emptyList()
        val found = LinkedHashSet<String>()
        for ((alias, lang) in detectionEntries) {
            if (alias.isBlank()) continue
            val hit = if (alias.any { it.code in 0x2E80..0x9FFF || it.code in 0xAC00..0xD7AF }) {
                lower.contains(alias)
            } else if (alias.length <= 3) {
                boundaryHit(lower, alias)
            } else {
                lower.contains(alias)
            }
            if (hit) found.add(lang.name)
        }
        // A bare provider / link label like "en", "ta" or "pt-BR" is an
        // explicit code and can safely be resolved as an exact code.
        val exact = lower.trim()
        if (found.isEmpty() && exact.length in 2..8 && exact.none { it.isWhitespace() }) {
            nameOfCode(exact)?.let { found.add(it) }
        }
        return found.toList()
    }

    /**
     * Strict language match used to decide whether a link carries the audio
     * language the user selected.  "Multi" / blank labels are neutral and are
     * handled by the caller.
     */
    fun strictlyMatches(label: String, wanted: String): Boolean {
        val want = wanted.trim()
        if (want.isBlank() || want.equals("Multi", true) || want.equals("Auto", true)) return true
        val value = label.trim()
        if (value.isBlank()) return false
        val lower = value.lowercase()
        if (lower == "multi" || lower.contains("multi-audio") || lower.contains("multi audio")) {
            return false
        }
        val wantedInfo = info(want)
        val wantedKeys = if (wantedInfo != null) {
            buildList {
                add(wantedInfo.name.lowercase())
                add(wantedInfo.code.lowercase())
                if (wantedInfo.nativeName.isNotBlank()) add(wantedInfo.nativeName.lowercase())
                wantedInfo.aliases.forEach { add(it.lowercase()) }
            }.distinct()
        } else {
            listOf(want.lowercase())
        }
        if (wantedKeys.any { key -> aliasHit(lower, key) }) return true
        return false
    }

    private fun aliasHit(lowerText: String, key: String): Boolean {
        val k = key.trim().lowercase()
        if (k.isBlank()) return false
        val ascii = k.all { it.code < 128 }
        return if (ascii && k.length <= 3) {
            boundaryHit(lowerText, k)
        } else {
            lowerText.contains(k)
        }
    }

    private fun boundaryHit(lowerText: String, needle: String): Boolean {
        var index = lowerText.indexOf(needle)
        while (index >= 0) {
            val before = if (index == 0) null else lowerText[index - 1]
            val end = index + needle.length
            val after = if (end >= lowerText.length) null else lowerText[end]
            val beforeOk = before == null || before !in 'a'..'z'
            val afterOk = after == null || after !in 'a'..'z'
            if (beforeOk && afterOk) return true
            index = lowerText.indexOf(needle, index + 1)
        }
        return false
    }

    fun isNeutral(label: String): Boolean {
        val value = label.trim().lowercase()
        return value.isBlank() || value == "multi" || value == "auto" ||
            value.contains("multi-audio") || value.contains("multi audio")
    }
}
