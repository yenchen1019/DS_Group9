import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 分數說明：把一個網站的總分拆開，讓使用者看得懂「為什麼排這個名次」。
 *
 *   首頁分數 = 查詢相關 + 電影詞（× 相關係數） + 標題加權 + 負面詞
 *   網站分數 = 首頁分數 + 子網頁貢獻（每往下一層 × 0.5）
 *   總分     = 網站分數 × 網站係數 + 網站加分（電影資料網站 ×2 + 30、新聞八卦 ×0.5）
 *
 * 各部分加起來會等於排名用的總分（Ranker.adjustedScore）。
 */
public record ScoreExplanation(
        double topic,          // 首頁：查詢詞、延伸詞、拆字
        double movie,          // 首頁：電影相關詞（已乘相關係數）
        double title,          // 首頁：標題加權（關鍵字在標題多算的分數）
        double negative,       // 首頁：負面詞扣分（0 或負數）
        double factor,         // 首頁：相關係數（1、0.6、0.3）
        double rootScore,      // 首頁分數
        double children,       // 子網頁貢獻
        double siteScore,      // 網站分數 = 首頁 + 子網頁
        String siteRule,       // 網站加權說明（沒有時為空字串）
        double total) {        // 總分

    public static ScoreExplanation of(Tree tree) {
        Node root = tree.getRoot();
        double rootScore = root.getSum();
        double site = tree.getScore();
        return new ScoreExplanation(root.getTopicPart(), root.getMoviePart(), root.getTitlePart(),
                root.getNegativePart(), root.getRelevanceFactor(), rootScore, site - rootScore, site,
                Ranker.siteRule(root.getUrl()), Ranker.adjustedScore(tree));
    }

    /** 一行說明，例如：查詢相關 15 + 電影詞 120 + 標題加權 30 = 首頁 165；子網頁 +40；電影資料網站 ×2 + 30 → 440 */
    public String summary() {
        List<String> parts = new ArrayList<>();
        if (topic != 0) parts.add("查詢相關 " + num(topic));
        if (movie != 0) parts.add("電影詞 " + num(movie) + (factor < 1 ? "（×" + num(factor) + "，沒提到查詢詞）" : ""));
        if (title != 0) parts.add("標題加權 " + num(title));
        if (negative != 0) parts.add("負面詞 " + num(negative));
        StringBuilder sb = new StringBuilder();
        sb.append(parts.isEmpty() ? "沒有命中關鍵字" : String.join(" + ", parts).replace("+ 負面詞 -", "− 負面詞 "));
        sb.append(" = 首頁 ").append(num(rootScore));
        if (Math.abs(children) >= 0.05) sb.append("；子網頁 +").append(num(children));
        if (!siteRule.isEmpty()) sb.append("；").append(siteRule);
        sb.append(" → 總分 ").append(num(total));
        return sb.toString();
    }

    static String num(double d) {
        double r = Math.round(d * 10) / 10.0;
        return r == Math.floor(r) ? String.valueOf((long) r) : String.format(Locale.ROOT, "%.1f", r);
    }
}
