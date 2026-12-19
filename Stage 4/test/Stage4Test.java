import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 不需要網路與 API 金鑰的測試：在本機開一個小網站，用 seeds 模式跑完整流程。
 * 執行：./run.sh test
 */
public class Stage4Test {
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        testQueryProcessor();
        testTermMatcher();
        testStage4();
        testLanguages();
        testLongText();
        testPipeline();
        testCache();
        testEvaluate();
        System.out.println(failures == 0 ? "\n全部測試通過" : "\n失敗 " + failures + " 項");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void testQueryProcessor() {
        QueryProcessor qp = new QueryProcessor(new KeywordDictionary());
        check("有狗的動畫電影", names(qp.parse("有狗的動畫電影")), List.of("狗", "動畫", "電影"));
        check("全形與引號", names(qp.parse("「玩具總動員」　ＩＭＡＸ")), List.of("玩具總動員", "IMAX"));
        check("狗和貓", names(qp.parse("狗和貓")), List.of("狗", "貓"));
        check("郁方", names(qp.parse("郁方")), List.of("郁方"));
        List<Keyword> kws = qp.parse("狗");
        check("狗 的類別", kws.get(0).getCategory(), KeywordCategory.QUERY);
        check("沒有核心詞時補「電影」", qp.buildSearchQuery("狗", kws), "狗 電影");
        check("有核心詞時不補", qp.buildSearchQuery("狗 電影", qp.parse("狗 電影")), "狗 電影");
    }

    static void testTermMatcher() {
        TermMatcher m = new TermMatcher(List.of("電影", "電影院", "劇情", "劇情反轉", "3D"));
        Map<String, Integer> c = m.count("去電影院看電影，劇情反轉很好看，3D 版本，不是 3DS");
        check("最長匹配", c, Map.of("電影院", 1, "電影", 1, "劇情反轉", 1, "3D", 1));
    }

    static void testPipeline() throws Exception {
        Map<String, String> pages = new HashMap<>();
        pages.put("/movie", page("忠犬小八 電影介紹",
                "這是一部關於狗的電影，導演拍攝了很多狗的鏡頭。<a href=\"/movie/review\">影評</a>"
                        + "<a href=\"/movie/cast\">演員</a><a href=\"https://other.example/x\">外站</a>"
                        + "<a href=\"/movie\">回首頁</a>"));
        pages.put("/movie/review", page("影評", "影評：狗狗演技很好，推薦。"));
        pages.put("/movie/cast", page("演員", "主演名單"));
        pages.put("/pet", page("養狗須知", "狗 狗 狗 飼料與疫苗"));
        pages.put("/short", page("狗", "這是一部關於狗的電影介紹頁面，內容完全正常。"));
        pages.put("/shop1", page("加大桌墊", "桌墊 售價 299 元，免運，加入購物車，現貨供應"));
        pages.put("/shop2", page("滑鼠桌墊", "桌墊 特價 199 元，運費另計，宅配到府，商品規格"));
        for (int i = 1; i <= 5; i++) pages.put("/dog" + i, page("狗電影" + i, "這部電影的導演拍攝了很多狗，上映後票房很好，主演是狗"));
        pages.put("/yu", page("郁方", "郁方 主演的電影作品"));
        pages.put("/blank", "<html><head></head><body><div id=\"app\"></div></body></html>");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = pages.get(ex.getRequestURI().getPath());
            int code = body == null ? 404 : 200;
            byte[] bytes = (body == null ? "not found" : body).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        Path seeds = Files.createTempFile("seeds", ".txt");
        Files.writeString(seeds, base + "/pet | 養狗須知 | 寵物\n" + base + "/movie | 忠犬小八 | 狗 電影\n"
                + base + "/movie#dup | 重複 | 重複\n");
        Path cfg = Files.createTempFile("cfg", ".properties");
        Files.writeString(cfg, "SEARCH_PROVIDER=SEEDS\nSEEDS_FILE=" + seeds.toString().replace("\\", "/") + "\n");

        try {
            Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(new AppConfig(cfg)));
            SearchOptions opt = new SearchOptions();
            SearchResult r = ViewControl.getInstance().onSearch("狗", opt, null);

            check("重複網址只留一個", r.candidateCount(), 2);
            Tree first = r.ranked().get(0);
            check("電影網頁排第一", first.getRoot().getUrl(), base + "/movie");
            check("原排名是第 2", first.getRoot().getOriginalRank(), 2);

            // 比較：直接搜尋原始查詢（不補「電影」）的前幾名，保留搜尋引擎原本的順序
            check("比較：直接搜尋的查詢是使用者輸入的「狗」", r.baselineQuery(), "狗");
            check("比較：直接搜尋第 1 名是寵物網頁", r.baseline().get(0).getUrl(), base + "/pet");
            check("比較：電影網頁在直接搜尋是第 2 名", r.baselineRank(first), 2);
            check("比較：直接搜尋最多取 top 筆", r.baseline().size() <= opt.top, true);
            SearchOptions noBaseline = new SearchOptions();
            noBaseline.baseline = false;
            SearchResult rNo = ViewControl.getInstance().onSearch("狗", noBaseline, null);
            check("--no-baseline：沒有比較資料", rNo.baseline().isEmpty() && rNo.baselineQuery() == null, true);
            check("比較網址時忽略 https、www、結尾斜線",
                    SearchResult.compareKey("https://www.Example.com/a/"), SearchResult.compareKey("http://example.com/a#top"));
            check("只展開同網站、不重複的子頁", first.getRoot().getChildren().size(), 2);

            double expected = first.getRoot().getSum();
            for (Node c : first.getRoot().getChildren()) expected += c.getSum() * 0.5;
            check("網站總分 = 根頁 + Σ子頁×0.5", round(first.getScore()), round(expected));

            // 手算根頁分數：標題+摘要+正文中 狗×3(查詢詞+5)、電影×3(核心詞+10)、導演×1(核心詞+10)、拍攝×1(+3)、影評×1(+1)
            check("根頁分數", round(first.getRoot().getSum()), 3 * 5 + 3 * 10 + 10 + 3 + 1.0);

            HtmlHandler h = new HtmlHandler(5);
            check("標題只有一個字也能讀取", canFetch(h, base + "/short"), true);
            check("沒標題又沒文字的網頁視為無效", canFetch(h, base + "/blank"), false);

            SearchOptions noExpand = new SearchOptions();
            noExpand.expand = false;
            SearchResult r2 = ViewControl.getInstance().onSearch("狗", noExpand, null);
            check("--no-expand 也能正常排序", r2.ranked().get(0).getRoot().getUrl(), base + "/movie");

            SearchOptions filtered = new SearchOptions();
            filtered.filter = "導演";
            check("篩選條件", ViewControl.getInstance().onSearch("狗", filtered, null).ranked().size(), 1);

            // 依序往下找：電影 → 紀錄片 → 電影周邊；結果不滿 top 個時也往下找來補
            List<String> logs = new ArrayList<>();
            ViewControl.getInstance().onSearch("狗", new SearchOptions(), logs::add);
            check("有電影但不滿 10 個：補找紀錄片", logs.stream().anyMatch(m -> m.contains("【紀錄片搜尋】結果只有")), true);
            check("有電影但不滿 10 個：最後擴大搜尋", logs.stream().anyMatch(m -> m.contains("【擴大搜尋】")), true);

            StringBuilder dogSeeds = new StringBuilder();
            for (int i = 1; i <= 5; i++) dogSeeds.append(base).append("/dog").append(i).append(" | 狗電影").append(i).append(" | 狗\n");
            Files.writeString(seeds, dogSeeds.toString());
            SearchOptions top5 = new SearchOptions();
            top5.top = 5;
            logs.clear();
            SearchResult enough = ViewControl.getInstance().onSearch("狗", top5, logs::add);
            check("有電影且滿 top 個：不再往下找", logs.stream().anyMatch(m -> m.contains("【紀錄片搜尋】")), false);
            check("有電影且滿 top 個：結果都是電影", enough.ranked().stream().allMatch(t -> t.getType() == ResultType.MOVIE), true);
            check("第一次搜尋已有 top 筆電影：不做延伸搜尋", logs.stream().anyMatch(m -> m.contains("【擴展搜尋】")), false);
            check("第一次搜尋已有 top 筆電影：記錄原因", logs.stream().anyMatch(m -> m.contains("不需要延伸搜尋")), true);

            Files.writeString(seeds, base + "/shop1 | 加大桌墊 | 桌墊\n" + base + "/shop2 | 滑鼠桌墊 | 桌墊\n");
            SearchOptions top2 = new SearchOptions();
            top2.top = 2;
            logs.clear();
            ViewControl.getInstance().onSearch("桌墊", top2, logs::add);
            check("沒有電影：改找紀錄片", logs.stream().anyMatch(m -> m.contains("沒有找到相關電影，改找")), true);
            check("沒有電影也沒有紀錄片：改找電影周邊", logs.stream().anyMatch(m -> m.contains("沒有找到相關電影或紀錄片")), true);

            Files.writeString(seeds, base + "/yu | 郁方 | 郁方 主演\n");
            SearchOptions top1 = new SearchOptions();
            top1.top = 1;
            logs.clear();
            ViewControl.getInstance().onSearch("郁方", top1, logs::add);
            check("人名：沒有電影時找紀錄片", logs.stream().anyMatch(m -> m.contains("【紀錄片搜尋】")), true);
            check("人名：不找電影周邊", logs.stream().anyMatch(m -> m.contains("【周邊搜尋】")), false);

            // 結果滿 top 個、也有電影，但全都只沾到拆字（申），沒有網頁提到完整的「申惟旻」：仍要往下找
            StringBuilder borderline = new StringBuilder();
            for (int i = 1; i <= 5; i++) borderline.append(base).append("/shen").append(i).append(" | 申電影").append(i).append(" | 申 電影 導演\n");
            Files.writeString(seeds, borderline.toString());
            logs.clear();
            ViewControl.getInstance().onSearch("申惟旻", new SearchOptions(), logs::add);
            check("只有擦邊電影：不算找到電影，改找紀錄片", logs.stream().anyMatch(m -> m.contains("沒有網頁提到完整的「申惟旻」")), true);
            check("只有擦邊電影：用原始查詢擴大搜尋", logs.stream().anyMatch(m -> m.contains("【擴大搜尋】還沒有網頁提到完整的「申惟旻」")), true);
            UrlFilter ufShen = new UrlFilter(new HtmlHandler(5));
            Tree shenVideo = new Tree(new Node("中阮/申惟旻", "https://www.youtube.com/c", "高手觀摩"), ufShen);
            Tree shenMovie = new Tree(new Node("我們的電影", "https://zh.wikipedia.org/a", "申 電影"), ufShen);
            check("有網站含完整查詢詞", SearchKeywordCommand.hasExactMatch(List.of(shenMovie, shenVideo), List.of("申惟旻")), true);
            check("只有擦邊網站", SearchKeywordCommand.hasExactMatch(List.of(shenMovie), List.of("申惟旻")), false);

            // 長文字：改用重點詞搜尋，並在結果提醒
            Files.writeString(seeds, base + "/movie | 忠犬小八 | 狗 電影\n");
            String longText = "我昨天看了忠犬小八這部電影，忠犬小八真的很感人。忠犬小八每天都在車站等主人，大家一定要看忠犬小八。";
            SearchResult longR = ViewControl.getInstance().onSearch(longText, new SearchOptions(), null);
            check("長文字：改用重點詞搜尋", longR.notice() != null && longR.notice().contains("改用文中的重點詞搜尋：「忠犬小八」"), true);

            // 往下找的搜尋失敗：在送出紀錄片搜尋前刪掉 seeds 檔，之後的搜尋都會失敗，應保留第一次的結果
            Files.writeString(seeds, base + "/shop1 | 加大桌墊 | 桌墊\n" + base + "/shop2 | 滑鼠桌墊 | 桌墊\n");
            SearchResult r3 = ViewControl.getInstance().onSearch("桌墊", new SearchOptions(), msg -> {
                if (msg.contains("【紀錄片搜尋】")) {
                    try { Files.deleteIfExists(seeds); } catch (Exception ignored) { }
                }
            });
            check("之後的搜尋失敗時保留第一次結果", r3.ranked().size(), 2);
            check("之後的搜尋失敗時顯示提醒", r3.notice() != null && r3.notice().contains("搜尋失敗"), true);
        } finally {
            server.stop(0);
        }
    }

    /** Stage 4 新功能：拆字擦邊、擦邊過濾、人名判斷、評分係數、語意分析、標題去重 */
    static void testStage4() {
        QueryProcessor qp = new QueryProcessor(new KeywordDictionary());

        // 拆字擦邊：只拆不在字典裡、2 字以上的查詢詞，虛字不拆
        check("拆字：有狗的動畫電影 不拆", SearchKeywordCommand.charsToSplit(qp.parse("有狗的動畫電影")), List.of());
        check("拆字：桌墊 → 桌、墊", SearchKeywordCommand.charsToSplit(qp.parse("桌墊")), List.of("桌", "墊"));
        check("拆字：引號內的虛字、常見字不拆", SearchKeywordCommand.charsToSplit(qp.parse("\"狗的一生\"")), List.of("狗"));
        check("拆字：量子力學 只拆 量、力（子、學太常見）", SearchKeywordCommand.charsToSplit(qp.parse("量子力學")), List.of("量", "力"));
        check("拆字：學生 全是常見字，不拆", SearchKeywordCommand.charsToSplit(qp.parse("學生")), List.of());
        check("拆字：吸管 → 吸、管（具體的字照拆）", SearchKeywordCommand.charsToSplit(qp.parse("吸管")), List.of("吸", "管"));
        check("拆字：申惟旻 → 申、惟、旻", SearchKeywordCommand.charsToSplit(qp.parse("申惟旻")), List.of("申", "惟", "旻"));
        check("擦邊詞：量子力學 不含常見字", SearchKeywordCommand.borderlineTerms(qp.parse("量子力學")), List.of("量子力學", "量", "力"));

        // 擦邊過濾用的詞
        check("擦邊詞：有狗的動畫電影", SearchKeywordCommand.borderlineTerms(qp.parse("有狗的動畫電影")), List.of("狗"));
        check("擦邊詞：桌墊", SearchKeywordCommand.borderlineTerms(qp.parse("桌墊")), List.of("桌墊", "桌", "墊"));
        check("擦邊詞：動畫電影", SearchKeywordCommand.borderlineTerms(qp.parse("動畫電影")), List.of("動畫"));
        check("擦邊詞：只有核心詞不過濾", SearchKeywordCommand.borderlineTerms(qp.parse("電影")), List.of());

        // 人名判斷
        check("人名：郁方", qp.buildSearchQuery("郁方", qp.parse("郁方")), "郁方 電影作品 主演");
        check("人名：歐陽娜娜", qp.buildSearchQuery("歐陽娜娜", qp.parse("歐陽娜娜")), "歐陽娜娜 電影作品 主演");
        check("人名：申惟旻", qp.buildSearchQuery("申惟旻", qp.parse("申惟旻")), "申惟旻 電影作品 主演");
        check("人名：傅培梅", qp.buildSearchQuery("傅培梅", qp.parse("傅培梅")), "傅培梅 電影作品 主演");
        check("非人名：桌墊", qp.buildSearchQuery("桌墊", qp.parse("桌墊")), "桌墊 電影");
        check("非人名：龍貓", qp.buildSearchQuery("龍貓", qp.parse("龍貓")), "龍貓 電影");

        // 評分：電影詞每頁最多算 10 次；沒命中查詢詞時電影分打折
        Map<String, KeywordCategory> cats = new LinkedHashMap<>();
        cats.put("狗", KeywordCategory.QUERY);
        cats.put("寵物", KeywordCategory.EXTENDED);
        cats.put("吸", KeywordCategory.SPLIT);
        cats.put("電影", KeywordCategory.CORE);
        TermMatcher tm = new TermMatcher(cats.keySet());
        String movies = "電影".repeat(15);
        check("評分：命中查詢詞，電影詞最多算 10 次", pageScore(tm, cats, "狗" + movies), 5 + 10 * 10.0);
        check("評分：只命中延伸詞，電影分 ×0.6", pageScore(tm, cats, "寵物" + movies), 2 + 10 * 10 * 0.6);
        check("評分：都沒命中，電影分 ×0.3", pageScore(tm, cats, movies), 10 * 10 * 0.3);
        check("評分：只命中拆字，電影分 ×0.3", pageScore(tm, cats, "吸" + movies), 2 + 10 * 10 * 0.3);
        check("評分：查詢詞不設上限", pageScore(tm, cats, "狗".repeat(20)), 20 * 5.0);
        // 標題加權：出現在標題的關鍵字一次算 3 次（多算 TITLE_BONUS = 2 次）
        check("標題加權：關鍵字在摘要", pageScore(tm, cats, "", "狗 電影"), 5 + 10.0);
        check("標題加權：同樣的關鍵字在標題，分數 ×3", pageScore(tm, cats, "狗 電影", ""), (5 + 10) * 3.0);
        check("標題加權：標題和摘要都有，各自計算", pageScore(tm, cats, "電影", "狗 電影"), 5 + 10 * 2 + 10 * 2.0);
        // 負面詞：盜版、博弈網站扣分，不受相關係數打折，最低 0 分
        KeywordDictionary zhDict = new KeywordDictionary();
        check("負面詞：免費線上看是負面詞", zhDict.lookup("免費線上看"), KeywordCategory.NEGATIVE);
        check("負面詞：單獨的「線上看」不是負面詞", zhDict.contains("線上看"), false);
        Map<String, KeywordCategory> negCats = new LinkedHashMap<>(cats);
        negCats.put("導演", KeywordCategory.CORE);
        negCats.put("主演", KeywordCategory.CORE);
        negCats.put("免費線上看", KeywordCategory.NEGATIVE);
        TermMatcher negTm = new TermMatcher(negCats.keySet());
        check("負面詞：每次扣 15 分", pageScore(negTm, negCats, "狗 電影 導演 主演 免費線上看"), 5 + 30 - 15.0);
        check("負面詞：扣到最低 0 分", pageScore(negTm, negCats, "電影 免費線上看 免費線上看 免費線上看"), 0.0);
        check("負面詞：使用者自己搜的負面詞當查詢詞", qp.parse("博弈").get(0).getCategory(), KeywordCategory.QUERY);

        // 分數說明：各部分加起來等於總分
        Node expl = new Node("狗 電影", "https://www.imdb.com/title/x", "電影 導演 免費線上看");
        expl.buildKeywords(negTm, negCats);
        expl.calculateSum();
        check("分數說明：查詢相關（狗 ×1）", expl.getTopicPart(), 5.0);
        check("分數說明：電影詞（電影 ×2、導演 ×1）", expl.getMoviePart(), 30.0);
        check("分數說明：標題加權（狗、電影在標題，各多算 2 次）", expl.getTitlePart(), (5 + 10) * 2.0);
        check("分數說明：負面詞", expl.getNegativePart(), -15.0);
        check("分數說明：各部分加起來 = 單頁分數", round(expl.getTopicPart() + expl.getMoviePart() + expl.getTitlePart()
                + expl.getNegativePart()), round(expl.getSum()));
        Tree explTree = new Tree(expl, new UrlFilter(new HtmlHandler(5)));
        explTree.computeScore();
        ScoreExplanation se = ScoreExplanation.of(explTree);
        check("分數說明：電影資料網站的加權", se.siteRule(), "電影資料網站 ×2 + 30");
        check("分數說明：總分和排名用的分數一致", round(se.total()), round(Ranker.adjustedScore(explTree)));
        check("分數說明：一行說明", se.summary(),
                "查詢相關 5 + 電影詞 30 + 標題加權 30 − 負面詞 15 = 首頁 50；電影資料網站 ×2 + 30 → 總分 130");
        Node noTopic = new Node("", "https://x.example/", "電影 電影");
        noTopic.buildKeywords(negTm, negCats);
        noTopic.calculateSum();
        check("分數說明：沒提到查詢詞時標出相關係數", noTopic.getRelevanceFactor(), 0.3);

        // 語意分析：殘字、單字關鍵字、《片名》
        UrlFilter uf = new UrlFilter(new HtmlHandler(5));
        List<Tree> trees = new ArrayList<>();
        String[][] fake = {
                {"https://a.example/1", "4部寵物電影《為了與你相遇》最好哭", "為了與你相遇講述寵物狗的冒險喜劇"},
                {"https://b.example/2", "十大狗狗電影：為了與你相遇", "《為了與你相遇》寵物冒險喜劇，還有桌遊"},
                {"https://c.example/3", "桌遊改編寵物電影", "桌遊冒險喜劇動畫"}};
        for (String[] f : fake) trees.add(new Tree(new Node(f[1], f[0], f[2]), uf));
        List<Keyword> kws = qp.parse("有狗的動畫電影");
        kws.add(new Keyword("桌", KeywordCategory.SPLIT, 0));
        List<String> ext = SemanticAnalyzer.extractExtendedKeywords(trees, kws, 10);
        check("語意分析：不出現殘字「了與你」", ext.contains("了與你"), false);
        check("語意分析：被長詞包含的「冒險喜」淘汰", ext.contains("冒險喜"), false);
        check("語意分析：《片名》整個當延伸詞", ext.contains("為了與你相遇"), true);
        check("語意分析：單字關鍵字不會擋掉「桌遊」", ext.contains("桌遊"), true);
        List<Tree> junk = new ArrayList<>();
        junk.add(new Tree(new Node("電影好物MOVIE TOWN猜電影滑鼠墊", "https://j.example/1", "猜電影滑鼠墊"), uf));
        junk.add(new Tree(new Node("SAME電影好物MOVIE TOWN猜電影滑鼠墊", "https://k.example/2", "猜電影滑鼠墊"), uf));
        List<String> junkExt = SemanticAnalyzer.extractExtendedKeywords(junk, qp.parse("桌墊"), 10);
        check("語意分析：不出現中英混雜的殘字", junkExt.stream().anyMatch(t -> t.matches(".*[a-z0-9].*")), false);
        check("語意分析：不出現含「電影」的片段", junkExt.stream().anyMatch(t -> t.contains("電影")), false);
        List<Tree> dogTrees = List.of(new Tree(new Node("狗狗電影推薦", "https://q.example/1", "十部狗狗電影"), uf),
                new Tree(new Node("必看狗狗電影", "https://r.example/2", "狗狗電影清單"), uf));
        check("語意分析：不出現切到「電影」一半的片段（狗狗電）",
                SemanticAnalyzer.extractExtendedKeywords(dogTrees, qp.parse("狗"), 10).contains("狗狗電"), false);
        // 一般詞：「原因」「人知」出現在不同網域也不當延伸詞；有意義的「中阮」照常保留
        List<Tree> shenTrees = List.of(
                new Tree(new Node("申惟旻 中阮演出", "https://s1.example/1", "不為人知的原因，中阮獨奏"), uf),
                new Tree(new Node("中阮/申惟旻 高手觀摩", "https://s2.example/2", "鮮為人知的原因"), uf),
                new Tree(new Node("申惟旻 中阮", "https://s3.example/3", "原因揭曉"), uf));
        List<String> shenExt = SemanticAnalyzer.extractExtendedKeywords(shenTrees, qp.parse("申惟旻"), 10);
        check("語意分析：一般詞「原因」不當延伸詞", shenExt.contains("原因"), false);
        // 相關主題：「烏拉呀哈」的網頁都在講烏薩奇 → 找得到「烏薩奇」當相關主題
        List<Tree> usagiTrees = List.of(
                new Tree(new Node("我也有會講話的烏薩奇了！烏拉呀哈", "https://www.facebook.com/v/1", "烏拉呀哈呀哈烏拉 #吉伊卡哇 #烏薩奇"), uf),
                new Tree(new Node("好喜歡烏薩奇這幾段語音包 烏拉呀哈", "https://www.threads.com/p/2", "吉伊卡哇 烏薩奇每天這樣烏拉呀哈"), uf));
        List<String> usagiTopics = SemanticAnalyzer.extractExtendedKeywords(usagiTrees, qp.parse("烏拉呀哈"), 3);
        check("相關主題：烏拉呀哈 → 烏薩奇或吉伊卡哇", usagiTopics.contains("烏薩奇") || usagiTopics.contains("吉伊卡哇"), true);
        check("相關主題：標題裡出現在 2 個網站的詞才選（烏薩奇）",
                SearchKeywordCommand.chooseTopic(usagiTrees, List.of("烏薩奇")), "烏薩奇");
        List<Tree> schoolTrees = List.of(
                new Tree(new Node("申某某 熱門同學會", "https://a.example/1", "大學同學"), uf),
                new Tree(new Node("某大學 碩專班名單", "https://b.example/2", "大學入學"), uf),
                new Tree(new Node("某某大學 指導教授", "https://c.example/3", "大學"), uf));
        check("相關主題：籠統的「大學」不選", SearchKeywordCommand.chooseTopic(schoolTrees, List.of("大學")), null);
        check("相關主題：只在摘要出現的詞不選", SearchKeywordCommand.chooseTopic(usagiTrees, List.of("呀哈烏拉")), null);
        check("語意分析：成語片段「人知」不當延伸詞", shenExt.contains("人知"), false);
        check("語意分析：有意義的「中阮」照常保留", shenExt.contains("中阮"), true);
        check("一般詞只擋完全相同的詞：「時間旅行」不算一般詞", SemanticAnalyzer.GENERIC_TERMS.contains("時間旅行"), false);

        // 電影周邊：作品/角色與周邊詞會加分；購物頁面判斷
        KeywordDictionary dict = new KeywordDictionary();
        check("字典：鋼鐵人是電影作品與角色", dict.lookup("鋼鐵人"), KeywordCategory.FRANCHISE);
        check("字典：官方授權是電影周邊詞", dict.lookup("官方授權"), KeywordCategory.MERCH);
        Map<String, KeywordCategory> merchCats = new LinkedHashMap<>(dict.entries());
        merchCats.put("桌墊", KeywordCategory.QUERY);
        TermMatcher merchMatcher = new TermMatcher(merchCats.keySet());
        check("周邊：鋼鐵人桌墊分數高於普通桌墊",
                pageScore(merchMatcher, merchCats, "漫威官方授權 鋼鐵人 桌墊") > pageScore(merchMatcher, merchCats, "加大 桌墊"), true);
        check("購物頁面：商品頁", SearchKeywordCommand.looksLikeShoppingPage("桌墊 售價 299 元 免運 加入購物車"), true);
        check("購物頁面：電影介紹不是", SearchKeywordCommand.looksLikeShoppingPage("忠犬小八 電影介紹 導演 上映 影評"), false);

        // 相關紀錄片：講這個東西的紀錄片；商品、只沾到邊的不算
        Tree docCup = new Tree(new Node("陶藝紀錄片試片", "https://d.example/1", "陶藝家做出粉紅色杯子的釉色實驗紀錄片"), uf);
        Tree docWine = new Tree(new Node("柯南果然是紀錄片", "https://d.example/2", "要做這個實驗你家要有紅酒杯"), uf);
        Tree merchDoc = new Tree(new Node("權志龍紀錄片 限定款 電影主題雙層杯子", "https://d.example/3", "現貨"), uf);
        Tree merchCup = new Tree(new Node("電影造型杯子的比價推薦", "https://d.example/4", "威秀限定"), uf);
        List<String> cup = List.of("杯子");
        check("紀錄片：講杯子的紀錄片", SearchKeywordCommand.isDocumentaryAbout(docCup, cup), true);
        check("紀錄片：只提到紅酒杯不算", SearchKeywordCommand.isDocumentaryAbout(docWine, cup), false);
        check("紀錄片：名字有紀錄片的商品不算", SearchKeywordCommand.isDocumentaryAbout(merchDoc, cup), false);
        check("商品頁：標題有比價", SearchKeywordCommand.isProductPage(merchCup.getRoot()), true);
        check("商品頁：標題有尺寸", SearchKeywordCommand.isProductPage(
                new Node("電競滑鼠墊電影武士劍- 31.5 x 11.8 高清印刷桌墊", "https://p.example/1", "")), true);
        check("商品頁：標題有容量", SearchKeywordCommand.isProductPage(
                new Node("陶瓷塗層保冰杯 887ml", "https://p.example/2", "")), true);
        check("不是商品頁：70mm IMAX 放映", SearchKeywordCommand.isProductPage(
                new Node("《沙丘》70mm IMAX 場次", "https://p.example/3", "")), false);
        // 結果分類與排列：電影 > 紀錄片 > 電影周邊 > 影片 > 其他相關
        Map<String, KeywordCategory> tc = new LinkedHashMap<>(new KeywordDictionary().entries());
        tc.put("杯子", KeywordCategory.QUERY);
        TermMatcher tmc = new TermMatcher(tc.keySet());
        Tree movie = scoredTree("杯子 電影", "https://m.example/1", "這部電影的導演拍攝杯子，上映後票房很好，主演很多", tmc, tc);
        Tree doc = scoredTree("杯子紀錄片", "https://m.example/2", "陶藝家製作杯子的紀錄片，記錄杯子從土到成品，杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子", tmc, tc);
        Tree merch = scoredTree("電影造型杯子 比價", "https://m.example/3", "威秀限定杯子", tmc, tc);
        Tree video = scoredTree("杯子開箱", "https://www.youtube.com/watch?v=abc", "杯子影片", tmc, tc);
        Tree reel = scoredTree("杯子", "https://www.instagram.com/reel/xyz/", "杯子", tmc, tc);
        Tree other = scoredTree("杯子怎麼洗", "https://o.example/1", "杯子清潔小技巧", tmc, tc);
        check("分類：電影", SearchKeywordCommand.classify(movie, cup), ResultType.MOVIE);
        check("分類：紀錄片", SearchKeywordCommand.classify(doc, cup), ResultType.DOCUMENTARY);
        check("分類：電影周邊", SearchKeywordCommand.classify(merch, cup), ResultType.MERCH);
        check("分類：YouTube 影片", SearchKeywordCommand.classify(video, cup), ResultType.VIDEO);
        check("分類：Reels", SearchKeywordCommand.classify(reel, cup), ResultType.VIDEO);
        Tree movieReel = scoredTree("11.13《杯子人生》影后真槍實彈上陣", "https://www.instagram.com/reel/abc/", "導演拍攝杯子的故事", tmc, tc);
        check("分類：講某部電影的宣傳短片算電影", SearchKeywordCommand.classify(movieReel, cup), ResultType.MOVIE);
        Tree trailer = scoredTree("《杯子人生》正式預告", "https://www.youtube.com/watch?v=t1", "杯子", tmc, tc);
        check("分類：YouTube 電影預告片算電影", SearchKeywordCommand.classify(trailer, cup), ResultType.MOVIE);
        Tree bookVideo = scoredTree("《杯子大全》開箱", "https://www.youtube.com/watch?v=b1", "杯子開箱影片", tmc, tc);
        check("分類：有書名號但沒提到電影的影片仍是影片", SearchKeywordCommand.classify(bookVideo, cup), ResultType.VIDEO);
        Tree enVideo = scoredTree("Frozen (2013) Movie | Kristen Bell", "https://www.youtube.com/watch?v=en1", "Elsa and Anna", tmc, tc);
        check("分類：英文標題寫著 Movie 的影片算電影", SearchKeywordCommand.classify(enVideo, cup), ResultType.MOVIE);
        Tree biliMovie = scoredTree("威震八方_电影_bilibili", "https://www.bilibili.com/video/BV1abc", "简介：恶霸横行", tmc, tc);
        check("分類：簡體字「电影」的影片也算電影", SearchKeywordCommand.classify(biliMovie, cup), ResultType.MOVIE);
        Tree foodShop = scoredTree("杯子雲集安心餐點｜冷凍商品", "https://shop.example/cup", "購物車 加入購物車 冷凍水餃", tmc, tc);
        check("分類：跟電影無關的商品頁不算周邊", SearchKeywordCommand.classify(foodShop, cup) != ResultType.MERCH, true);
        check("直接搜尋分類：跟電影無關的商品不算周邊", WebServer.baselineTypeLabel(new Node("八方雲集安心餐點｜冷凍商品", "https://www.8way.com.tw/product", "水餃、鍋貼")), "其他");
        check("直接搜尋分類：電影藍光是周邊", WebServer.baselineTypeLabel(new Node("威震八方 藍光BD 商品", "https://www.ruten.com.tw/item/1", "電影藍光")), "周邊");
        check("直接搜尋分類：講電影的影片算電影", WebServer.baselineTypeLabel(new Node("威震八方_电影_bilibili", "https://www.bilibili.com/bangumi/media/md1/", "简介")), "電影");
        Tree cinema = scoredTree("劇場版杯子(國語版)", "https://www.showtimes.com.tw/programs/12857/", "上映日期：2026-08-07", tmc, tc);
        check("分類：影城網站的節目頁算電影", SearchKeywordCommand.classify(cinema, cup), ResultType.MOVIE);
        Tree filmArticle = scoredTree("你看懂《杯子》了嗎？", "https://crossing.example/1", "這次推出的《劇場版杯子：人魚島的秘密》改編自原作", tmc, tc);
        check("分類：摘要寫著劇場版的文章算電影", SearchKeywordCommand.classify(filmArticle, cup), ResultType.MOVIE);
        check("分類：其他相關", SearchKeywordCommand.classify(other, cup), ResultType.OTHER);
        check("排列：電影 > 紀錄片 > 周邊 > 影片 > 其他",
                SearchKeywordCommand.orderByType(List.of(other, video, merch, doc, movie), cup),
                List.of(movie, doc, merch, video, other));
        Tree news = scoredTree("看電影吸不到飲料 杯子", "https://n.example/1", "看電影時杯子掉了，電影院裡電影很好看，電影 電影", tmc, tc);
        check("分類：只提到看電影的新聞不算電影", SearchKeywordCommand.classify(news, cup), ResultType.OTHER);
        Tree ytDoc = scoredTree("杯子紀錄片", "https://www.youtube.com/watch?v=doc", "陶藝家製作杯子的紀錄片，杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子", tmc, tc);
        check("分類：YouTube 上的紀錄片仍算紀錄片", SearchKeywordCommand.classify(ytDoc, cup), ResultType.DOCUMENTARY);
        Tree setn = scoredTree("看電影杯子掉了", "https://www.setn.com/news/1", "電影 導演 上映 票房 電影 電影 杯子", tmc, tc);
        check("分類：新聞網站的生活新聞不算電影", SearchKeywordCommand.classify(setn, cup), ResultType.OTHER);
        Tree premiere = scoredTree("杯子京都首映主角們盛裝出席", "https://news.tvbs.com.tw/life/1", "電影 首映 首映 首映 導演 電影院 取景 拍攝 杯子", tmc, tc);
        check("分類：新聞標題寫著首映的報導算電影", SearchKeywordCommand.classify(premiere, cup), ResultType.MOVIE);
        Tree portal = scoredTree("首張顯微照片問世啟發新思路", "https://hlj.people.com.cn/n2/2020/c1.html", "拍攝 拍攝 拍攝 拍攝 拍攝 紀錄片 推薦 杯子", tmc, tc);
        check("分類：入口新聞網站的科學報導不算電影", SearchKeywordCommand.classify(portal, cup), ResultType.OTHER);
        Tree docNews = scoredTree("杯子紀錄片上線", "https://hlj.people.com.cn/n2/2020/c2.html",
                "紀錄片 電影 電影 電影 電影 電影 電影 電影 電影 電影 電影 導演 導演 導演 導演 導演 上映 上映 "
                        + "杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子 杯子", tmc, tc);
        check("分類：新聞網站標題寫著紀錄片仍算紀錄片", SearchKeywordCommand.classify(docNews, cup), ResultType.DOCUMENTARY);
        check("Google 轉址：goto 網址要換掉", SearchApiClient.isGoogleRedirect("https://www.google.com/goto?url=CAESbQ"), true);
        check("Google 轉址：一般網址不用換", SearchApiClient.isGoogleRedirect("https://www.google.com/search?q=x"), false);
        check("Google 轉址：/url?q= 直接解出目標", SearchApiClient.unwrapPlainRedirect("https://www.google.com/url?q=https%3A%2F%2Fyololab.net%2Fa&sa=U"), "https://yololab.net/a");
        check("Google 轉址：從 Location 標頭取得", SearchApiClient.targetFromResponse("https://th.wikipedia.org/wiki/x", ""), "https://th.wikipedia.org/wiki/x");
        check("Google 轉址：從轉址頁面的 HTML 取得", SearchApiClient.targetFromResponse(null,
                "<meta content=\"0;url=https://www.gstatic.com/a\"><a href=\"https://central.co.th/chiikawa?a=1&amp;b=2\">"), "https://central.co.th/chiikawa?a=1&b=2");
        Tree listBlog = scoredTree("十部跟杯子有關的時空旅行電影", "https://vocus.example/1", "天能、你的名字", tmc, tc);
        check("分類：標題寫著電影的文章算電影", SearchKeywordCommand.classify(listBlog, cup), ResultType.MOVIE);
        Tree snippetFilm = scoredTree("杯子的故事", "https://blog.example/2", "這部片在蘇丹斯電影節首映，講一個杯子的旅程", tmc, tc);
        check("分類：摘要寫著首映的網頁算電影", SearchKeywordCommand.classify(snippetFilm, cup), ResultType.MOVIE);
        check("直接搜尋分類：標題寫著電影的文章算電影", WebServer.baselineTypeLabel(new Node("6部狗奴必催淚電影", "https://www.marieclaire.com.tw/1", "賽車狗")), "電影");
        check("直接搜尋分類：生活新聞不算電影", WebServer.baselineTypeLabel(new Node("看電影杯子掉了", "https://www.setn.com/news/2", "電影院裡")), "其他");
        Tree wiki = scoredTree("Category:杯子電影", "https://zh.wikipedia.org/wiki/x", "杯子題材電影", tmc, tc);
        check("分類：維基百科電影分類頁算電影", SearchKeywordCommand.classify(wiki, cup), ResultType.MOVIE);
        check("分數太低的紀錄片不算紀錄片", SearchKeywordCommand.classify(docCup, cup) == ResultType.DOCUMENTARY, false);
        check("Reels 網址放行", new UrlFilter(new HtmlHandler(5)).isAllowed("https://www.instagram.com/reel/xyz/"), true);
        check("一般 Instagram 貼文仍擋掉", new UrlFilter(new HtmlHandler(5)).isAllowed("https://www.instagram.com/p/xyz/"), false);

        // 語意分析只看標題/摘要有完整查詢詞的網頁
        Tree straw1 = new Tree(new Node("救命吸管", "https://s.example/1", "露營必備"), uf);
        Tree straw2 = new Tree(new Node("動畫短片 液", "https://s.example/2", "用臍帶做成巨大的吸管"), uf);
        Tree vampire = new Tree(new Node("吸吸吸吸吸血鬼", "https://s.example/3", "吸血鬼電影"), uf);
        check("語意分析只看有完整查詢詞的網頁",
                SearchKeywordCommand.treesForAnalysis(List.of(vampire, straw1, straw2), List.of("吸管")), List.of(straw1, straw2));
        // 提到查詢詞的網頁不到 2 個時不做擴展（冷門人名：前幾名都是無關的電影網頁，會找到「人知」「原因」）
        Tree unrelated1 = new Tree(new Node("我們的電影 - 維基百科", "https://zh.wikipedia.org/a", "不為人知的原因"), uf);
        Tree unrelated2 = new Tree(new Node("學習的理由", "https://movies.example/b", "鮮為人知的原因"), uf);
        Tree me = new Tree(new Node("中阮/申惟旻", "https://www.youtube.com/c", "高手觀摩"), uf);
        check("提到查詢詞的網頁只有 1 個：不做擴展",
                SearchKeywordCommand.treesForAnalysis(List.of(unrelated1, unrelated2, me), List.of("申惟旻")).isEmpty(), true);
        check("提到查詢詞的網頁 0 個：不做擴展",
                SearchKeywordCommand.treesForAnalysis(List.of(unrelated1, unrelated2), List.of("申惟旻")).isEmpty(), true);

        check("只留相關：拿掉沒有完整查詢詞的網站",
                SearchKeywordCommand.keepOnlyRelated(List.of(vampire, straw1, straw2), List.of("吸管")), List.of(straw1, straw2));
        check("只留相關：一個都沒有時回傳空清單（改用擦邊結果）",
                SearchKeywordCommand.keepOnlyRelated(List.of(vampire, straw1), List.of("桌墊")), List.of());
        check("只留相關：查詢全是字典詞時不篩選",
                SearchKeywordCommand.keepOnlyRelated(List.of(vampire, straw1), List.of()), List.of(vampire, straw1));

        // 標題去重用的比對字串
        check("標題去重：去掉結尾網站名",
                SearchKeywordCommand.titleKey("【瑪思特】3D情境桌上墊(60x34cm) - 全電商"),
                SearchKeywordCommand.titleKey("【瑪思特】3D情境桌上墊(60x34cm)"));
    }

    /** 長文字：找重點詞 */
    static void testLongText() throws Exception {
        QueryProcessor qp = new QueryProcessor(new KeywordDictionary());
        check("《》當成一個完整的詞", names(qp.parse("《為了與你相遇》 狗")), List.of("為了與你相遇", "狗"));
        check("短查詢不是長文字", ViewControl.isLongInput("有狗的動畫電影"), false);
        check("有句號的一段話是長文字", ViewControl.isLongInput("最近看了一部關於狗的電影，主角是一隻會轉世的狗。"), true);
        check("拆字：一整句話不拆", SearchKeywordCommand.charsToSplit(List.of(new Keyword("只是在測試搜尋引擎的一段文字", KeywordCategory.QUERY, 0))).isEmpty(), true);

        String review = "最近終於看了《為了與你相遇》，這部電影講的是一隻狗貝利的故事。貝利第一次出生時是一隻流浪狗，"
                + "後來被小男孩伊森收養。貝利死去之後又轉世成警犬，每一次轉世都讓牠更了解人類。很多觀眾說看到貝利再次找到伊森的時候哭得很慘。"
                + "如果你喜歡狗，一定要看《為了與你相遇》，貝利的旅程還在繼續。";
        List<String> terms = SemanticAnalyzer.keyTerms(review, Language.ZH, new KeywordDictionary().entries().keySet(), 2);
        check("長文字重點詞：片名優先", terms.get(0), "為了與你相遇");
        check("長文字重點詞：主角", terms.contains("貝利"), true);

        check("重點詞加「」後整個保留", names(qp.parse(ViewControl.quoteTerms(List.of("為了與你相遇", "貝利")))), List.of("為了與你相遇", "貝利"));
        check("非人名：柴犬", qp.buildSearchQuery("柴犬", qp.parse("柴犬")), "柴犬 電影");
    }

    /** 多語言：用 Unicode 文字系統判斷語言、各語言的字典與搜尋字串、語意分析 */
    static void testLanguages() {
        check("語言：中文", Language.detect("有狗的動畫電影"), Language.ZH);
        check("語言：英文", Language.detect("dog"), Language.EN);
        check("語言：西班牙文（特有字母）", Language.detect("película"), Language.ES);
        check("語言：西班牙文（常見單字）", Language.detect("perro"), Language.ES);
        check("語言：泰文", Language.detect("หมา"), Language.TH);
        check("語言：韓文", Language.detect("강아지"), Language.KO);
        check("語言：日文（有假名）", Language.detect("犬の映画"), Language.JA);
        check("語言：日文（只有漢字但有「映画」）", Language.detect("犬 映画"), Language.JA);
        check("長文字：結尾的決定", ViewControl.findDecision("我想看跟貓有關的電影。可是貓片太療癒了，不然看恐怖片好了！可是我今天不想被嚇到欸。到底要選什麼啦……，好啦看鋼鐵人好了。"), "鋼鐵人");
        check("長文字：開頭的決定", ViewControl.findDecision("我要看鋼鐵人，因為我最近很喜歡科技，而且主角很帥，他演得超級好"), "鋼鐵人");
        check("長文字：一直猶豫沒有決定", ViewControl.findDecision("可是恐怖片好可怕，但愛情片又太浪漫了，會不會太無聊呢"), null);
        check("語言：俄文", Language.detect("собака"), Language.RU);
        check("語言：德文（特有字母）", Language.detect("Zeitreise für Kinder"), Language.DE);
        check("語言：德文（常見單字）", Language.detect("Hund"), Language.DE);
        check("語言：法文（特有字母）", Language.detect("voyage à travers le temps"), Language.FR);
        check("語言：法文（常見單字）", Language.detect("chien"), Language.FR);
        check("語言：西班牙文的 é 不會被當法文", Language.detect("película"), Language.ES);
        check("語言：英文不受影響", Language.detect("time travel"), Language.EN);
        check("語言：夾雜外語人名的英文長文仍是英文",
                Language.detect("Bacillus Calmette-Guérin is a classical agonist that has demonstrated strong effects in the treatment of cancer"), Language.EN);
        check("語言：整句西班牙文不受影響", Language.detect("una película de perros que es muy buena"), Language.ES);
        check("語言：整句法文不受影響", Language.detect("un film sur les chiens avec une belle histoire"), Language.FR);
        QueryProcessor ruQp = new QueryProcessor(new KeywordDictionary(Language.RU));
        check("俄文：補「фильм」再搜尋", ruQp.buildSearchQuery("собака", ruQp.parse("собака")), "собака фильм");
        check("俄文：已經有「фильм」不再補", ruQp.buildSearchQuery("собака фильм", ruQp.parse("собака фильм")), "собака фильм");
        QueryProcessor deQp = new QueryProcessor(new KeywordDictionary(Language.DE));
        check("德文：補「Film」再搜尋", deQp.buildSearchQuery("Hund", deQp.parse("Hund")), "Hund Film");
        QueryProcessor frQp = new QueryProcessor(new KeywordDictionary(Language.FR));
        check("法文：電影詞在字典裡", new KeywordDictionary(Language.FR).lookup("bande-annonce"), KeywordCategory.CORE);
        check("法文：補「film」再搜尋", frQp.buildSearchQuery("chien", frQp.parse("chien")), "chien film");
        check("俄文：Google 設定為俄羅斯", Language.RU.getGl(), "ru");

        check("字典：英文 movie 是核心詞", new KeywordDictionary(Language.EN).lookup("movie"), KeywordCategory.CORE);
        check("字典：西班牙文 película 是核心詞", new KeywordDictionary(Language.ES).lookup("película"), KeywordCategory.CORE);
        check("字典：泰文 ภาพยนตร์ 是核心詞", new KeywordDictionary(Language.TH).lookup("ภาพยนตร์"), KeywordCategory.CORE);
        check("字典：韓文 영화 是核心詞", new KeywordDictionary(Language.KO).lookup("영화"), KeywordCategory.CORE);
        check("字典：日文 映画 是核心詞", new KeywordDictionary(Language.JA).lookup("映画"), KeywordCategory.CORE);
        check("字典：中文不收日文的「監督」", new KeywordDictionary().lookup("監督"), KeywordCategory.QUERY);

        String[][] queries = {
                {"dog", "dog movie"}, {"perro", "perro película"}, {"หมา", "หมา ภาพยนตร์"},
                {"강아지", "강아지 영화"}, {"犬の映画", "犬の映画"}, {"Tom Hanks", "Tom Hanks movies filmography"},
                {"김태리", "김태리 영화 출연작"}, {"Toy Story", "Toy Story movie"}, {"The Godfather", "The Godfather movie"}};
        for (String[] q : queries) {
            QueryProcessor lqp = new QueryProcessor(new KeywordDictionary(Language.detect(q[0])));
            check("搜尋字串：" + q[0], lqp.buildSearchQuery(q[0], lqp.parse(q[0])), q[1]);
        }
        QueryProcessor ja = new QueryProcessor(new KeywordDictionary(Language.JA));
        check("日文：去掉助詞「の」", names(ja.parse("犬の映画")), List.of("犬", "映画"));
        QueryProcessor en = new QueryProcessor(new KeywordDictionary(Language.EN));
        check("英文：中間有空格的片名整個查得到", names(en.parse("Toy Story")), List.of("Toy Story"));

        UrlFilter uf = new UrlFilter(new HtmlHandler(5));
        List<Tree> enTrees = List.of(
                new Tree(new Node("Best dog movies about army dogs", "https://a.example/1", "army dogs comedy with the best"), uf),
                new Tree(new Node("Army dog films list", "https://b.example/2", "army dogs heroes"), uf));
        List<String> enExt = SemanticAnalyzer.extractExtendedKeywords(enTrees, en.parse("dog"), 5, Language.EN);
        check("英文語意分析：找到 army", enExt.contains("army"), true);
        check("英文語意分析：不出現停用詞 the、with", enExt.contains("the") || enExt.contains("with"), false);
        List<Tree> jaTrees = List.of(
                new Tree(new Node("犬が活躍するハート・オブ・ビースト", "https://c.example/1", "ベストな映画"), uf),
                new Tree(new Node("ハート・オブ・ビースト 感想", "https://d.example/2", "犬がする映画"), uf));
        List<String> jaExt = SemanticAnalyzer.extractExtendedKeywords(jaTrees, ja.parse("犬の映画"), 5, Language.JA);
        check("日文語意分析：片假名整個詞（ビースト）", jaExt.contains("ビースト"), true);
        check("日文語意分析：不出現平假名或片段（する、スト）", jaExt.contains("する") || jaExt.contains("スト"), false);

        // 相近寫法：結果完全沒有查詢詞時，從標題找最接近的寫法
        List<Tree> chiikawa = List.of(
                new Tree(new Node("『映画ちいかわ 人魚の島のひみつ』大ヒット上映中", "https://f.example/1", ""), uf),
                new Tree(new Node("『ちいかわ』初の映画化で2026年夏公開", "https://g.example/2", ""), uf));
        check("相近寫法：ジイカワ → ちいかわ", SearchKeywordCommand.findSimilarSpelling(chiikawa, "ジイカワ"), "ちいかわ");
        check("相近寫法：チイカワ → ちいかわ（片假名／平假名）", SearchKeywordCommand.findSimilarSpelling(chiikawa, "チイカワ"), "ちいかわ");
        List<Tree> latin = List.of(new Tree(new Node("Chiikawa movie review", "https://h.example/1", ""), uf),
                new Tree(new Node("Chiikawa: the movie", "https://i.example/2", ""), uf));
        check("相近寫法：chiikwa → Chiikawa", SearchKeywordCommand.findSimilarSpelling(latin, "chiikwa"), "Chiikawa");
        check("相近寫法：差太多就不猜", SearchKeywordCommand.findSimilarSpelling(chiikawa, "ドラえもん"), null);

        check("英文商品頁", SearchKeywordCommand.isProductPage(new Node("Dog movie poster - Buy now", "https://e.example/1", "")), true);
        check("韓文紀錄片詞", SearchKeywordCommand.mentionsDocumentary("강아지 다큐멘터리"), true);
    }

    static Tree scoredTree(String title, String url, String snippet, TermMatcher tm, Map<String, KeywordCategory> cats) {
        Tree t = new Tree(new Node(title, url, snippet), new UrlFilter(new HtmlHandler(5)));
        t.getRoot().buildKeywords(tm, cats);
        t.computeScore();
        return t;
    }

    /** 文字放在摘要（不是標題），測試一般的計分規則；標題加權另外測 */
    static double pageScore(TermMatcher tm, Map<String, KeywordCategory> cats, String text) {
        return pageScore(tm, cats, "", text);
    }

    static double pageScore(TermMatcher tm, Map<String, KeywordCategory> cats, String title, String snippet) {
        Node n = new Node(title, "https://x.example/", snippet);
        n.buildKeywords(tm, cats);
        return round(n.calculateSum());
    }

    static boolean canFetch(HtmlHandler h, String url) {
        try {
            h.fetch(url);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String page(String title, String body) {
        return "<html><head><meta charset=\"utf-8\"><title>" + title + "</title>"
                + "<script>var 電影 = 1;</script></head><body>" + body + "</body></html>";
    }

    static List<String> names(List<Keyword> ks) {
        List<String> out = new ArrayList<>();
        for (Keyword k : ks) out.add(k.getName());
        return out;
    }

    static double round(double d) { return Math.round(d * 100) / 100.0; }

    /** 快取：搜尋 API 結果的檔案快取、整個搜尋結果的記憶體快取 */
    static void testCache() throws Exception {
        Path dir = Files.createTempDirectory("cache");
        SearchCache fileCache = new SearchCache(dir, java.time.Duration.ofHours(1));
        String key = SearchCache.key("SERPAPI", "ZH", "10", "狗");
        check("檔案快取：key 固定", SearchCache.key("SERPAPI", "ZH", "10", "狗"), key);
        check("檔案快取：查詢不同 key 就不同", SearchCache.key("SERPAPI", "ZH", "10", "貓").equals(key), false);
        check("檔案快取：沒有時回傳 null", fileCache.get(key) == null, true);
        fileCache.put(key, List.of(new Node("忠犬\t小八", "https://a.example/1", "狗 電影"),
                new Node("養狗須知", "https://b.example/2", "寵物")));
        List<Node> got = fileCache.get(key);
        check("檔案快取：存兩筆讀兩筆", got.size(), 2);
        check("檔案快取：保留原始順序與名次", got.get(1).getUrl() + "#" + got.get(1).getOriginalRank(), "https://b.example/2#2");
        check("檔案快取：標題裡的 tab 換成空白", got.get(0).getTitle(), "忠犬 小八");
        check("檔案快取：剛存的是 0 分鐘前", fileCache.ageMinutes(key), 0L);
        Files.setLastModifiedTime(dir.resolve(key + ".tsv"),
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 2 * 3600_000L));
        check("檔案快取：超過有效時間就不用", fileCache.get(key) == null && fileCache.ageMinutes(key) == -1, true);

        // 有金鑰時從快取讀，不呼叫 API（快取裡先放好結果，API 金鑰是假的，真的呼叫就會失敗）
        Path cfg = Files.createTempFile("cfg", ".properties");
        Files.writeString(cfg, "SEARCH_PROVIDER=SERPAPI\nSERPAPI_KEY=test\nCACHE_DIR=" + dir.toString().replace("\\", "/") + "\n");
        SearchApiClient client = SearchApiClient.fromConfig(new AppConfig(cfg));
        check("有金鑰時開啟快取", client.hasCache(), true);
        fileCache.put(key, List.of(new Node("忠犬小八", "https://a.example/1", "狗 電影")));
        check("搜尋時先用快取，不花 API", client.search("狗", 10, Language.ZH).get(0).getTitle(), "忠犬小八");
        check("可以查到快取存了幾分鐘", client.cachedAgeMinutes("狗", 10, Language.ZH), 0L);
        check("沒快取過的搜尋回傳 -1", client.cachedAgeMinutes("貓", 10, Language.ZH), -1L);
        Files.writeString(cfg, "SEARCH_PROVIDER=SERPAPI\nSERPAPI_KEY=test\nCACHE_HOURS=0\n");
        check("CACHE_HOURS=0 不快取", SearchApiClient.fromConfig(new AppConfig(cfg)).hasCache(), false);
        Files.writeString(cfg, "SEARCH_PROVIDER=SEEDS\n");
        check("離線清單不快取", SearchApiClient.fromConfig(new AppConfig(cfg)).hasCache(), false);

        // 記憶體快取：時鐘可以換掉，模擬時間經過
        long[] now = {0};
        ResultCache<String> rc = new ResultCache<>(2, 1000, () -> now[0]);
        rc.put("狗", "結果A");
        now[0] = 500;
        check("記憶體快取：有效時間內拿得到", rc.get("狗"), "結果A");
        check("記憶體快取：存了幾秒", rc.ageSeconds("狗"), 0L);
        now[0] = 1501;
        check("記憶體快取：過期就拿不到", rc.get("狗") == null, true);
        rc.put("a", "1");
        rc.put("b", "2");
        rc.get("a");
        rc.put("c", "3");
        check("記憶體快取：滿了先丟最久沒用的", rc.get("b") == null && rc.get("a") != null && rc.get("c") != null, true);

        SearchOptions o1 = new SearchOptions(), o2 = new SearchOptions();
        check("選項相同時 signature 相同", o1.signature(), o2.signature());
        o2.top = 3;
        check("選項不同時 signature 不同", o1.signature().equals(o2.signature()), false);
    }

    /** Stage 6 評估工具：CSV 讀寫、Precision@5、prompt */
    static void testEvaluate() throws Exception {
        String[] tricky = {"與電影無直接關係的詞", "狗", "ours", "1", "《忠犬小八》, \"經典\"\n第二行", "https://a.example/1", ""};
        Path csv = Files.createTempFile("results", ".csv");
        Evaluate.writeCsv(csv, List.of(tricky, new String[]{"與電影無直接關係的詞", "狗", "direct", "1", "養狗須知", "https://b.example/2", ""}));
        List<String[]> back = Evaluate.readCsv(csv);
        check("評估：CSV 寫入再讀回筆數相同（標題列略過）", back.size(), 2);
        check("評估：逗號、引號、換行都能正確讀回", back.get(0)[4], tricky[4]);
        Path oldCsv = Files.createTempFile("old", ".csv");
        Files.writeString(oldCsv, "query,source,rank,title,url,relevant\n狗,ours,1,t,u,1\n");
        check("評估：舊格式（沒有 category 欄）也讀得懂", Evaluate.readCsv(oldCsv).get(0)[Evaluate.C_RELEVANT], "1");
        check("評估：CSV 有 BOM，Excel 打開中文不亂碼", Files.readAllBytes(csv)[0] == (byte) 0xEF, true);

        List<String[]> rows = new ArrayList<>();
        // 本系統：查詢 A 相關 4/5，查詢 B 相關 3/5 → 平均 0.7；直接搜尋：A 1/5、B 2/5 → 平均 0.3
        int[][] ours = {{1, 1, 1, 1, 0}, {1, 1, 1, 0, 0}}, direct = {{1, 0, 0, 0, 0}, {1, 1, 0, 0, 0}};
        String[] qs = {"A", "B"}, cats = {"電影名稱", "劇情描述"};
        for (int q = 0; q < 2; q++) {
            for (int i = 0; i < 5; i++) {
                rows.add(new String[]{cats[q], qs[q], "ours", String.valueOf(i + 1), "t", "u", String.valueOf(ours[q][i])});
                rows.add(new String[]{cats[q], qs[q], "direct", String.valueOf(i + 1), "t", "u", String.valueOf(direct[q][i])});
            }
        }
        rows.add(new String[]{"電影名稱", "A", "chatgpt", "1", "t", "u", ""});   // 沒標記的不算
        Map<String, Double> p = Evaluate.precisionAtK(rows);
        check("評估：本系統平均 Precision@5", round(p.get("ours")), 0.7);
        check("評估：直接搜尋平均 Precision@5", round(p.get("direct")), 0.3);
        check("評估：沒標記的來源不算", p.containsKey("chatgpt"), false);
        check("評估：只算「電影名稱」類別", round(Evaluate.precisionAtK(rows, "電影名稱").get("ours")), 0.8);
        check("評估：只算「劇情描述」類別", round(Evaluate.precisionAtK(rows, "劇情描述").get("direct")), 0.4);

        List<String[]> qsParsed = Evaluate.parseQueries(List.of("# 註解", "## 電影名稱", "鋼鐵人", "", "## 劇情描述", "會轉世的狗"));
        check("題庫：讀到 2 個查詢（註解、空行略過）", qsParsed.size(), 2);
        check("題庫：「## 類別」套用到下面的查詢", qsParsed.get(1)[0] + "/" + qsParsed.get(1)[1], "劇情描述/會轉世的狗");
        check("題庫：預設題庫依期中報告的使用者輸入類型分 7 類",
                Evaluate.parseQueries(List.of(Evaluate.DEFAULT_QUERIES.split("\n"))).stream().map(x -> x[0]).distinct().count(), 7L);

        String prompt = Evaluate.prompt("量子力學");
        check("評估：prompt 含查詢詞", prompt.contains("「量子力學」"), true);
        check("評估：prompt 含評分規則（負面詞、標題加權）", prompt.contains("負面詞") && prompt.contains("標題"), true);
    }

    static void check(String name, Object actual, Object expected) {
        boolean ok = Objects.equals(actual, expected);
        if (!ok) failures++;
        System.out.println((ok ? "  ✓ " : "  ✗ ") + name + (ok ? "" : "  期望 " + expected + "，實際 " + actual));
    }
}
