import java.util.List;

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
        long elapsedMillis) {

    /** 在提醒訊息前面加上一句（例如「輸入太長，改用文中的重點詞」「圖片辨識為：柴犬」） */
    public SearchResult withNotice(String extra) {
        String merged = notice == null || notice.isBlank() ? extra : extra + "；" + notice;
        return new SearchResult(rawQuery, language, searchQuery, secondQuery, merged, keywords, source,
                candidateCount, ranked, elapsedMillis);
    }
}
