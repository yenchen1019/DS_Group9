import java.util.*;

/** 關鍵字 → 類別 的對照表（對應期中報告 2.1 的 11 類加分詞）。 */
public class KeywordDictionary {
    private final Map<String, KeywordCategory> dict = new LinkedHashMap<>();
    /** 小寫 → 原字串，讓英文查詢不分大小寫 */
    private final Map<String, String> lowerIndex = new HashMap<>();

    public KeywordDictionary() {
        loadDefaults();
    }

    public final void loadDefaults() {
        put(KeywordCategory.CORE, "電影", "上映", "導演", "主演", "片長", "預告", "電影院");
        put(KeywordCategory.GENRE, "動作", "愛情", "喜劇", "恐怖", "科幻", "懸疑", "動畫", "紀錄片");
        put(KeywordCategory.TECH, "IMAX", "3D", "4D", "VR 演唱會", "Dolby Cinema");
        put(KeywordCategory.RELEASE, "場次", "戲院", "票房", "分級", "首映");
        put(KeywordCategory.BEHIND, "幕後", "花絮", "拍攝", "取景", "原著");
        put(KeywordCategory.AWARD, "奧斯卡", "金馬獎", "坎城影展", "威尼斯影展", "柏林影展", "日舞影展",
                "最佳影片", "最佳導演");
        put(KeywordCategory.STUDIO, "Disney", "迪士尼", "Walt Disney", "Universal", "環球影業",
                "Warner Bros.", "Warner Brothers", "華納兄弟", "Paramount", "派拉蒙", "中影股份有限公司");
        put(KeywordCategory.CINEMA, "威秀", "秀泰", "美麗華", "國賓", "樂聲影城", "哈拉影城", "總督數位影城",
                "喜樂時代影城", "光點華山電影館", "光點台北", "誠品電影院", "真善美劇院");
        put(KeywordCategory.REVIEW, "影評", "心得", "評價", "推薦", "無雷", "評分", "口碑", "專業評價", "爛番茄");
        put(KeywordCategory.PLOT, "劇透", "暴雷", "彩蛋", "片尾片段", "致敬", "劇情反轉", "開放式結局", "劇情");
        put(KeywordCategory.FOOD, "爆米花", "碳酸飲料", "熱狗", "吉拿棒", "電影套餐");

        // 電影周邊商品頁常不寫「電影」兩字，而是寫作品或角色名稱（例如「鋼鐵人 滑鼠桌墊」），
        // 所以列出熱門電影系列與角色。刻意不收「超人」「小丑」「金剛」這類也常出現在一般詞裡的名字
        // （超人氣、小丑魚、金剛經），避免誤加分。想到新的作品直接加在這裡。
        put(KeywordCategory.FRANCHISE,
                "漫威", "Marvel", "復仇者聯盟", "鋼鐵人", "蜘蛛人", "美國隊長", "雷神索爾", "浩克", "黑寡婦",
                "奇異博士", "黑豹", "死侍", "星際異攻隊", "蝙蝠俠", "神力女超人", "正義聯盟",
                "星際大戰", "Star Wars", "黑武士", "尤達", "哈利波特", "Harry Potter", "霍格華茲", "魔戒",
                "侏羅紀公園", "侏羅紀世界", "哥吉拉", "變形金剛", "玩命關頭", "不可能的任務", "007",
                "玩具總動員", "巴斯光年", "胡迪", "冰雪奇緣", "艾莎", "獅子王", "米奇", "米老鼠", "小美人魚",
                "皮克斯", "Pixar", "怪獸電力公司", "海底總動員", "腦筋急轉彎", "小小兵", "神偷奶爸",
                "史瑞克", "功夫熊貓", "吉卜力", "宮崎駿", "龍貓", "神隱少女", "魔女宅急便", "霍爾的移動城堡");
        // 電影周邊詞：不收單獨的「周邊」，避免「捷運站周邊」這類地點描述被加分
        put(KeywordCategory.MERCH, "電影周邊", "周邊商品", "官方周邊", "正版周邊", "聯名", "官方授權",
                "正版授權", "電影主題", "電影海報");
    }

    private void put(KeywordCategory category, String... terms) {
        for (String t : terms) {
            dict.put(t, category);
            lowerIndex.put(t.toLowerCase(Locale.ROOT), t);
        }
    }

    /** 查詢某個詞屬於哪一類；不在表中回傳 QUERY */
    public KeywordCategory lookup(String term) {
        String key = lowerIndex.get(term.toLowerCase(Locale.ROOT));
        return key == null ? KeywordCategory.QUERY : dict.get(key);
    }

    public boolean contains(String term) {
        return lowerIndex.containsKey(term.toLowerCase(Locale.ROOT));
    }

    /** 回傳字典裡的標準寫法（例如 imax → IMAX） */
    public String canonical(String term) {
        String key = lowerIndex.get(term.toLowerCase(Locale.ROOT));
        return key == null ? term : key;
    }

    public double getWeight(String term) {
        return lookup(term).getWeight();
    }

    public Map<String, KeywordCategory> entries() {
        return Collections.unmodifiableMap(dict);
    }

    public int size() { return dict.size(); }
}
