import java.util.*;

/** 一個 Node 就是一個網頁。 */
public class Node {
    // 祖先與小孩
    private Node ancestor;
    private final List<Node> children = new ArrayList<>();

    // 網頁基本資訊（由搜尋 API 提供）
    private String title;
    private final String url;
    private final String snippet;
    private int originalRank;   // 在搜尋 API 結果中的原始名次（子頁為 0）

    // 正文與子連結（由 HtmlHandler 讀取）
    private String body = "";
    private List<HtmlHandler.Link> subLinks = new ArrayList<>();
    private String fetchError;

    // 分數；無法讀取的網頁只用 title + snippet 計分
    private List<Keyword> keywords = new ArrayList<>();
    private Map<String, Integer> titleCounts = new HashMap<>();   // 每個關鍵字在標題出現的次數
    private double sum;
    // 分數說明（calculateSum 時記下，各部分加起來 = sum；給畫面顯示「為什麼這個分數」）
    private double partTopic, partMovie, partTitle, partNegative, partFactor = 1.0;
    private boolean accessible;
    private boolean queryRequired;   // 使用者的查詢中有沒有「查詢詞」(QUERY)

    /** 每個電影詞（非查詢詞）在單頁最多計算的次數 */
    public static final int KEYWORD_CAP = 10;
    /** 只命中延伸詞、沒命中查詢詞時，電影分的係數 */
    public static final double BORDERLINE_FACTOR = 0.6;
    /** 查詢詞、延伸詞都沒命中（只有拆字或什麼都沒有）時，電影分的係數 */
    public static final double NO_TOPIC_FACTOR = 0.3;
    /**
     * 標題加權：關鍵字出現在標題時，除了本來算的 1 次，再多算 TITLE_BONUS 次（標題的一次 = 內文的 3 次）。
     * 標題寫著「電影」和內文某處提到「電影」，相關程度差很多（期中報告 2.1：關鍵字出現的位置）。
     */
    public static final int TITLE_BONUS = 2;

    public Node(String title, String url, String snippet) {
        this.title = title == null ? "" : title;
        this.url = url;
        this.snippet = snippet == null ? "" : snippet;
    }

    /** 下載並解析本頁；失敗時記錄原因，之後只用 title + snippet 計分 */
    public void fetch(HtmlHandler handler, UrlFilter filter) {
        if (!filter.canFetch(url)) {
            fetchError = "robots.txt 不允許";
            return;
        }
        try {
            HtmlHandler.Page page = handler.fetch(url);
            String pageTitle = handler.getPageName(page.html());
            if (title.isEmpty()) title = pageTitle;
            body = handler.getBody(page.html());
            subLinks = handler.getSubLinkWithText(page.html(), page.finalUrl());
            accessible = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fetchError = "中斷";
        } catch (Exception e) {
            fetchError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    /**
     * 用 HtmlHandler 找到的 href 建立子節點（只取同網站的連結）。
     * 連結文字含有關鍵字的優先，其次照網頁中出現的順序；這樣比較不會只抓到選單連結。
     * 子節點先不下載，由 SearchKeywordCommand 平行下載。
     */
    public List<Node> buildChildren(Tree tree, UrlFilter filter, int maxChildren, TermMatcher matcher) {
        List<Node> added = new ArrayList<>();
        if (!accessible || maxChildren <= 0) return added;
        String host = hostOf(url);
        List<HtmlHandler.Link> relevant = new ArrayList<>(), others = new ArrayList<>();
        for (HtmlHandler.Link link : subLinks) {
            if (!filter.isAllowed(link.url()) || !sameSite(host, hostOf(link.url())) || !filter.canFetch(link.url())) continue;
            (matcher.count(link.text()).isEmpty() ? others : relevant).add(link);
        }
        relevant.addAll(others);
        for (HtmlHandler.Link link : relevant) {
            if (added.size() >= maxChildren) break;
            Node child = new Node("", link.url(), "");
            if (tree.append(this, child)) added.add(child);
        }
        return added;
    }

    /** 計算每個關鍵字在網頁中出現的次數 */
    public void buildKeywords(TermMatcher matcher, Map<String, KeywordCategory> categories) {
        String text = title + " " + snippet + " " + body;
        queryRequired = categories.containsValue(KeywordCategory.QUERY);
        titleCounts = matcher.count(title);
        keywords = new ArrayList<>();
        for (Map.Entry<String, Integer> e : matcher.count(text).entrySet()) {
            KeywordCategory c = categories.getOrDefault(e.getKey(), KeywordCategory.QUERY);
            keywords.add(new Keyword(e.getKey(), c, e.getValue()));
        }
        keywords.sort((a, b) -> Double.compare(b.getScore(), a.getScore()));
    }

    /**
     * 計算單頁分數：
     *   主題分 = Σ 查詢詞(QUERY) 次數 × 權重 + Σ 延伸詞(EXTENDED)/拆字(SPLIT) min(次數, 上限) × 權重
     *   電影分 = Σ 其他電影詞 min(次數, 上限) × 權重
     *   負面分 = Σ 負面詞 min(次數, 上限) × 權重（權重是負的，不受相關係數打折）
     *   單頁分數 = max(0, 主題分 + 電影分 × 相關係數 + 負面分)
     * - 標題加權：出現在標題的關鍵字每次多算 TITLE_BONUS 次。
     * - 每個電影詞最多算 KEYWORD_CAP 次：避免很長的網頁（演員維基百科「電影」×185）只靠字數衝到第一。
     * - 相關係數：使用者有輸入查詢詞時，頁面有命中查詢詞 ×1、只有延伸詞 ×0.6、只有拆字或都沒有 ×0.3。
     *   拆字（「吸管」→ 吸）只是擦邊，「吸血鬼」不該因為有「吸」就和講吸管的網頁一樣高分；
     *   讓「跟查詢主題有關」比「電影詞很多」更重要。查詢全是字典詞（例如「動畫電影」）時一律 ×1。
     */
    public double calculateSum() {
        double topic = 0, movie = 0, negative = 0, titleTopic = 0, titleMovie = 0;
        boolean hitQuery = false, hitExtended = false;
        for (Keyword k : keywords) {
            int capped = Math.min(k.getCount(), KEYWORD_CAP);
            double title = Math.min(titleCounts.getOrDefault(k.getName(), 0), KEYWORD_CAP) * TITLE_BONUS * k.getWeight();
            switch (k.getCategory()) {
                case QUERY -> { topic += k.getScore(); titleTopic += title; hitQuery |= k.getCount() > 0; }
                case EXTENDED -> { topic += capped * k.getWeight(); titleTopic += title; hitExtended |= k.getCount() > 0; }
                case SPLIT -> { topic += capped * k.getWeight(); titleTopic += title; }
                case NEGATIVE -> negative += capped * k.getWeight() + title;
                default -> { movie += capped * k.getWeight(); titleMovie += title; }
            }
        }
        double factor = !queryRequired || hitQuery ? 1.0 : hitExtended ? BORDERLINE_FACTOR : NO_TOPIC_FACTOR;
        partTopic = topic;
        partMovie = movie * factor;
        partTitle = titleTopic + titleMovie * factor;
        partNegative = negative;
        partFactor = factor;
        sum = Math.max(0, partTopic + partMovie + partTitle + partNegative);
        return sum;
    }

    /** 分數說明：主題分（查詢詞、延伸詞、拆字）、電影詞（已乘相關係數）、標題加權、負面詞、相關係數 */
    public double getTopicPart() { return partTopic; }
    public double getMoviePart() { return partMovie; }
    public double getTitlePart() { return partTitle; }
    public double getNegativePart() { return partNegative; }
    public double getRelevanceFactor() { return partFactor; }

    /** 給篩選條件用：本頁是否包含某個字 */
    public boolean containsText(String term) {
        String t = term.toLowerCase(Locale.ROOT);
        return (title + " " + snippet + " " + body).toLowerCase(Locale.ROOT).contains(t);
    }

    static String hostOf(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static boolean sameSite(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        return stripWww(a).equals(stripWww(b));
    }

    private static String stripWww(String h) {
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    public int getLevel() {
        int level = 0;
        for (Node n = ancestor; n != null; n = n.ancestor) level++;
        return level;
    }

    void addChild(Node child) {
        child.ancestor = this;
        children.add(child);
    }

    public boolean isRoot() { return ancestor == null; }
    public Node getAncestor() { return ancestor; }
    public List<Node> getChildren() { return children; }
    public List<Keyword> getKeywords() { return keywords; }
    public String getTitle() { return title; }
    public String getUrl() { return url; }
    public String getSnippet() { return snippet; }
    public String getBody() { return body; }
    public double getSum() { return sum; }
    public boolean isAccessible() { return accessible; }
    public String getFetchError() { return fetchError; }
    public int getOriginalRank() { return originalRank; }
    public void setOriginalRank(int r) { originalRank = r; }

    @Override
    public String toString() {
        return String.format("%s (%s) 單頁分數 %.1f", title.isEmpty() ? "(無標題)" : title, url, sum);
    }
}
