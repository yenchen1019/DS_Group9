import java.util.List;

/** 一次搜尋的輸出：排名後的網站樹與相關資訊。 */
public record SearchResult(
        String rawQuery,
        String searchQuery,
        String secondQuery,     // 第二次搜尋（擴展或周邊），沒有時為 null
        String notice,          // 提醒訊息（例如第二次搜尋失敗），沒有時為 null
        List<Keyword> keywords,
        String source,
        int candidateCount,
        List<Tree> ranked,
        long elapsedMillis) {
}
