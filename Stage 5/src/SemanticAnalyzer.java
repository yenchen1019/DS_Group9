import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Stage 4: 語意分析 (跨網域 DF 驗證版) */
public class SemanticAnalyzer {
    
    // 擴充停用詞表：加入網頁常見底板字、維基百科廢字
    private static final Set<String> STOPWORDS = Set.of(
        "的", "了", "和", "與", "或", "是", "在", "我", "有", "也", "就", "不", "人", "都", 
        "一", "一個", "上", "這", "為", "影片", "電影", "線上", "觀看", "可以", "我們",
        "他", "她", "它", "中", "及", "等", "被", "把", "從", "到", "向", "著",
        "a", "an", "the", "in", "on", "at", "to", "for", "of", "and", "or", "is", "are",
        "te", "da", "le", "la", "de", "el", "al", "en",
        "百科", "維基", "維基百科", "自由", "首頁", "分類", "編輯", "導覽", "搜尋", "閱讀", "檢視", "作品", "主演"
    );

    /**
     * 一般詞：到處都會出現、跟查詢的主題無關的詞。它們常常出現在不同網域，會通過跨網域驗證，
     * 所以要另外擋掉，否則像「原因」「人知」（不為人知）會被選成延伸詞，把第二次搜尋帶偏。
     * 只擋「完全相同」的詞：「時間旅行」這種含有一般詞、但本身有意義的詞照常保留。
     */
    static final Set<String> GENERIC_TERMS = Set.of(
        // 疑問、說明
        "原因", "理由", "方法", "方式", "問題", "答案", "結果", "過程", "情況", "狀況", "意思", "什麼", "怎麼",
        "為什麼", "如何", "是否", "到底", "究竟",
        // 時間
        "時候", "時間", "今天", "昨天", "明天", "現在", "以前", "之前", "之後", "以後", "目前", "最近", "當時",
        "後來", "最後", "開始", "終於", "已經", "一直", "每天", "今年", "去年", "近年",
        // 人稱、指示
        "大家", "自己", "我們", "你們", "他們", "她們", "這個", "那個", "這些", "那些", "這部", "那部", "這樣",
        "那樣", "其中", "一些", "所有", "其他", "其實",
        // 連接、程度
        "因為", "所以", "如果", "雖然", "但是", "而且", "還是", "只是", "不是", "沒有", "可能", "應該", "一定",
        "真的", "非常", "特別", "比較", "更多", "以及", "包括", "例如", "甚至", "然後", "不過",
        // 一般動詞
        "知道", "認為", "表示", "發現", "成為", "進行", "使用", "提供", "需要", "希望", "覺得", "看到", "看看",
        "分享", "介紹", "整理", "告訴", "了解", "喜歡",
        // 網頁常見字
        "相關", "內容", "資訊", "文章", "網站", "官方", "最新", "全部", "查看", "更新", "留言", "下載", "登入",
        "會員", "首頁", "點擊", "連結", "來源", "版權",
        // 切片常見的成語片段（不為人知、鮮為人知、無人知曉）
        "人知", "為人", "知曉");

    /** 書名號裡的片名，2～12 字 */
    private static final Pattern BOOK_TITLE = Pattern.compile("《([^》]{2,12})》");

    /** 常出現在切壞的 N-gram 頭尾的虛字 */
    private static final String FILLER_CHARS = "的了和與及或是在有我你他她它們這那也就都不之而以於為把被從到嗎呢吧啊個等";

    /** 用空格分詞的語言（英文、西班牙文、韓文）的停用詞 */
    private static final Set<String> WORD_STOPWORDS = Set.of(
        "the", "a", "an", "and", "or", "of", "in", "on", "at", "to", "for", "with", "by", "from", "is", "are",
        "was", "were", "be", "this", "that", "these", "those", "it", "its", "as", "you", "your", "we", "our",
        "they", "their", "he", "she", "his", "her", "not", "no", "all", "more", "most", "new", "best", "top",
        "how", "what", "why", "when", "who", "which", "can", "will", "about", "into", "out", "up", "has", "have",
        "had", "do", "does", "watch", "online", "free", "full", "official", "video", "videos", "list",
        "wikipedia", "youtube", "com", "www", "http", "https",
        "el", "la", "los", "las", "un", "una", "de", "del", "y", "o", "en", "con", "por", "para", "que", "se",
        "su", "sus", "al", "lo", "es", "son", "más", "como", "todo", "todos", "ver", "gratis", "mejores", "mejor",
        "nueva", "nuevo", "sobre", "este", "esta", "estos", "sin", "entre", "desde", "hasta", "pero", "muy",
        "también", "fue", "ser", "hay", "cuando", "donde", "porque", "aquí", "así",
        "after", "before", "over", "than", "then", "there", "here", "just", "only", "also", "very", "like",
        "get", "one", "two", "first", "time", "year", "years", "day",
        "나오는", "나온", "같은", "관련", "모음", "정리", "보는", "보면", "에서", "으로",
        "der", "die", "das", "und", "mit", "ein", "eine", "einen", "den", "dem", "des", "von", "für", "über",
        "auf", "ist", "sind", "nicht", "auch", "wie", "zum", "zur", "bei", "nach", "aus", "alle", "neue",
        "les", "une", "et", "avec", "pour", "sur", "dans", "aux", "est", "sont", "pas", "plus", "tout",
        "tous", "nouveau", "meilleurs", "voir", "qui", "par", "ses", "cette",
        "и", "в", "во", "на", "с", "со", "о", "об", "про", "для", "по", "из", "у", "к", "не", "что", "как",
        "это", "все", "лучшие", "смотреть", "онлайн", "бесплатно", "года", "год",
        "및", "그리고", "있는", "하는", "대한", "위한", "이", "그", "저", "더", "최고", "추천", "보기", "다시보기",
        "무료", "공식", "영상");

    /** 日文助詞：出現在 N-gram 頭尾多半是切壞的片段 */
    private static final String JAPANESE_FILLER_CHARS = "のがをはにでともやへ";
    /** 泰文的前置母音（เ แ โ ใ ไ）不會出現在詞尾 */
    private static final String THAI_LEADING_VOWELS = "เแโใไ";

    /** 中文的延伸詞（原本的用法） */
    public static List<String> extractExtendedKeywords(List<Tree> topTrees, List<Keyword> existingKeywords, int limit) {
        return extractExtendedKeywords(topTrees, existingKeywords, limit, Language.ZH);
    }

    /**
     * 依查詢的語言找延伸詞：英文、西班牙文、韓文用「單字」與「兩個單字的詞組」；
     * 中文、日文用 2～4 字的片段；泰文沒有空格、詞比較長，用 2～6 字的片段。
     */
    public static List<String> extractExtendedKeywords(List<Tree> topTrees, List<Keyword> existingKeywords, int limit,
                                                       Language lang) {
        Set<String> alwaysSearched = alwaysSearched(lang);
        Map<String, Integer> termFrequency = new HashMap<>(); 
        
        // 【關鍵優化】：這裡的 Set 改為儲存 Domain (網域)，而不是單一網址
        Map<String, Set<String>> domainFrequency = new HashMap<>(); 
        
        Set<String> existingNames = existingKeywords.stream()
                .map(k -> k.getName().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        int analyzeCount = Math.min(topTrees.size(), 5);
        for (int i = 0; i < analyzeCount; i++) {
            Node root = topTrees.get(i).getRoot();
            
            // 取得該網頁的網域 (例如: zh.wikipedia.org)
            String domain = getHost(root.getUrl()); 
            
            String rawText = root.getTitle() + " " + root.getSnippet();

            // 《片名》整個當成一個候選詞（例如《為了與你相遇》），不會被 N-gram 切成「了與你」
            Matcher titleMatcher = BOOK_TITLE.matcher(rawText);
            while (titleMatcher.find()) {
                String term = titleMatcher.group(1).trim().toLowerCase(Locale.ROOT);
                if (term.length() >= 2 && !STOPWORDS.contains(term) && !isExisting(term, existingNames)) {
                    termFrequency.merge(term, 1, Integer::sum);
                    domainFrequency.computeIfAbsent(term, t -> new HashSet<>()).add(domain);
                }
            }

            String text = rawText.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]", " "); 
            
            String[] parts = text.split("\\s+");

            if (lang.usesSpaces()) {
                addWordCandidates(parts, lang, alwaysSearched, existingNames, domain, termFrequency, domainFrequency);
                continue;
            }
            if (lang == Language.JA) {
                addJapaneseCandidates(rawText, alwaysSearched, existingNames, domain, termFrequency, domainFrequency);
                continue;
            }
            int maxLen = lang == Language.TH ? 6 : 4;

            for (String part : parts) {
                if (part.length() < 2) continue; 
                
                // 過濾純英文、純數字與英數混合字串（34cm、3d、2016年的 2016 等尺寸/規格字）
                if (part.matches("[a-z0-9]+")) {
                    continue; 
                }

                // 擷取 N-gram（中文、日文 2～4 字，泰文 2～6 字）
                for (int len = 2; len <= Math.min(part.length(), maxLen); len++) {
                    for (int j = 0; j <= part.length() - len; j++) {
                        String term = part.substring(j, j + len).toLowerCase(Locale.ROOT);
                        
                        if (!isNumeric(term) 
                            && !term.matches("[a-z0-9]+") 
                            && !STOPWORDS.contains(term) 
                            && !GENERIC_TERMS.contains(term)
                            && !hasFillerEdge(term)
                            && !badEdge(term, lang)                   // 日文助詞、泰文上下標符號切壞的片段
                            && !term.matches(".*[a-z0-9].*")          // 中英混在一起的殘字（物mov）
                            && !containsAny(term, alwaysSearched)     // 搜尋字串本來就有「電影」，不用再當延伸詞
                            && !cutsThrough(part, j, len, alwaysSearched)   // 切到「電影」一半（狗狗電）
                            && !isExisting(term, existingNames)) {
                            
                            termFrequency.put(term, termFrequency.getOrDefault(term, 0) + 1);
                            
                            // 記錄這個詞出現在哪個網域
                            domainFrequency.putIfAbsent(term, new HashSet<>());
                            domainFrequency.get(term).add(domain);
                        }
                    }
                }
            }
        }

        Map<String, Double> termScores = new HashMap<>();
        
        for (Map.Entry<String, Integer> entry : termFrequency.entrySet()) {
            String term = entry.getKey();
            int tf = entry.getValue();
            
            // 計算跨網域頻率 (DF)
            int df = domainFrequency.get(term).size();
            
            // 【終極殺手鐧】：如果分析的網頁大於 1 個，但這個詞只出現在「單一網域」(DF < 2)
            // 代表它極度可能是該網站的專有名詞 (如劉偉儀) 或是殘破句 (如本翻閱出)，直接淘汰！
            if (analyzeCount > 1 && df < 2) {
                continue; 
            }
            
            double idfWeight = (double) analyzeCount / Math.max(1, df); 
            double score = tf * idfWeight;
            
            if (term.length() >= 3) {
                score *= 1.2; 
            }
            
            termScores.put(term, score);
        }

        removeSubsumed(termScores, termFrequency);

        return termScores.entrySet().stream()
                .filter(e -> e.getValue() > 1.0) 
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey)
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * 去掉被更長候選詞完全包含、且出現次數沒有比較多的片段。
     * 例如「冒險喜」出現次數和「冒險喜劇」一樣，代表它只是「冒險喜劇」的一部分，留長的就好。
     */
    /**
     * 從一段長文字（貼上的文章、上傳的檔案、以圖搜圖找到的網頁標題）找出最能代表它的幾個詞，拿來當搜尋關鍵字。
     * 《片名》優先（×3），其餘依出現次數；排除虛詞、字典裡的一般電影詞（電影、導演…）與切壞的片段。
     * 例：一篇《為了與你相遇》的影評 →「為了與你相遇」「貝利」。
     */
    public static List<String> keyTerms(String text, Language lang, Collection<String> exclude, int limit) {
        if (text == null || text.isBlank()) return List.of();
        Set<String> excluded = new HashSet<>();
        for (String e : exclude) excluded.add(e.toLowerCase(Locale.ROOT));
        Set<String> alwaysSearched = alwaysSearched(lang);
        Map<String, Integer> tf = new HashMap<>();
        Map<String, Set<String>> unused = new HashMap<>();
        Map<String, Integer> titleCount = new HashMap<>();

        Matcher m = BOOK_TITLE.matcher(text);
        while (m.find()) titleCount.merge(m.group(1).trim().toLowerCase(Locale.ROOT), 1, Integer::sum);

        String low = text.toLowerCase(Locale.ROOT);
        String[] parts = low.replaceAll("[^\\p{L}\\p{Nd}]", " ").split("\\s+");
        if (lang.usesSpaces()) {
            addWordCandidates(parts, lang, alwaysSearched, Set.of(), "doc", tf, unused);
        } else if (lang == Language.JA) {
            addJapaneseCandidates(text, alwaysSearched, Set.of(), "doc", tf, unused);
        } else {
            int maxLen = lang == Language.TH ? 6 : 4;
            for (String part : parts) {
                if (part.length() < 2 || part.matches("[a-z0-9]+")) continue;
                for (int len = 2; len <= Math.min(part.length(), maxLen); len++) {
                    for (int j = 0; j <= part.length() - len; j++) {
                        String term = part.substring(j, j + len);
                        if (!STOPWORDS.contains(term) && !GENERIC_TERMS.contains(term)
                                && !hasFillerEdge(term) && !badEdge(term, lang)
                                && !term.matches(".*[a-z0-9].*") && !containsAny(term, alwaysSearched)
                                && !cutsThrough(part, j, len, alwaysSearched)) {
                            tf.merge(term, 1, Integer::sum);
                        }
                    }
                }
            }
        }
        for (Map.Entry<String, Integer> t : titleCount.entrySet()) tf.merge(t.getKey(), t.getValue(), Integer::sum);

        // 長文字裡只出現一次的詞多半是雜訊；短文字（圖片標題）就不限制
        int minCount = text.length() > 200 ? 2 : 1;
        Map<String, Double> scores = new HashMap<>();
        for (Map.Entry<String, Integer> e : tf.entrySet()) {
            String term = e.getKey();
            if (excluded.contains(term) || STOPWORDS.contains(term) || isNumeric(term)) continue;
            boolean title = titleCount.containsKey(term);
            if (!title && e.getValue() < minCount) continue;
            double score = e.getValue() * (term.length() >= 3 ? 1.2 : 1.0) * (title ? 3 : 1);
            scores.put(term, score);
        }
        removeSubsumed(scores, tf);
        return scores.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey).limit(limit).collect(Collectors.toList());
    }

    private static void removeSubsumed(Map<String, Double> termScores, Map<String, Integer> termFrequency) {
        List<String> terms = new ArrayList<>(termScores.keySet());
        terms.sort((a, b) -> b.length() - a.length());
        Set<String> kept = new LinkedHashSet<>();
        for (String t : terms) {
            boolean subsumed = false;
            for (String longer : kept) {
                if (longer.length() > t.length() && longer.contains(t)
                        && termFrequency.get(longer) >= termFrequency.get(t)) {
                    subsumed = true;
                    break;
                }
            }
            if (subsumed) termScores.remove(t);
            else kept.add(t);
        }
    }

    /** 開頭或結尾是虛字（了、與、你…）的 N-gram 多半是切壞的殘字，例如「了與你」「與你相遇」 */
    private static boolean hasFillerEdge(String term) {
        return FILLER_CHARS.indexOf(term.charAt(0)) >= 0
                || FILLER_CHARS.indexOf(term.charAt(term.length() - 1)) >= 0;
    }

    /** 搜尋時本來就會帶上的字（「電影」、movie、película…），含有它們的片段（猜電影滑）不當延伸詞 */
    private static Set<String> alwaysSearched(Language lang) {
        Set<String> out = new HashSet<>(List.of("電影", "影片", lang.getMovieWord().toLowerCase(Locale.ROOT)));
        if (lang == Language.EN) out.addAll(List.of("movie", "movies", "film", "films"));
        if (lang == Language.ES) out.addAll(List.of("película", "películas", "peli", "pelis", "cine"));
        if (lang == Language.DE) out.addAll(List.of("film", "filme", "kino"));
        if (lang == Language.FR) out.addAll(List.of("film", "films", "cinéma"));
        if (lang == Language.RU) out.addAll(List.of("фильм", "фильмы", "фильма", "кино"));
        return out;
    }

    /** 片段 part[start, start+len) 是否只切到某個「電影」的一半（例如「狗狗電影」切出「狗狗電」） */
    private static boolean cutsThrough(String part, int start, int len, Set<String> words) {
        int end = start + len;
        for (String w : words) {
            for (int i = part.indexOf(w); i >= 0; i = part.indexOf(w, i + 1)) {
                int wEnd = i + w.length();
                boolean overlaps = start < wEnd && i < end;
                boolean covers = start <= i && wEnd <= end;
                if (overlaps && !covers) return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String term, Set<String> words) {
        for (String w : words) if (term.contains(w)) return true;
        return false;
    }

    /** 日文：頭尾是助詞；泰文：開頭是上下標符號（不能單獨存在）或結尾是前置母音 */
    private static boolean badEdge(String term, Language lang) {
        if (lang == Language.JA) {
            return JAPANESE_FILLER_CHARS.indexOf(term.charAt(0)) >= 0
                    || JAPANESE_FILLER_CHARS.indexOf(term.charAt(term.length() - 1)) >= 0;
        }
        if (lang == Language.TH) {
            return Character.getType(term.charAt(0)) == Character.NON_SPACING_MARK
                    || THAI_LEADING_VOWELS.indexOf(term.charAt(term.length() - 1)) >= 0;
        }
        return false;
    }

    /**
     * 日文：依文字種類切成完整的詞，一段連續的漢字（劇場公開）或一段連續的片假名（ハート、ビースト）算一個詞；
     * 平假名多半是助詞、詞尾（の、する），不當候選詞。避免 N-gram 切出「スト」這種片段。
     */
    private static void addJapaneseCandidates(String text, Set<String> alwaysSearched, Set<String> existingNames,
                                              String domain, Map<String, Integer> termFrequency,
                                              Map<String, Set<String>> domainFrequency) {
        StringBuilder run = new StringBuilder();
        Character.UnicodeScript runScript = null;
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            // 長音符號「ー」在 Unicode 屬於 COMMON，要當成片假名，否則「ビースト」會被切成「ビ」「スト」
            Character.UnicodeScript sc = c == 'ー' ? Character.UnicodeScript.KATAKANA
                    : Character.isLetter(c) ? Character.UnicodeScript.of(c) : null;
            boolean keep = sc == Character.UnicodeScript.HAN || sc == Character.UnicodeScript.KATAKANA;
            if (keep && sc == runScript) {
                run.append(c);
                continue;
            }
            String term = run.toString().toLowerCase(Locale.ROOT);
            if (term.length() >= 2 && !STOPWORDS.contains(term) && !GENERIC_TERMS.contains(term)
                    && !containsAny(term, alwaysSearched)
                    && !isExisting(term, existingNames)) {
                addCandidate(term, domain, termFrequency, domainFrequency);
            }
            run.setLength(0);
            runScript = keep ? sc : null;
            if (keep) run.append(c);
        }
    }

    /** 用空格分詞的語言：每個有意義的單字，以及相鄰兩個單字組成的詞組（toy story） */
    private static void addWordCandidates(String[] words, Language lang, Set<String> alwaysSearched,
                                          Set<String> existingNames, String domain,
                                          Map<String, Integer> termFrequency, Map<String, Set<String>> domainFrequency) {
        int minLen = lang == Language.KO ? 2 : 3;
        String prev = null;
        for (String w : words) {
            boolean ok = w.length() >= minLen && !WORD_STOPWORDS.contains(w) && !w.matches(".*\\d.*")
                    && !alwaysSearched.contains(w) && !isExisting(w, existingNames);
            if (ok) {
                addCandidate(w, domain, termFrequency, domainFrequency);
                if (prev != null) addCandidate(prev + " " + w, domain, termFrequency, domainFrequency);
            }
            prev = ok ? w : null;
        }
    }

    private static void addCandidate(String term, String domain,
                                     Map<String, Integer> termFrequency, Map<String, Set<String>> domainFrequency) {
        termFrequency.merge(term, 1, Integer::sum);
        domainFrequency.computeIfAbsent(term, t -> new HashSet<>()).add(domain);
    }

    private static boolean isNumeric(String str) {
        return str.matches("\\d+");
    }

    /**
     * 是否和已有的關鍵字重複（互相包含）。
     * 單字關鍵字（擦邊拆出來的「桌」「墊」）不參與比對：
     * 否則任何含有該字的詞（桌遊、影評…）都會被誤排除，導致抓不到延伸詞。
     */
    private static boolean isExisting(String term, Set<String> existingNames) {
        for (String ex : existingNames) {
            if (ex.codePointCount(0, ex.length()) < 2) continue;
            if (ex.contains(term) || term.contains(ex)) return true;
        }
        return false;
    }
    
    // 解析網址的輔助方法
    private static String getHost(String urlStr) {
        try {
            String host = java.net.URI.create(urlStr).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }
}