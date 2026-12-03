/**
 * 搜尋結果的類別，也是最後的排列順序：電影 > 紀錄片 > 電影周邊 > 影片 > 其他相關。
 * 同一類內依分數排序。只命中拆字（「吸管」→「吸」血鬼）的網站不顯示。
 */
public enum ResultType {
    MOVIE("電影"),
    DOCUMENTARY("相關紀錄片"),
    MERCH("電影周邊"),
    VIDEO("影片"),
    OTHER("其他相關");

    private final String label;

    ResultType(String label) { this.label = label; }

    public String getLabel() { return label; }
}
