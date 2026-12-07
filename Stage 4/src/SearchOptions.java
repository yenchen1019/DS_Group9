/** 一次搜尋的參數。 */
public class SearchOptions {
    public int limit = 10;          // 從搜尋 API 取幾筆候選網站
    public int maxChildren = 4;     // 每個網頁最多展開幾個子連結
    public int depth = 1;           // 子頁展開幾層（Root 為第 0 層）
    public int top = 5;             // 最後顯示前幾名；結果不滿這麼多個時才會往下找（紀錄片、周邊、擴大搜尋）
    public int timeoutSeconds = 6;  // 單一網頁下載逾時
    public int siteTimeoutSeconds = 15; // 一輪搜尋所有網站（整棵樹）一起處理的逾時，超過的網站只用標題和摘要計分
    public String filter;           // 篩選條件，例如「動畫」或「2024」
    public boolean expand = true;   // 是否做語意分析與第二次擴展搜尋（關掉可省一半搜尋 API 額度）
    public boolean baseline = true; // 是否取得「直接搜尋原始查詢」的前幾名給畫面比較（擴大搜尋沒搜過時多用 1 次 API）
    public boolean cache = true;    // 是否使用快取（搜尋 API 結果 24 小時、整個搜尋結果 30 分鐘）；--no-cache 關閉

    /** 會影響搜尋結果的選項，記憶體快取用它分辨「同樣的搜尋」 */
    public String signature() {
        return limit + "|" + maxChildren + "|" + depth + "|" + top + "|" + timeoutSeconds + "|"
                + siteTimeoutSeconds + "|" + (filter == null ? "" : filter) + "|" + expand + "|" + baseline;
    }
}
