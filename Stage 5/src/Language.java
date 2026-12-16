import java.util.*;

/**
 * 查詢的語言：用 Unicode 的文字系統（Character.UnicodeScript）判斷。
 * 每個字元都屬於一種文字系統，例如「狗」是 HAN、「ห」是 THAI、「강」是 HANGUL、「d」是 LATIN、「の」是 HIRAGANA。
 * 數一數查詢裡各種文字系統的字有幾個，就知道是哪種語言：
 * - 有平假名／片假名 → 日文（日文也會用漢字，所以要先看有沒有假名）
 * - 韓文字母 → 韓文；泰文字母 → 泰文；漢字 → 中文
 * - 西里爾字母 → 俄文
 * - 拉丁字母：英文、西班牙文、德文、法文都用拉丁字母，Unicode 分不出來，
 *   再看各語言特有的字母（西班牙文 ñ ¿ ¡、德文 ä ö ü ß、法文 è ê ç œ）和常見單字，計分最高的就是那個語言
 *
 * 每種語言有自己的搜尋字（「電影」、movie、película…）和 Google 的語言／地區設定，
 * 讓泰文查詢找泰文網頁、韓文查詢找韓文網頁。
 */
public enum Language {
    //        名稱      搜尋時加的字        人名查詢加的字            紀錄片           電影周邊                   Google hl / gl
    ZH("中文",     "電影",       "電影作品 主演",        "紀錄片",        "電影周邊",              "zh-TW", "tw"),
    EN("英文",     "movie",      "movies filmography",    "documentary",   "movie merchandise",     "en",    "us"),
    ES("西班牙文", "película",   "películas filmografía", "documental",    "merchandising película", "es",    "es"),
    TH("泰文",     "ภาพยนตร์",  "ภาพยนตร์ นักแสดง",    "สารคดี",        "สินค้า ภาพยนตร์",       "th",    "th"),
    KO("韓文",     "영화",       "영화 출연작",           "다큐멘터리",    "영화 굿즈",             "ko",    "kr"),
    JA("日文",     "映画",       "映画 出演作",           "ドキュメンタリー", "映画 グッズ",          "ja",    "jp"),
    DE("德文",     "Film",       "Filme Filmografie",     "Dokumentarfilm", "Film Merchandise",     "de",    "de"),
    FR("法文",     "film",       "films filmographie",    "documentaire",  "produits dérivés film", "fr",    "fr"),
    RU("俄文",     "фильм",      "фильмы фильмография",   "документальный фильм", "мерч фильм",     "ru",    "ru");

    private final String label;
    private final String movieWord;
    private final String personSuffix;
    private final String documentaryWord;
    private final String merchWord;
    private final String hl;
    private final String gl;

    Language(String label, String movieWord, String personSuffix, String documentaryWord, String merchWord,
             String hl, String gl) {
        this.label = label;
        this.movieWord = movieWord;
        this.personSuffix = personSuffix;
        this.documentaryWord = documentaryWord;
        this.merchWord = merchWord;
        this.hl = hl;
        this.gl = gl;
    }

    /** 各語言特有的字母（é 西班牙文、法文都會用，分給兩邊各 1 分，再靠單字分出來） */
    private static final String SPANISH_CHARS = "ñáíóú¿¡";
    private static final String GERMAN_CHARS = "äöüß";
    private static final String FRENCH_CHARS = "èêëàâçœîïôûù";
    /** 德文常見的單字（英文、西班牙文不會用） */
    private static final Set<String> GERMAN_WORDS = Set.of(
            "der", "die", "das", "und", "mit", "ein", "eine", "einen", "über", "für", "von", "im", "ist",
            "hund", "hunde", "katze", "katzen", "filme", "kino", "zeitreise", "liebe");
    /** 法文常見的單字（英文、西班牙文不會用） */
    private static final Set<String> FRENCH_WORDS = Set.of(
            "le", "les", "des", "du", "une", "et", "avec", "pour", "sur", "dans", "au", "aux",
            "chien", "chiens", "chat", "chats", "cinéma", "voyage", "amour");
    /** 英文常見的單字：一整段英文文章裡會出現很多個，用來擋掉少數幾個外語字母造成的誤判 */
    private static final Set<String> ENGLISH_WORDS = Set.of(
            "the", "of", "and", "is", "are", "that", "this", "with", "for", "from", "was", "were", "have",
            "has", "been", "which", "while", "by", "an", "as", "its", "their", "we", "our", "they", "it",
            "not", "but", "can", "will", "these", "those", "there", "here", "about", "into", "than", "then");

    /** 西班牙文常見的單字（英文不會用） */
    private static final Set<String> SPANISH_WORDS = Set.of(
            "el", "la", "los", "las", "de", "del", "una", "con", "sobre", "para", "por", "película", "películas",
            "peli", "pelis", "perro", "perros", "gato", "gatos", "y", "que", "en");

    /** 只有日文會用的漢字詞（中文說「電影」，日文說「映画」）：只有漢字、沒有假名時用來分辨日文 */
    private static final List<String> JAPANESE_KANJI_WORDS = List.of("映画", "予告編", "劇場版", "興行収入", "邦画", "洋画");

    /** 判斷查詢的語言；沒有任何文字時當成中文 */
    public static Language detect(String text) {
        if (text == null) return ZH;
        Map<Character.UnicodeScript, Integer> count = new EnumMap<>(Character.UnicodeScript.class);
        text.codePoints().filter(Character::isLetter)
                .forEach(cp -> count.merge(Character.UnicodeScript.of(cp), 1, Integer::sum));
        int kana = count.getOrDefault(Character.UnicodeScript.HIRAGANA, 0)
                + count.getOrDefault(Character.UnicodeScript.KATAKANA, 0);
        if (kana > 0) return JA;
        if (JAPANESE_KANJI_WORDS.stream().anyMatch(text::contains)) return JA;

        Language best = ZH;
        int bestCount = 0;
        for (Map.Entry<Character.UnicodeScript, Integer> e : count.entrySet()) {
            Language lang = switch (e.getKey()) {
                case HANGUL -> KO;
                case CYRILLIC -> RU;
                case THAI -> TH;
                case LATIN -> latinLanguage(text);
                case HAN -> ZH;
                default -> null;
            };
            if (lang != null && e.getValue() > bestCount) {
                best = lang;
                bestCount = e.getValue();
            }
        }
        return best;
    }

    /** 拉丁字母的查詢：特有字母每個 2 分、常見單字每個 1 分，分數最高的語言勝出；都沒有就是英文 */
    private static Language latinLanguage(String text) {
        String low = text.toLowerCase(Locale.ROOT);
        int es = 0, de = 0, fr = 0, en = 0;
        for (char c : low.toCharArray()) {
            if (SPANISH_CHARS.indexOf(c) >= 0) es += 2;
            if (GERMAN_CHARS.indexOf(c) >= 0) de += 2;
            if (FRENCH_CHARS.indexOf(c) >= 0) fr += 2;
            if (c == 'é') { es++; fr++; }
        }
        for (String w : low.split("[^\\p{L}]+")) {
            if (SPANISH_WORDS.contains(w)) es++;
            if (GERMAN_WORDS.contains(w)) de++;
            if (FRENCH_WORDS.contains(w)) fr++;
            if (ENGLISH_WORDS.contains(w)) en++;
        }
        // 一整段英文文章裡難免夾雜外語人名（Calmette-Guérin）；英文常見字明顯比較多時就是英文
        if (en > es && en > de && en > fr) return EN;
        if (es == 0 && de == 0 && fr == 0) return EN;
        if (fr > es && fr >= de) return FR;
        if (de > es && de > fr) return DE;
        return ES;
    }

    /** 英文、西班牙文、德文、法文、俄文、韓文用空格分詞；中文、日文、泰文沒有空格，要用字元切 */
    public boolean usesSpaces() {
        return this == EN || this == ES || this == DE || this == FR || this == RU || this == KO;
    }

    public String getLabel() { return label; }
    public String getMovieWord() { return movieWord; }
    public String getPersonSuffix() { return personSuffix; }
    public String getDocumentaryWord() { return documentaryWord; }
    public String getMerchWord() { return merchWord; }
    public String getHl() { return hl; }
    public String getGl() { return gl; }
}
