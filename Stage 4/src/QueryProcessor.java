import java.util.*;
import java.util.regex.*;

/**
 * 查詢前處理：全形轉半形、雙引號片語、關鍵字拆分、停用詞過濾，再依字典設定權重。
 * 例：「有狗的動畫電影」→ 狗(查詢詞) / 動畫(類型) / 電影(核心詞)
 * 依字典的語言處理：中文去掉「的、和」等連接詞，日文去掉「の、が」等助詞，英文／西班牙文去掉 the、el 等停用詞。
 */
public class QueryProcessor {
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"|“([^”]+)”|「([^」]+)」|『([^』]+)』|《([^》]+)》");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s,，、。.;；:：!！?？/|()（）\\[\\]【】]+");

    /** 出現在片段中間就切開的連接詞 */
    private static final String[] SPLIT_WORDS = {
            "有沒有", "我想看", "關於", "有關", "相關", "一部", "一些", "什麼", "哪些", "哪部",
            "的", "和", "與", "跟", "及", "或"
    };
    /** 只在片段開頭或結尾才去掉的字（避免切壞人名，例如「有村架純」） */
    private static final String EDGE_CHARS = "有我想看找要請嗎呢吧了";
    /** 英文與西班牙文的停用詞（拉丁字母的查詢都套用） */
    private static final Set<String> LATIN_STOPWORDS = Set.of(
            "a", "an", "the", "of", "and", "or", "in", "on", "with", "about", "for", "to", "movie", "movies", "film",
            "films", "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "y", "o", "en", "con",
            "sobre", "para", "por", "que", "película", "películas", "peli", "pelis",
            "der", "die", "das", "und", "mit", "ein", "eine", "über", "für", "von", "filme",   // 德文
            "le", "les", "des", "du", "une", "et", "avec", "pour", "sur", "dans", "au", "aux");      // 法文
    /** 俄文的停用詞 */
    private static final Set<String> RUSSIAN_STOPWORDS = Set.of(
            "и", "в", "во", "на", "с", "со", "о", "об", "про", "для", "по", "из", "у", "к", "не", "что", "как",
            "фильм", "фильмы", "кино");
    /** 韓文查詢常見的非主題詞 */
    private static final Set<String> KOREAN_STOPWORDS = Set.of("나오는", "있는", "관련", "대한", "같은", "추천");
    /** 日文助詞：出現在片段中間就切開（犬の → 犬） */
    private static final String[] JAPANESE_SPLIT_WORDS = {"について", "の", "が", "を", "は", "と", "で", "に", "も", "や"};
    /** 拉丁字母的人名：2～3 個大寫開頭的單字（Tom Hanks、Penélope Cruz） */
    private static final Pattern LATIN_NAME = Pattern.compile("\\p{Lu}[\\p{L}'’.-]+( \\p{Lu}[\\p{L}'’.-]+){1,2}");

    private final KeywordDictionary dictionary;
    private final TermMatcher matcher;
    private final Language language;

    public QueryProcessor(KeywordDictionary dictionary) {
        this.dictionary = dictionary;
        this.matcher = new TermMatcher(dictionary.entries().keySet());
        this.language = dictionary.getLanguage();
    }

    public Language getLanguage() { return language; }

    public KeywordDictionary getDictionary() { return dictionary; }

    /** 拆字後查字典設定權重，產生 Keyword 物件（不重複） */
    public List<Keyword> parse(String input) {
        Map<String, Keyword> result = new LinkedHashMap<>();
        // 英文／西班牙文人名（Tom Hanks）整個當一個查詢詞，不拆成 Tom、Hanks
        String norm = normalize(input);
        if (looksLikeLatinName(norm)) {
            result.put(norm.toLowerCase(Locale.ROOT), new Keyword(norm, KeywordCategory.QUERY));
            return new ArrayList<>(result.values());
        }
        for (String t : tokenize(normalize(input))) {
            String key = t.toLowerCase(Locale.ROOT);
            if (!result.containsKey(key)) {
                // 使用者自己輸入的負面詞（例如想找賭片而搜「博弈」）當成查詢詞，不扣分
                KeywordCategory c = dictionary.lookup(t);
                if (c == KeywordCategory.NEGATIVE) c = KeywordCategory.QUERY;
                result.put(key, new Keyword(dictionary.canonical(t), c));
            }
        }
        if (result.isEmpty() && !normalize(input).isEmpty()) {
            String raw = normalize(input);
            result.put(raw, new Keyword(raw, KeywordCategory.QUERY));
        }
        return new ArrayList<>(result.values());
    }

    /**
     * 實際送給搜尋 API 的字串（依查詢的語言）。
     * - 有核心詞（例如「電影」、movie、영화）：照原樣搜尋
     * - 看起來像人名：補「電影作品 主演」（英文 movies filmography、韓文 영화 출연작…）
     * - 其他：補「電影」（英文 movie、西班牙文 película、泰文 ภาพยนตร์、韓文 영화、日文 映画）
     */
    public String buildSearchQuery(String input, List<Keyword> keywords) {
        String q = normalize(input);
        boolean hasCore = keywords.stream().anyMatch(k -> k.getCategory() == KeywordCategory.CORE);
        if (hasCore) return q;
        if (looksLikePersonName(keywords)) return q + " " + language.getPersonSuffix();
        return q + " " + language.getMovieWord();
    }

    /**
     * 常見中文姓氏（單姓），用來分辨「郁方」這類人名和「桌墊」這類一般名詞。
     * 刻意不收「龍、馬、金、白、熊、石、花、柴…」這種也常當名詞開頭的字（龍貓、金魚、白雪公主、柴犬），
     * 寧可把人名當一般詞搜「X 電影」，也不要把一般詞誤當人名去搜「電影作品 主演」。
     */
    private static final String SURNAMES =
            "王李張劉陳楊黃趙吳周徐孫朱胡郭何林羅鄭梁謝宋唐許韓馮鄧曹彭曾蕭董袁潘蔣蔡余杜葉程蘇魏呂丁任沈"
            + "姚盧姜崔鍾譚陸汪范廖賈韋鄒孟秦邱尹薛閆段侯陶黎賀顧郝龔邵嚴覃戴莫"
            + "郁柯翁洪游詹賴莊巫鄔施倪辜涂阮卓歐凌殷尤裴舒岳"
            + "申傅樊邢聶鄺褚翟竇欒冉繆";
    /** 常見韓國姓氏（3 個字的韓文查詢以這些開頭才當人名；不收「강」「이」「조」，避免 강아지、이야기 被當人名） */
    private static final String KOREAN_SURNAMES = "김박최윤장임한황송권";

    /** 常見複姓 */
    private static final String[] COMPOUND_SURNAMES = {"歐陽", "司馬", "上官", "諸葛", "東方", "皇甫", "令狐", "慕容", "張簡", "范姜"};

    /**
     * 粗略判斷是不是人名：只有一個沒命中字典的查詢詞，且是
     * 以常見姓氏開頭的 2～4 個中文字（郁方、周冬雨）、英文／西班牙文姓名（Tom Hanks），
     * 或以常見姓氏開頭的 3 個韓文字（김태리）。
     * 「桌墊」第一個字不是姓氏，就不會被誤判成人名而補上「電影作品 主演」。
     */
    static boolean looksLikePersonName(List<Keyword> keywords) {
        if (keywords.size() != 1) return false;
        Keyword k = keywords.get(0);
        if (k.getCategory() != KeywordCategory.QUERY) return false;
        String name = k.getName();
        if (LATIN_NAME.matcher(name).matches()) return true;
        if (name.matches("[가-힣]{3}")) return KOREAN_SURNAMES.indexOf(name.charAt(0)) >= 0;
        if (!name.matches("[\\u4e00-\\u9fff]{2,4}")) return false;
        for (String s : COMPOUND_SURNAMES) {
            if (name.startsWith(s) && name.length() >= 3) return true;
        }
        return SURNAMES.indexOf(name.charAt(0)) >= 0;
    }

    /**
     * 拉丁字母的人名：2～3 個大寫開頭的單字，不是字典裡的片名（Toy Story），
     * 也不是冠詞開頭的片名（The Godfather、El Laberinto del Fauno）
     */
    private boolean looksLikeLatinName(String text) {
        if (!LATIN_NAME.matcher(text).matches() || dictionary.contains(text)) return false;
        String[] words = text.split(" ");
        if (LATIN_STOPWORDS.contains(words[0].toLowerCase(Locale.ROOT))) return false;
        return Arrays.stream(words).noneMatch(dictionary::contains);
    }

    /** 基本文字處理：全形轉半形、合併空白 */
    public String normalize(String input) {
        if (input == null) return "";
        StringBuilder sb = new StringBuilder(input.length());
        for (char c : input.toCharArray()) {
            if (c == '　') sb.append(' ');
            else if (c >= '！' && c <= '～') sb.append((char) (c - 0xFEE0));
            else sb.append(c);
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    /** 關鍵字拆分 */
    public List<String> tokenize(String s) {
        List<String> tokens = new ArrayList<>();
        // 1. 引號內視為同一個關鍵字
        Matcher m = QUOTED.matcher(s);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (m.find()) {
            rest.append(s, last, m.start()).append(' ');
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) != null && !m.group(g).isBlank()) tokens.add(m.group(g).trim());
            }
            last = m.end();
        }
        rest.append(s.substring(last));

        // 2. 先整句用字典做最長匹配（中間有空格的詞也找得到，例如 Toy Story、box office），
        //    沒命中的部分再依標點與空白切開
        for (TermMatcher.Segment seg : matcher.segment(rest.toString())) {
            if (seg.matched()) {
                tokens.add(seg.text());
                continue;
            }
            for (String chunk : SEPARATORS.split(seg.text())) {
                if (!chunk.isBlank()) tokens.addAll(cleanUnmatched(chunk));
            }
        }
        return tokens;
    }

    /** 沒有命中字典的片段：去掉停用詞後當成查詢詞 */
    private List<String> cleanUnmatched(String text) {
        List<String> out = new ArrayList<>();
        String w0 = text.trim();
        // 拉丁字母（英文、西班牙文，含 á ñ 等）：去掉停用詞
        if (w0.matches("[\\p{IsLatin}\\p{Nd}'’&.-]+")) {
            if (!w0.isEmpty() && !LATIN_STOPWORDS.contains(w0.toLowerCase(Locale.ROOT))) out.add(w0);
            return out;
        }
        // 西里爾字母（俄文）：以空格分詞，去掉停用詞
        if (w0.matches("[\\p{IsCyrillic}\\p{Nd}'’-]+")) {
            if (!RUSSIAN_STOPWORDS.contains(w0.toLowerCase(Locale.ROOT))) out.add(w0);
            return out;
        }
        // 韓文以空格分詞；泰文沒有空格也沒有可靠的連接詞，整段當一個查詢詞
        if (language == Language.KO || language == Language.TH) {
            if (!w0.isEmpty() && !KOREAN_STOPWORDS.contains(w0)) out.add(w0);
            return out;
        }
        List<String> parts = new ArrayList<>(List.of(text));
        for (String sw : language == Language.JA ? JAPANESE_SPLIT_WORDS : SPLIT_WORDS) {
            List<String> next = new ArrayList<>();
            for (String p : parts) next.addAll(Arrays.asList(p.split(Pattern.quote(sw))));
            parts = next;
        }
        for (String p : parts) {
            String w = language == Language.JA ? p.trim() : stripEdges(p.trim());
            if (!w.isEmpty()) out.add(w);
        }
        return out;
    }

    private static String stripEdges(String w) {
        int start = 0, end = w.length();
        while (start < end && EDGE_CHARS.indexOf(w.charAt(start)) >= 0) start++;
        while (end > start && EDGE_CHARS.indexOf(w.charAt(end - 1)) >= 0) end--;
        return w.substring(start, end);
    }
}
