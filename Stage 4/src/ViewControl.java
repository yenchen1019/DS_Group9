import java.util.*;
import java.util.function.Consumer;

/**
 * 前端控制（Singleton）：抓到使用者輸入，交給 QueryProcessor 拆字與設定權重，再傳給 Facade。
 * 命令列（Main）與網頁（Stage 5 的 WebServer）都透過這裡呼叫後端。三種搜尋方式：
 * - onSearch：關鍵字；太長的文字（貼上一整段文章）自動改用文中的重點詞
 * - onSearchFile：上傳檔案（txt、md、csv、html、docx），用檔案內容的重點詞搜尋
 * - onSearchImage：圖片網址，用 Google Lens 找相似的網頁，再用它們標題的共同詞搜尋
 */
public class ViewControl {
    private static ViewControl instance;

    /** 超過這麼多字，或超過 20 字而且有句號、問號等句子標點，就當成「一段文字」而不是關鍵字 */
    static final int LONG_INPUT_CHARS = 60;
    private static final int LONG_SENTENCE_CHARS = 20;
    /** 從長文字、檔案、圖片取幾個重點詞來搜尋 */
    private static final int KEY_TERMS = 2;

    private ViewControl() { }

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

    /** 上傳檔案搜尋：讀出檔案內容，用重點詞搜尋（很短的檔案直接當關鍵字） */
    public SearchResult onSearchFile(String fileName, byte[] data, SearchOptions options, Consumer<String> log)
            throws Exception {
        String text = FileText.extract(fileName, data).trim();
        if (text.isEmpty()) throw new IllegalArgumentException("檔案裡沒有文字");
        if (!isLongInput(text) && text.codePointCount(0, text.length()) <= LONG_SENTENCE_CHARS) {
            return searchKeyword(text, options, log).withNotice("檔案「" + fileName + "」的內容：" + text);
        }
        return searchByText(text, "檔案「" + fileName + "」", options, log);
    }

    /** 以圖搜圖：Google Lens 找相似的網頁，取它們標題裡共同的詞當關鍵字 */
    public SearchResult onSearchImage(String imageUrl, SearchOptions options, Consumer<String> log) throws Exception {
        Facade facade = Facade.getInstance();
        if (facade.getSearchApiClient() == null) throw new IllegalStateException("尚未設定 SearchApiClient");
        List<Node> matches = facade.getSearchApiClient().searchImage(imageUrl);
        if (matches.isEmpty()) throw new IllegalArgumentException("Google Lens 找不到和這張圖片相似的網頁");
        String terms = quoteTerms(imageKeyTerms(matches));
        if (terms.isBlank()) throw new IllegalArgumentException("辨識不出這張圖片可以拿來搜尋的內容");
        if (log != null) log.accept("【以圖搜圖】圖片辨識為：" + terms);
        return searchKeyword(terms, options, log).withNotice("圖片辨識為：" + terms);
    }

    /**
     * 相似網頁標題裡的共同詞：先用中文的方式找（出現在至少 2 個不同網站的詞，例如「柴犬」），
     * 找不到再依標題的主要語言找（Shiba Inu）。
     */
    static List<String> imageKeyTerms(List<Node> matches) {
        UrlFilter filter = new UrlFilter(new HtmlHandler(5));
        List<Tree> trees = new ArrayList<>();
        StringBuilder titles = new StringBuilder();
        for (Node n : matches) {
            trees.add(new Tree(new Node(n.getTitle(), n.getUrl(), ""), filter));
            titles.append(n.getTitle()).append('\n');
        }
        List<String> zh = SemanticAnalyzer.extractExtendedKeywords(trees, List.of(), KEY_TERMS, Language.ZH);
        if (!zh.isEmpty()) return zh;
        Language lang = Language.detect(titles.toString());
        List<String> other = SemanticAnalyzer.extractExtendedKeywords(trees, List.of(), KEY_TERMS, lang);
        if (!other.isEmpty()) return other;
        return SemanticAnalyzer.keyTerms(titles.toString(), lang,
                Facade.getInstance().getDictionary(lang).entries().keySet(), KEY_TERMS);
    }

    /** 一段文字 → 重點詞 → 搜尋，並在結果提醒用了哪些重點詞 */
    private SearchResult searchByText(String text, String source, SearchOptions options, Consumer<String> log)
            throws Exception {
        Language lang = Language.detect(text);
        List<String> terms = SemanticAnalyzer.keyTerms(text, lang,
                Facade.getInstance().getDictionary(lang).entries().keySet(), KEY_TERMS);
        if (terms.isEmpty()) throw new IllegalArgumentException("文字裡找不到可以搜尋的重點詞");
        String query = quoteTerms(terms);
        String notice = source + "，改用文中的重點詞搜尋：" + query;
        if (log != null) log.accept("【長文字】" + notice);
        return searchKeyword(query, options, log).withNotice(notice);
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
        // 用 Unicode 文字系統判斷查詢的語言，再用那個語言的字典拆字
        List<Keyword> keywords = facade.getQueryProcessor(Language.detect(input)).parse(input);
        if (keywords.isEmpty()) throw new IllegalArgumentException("請輸入關鍵字");
        return facade.distribute("S", input, keywords, options, log);
    }

    /** 是不是一段文字（而不是關鍵字）：很長，或中等長度但有句子標點 */
    static boolean isLongInput(String text) {
        int n = text.codePointCount(0, text.length());
        return n > LONG_INPUT_CHARS || (n > LONG_SENTENCE_CHARS && text.matches("(?s).*[。！？；.!?;].*"));
    }
}
