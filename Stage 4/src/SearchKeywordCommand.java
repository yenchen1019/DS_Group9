import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Stage 3 & 4 主流程 (高容錯、擦邊關聯版)：
 * 支援任意關鍵字探索，自動拆解字元進行擦邊計分。
 */
public class SearchKeywordCommand extends AbstractCommand {
    private final String rawQuery;
    private final List<Keyword> keywords;
    private final SearchOptions options;
    private final KeywordDictionary dictionary;
    private final QueryProcessor queryProcessor;
    private final SearchApiClient api;
    private final HtmlHandler handler;
    private final UrlFilter urlFilter;
    private final BoManager boManager;
    private final Ranker ranker;
    private final Consumer<String> log;

    private SearchResult result;
    private Exception error;
    private String secondQuery;   // 第二次搜尋送出的字串（顯示用），沒有第二次搜尋時為 null
    private String notice;        // 要提醒使用者的訊息（例如第二次搜尋失敗）

    /** 和查詢詞相關的網站少於這個數量時，補搜相關紀錄片與電影周邊 */
    private static final int MIN_RELATED_SITES = 5;

    /** 紀錄片至少要有這個分數才歸類為「相關紀錄片」（擋掉只有 hashtag、讀不到內容的頁面） */
    private static final double MIN_DOCUMENTARY_SCORE = 50;
    /** 歸類為「電影」：根頁的電影詞至少出現這麼多次，而且分布在至少這麼多種類別 */
    private static final int MIN_MOVIE_KEYWORD_HITS = 5;
    private static final int MIN_MOVIE_CATEGORIES = 2;

    public SearchKeywordCommand(String rawQuery, List<Keyword> keywords, SearchOptions options,
                                KeywordDictionary dictionary, QueryProcessor queryProcessor,
                                SearchApiClient api, BoManager boManager, Ranker ranker, Consumer<String> log) {
        this.rawQuery = rawQuery;
        this.keywords = keywords;
        this.options = options;
        this.dictionary = dictionary;
        this.queryProcessor = queryProcessor;
        this.api = api;
        this.handler = new HtmlHandler(options.timeoutSeconds);
        this.urlFilter = new UrlFilter(handler);
        this.boManager = boManager;
        this.ranker = ranker;
        this.log = log == null ? s -> { } : log;
    }

    @Override
    public void execute() {
        long startTime = System.currentTimeMillis();
        try {
            boManager.clear();

            // 實際送給 API 的搜尋字串 (例如："小熊 電影作品 主演")
            String searchQuery = queryProcessor.buildSearchQuery(rawQuery, keywords);
            log.accept("【初次搜尋】送出搜尋：「" + searchQuery + "」 (來源：" + api.describe() + ")");
            
            // ================== 建立計分字典 (支援擦邊拆字) ==================
            Map<String, KeywordCategory> initialCategories = new LinkedHashMap<>();
            dictionary.entries().forEach(initialCategories::put);
            for (Keyword k : keywords) initialCategories.putIfAbsent(k.getName(), k.getCategory());
            
            // 【關鍵修改 1：自動拆字擦邊加分】
            // 只拆「沒命中字典的查詢詞」(QUERY，且 2 字以上)，例如「桌墊」→ 桌/墊。
            // QueryProcessor.parse() 已經切掉「的、有、和」等連接詞，字典詞(電影、動畫…)也不會被拆，
            // 再用 FILLER_CHARS 擋掉漏網的虛字，避免「的」這種字在網頁裡出現幾百次而灌分。
            // 擦邊過濾用的詞：要在 keywords 加入單字/延伸詞「之前」先算好
            List<String> relatedTerms = borderlineTerms(keywords);
            // 使用者輸入、不在字典裡的完整查詢詞（例如「杯子」），用來判斷紀錄片是不是在講這個東西
            // 查詢像人名（郁方）時，補充搜尋只找紀錄片、不找「電影周邊」；要在 keywords 加入拆字之前判斷
            boolean personQuery = QueryProcessor.looksLikePersonName(keywords);
            List<String> queryWords = keywords.stream()
                    .filter(k -> k.getCategory() == KeywordCategory.QUERY)
                    .map(k -> k.getName().toLowerCase(Locale.ROOT)).collect(Collectors.toList());

            for (String single : charsToSplit(keywords)) {
                initialCategories.putIfAbsent(single, KeywordCategory.SPLIT);
                // 加入 keywords 列表，讓終端機能印出命中次數
                if (keywords.stream().noneMatch(k -> k.getName().equals(single))) {
                    keywords.add(new Keyword(single, KeywordCategory.SPLIT, 0));
                }
            }

            TermMatcher initialMatcher = new TermMatcher(initialCategories.keySet());

            // 執行第一次搜尋並取得候選網頁
            List<Tree> firstPassTrees = performSearchPass(searchQuery, initialMatcher, initialCategories, new HashSet<>());
            
            // 【關鍵修改 2：寬鬆的擦邊過濾】只要命中任何一個字元就保留
            for (Tree t : firstPassTrees) {
                if (isBorderlineRelated(t, relatedTerms)) {
                    boManager.add(t);
                } else {
                    log.accept("淘汰完全無關網頁：連擦邊字都沒有 (" + t.getRoot().getUrl() + ")");
                }
            }
            
            // 去掉標題重複的網站：同一商品/文章出現在多個網域時，不重複佔名次，也不讓語意分析的跨網域驗證被灌水
            List<Tree> firstPassRanked = dedupeByTitle(ranker.rank(boManager.getBo()));

            // ================== 第 2 階段：語意分析與擴展搜尋 ==================
            List<Tree> secondPassTrees = new ArrayList<>();
            List<String> searched = new ArrayList<>();      // 第二次之後送出的搜尋（顯示用）
            TermMatcher scoringMatcher = initialMatcher;     // 補充搜尋要用和其他網頁相同的計分字典
            Map<String, KeywordCategory> scoringCategories = initialCategories;
            String base = queryProcessor.normalize(rawQuery);

            // 第二次之後的搜尋失敗（API 額度用完、網路不穩…）時保留已取得的結果，不讓整個搜尋失敗
            try {
                if (!options.expand) {
                    log.accept("【語意分析】已關閉擴展搜尋（--no-expand），只用第一次搜尋的結果。");
                } else if (isMerchMode(firstPassRanked, keywords)) {
                    // 【周邊模式】初次結果大多是購物頁面 → 使用者在找商品，
                    // 改找「這個東西的紀錄片」（例如製作杯子的紀錄片）與「電影周邊」版本的商品
                    log.accept("【周邊模式】初次結果多為購物頁面，改找相關紀錄片與電影周邊商品");
                    searchDocumentariesAndMerch(base, scoringMatcher, scoringCategories,
                            firstPassTrees, secondPassTrees, searched, !personQuery);
                } else if (!firstPassRanked.isEmpty()) {
                    log.accept("【語意分析】開始從初步結果擷取延伸關鍵字...");
                    List<String> extendedTerms = SemanticAnalyzer.extractExtendedKeywords(
                            treesForAnalysis(firstPassRanked, queryWords), keywords, 2);

                    if (!extendedTerms.isEmpty()) {
                        log.accept("【語意分析】發現延伸關鍵字：" + String.join(", ", extendedTerms) + "，啟動擴展搜尋...");

                        List<Keyword> combinedKeywords = new ArrayList<>(keywords);
                        Map<String, KeywordCategory> extendedCategories = new LinkedHashMap<>(initialCategories);
                        for (String term : extendedTerms) {
                            combinedKeywords.add(new Keyword(term, KeywordCategory.EXTENDED, 0));
                            extendedCategories.putIfAbsent(term, KeywordCategory.EXTENDED);
                        }
                        TermMatcher extendedMatcher = new TermMatcher(extendedCategories.keySet());
                        String extendedQuery = searchQuery + " " + String.join(" ", extendedTerms);
                        log.accept("【擴展搜尋】送出搜尋：「" + extendedQuery + "」");

                        List<Tree> extendedTrees = performSearchPass(extendedQuery, extendedMatcher, extendedCategories,
                                seenUrlKeys(firstPassTrees));
                        offsetOriginalRanks(firstPassTrees, extendedTrees);
                        secondPassTrees.addAll(extendedTrees);
                        searched.add("擴展搜尋「" + extendedQuery + "」");
                        secondQuery = String.join("、", searched);

                        // 更新第一次網頁的分數
                        for (Tree t : firstPassTrees) {
                            for (Node n : t.toList()) n.buildKeywords(extendedMatcher, extendedCategories);
                            t.computeScore();
                        }
                        scoringMatcher = extendedMatcher;
                        scoringCategories = extendedCategories;
                        keywords.clear();
                        keywords.addAll(combinedKeywords);
                    } else {
                        log.accept("【語意分析】未發現足夠的延伸關鍵字，保持原結果。");
                    }

                    // 【補充搜尋】跟查詢詞相關的網站太少（例如「吸管」只有幾個），補搜相關紀錄片與電影周邊，
                    // 填補之後被拿掉的無關結果（吸血鬼、吸毒人生）的位置
                    int related = countRelated(firstPassTrees, secondPassTrees, relatedTerms, queryWords);
                    if (!queryWords.isEmpty() && related < MIN_RELATED_SITES) {
                        log.accept("【補充搜尋】和「" + base + "」相關的網站只有 " + related + " 個，補搜相關紀錄片"
                                + (personQuery ? "" : "與電影周邊"));
                        searchDocumentariesAndMerch(base, scoringMatcher, scoringCategories,
                                firstPassTrees, secondPassTrees, searched, !personQuery);
                    }
                }
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                // 已經成功的搜尋結果（例如紀錄片搜尋）保留，失敗的那次不加入
                addNotice("第二次搜尋失敗（" + e.getMessage() + "），只顯示已取得的結果");
            }

            // ================== 最終統整與排序 ==================
            boManager.clear();
            
            for (Tree t : firstPassTrees) {
                if (isBorderlineRelated(t, relatedTerms)) boManager.add(t);
            }
            for (Tree t : secondPassTrees) {
                if (isBorderlineRelated(t, relatedTerms)) boManager.add(t);
            }
            
            List<Tree> finalRanked = dedupeByTitle(ranker.rank(boManager.getBo()));
            // 只要有網站含完整查詢詞，就拿掉完全沒有的（只沾到拆字的「吸血鬼」）；一個都沒有時保留擦邊結果並提醒
            List<Tree> onlyRelated = keepOnlyRelated(finalRanked, queryWords);
            if (onlyRelated.isEmpty() && !finalRanked.isEmpty()) {
                addNotice("找不到完全符合「" + base + "」的網頁，以下是擦邊相關的結果");
            } else {
                finalRanked = onlyRelated;
            }
            // 依類別排列：電影 > 紀錄片 > 電影周邊 > 影片 > 其他相關
            finalRanked = orderByType(finalRanked, queryWords);
            List<Tree> filtered = ranker.filter(finalRanked, options.filter);
            
            // 候選網站數用「去掉重複標題之後」的數量，才會和畫面列出的網站對得上
            result = new SearchResult(rawQuery, searchQuery, secondQuery, notice, keywords, api.describe(),
                    finalRanked.size(), ranker.topN(filtered, options.top),
                    System.currentTimeMillis() - startTime);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = e;
        } catch (Exception e) {
            error = e;
        }
    }

    /** 不拿來擦邊計分的虛字（在一般中文網頁出現頻率極高） */
    private static final String FILLER_CHARS = "的了和與及或是在有我你他她它們這那也就都不一個之而以於為把被從到嗎呢吧啊";

    /** 從查詢詞中挑出要拆成單字擦邊計分的中文字（不重複、依出現順序） */
    static List<String> charsToSplit(List<Keyword> keywords) {
        Set<String> out = new LinkedHashSet<>();
        for (Keyword k : keywords) {
            if (k.getCategory() != KeywordCategory.QUERY) continue;
            String name = k.getName();
            if (name.codePointCount(0, name.length()) < 2) continue; // 單字查詢詞本身就會計分，不用再拆
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (String.valueOf(c).matches("[\\u4e00-\\u9fa5]") && FILLER_CHARS.indexOf(c) < 0) {
                    out.add(String.valueOf(c));
                }
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * 擦邊過濾要檢查的詞：
     * - 有沒命中字典的查詢詞(QUERY)：用查詢詞本身 + 拆出來的單字（例如 桌墊、桌、墊）
     * - 查詢全是字典詞（例如「動畫電影」）：用核心詞以外的字典詞（動畫）
     * - 只剩核心詞（例如「電影」）：回傳空清單，不過濾
     * 不再用原始查詢的每個字，避免「的」「有」讓所有網頁都過關。
     */
    static List<String> borderlineTerms(List<Keyword> keywords) {
        Set<String> terms = new LinkedHashSet<>();
        for (Keyword k : keywords) {
            if (k.getCategory() == KeywordCategory.QUERY) terms.add(k.getName().toLowerCase(Locale.ROOT));
        }
        if (!terms.isEmpty()) {
            terms.addAll(charsToSplit(keywords));
        } else {
            for (Keyword k : keywords) {
                if (k.getCategory() != KeywordCategory.CORE) terms.add(k.getName().toLowerCase(Locale.ROOT));
            }
        }
        return new ArrayList<>(terms);
    }

    /** 判斷網頁是否與原查詢有「擦邊」關係：任一頁面命中任一個擦邊詞就保留 */
    private static boolean isBorderlineRelated(Tree tree, List<String> relatedTerms) {
        if (relatedTerms.isEmpty()) return true; // 沒有可檢查的詞，不強制過濾，交給分數決定

        for (Node n : tree.toList()) {
            String text = (Objects.toString(n.getTitle(), "") + " " + Objects.toString(n.getSnippet(), "")
                    + " " + Objects.toString(n.getBody(), "")).toLowerCase(Locale.ROOT);
            for (String term : relatedTerms) {
                if (text.contains(term)) return true;
            }
        }
        return false;
    }

    private List<Tree> performSearchPass(String query, TermMatcher matcher, Map<String, KeywordCategory> categories, Set<String> seenUrls) throws Exception {
        List<Node> candidates = dedupe(api.search(query, options.limit));
        List<Tree> parsedTrees = new ArrayList<>();
        
        if(candidates.isEmpty()) return parsedTrees;
        
        List<Node> newCandidates = candidates.stream()
                .filter(n -> !seenUrls.contains(urlKey(n.getUrl())))
                .collect(Collectors.toList());
                
        if(newCandidates.isEmpty()) return parsedTrees;
                
        log.accept("取得 " + newCandidates.size() + " 個新候選網頁，開始下載與計分...");
        
        ExecutorService sitePool = Executors.newFixedThreadPool(Math.min(8, Math.max(1, newCandidates.size())));
        ExecutorService pagePool = Executors.newFixedThreadPool(16);
        
        try {
            List<Future<Tree>> futures = new ArrayList<>();
            for (Node root : newCandidates) {
                futures.add(sitePool.submit(() -> buildTree(root, matcher, categories, pagePool)));
            }
            
            for (int i = 0; i < futures.size(); i++) {
                try {
                    Tree tree = futures.get(i).get(options.siteTimeoutSeconds, TimeUnit.SECONDS);
                    parsedTrees.add(tree);
                } catch (TimeoutException | ExecutionException e) {
                    futures.get(i).cancel(true);
                    Tree fallback = fallbackTree(newCandidates.get(i), matcher, categories);
                    parsedTrees.add(fallback);
                }
            }
        } finally {
            sitePool.shutdownNow();
            pagePool.shutdownNow();
        }
        return parsedTrees;
    }

    private Tree buildTree(Node root, TermMatcher matcher, Map<String, KeywordCategory> categories, ExecutorService pagePool) {
        Tree tree = new Tree(root, urlFilter);
        root.fetch(handler, urlFilter);
        
        List<Node> level = List.of(root);
        for (int d = 1; d <= options.depth && !level.isEmpty(); d++) {
            int maxKids = d == 1 ? options.maxChildren : Math.max(1, options.maxChildren / 2);
            List<Node> next = new ArrayList<>();
            
            for (Node parent : level) {
                next.addAll(parent.buildChildren(tree, urlFilter, maxKids, matcher));
            }
            
            List<CompletableFuture<Void>> jobs = new ArrayList<>();
            for (Node child : next) {
                jobs.add(CompletableFuture.runAsync(() -> child.fetch(handler, urlFilter), pagePool));
            }
            CompletableFuture.allOf(jobs.toArray(new CompletableFuture<?>[0])).join();
            level = next;
        }
        
        for (Node n : tree.toList()) n.buildKeywords(matcher, categories);
        tree.computeScore();
        return tree;
    }

    private Tree fallbackTree(Node original, TermMatcher matcher, Map<String, KeywordCategory> categories) {
        Node root = new Node(original.getTitle(), original.getUrl(), original.getSnippet());
        root.setOriginalRank(original.getOriginalRank());
        Tree tree = new Tree(root, urlFilter);
        root.buildKeywords(matcher, categories);
        tree.computeScore();
        return tree;
    }

    /**
     * 標題相同的網站只保留排名最前面（分數最高）的那個。
     * 例如「【瑪思特】3D情境桌上墊(60x34cm) - 全電商」和「【瑪思特】3D情境桌上墊(60x34cm)」視為同一個。
     * trees 必須已經依分數排序。
     */
    private List<Tree> dedupeByTitle(List<Tree> trees) {
        Set<String> seenTitles = new HashSet<>();
        List<Tree> out = new ArrayList<>();
        for (Tree t : trees) {
            String key = titleKey(t.getRoot().getTitle());
            if (key.length() >= 4 && !seenTitles.add(key)) {
                log.accept("略過重複標題：" + t.getRoot().getTitle() + " (" + t.getRoot().getUrl() + ")");
                continue;
            }
            out.add(t);
        }
        return out;
    }

    /** 比對用的標題：去掉結尾「 - 網站名」「 | 網站名」，只留文字與數字並轉小寫 */
    static String titleKey(String title) {
        if (title == null) return "";
        String main = title.split("\\s+[-|｜–—]\\s+")[0];
        return main.replaceAll("[^\\p{L}\\p{Nd}]", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 語意分析只看標題/摘要有完整查詢詞的網頁（至少 2 個時）。
     * 否則查「吸管」時，前幾名的「吸血鬼」「吸毒人生」這種只沾到「吸」的網頁，會讓延伸詞變成「人生」。
     */
    static List<Tree> treesForAnalysis(List<Tree> ranked, List<String> queryWords) {
        if (queryWords.isEmpty()) return ranked;
        List<Tree> about = new ArrayList<>();
        for (Tree t : ranked) {
            String head = (t.getRoot().getTitle() + " " + t.getRoot().getSnippet()).toLowerCase(Locale.ROOT);
            if (queryWords.stream().anyMatch(head::contains)) about.add(t);
        }
        return about.size() >= 2 ? about : ranked;
    }

    private void addNotice(String msg) {
        notice = notice == null ? msg : notice + "；" + msg;
        log.accept(msg);
    }

    /**
     * 只留下「任一頁有完整查詢詞」的網站（例如查「吸管」時拿掉只沾到「吸」的吸血鬼、吸毒人生），維持原本順序。
     * 查詢沒有不在字典裡的詞（例如「動畫電影」）時不篩選；一個符合的都沒有時回傳空清單，由呼叫端改用擦邊結果。
     */
    static List<Tree> keepOnlyRelated(List<Tree> ranked, List<String> queryWords) {
        if (queryWords.isEmpty()) return ranked;
        List<Tree> out = new ArrayList<>();
        for (Tree t : ranked) if (containsQueryWord(t, queryWords)) out.add(t);
        return out;
    }

    /** 通過擦邊過濾、而且含完整查詢詞的網站數 */
    private static int countRelated(List<Tree> first, List<Tree> second, List<String> relatedTerms, List<String> queryWords) {
        int n = 0;
        for (List<Tree> list : List.of(first, second)) {
            for (Tree t : list) if (isBorderlineRelated(t, relatedTerms) && containsQueryWord(t, queryWords)) n++;
        }
        return n;
    }

    /**
     * 搜尋「查詢 紀錄片」與「查詢 電影周邊」（includeMerch 為 false 時只找紀錄片，例如人名查詢），
     * 結果加進 secondPassTrees；最後依類別排列時，相關紀錄片排在電影之後、電影周邊之前。
     * 紀錄片搜尋失敗只提醒、繼續找周邊；周邊搜尋失敗則把例外往外丟，由外層保留已取得的結果。
     */
    private void searchDocumentariesAndMerch(String base, TermMatcher matcher, Map<String, KeywordCategory> categories,
                                             List<Tree> firstPassTrees, List<Tree> secondPassTrees,
                                             List<String> searched, boolean includeMerch) throws Exception {
        String docQuery = base + " 紀錄片";
        log.accept("【紀錄片搜尋】送出搜尋：「" + docQuery + "」");
        try {
            List<Tree> fetched = new ArrayList<>(firstPassTrees);
            fetched.addAll(secondPassTrees);
            List<Tree> docTrees = performSearchPass(docQuery, matcher, categories, seenUrlKeys(fetched));
            offsetOriginalRanks(fetched, docTrees);
            secondPassTrees.addAll(docTrees);
            searched.add("紀錄片搜尋「" + docQuery + "」");
            secondQuery = String.join("、", searched);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            addNotice("紀錄片搜尋失敗（" + e.getMessage() + "）");
        }
        if (!includeMerch) return;

        String merchQuery = base + " 電影周邊";
        log.accept("【周邊搜尋】送出搜尋：「" + merchQuery + "」");
        List<Tree> fetched = new ArrayList<>(firstPassTrees);
        fetched.addAll(secondPassTrees);
        List<Tree> merchTrees = performSearchPass(merchQuery, matcher, categories, seenUrlKeys(fetched));
        offsetOriginalRanks(fetched, merchTrees);
        secondPassTrees.addAll(merchTrees);
        searched.add("周邊搜尋「" + merchQuery + "」");
        secondQuery = String.join("、", searched);
    }

    private static boolean containsQueryWord(Tree tree, List<String> queryWords) {
        for (Node n : tree.toList()) {
            String text = (n.getTitle() + " " + n.getSnippet() + " " + n.getBody()).toLowerCase(Locale.ROOT);
            if (queryWords.stream().anyMatch(text::contains)) return true;
        }
        return false;
    }

    /** 紀錄片的寫法 */
    private static final String[] DOCUMENTARY_WORDS = {"紀錄片", "纪录片", "記錄片", "documentary", "紀實"};

    /**
     * 這個網站是不是「在講查詢的東西的紀錄片」，三個條件都要符合：
     * 1. 網頁提到紀錄片
     * 2. 標題或摘要有完整的查詢詞（例如「杯子」；只有「紅酒杯」不算）
     * 3. 不是商品頁（擋掉「權志龍紀錄片 限定款 電影主題雙層杯」這種商品）
     */
    static boolean mentionsDocumentary(String text) {
        String low = text.toLowerCase(Locale.ROOT);
        return Arrays.stream(DOCUMENTARY_WORDS).anyMatch(low::contains);
    }

    static boolean isDocumentaryAbout(Tree tree, List<String> queryWords) {
        if (queryWords.isEmpty()) return false;
        Node root = tree.getRoot();
        String head = (root.getTitle() + " " + root.getSnippet()).toLowerCase(Locale.ROOT);
        String all = head + " " + root.getBody().toLowerCase(Locale.ROOT);
        boolean about = queryWords.stream().anyMatch(head::contains);
        boolean documentary = Arrays.stream(DOCUMENTARY_WORDS).anyMatch(all::contains);
        return about && documentary && !isProductPage(root);
    }

    /** 影音網站：YouTube、Bilibili、抖音、Vimeo…（Reels、TikTok 影片由 UrlFilter.isShortVideoUrl 判斷） */
    private static final String[] VIDEO_SITES = {
            "youtube.com", "youtu.be", "bilibili.com", "b23.tv", "douyin.com", "vimeo.com", "dailymotion.com"
    };

    /** 判斷一個網站屬於哪一類 */
    static ResultType classify(Tree tree, List<String> queryWords) {
        Node root = tree.getRoot();
        boolean documentary = Ranker.adjustedScore(tree) >= MIN_DOCUMENTARY_SCORE && isDocumentaryAbout(tree, queryWords);
        // 標題/摘要就寫著紀錄片的先判斷：放在 YouTube 上的紀錄片仍算紀錄片
        if (documentary && mentionsDocumentary(root.getTitle() + " " + root.getSnippet())) return ResultType.DOCUMENTARY;
        if (isVideoUrl(root.getUrl())) return ResultType.VIDEO;
        if (isProductPage(root)) return ResultType.MERCH;
        // 只在正文提到紀錄片的，先看是不是電影頁（「十大狗狗電影」清單裡剛好有一部紀錄片，仍是電影頁）
        if (isMoviePage(root)) return ResultType.MOVIE;
        if (documentary) return ResultType.DOCUMENTARY;
        return ResultType.OTHER;
    }

    /** 依類別排列（電影 > 紀錄片 > 電影周邊 > 影片 > 其他相關），同類維持原本的分數排序 */
    static List<Tree> orderByType(List<Tree> ranked, List<String> queryWords) {
        for (Tree t : ranked) t.setType(classify(t, queryWords));
        List<Tree> out = new ArrayList<>(ranked);
        out.sort(Comparator.comparing(Tree::getType));   // List.sort 是穩定排序，同類保持分數順序
        return out;
    }

    static boolean isVideoUrl(String url) {
        if (UrlFilter.isShortVideoUrl(url)) return true;
        String host = Node.hostOf(url);
        for (String s : VIDEO_SITES) {
            if (host.equals(s) || host.endsWith("." + s)) return true;
        }
        return false;
    }

    /**
     * 是不是在講電影的網頁：
     * - 電影資料網站（維基百科、開眼…）有提到核心電影詞就算
     * - 新聞網站要標題有《片名》才算（「看電影吸不到飲料」這種生活新聞不算）
     * - 其他網站：電影詞（查詢詞、延伸詞、拆字、周邊詞不算）出現 5 次以上，且分布在 2 種以上類別
     */
    static boolean isMoviePage(Node root) {
        if (Ranker.isMovieSite(root.getUrl())) {
            return root.getKeywords().stream().anyMatch(k -> k.getCategory() == KeywordCategory.CORE);
        }
        if (Ranker.isNewsSite(root.getUrl()) && !root.getTitle().contains("《")) return false;
        int hits = 0;
        Set<KeywordCategory> categories = EnumSet.noneOf(KeywordCategory.class);
        for (Keyword k : root.getKeywords()) {
            switch (k.getCategory()) {
                case QUERY, EXTENDED, SPLIT, MERCH -> { }
                default -> {
                    hits += k.getCount();
                    categories.add(k.getCategory());
                }
            }
        }
        return hits >= MIN_MOVIE_KEYWORD_HITS && categories.size() >= MIN_MOVIE_CATEGORIES;
    }

    /** 已下載過的網址（正規化後），「https://a.com/x」和「https://a.com/x/」才會被當成同一頁 */
    private Set<String> seenUrlKeys(List<Tree> trees) {
        return trees.stream().map(t -> urlKey(t.getRoot().getUrl())).collect(Collectors.toSet());
    }

    /**
     * 第二次搜尋的原排名接在第一次後面（例如第一次到 #6，第二次的 #1 顯示為 #7），
     * 否則兩次搜尋都有 #1、#2…，畫面上會出現重複的原排名
     */
    private static void offsetOriginalRanks(List<Tree> firstPass, List<Tree> secondPass) {
        int offset = firstPass.stream().mapToInt(t -> t.getRoot().getOriginalRank()).max().orElse(0);
        for (Tree t : secondPass) t.getRoot().setOriginalRank(t.getRoot().getOriginalRank() + offset);
    }

    /** 購物頁面常見的字；一頁出現其中 3 個以上就當成購物頁面 */
    private static final String[] SHOPPING_WORDS = {
            "購物車", "售價", "特價", "優惠價", "網路價", "免運", "運費", "現貨", "下單", "結帳",
            "商品", "規格", "庫存", "NT$", "加購", "宅配", "超商取貨"
    };
    private static final int SHOPPING_WORDS_PER_PAGE = 3;

    /**
     * 出現在標題或摘要就幾乎可以確定是商品的字。蝦皮這類動態網頁讀不到正文，
     * 只有標題和摘要，很難湊到 3 個購物詞，所以另外用標題/摘要判斷。
     */
    private static final String[] PRODUCT_TITLE_WORDS = {
            "比價", "價格", "售價", "特價", "免運", "現貨", "限定", "正版", "周邊", "週邊", "特典", "開箱",
            "官方授權", "購買", "團購", "預購"
    };

    /** 這個網頁是不是商品頁：正文有 3 個以上購物詞，或標題/摘要有明顯的商品詞 */
    static boolean isProductPage(Node root) {
        String head = root.getTitle() + " " + root.getSnippet();
        if (Arrays.stream(PRODUCT_TITLE_WORDS).anyMatch(head::contains)) return true;
        return looksLikeShoppingPage(head + " " + root.getBody());
    }

    /** 這段文字看起來是不是購物頁面 */
    static boolean looksLikeShoppingPage(String text) {
        if (text == null) return false;
        int hits = 0;
        for (String w : SHOPPING_WORDS) {
            if (text.contains(w) && ++hits >= SHOPPING_WORDS_PER_PAGE) return true;
        }
        return false;
    }

    /**
     * 是否切換到周邊模式：使用者有輸入不在字典裡的查詢詞（例如「桌墊」），
     * 而且初次結果前 5 名有一半以上是購物頁面，代表使用者在找的是「商品」而不是電影題材。
     * 查「狗」時結果是電影介紹，不會切換；查「桌墊」時結果是商品，就改找電影周邊。
     */
    static boolean isMerchMode(List<Tree> rankedTrees, List<Keyword> keywords) {
        boolean hasQueryTerm = keywords.stream().anyMatch(k -> k.getCategory() == KeywordCategory.QUERY);
        if (!hasQueryTerm || rankedTrees.isEmpty()) return false;
        int n = Math.min(5, rankedTrees.size());
        int shopping = 0;
        for (int i = 0; i < n; i++) {
            if (isProductPage(rankedTrees.get(i).getRoot())) shopping++;
        }
        return shopping * 2 > n;
    }

    /** 比對用的網址：正規化失敗時用原本的網址 */
    private String urlKey(String url) {
        String key = urlFilter.normalize(url);
        return key == null ? url : key;
    }

    private List<Node> dedupe(List<Node> nodes) {
        Set<String> seen = new HashSet<>();
        List<Node> out = new ArrayList<>();
        for (Node n : nodes) {
            String key = urlFilter.normalize(n.getUrl());
            if (key == null || !urlFilter.isAllowed(n.getUrl()) || !seen.add(key)) {
                log.accept("略過：" + n.getUrl());
                continue;
            }
            out.add(n);
        }
        return out;
    }

    public SearchResult getResult() { return result; }
    public Exception getError() { return error; }
}