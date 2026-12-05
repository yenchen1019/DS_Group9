import java.util.List;
import java.util.Locale;

/** 一次搜尋的輸出：排名後的網站樹與相關資訊。 */
public record SearchResult(
        String rawQuery,
        Language language,      // 查詢的語言（依 Unicode 文字系統判斷）
        String searchQuery,
        String secondQuery,     // 第二次搜尋（擴展或周邊），沒有時為 null
        String notice,          // 提醒訊息（例如第二次搜尋失敗），沒有時為 null
        List<Keyword> keywords,
        String source,
        int candidateCount,
        List<Tree> ranked,
        long elapsedMillis,
        String baselineQuery,   // 比較用：直接搜尋的查詢字串（使用者輸入的原始查詢，不補「電影」）
        List<Node> baseline) {  // 比較用：直接搜尋 baselineQuery 時搜尋引擎的前幾名（原始順序）；沒有時為空清單

    /** 沒有比較資料的版本（舊的呼叫方式照常可用） */
    public SearchResult(String rawQuery, Language language, String searchQuery, String secondQuery, String notice,
                        List<Keyword> keywords, String source, int candidateCount, List<Tree> ranked,
                        long elapsedMillis) {
        this(rawQuery, language, searchQuery, secondQuery, notice, keywords, source, candidateCount, ranked,
                elapsedMillis, null, List.of());
    }

    /** 在提醒訊息前面加上一句（例如「輸入太長，改用文中的重點詞」） */
    public SearchResult withNotice(String extra) {
        String merged = notice == null || notice.isBlank() ? extra : extra + "；" + notice;
        return new SearchResult(rawQuery, language, searchQuery, secondQuery, merged, keywords, source,
                candidateCount, ranked, elapsedMillis, baselineQuery, baseline);
    }

    /** 換掉耗時（快取命中時顯示這次實際花的時間，而不是當初搜尋的時間） */
    public SearchResult withElapsedMillis(long millis) {
        return new SearchResult(rawQuery, language, searchQuery, secondQuery, notice, keywords, source,
                candidateCount, ranked, millis, baselineQuery, baseline);
    }

    /**
     * 這個網站在「直接搜尋」結果裡排第幾名（1 起算）；不在前幾名裡回傳 0。
     * 給畫面顯示「直接搜尋第 X 名 → 現在第 Y 名」。
     */
    public int baselineRank(Tree tree) {
        String key = compareKey(tree.getRoot().getUrl());
        for (int i = 0; i < baseline.size(); i++) {
            if (compareKey(baseline.get(i).getUrl()).equals(key)) return i + 1;
        }
        return 0;
    }

    /** 比較兩個網址是否同一頁：忽略 http/https、www.、結尾斜線、#錨點、大小寫 */
    static String compareKey(String url) {
        if (url == null) return "";
        String u = url.trim().toLowerCase(Locale.ROOT);
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        u = u.replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }
}
