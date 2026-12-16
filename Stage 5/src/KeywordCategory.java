/**
 * 關鍵字類別與權重（對應期中報告 2.1）。
 * QUERY：使用者輸入、但不在字典中的詞（例如「狗」）。
 * EXTENDED：語意分析找出的延伸詞。SPLIT：查詢詞拆出的單字（例如「桌墊」→ 桌、墊）。
 * FRANCHISE / MERCH：電影作品與角色、電影周邊詞，讓「鋼鐵人桌墊」這種沒寫「電影」兩字的周邊商品也能加分。
 * NEGATIVE：盜版、博弈、色情等負面詞，扣分壓低這類網頁（電影搜尋很容易搜到盜版線上看網站）。
 */
public enum KeywordCategory {
    /** Stage 4：語意分析找出的延伸關鍵字 */
    EXTENDED("延伸詞", 2),
    /** Stage 4：查詢詞拆出的單字（擦邊計分）；只命中拆字的網頁，電影分和完全沒命中一樣打折 */
    SPLIT("拆字", 2),
    CORE("核心詞", 10),
    FRANCHISE("電影作品與角色", 4),
    MERCH("電影周邊", 3),
    GENRE("類型", 5),
    QUERY("查詢詞", 5),
    TECH("電影技術", 4),
    RELEASE("上映資訊", 3),
    BEHIND("幕後資訊", 3),
    AWARD("獎項與影展", 3),
    STUDIO("製片公司", 2.5),
    CINEMA("影城名稱", 2),
    REVIEW("評價與口碑", 1),
    PLOT("劇情細節", 1),
    FOOD("飲食", 1),
    /** 負面詞：每出現一次扣 15 分（比一個核心詞 +10 還重），不受相關係數打折 */
    NEGATIVE("負面詞", -15);

    private final String label;
    private final double weight;

    KeywordCategory(String label, double weight) {
        this.label = label;
        this.weight = weight;
    }

    public String getLabel() { return label; }

    public double getWeight() { return weight; }
}
