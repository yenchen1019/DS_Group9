import java.util.*;
import java.util.function.Consumer;

/**
 * 前端控制（Singleton）：抓到使用者輸入，交給 QueryProcessor 拆字與設定權重，再傳給 Facade。
 * 命令列（Main）與網頁（Stage 5 的 WebServer）都透過這裡呼叫後端。
 * - onSearch：關鍵字；太長的文字（貼上一整段文章）自動改用文中的重點詞
 */
public class ViewControl {
    private static ViewControl instance;

    /** 超過這麼多字，或超過 20 字而且有句號、問號等句子標點，就當成「一段文字」而不是關鍵字 */
    static final int LONG_INPUT_CHARS = 60;
    private static final int LONG_SENTENCE_CHARS = 20;
    /** 從長文字取幾個重點詞來搜尋 */
    private static final int KEY_TERMS = 2;

    /** 整個搜尋結果的記憶體快取：最多 100 筆、30 分鐘 */
    static final int RESULT_CACHE_SIZE = 100;
    static final long RESULT_CACHE_MILLIS = 30 * 60 * 1000L;
    private final ResultCache<SearchResult> resultCache = new ResultCache<>(RESULT_CACHE_SIZE, RESULT_CACHE_MILLIS);

    private ViewControl() { }

    /** 清掉記憶體快取（測試用，或想強制重新搜尋時） */
    public void clearCache() { resultCache.clear(); }

    public static synchronized ViewControl getInstance() {
        if (instance == null) instance = new ViewControl();
        return instance;
    }

    public SearchResult onSearch(String input, SearchOptions options, Consumer<String> log) throws Exception {
        String query = input == null ? "" : input.trim();
        if (isLongInput(query)) {
            return searchByText(query, "輸入有 " + query.codePointCount(0, query.length()) + " 字", options, log);
        }
        return searchKeyword(query, options, log);
    }

    /** 一段文字 → 重點詞 → 搜尋，並在結果提醒用了哪些重點詞 */
    private SearchResult searchByText(String text, String source, SearchOptions options, Consumer<String> log)
            throws Exception {
        Language lang = Language.detect(text);
        // 先看開頭和結尾有沒有「決定」（例如「……到底要選什麼啦，好啦看鋼鐵人好了」）
        String decision = findDecision(text);
        if (decision != null) {
            String notice = source + "，從開頭和結尾找到你的決定：「" + decision + "」";
            if (log != null) log.accept("【長文字】" + notice);
            return searchKeyword(decision, options, log).withNotice(notice);
        }
        List<String> terms = SemanticAnalyzer.keyTerms(text, lang,
                Facade.getInstance().getDictionary(lang).entries().keySet(), KEY_TERMS);
        if (terms.isEmpty()) throw new IllegalArgumentException("文字裡找不到可以搜尋的重點詞");
        String query = quoteTerms(terms);
        String notice = source + "，改用文中的重點詞搜尋：" + query;
        if (log != null) log.accept("【長文字】" + notice);
        return searchKeyword(query, options, log).withNotice(notice);
    }

    // ================== 長文字：從開頭和結尾找出「決定」 ==================
    // 人講話常常一路猶豫，最後才說出決定（「……好啦看鋼鐵人好了」），或一開始就先講（「我要看鋼鐵人，因為……」）。
    // 所以只看「最後兩句」和「開頭兩句」，中間猶豫的部分不看：
    //   要有「決定語氣」（好了、就看、決定、我要看…），而且沒有否定、猶豫（不要、可是、怕…）
    // 再把句子裡的語氣詞（好啦、看、好了…）去掉，剩下的就是要搜尋的東西。都找不到就交給原本的重點詞分析。

    private static final java.util.regex.Pattern CLAUSE_SPLIT = java.util.regex.Pattern.compile("[，,、；;。！？!?…\\n]+");
    private static final java.util.regex.Pattern DECISION_CUE = java.util.regex.Pattern.compile(
            ".*(好了|就看|決定|乾脆|我要看|我想看|想看|來部|來一部|找一部|就選|選這).*");
    private static final java.util.regex.Pattern HESITATION = java.util.regex.Pattern.compile(
            ".*(不要|不想|不對|不過|可是|但是|但|怕|又不是|會不會|沒什麼|睡不著|看不懂|很差|太.{1,6}了|好像|嗎|呢|？|\\?).*");
    /** 語氣詞、動詞：長的先去掉（「好啦」要比「好」先處理） */
    private static final String[] FILLERS = {
            "到底要選什麼", "好啦", "好了", "算了", "乾脆", "不然", "還是", "那就", "我要看", "我想看", "想要看", "想看",
            "來一部", "來部", "找一部", "一部", "就選", "決定", "最後", "我要", "我想", "想要", "看看", "看",
            "那", "就", "吧", "啦", "欸", "誒", "啊", "喔", "哦", "選", "要", "想", "部", "了"};
    /** 去掉語氣詞後只剩這些，等於沒講要看什麼（「我想看電影」） */
    private static final Set<String> GENERIC_CORE = Set.of("電影", "影片", "片", "一下", "什麼", "東西");

    static String findDecision(String text) {
        List<String> clauses = new ArrayList<>();
        for (String c : CLAUSE_SPLIT.split(text)) if (!c.isBlank()) clauses.add(c.trim());
        if (clauses.size() < 2) return null;
        List<Integer> order = new ArrayList<>();
        for (int i : new int[]{clauses.size() - 1, clauses.size() - 2, 0, 1}) {
            if (i >= 0 && i < clauses.size() && !order.contains(i)) order.add(i);
        }
        for (int i : order) {
            String c = clauses.get(i);
            if (HESITATION.matcher(c).matches() || !DECISION_CUE.matcher(c).matches()) continue;
            String core = stripFillers(c);
            int n = core.codePointCount(0, core.length());
            if (n >= 2 && n <= 20 && !GENERIC_CORE.contains(core)) return core;
        }
        return null;
    }

    static String stripFillers(String clause) {
        String core = clause;
        for (String f : FILLERS) core = core.replace(f, "");
        return core.replaceAll("^[跟和與有關的\\s]+|[的\\s]+$", "").trim();
    }

    /** 重點詞各自加上「」，查詢解析時才會整個保留（不然「為了與你相遇」會在「與」切開） */
    static String quoteTerms(List<String> terms) {
        StringBuilder sb = new StringBuilder();
        for (String t : terms) {
            if (sb.length() > 0) sb.append(' ');
            sb.append('「').append(t).append('」');
        }
        return sb.toString();
    }

    private SearchResult searchKeyword(String input, SearchOptions options, Consumer<String> log) throws Exception {
        Facade facade = Facade.getInstance();
        // 同樣的查詢、同樣的選項，30 分鐘內直接回傳上次的結果（離線清單 seeds.txt 不快取）
        boolean cacheable = options.cache && facade.getSearchApiClient() != null
                && facade.getSearchApiClient().hasCache();
        String cacheKey = input.trim() + "\u0001" + options.signature();
        long start = System.currentTimeMillis();
        if (cacheable) {
            SearchResult cached = resultCache.get(cacheKey);
            if (cached != null) {
                if (log != null) log.accept("【快取】「" + input.trim() + "」使用 " + resultCache.ageSeconds(cacheKey)
                        + " 秒前的搜尋結果（30 分鐘內相同的搜尋直接回傳）");
                return cached.withElapsedMillis(System.currentTimeMillis() - start);
            }
        }
        // 用 Unicode 文字系統判斷查詢的語言，再用那個語言的字典拆字
        List<Keyword> keywords = facade.getQueryProcessor(Language.detect(input)).parse(input);
        if (keywords.isEmpty()) throw new IllegalArgumentException("請輸入關鍵字");
        SearchResult result = facade.distribute("S", input, keywords, options, log);
        // 「直接搜尋」的對照結果沒拿到（例如網路逾時）時不存進快取，下次搜尋會再試一次
        boolean baselineMissing = options.baseline && result.baselineQuery() != null && result.baseline().isEmpty();
        if (cacheable && !baselineMissing) resultCache.put(cacheKey, result);
        return result;
    }

    /** 是不是一段文字（而不是關鍵字）：很長，或中等長度但有句子標點 */
    static boolean isLongInput(String text) {
        int n = text.codePointCount(0, text.length());
        return n > LONG_INPUT_CHARS || (n > LONG_SENTENCE_CHARS && text.matches("(?s).*[。！？；.!?;].*"));
    }
}
