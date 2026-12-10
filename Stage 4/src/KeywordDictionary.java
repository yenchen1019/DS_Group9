import java.util.*;

/**
 * 關鍵字 → 類別 的對照表（對應期中報告 2.1 的 11 類加分詞）。
 * 每種語言一份：同一個字在不同語言意思不同（日文「監督」是導演，中文「監督」是監督管理），
 * 混在一起會讓中文新聞的「監督」也被當成電影詞。各語言共用的只有 IMAX、Disney、Marvel 這類英文專有名詞。
 */
public final class KeywordDictionary {
    private final Map<String, KeywordCategory> dict = new LinkedHashMap<>();
    /** 小寫 → 原字串，讓英文查詢不分大小寫 */
    private final Map<String, String> lowerIndex = new HashMap<>();
    private final Language language;

    /** 中文字典 */
    public KeywordDictionary() {
        this(Language.ZH);
    }

    public KeywordDictionary(Language language) {
        this.language = language;
        switch (language) {
            case ZH -> loadChinese();
            case EN -> loadEnglish();
            case ES -> loadSpanish();
            case TH -> loadThai();
            case KO -> loadKorean();
            case JA -> loadJapanese();
            case DE -> loadGerman();
            case FR -> loadFrench();
            case RU -> loadRussian();
        }
        loadShared();
    }

    public Language getLanguage() { return language; }

    /** 各語言共用：英文專有名詞（電影技術、片商、熱門系列）；語言字典已經有的詞不覆蓋 */
    private void loadShared() {
        putIfAbsent(KeywordCategory.TECH, "IMAX", "3D", "4D", "Dolby Cinema");
        putIfAbsent(KeywordCategory.STUDIO, "Disney", "Walt Disney", "Universal", "Warner Bros.", "Warner Brothers",
                "Paramount", "Pixar", "DreamWorks");
        putIfAbsent(KeywordCategory.FRANCHISE, "Marvel", "Star Wars", "Harry Potter", "007");
    }

    /** 英文、西班牙文頁面常直接寫的熱門電影系列與角色英文名 */
    private void loadEnglishFranchises() {
        put(KeywordCategory.FRANCHISE,
                "Avengers", "Iron Man", "Spider-Man", "Spiderman", "Captain America", "Black Panther", "Deadpool",
                "Batman", "Wonder Woman", "Darth Vader", "Yoda", "Hogwarts", "Lord of the Rings",
                "Jurassic Park", "Jurassic World", "Godzilla", "Transformers", "Fast & Furious",
                "Mission: Impossible", "James Bond", "Toy Story", "Buzz Lightyear", "Lion King", "Mickey Mouse",
                "Minions", "Despicable Me", "Shrek", "Kung Fu Panda", "Ghibli", "Totoro", "Spirited Away");
    }

    private void loadEnglish() {
        put(KeywordCategory.CORE, "movie", "movies", "film", "films", "director", "directed by", "starring",
                "trailer", "cinema", "filmography", "full cast");
        put(KeywordCategory.GENRE, "animation", "animated", "horror", "comedy", "romance", "sci-fi",
                "science fiction", "thriller", "documentary", "drama");
        put(KeywordCategory.RELEASE, "box office", "premiere", "release date", "in theaters", "showtimes");
        put(KeywordCategory.BEHIND, "behind the scenes", "filming", "screenplay", "based on the novel");
        put(KeywordCategory.AWARD, "Oscar", "Oscars", "Academy Award", "Golden Globe", "Cannes", "Sundance",
                "Best Picture", "Best Director");
        put(KeywordCategory.REVIEW, "review", "reviews", "rating", "Rotten Tomatoes", "IMDb", "Metacritic", "critics");
        put(KeywordCategory.PLOT, "plot", "spoiler", "spoilers", "ending explained", "sequel", "prequel");
        put(KeywordCategory.FOOD, "popcorn");
        loadEnglishFranchises();
        put(KeywordCategory.MERCH, "merchandise", "merch", "officially licensed", "official licensed",
                "collectible", "movie poster");
    }

    private void loadSpanish() {
        put(KeywordCategory.CORE, "película", "películas", "peli", "pelis", "cine", "director", "dirigida por",
                "protagonizada por", "reparto", "tráiler", "trailer", "filmografía");
        put(KeywordCategory.GENRE, "animación", "animada", "terror", "comedia", "romántica", "ciencia ficción",
                "suspenso", "suspense", "documental", "drama");
        put(KeywordCategory.RELEASE, "estreno", "taquilla", "cartelera", "en cines");
        put(KeywordCategory.BEHIND, "rodaje", "guion", "guión", "detrás de cámaras");
        put(KeywordCategory.AWARD, "Oscar", "Óscar", "premios Goya", "Goya", "Cannes", "mejor película",
                "mejor director");
        put(KeywordCategory.REVIEW, "crítica", "críticas", "reseña", "opinión", "valoración", "puntuación");
        put(KeywordCategory.PLOT, "argumento", "sinopsis", "spoiler", "final explicado", "secuela");
        put(KeywordCategory.FOOD, "palomitas");
        loadEnglishFranchises();
        put(KeywordCategory.FRANCHISE, "Vengadores", "Hombre Araña", "Capitán América", "El Señor de los Anillos",
                "El Rey León", "Mi Vecino Totoro");
        put(KeywordCategory.MERCH, "merchandising", "producto oficial", "licencia oficial", "coleccionable", "póster");
    }

    private void loadGerman() {
        put(KeywordCategory.CORE, "Film", "Filme", "Kino", "Regie", "Regisseur", "Hauptrolle", "Darsteller",
                "Trailer", "Filmografie", "Besetzung", "Spielfilm");
        put(KeywordCategory.GENRE, "Animation", "Animationsfilm", "Zeichentrickfilm", "Horror", "Horrorfilm",
                "Komödie", "Liebesfilm", "Science-Fiction", "Thriller", "Dokumentarfilm", "Drama");
        put(KeywordCategory.RELEASE, "Kinostart", "Premiere", "Einspielergebnis", "im Kino");
        put(KeywordCategory.BEHIND, "Dreharbeiten", "Drehbuch", "hinter den Kulissen");
        put(KeywordCategory.AWARD, "Oscar", "Berlinale", "Goldener Bär", "Cannes", "bester Film");
        put(KeywordCategory.REVIEW, "Kritik", "Filmkritik", "Rezension", "Bewertung");
        put(KeywordCategory.PLOT, "Handlung", "Inhalt", "Spoiler", "Fortsetzung", "Ende erklärt");
        put(KeywordCategory.FOOD, "Popcorn");
        loadEnglishFranchises();
        put(KeywordCategory.MERCH, "Merchandise", "Fanartikel", "Lizenzprodukt", "Sammlerstück", "Filmplakat");
    }

    private void loadFrench() {
        put(KeywordCategory.CORE, "film", "films", "cinéma", "réalisateur", "réalisatrice", "réalisé par",
                "acteur", "actrice", "bande-annonce", "filmographie", "casting");
        put(KeywordCategory.GENRE, "animation", "film d'animation", "dessin animé", "horreur", "comédie",
                "romance", "science-fiction", "thriller", "documentaire", "drame");
        put(KeywordCategory.RELEASE, "sortie", "box-office", "avant-première", "au cinéma", "en salles");
        put(KeywordCategory.BEHIND, "tournage", "scénario", "coulisses");
        put(KeywordCategory.AWARD, "Oscar", "César", "Cannes", "Palme d'or", "meilleur film");
        put(KeywordCategory.REVIEW, "critique", "critiques", "avis", "note des spectateurs", "Allociné");
        put(KeywordCategory.PLOT, "synopsis", "intrigue", "spoiler", "fin expliquée", "suite");
        put(KeywordCategory.FOOD, "pop-corn", "popcorn");
        loadEnglishFranchises();
        put(KeywordCategory.FRANCHISE, "Le Roi Lion", "Mon voisin Totoro", "Le Seigneur des anneaux");
        put(KeywordCategory.MERCH, "produits dérivés", "licence officielle", "objet de collection", "affiche de film");
    }

    private void loadRussian() {
        put(KeywordCategory.CORE, "фильм", "фильмы", "кино", "режиссёр", "режиссер", "в главной роли",
                "актёр", "актер", "актриса", "трейлер", "фильмография", "в ролях");
        put(KeywordCategory.GENRE, "мультфильм", "анимация", "ужасы", "комедия", "мелодрама", "фантастика",
                "триллер", "документальный", "драма");
        put(KeywordCategory.RELEASE, "премьера", "прокат", "кассовые сборы", "в кино", "дата выхода");
        put(KeywordCategory.BEHIND, "съёмки", "съемки", "сценарий", "за кадром");
        put(KeywordCategory.AWARD, "Оскар", "Канны", "Ника", "лучший фильм");
        put(KeywordCategory.REVIEW, "рецензия", "рецензии", "отзывы", "рейтинг", "Кинопоиск", "критика");
        put(KeywordCategory.PLOT, "сюжет", "спойлер", "продолжение", "концовка");
        put(KeywordCategory.FOOD, "попкорн");
        put(KeywordCategory.FRANCHISE, "Мстители", "Железный человек", "Человек-паук", "Гарри Поттер",
                "Властелин колец", "Король Лев", "Тоторо");
        put(KeywordCategory.MERCH, "мерч", "сувениры", "официальная продукция", "коллекционный", "постер");
    }

    private void loadThai() {
        put(KeywordCategory.CORE, "ภาพยนตร์", "หนัง", "ผู้กำกับ", "นักแสดง", "นำแสดง", "ตัวอย่างหนัง",
                "โรงภาพยนตร์", "โรงหนัง", "มูฟวี่", "เดอะมูฟวี่");
        put(KeywordCategory.GENRE, "แอนิเมชัน", "การ์ตูน", "สยองขวัญ", "ตลก", "โรแมนติก", "ไซไฟ", "ระทึกขวัญ",
                "สารคดี", "ดราม่า");
        put(KeywordCategory.RELEASE, "เข้าฉาย", "รายได้", "บ็อกซ์ออฟฟิศ", "รอบฉาย");
        put(KeywordCategory.BEHIND, "เบื้องหลัง", "ถ่ายทำ", "บทภาพยนตร์");
        put(KeywordCategory.AWARD, "ออสการ์", "สุพรรณหงส์");
        put(KeywordCategory.REVIEW, "รีวิว", "รีวิวหนัง", "วิจารณ์", "คะแนน");
        put(KeywordCategory.PLOT, "เรื่องย่อ", "สปอยล์", "ภาคต่อ");
        put(KeywordCategory.FOOD, "ป๊อปคอร์น");
        loadEnglishFranchises();
        put(KeywordCategory.MERCH, "สินค้าลิขสิทธิ์", "ลิขสิทธิ์แท้", "ของสะสม");
    }

    private void loadKorean() {
        put(KeywordCategory.CORE, "영화", "감독", "출연", "주연", "배우", "예고편", "영화관", "극장", "필모그래피");
        put(KeywordCategory.GENRE, "애니메이션", "공포", "코미디", "로맨스", "스릴러", "다큐멘터리", "다큐", "드라마");
        put(KeywordCategory.RELEASE, "개봉", "흥행", "관객", "박스오피스", "상영");
        put(KeywordCategory.BEHIND, "촬영", "비하인드", "각본", "원작");
        put(KeywordCategory.AWARD, "아카데미", "오스카", "청룡영화상", "백상예술대상", "칸 영화제");
        put(KeywordCategory.REVIEW, "리뷰", "평점", "후기", "관람평", "평론");
        put(KeywordCategory.PLOT, "줄거리", "스포", "결말", "속편");
        put(KeywordCategory.FOOD, "팝콘");
        loadEnglishFranchises();
        put(KeywordCategory.MERCH, "굿즈", "공식 굿즈", "정품", "콜라보");
    }

    private void loadJapanese() {
        put(KeywordCategory.CORE, "映画", "監督", "出演", "主演", "予告編", "映画館", "劇場版", "キャスト");
        put(KeywordCategory.GENRE, "アニメ", "アニメーション", "ホラー", "コメディ", "恋愛", "サスペンス", "ドキュメンタリー");
        put(KeywordCategory.RELEASE, "公開", "興行収入", "上映", "劇場公開");
        put(KeywordCategory.BEHIND, "撮影", "メイキング", "脚本", "原作");
        put(KeywordCategory.AWARD, "アカデミー賞", "日本アカデミー賞", "カンヌ", "受賞");
        put(KeywordCategory.REVIEW, "レビュー", "感想", "評価", "口コミ");
        put(KeywordCategory.PLOT, "あらすじ", "ネタバレ", "続編", "結末");
        put(KeywordCategory.FOOD, "ポップコーン");
        loadEnglishFranchises();
        put(KeywordCategory.FRANCHISE, "マーベル", "スター・ウォーズ", "ハリー・ポッター", "ジブリ", "トトロ",
                "千と千尋の神隠し", "ドラえもん", "名探偵コナン");
        put(KeywordCategory.MERCH, "グッズ", "公式グッズ", "コラボ", "限定グッズ");
    }

    private void loadChinese() {
        put(KeywordCategory.CORE, "電影", "上映", "導演", "主演", "片長", "預告", "電影院", "劇場版", "電影版");
        // 負面詞：盜版線上看、博弈、色情網站常見的字；單獨的「線上看」不算（正版串流平台也會寫）
        put(KeywordCategory.NEGATIVE, "線上看小鴨", "小鴨影音", "免費線上看", "高清線上看", "線上看完整版", "盜版",
                "娛樂城", "博弈", "百家樂", "老虎機", "運彩", "色情", "成人影片");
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

    private void putIfAbsent(KeywordCategory category, String... terms) {
        for (String t : terms) {
            if (!contains(t)) put(category, t);
        }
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
