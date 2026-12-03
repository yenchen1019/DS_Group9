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

            for (String single : charsToSplit(keywords)) {
                initialCategories.putIfAbsent(single, KeywordCategory.EXTENDED);
                // 加入 keywords 列表，讓終端機能印出命中次數
                if (keywords.stream().noneMatch(k -> k.getName().equals(single))) {
                    keywords.add(new Keyword(single, KeywordCategory.EXTENDED, 0));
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
            
            if (!options.expand) {
                log.accept("【語意分析】已關閉擴展搜尋（--no-expand），只用第一次搜尋的結果。");
            } else if (!firstPassRanked.isEmpty()) {
                log.accept("【語意分析】開始從初步結果擷取延伸關鍵字...");
                List<String> extendedTerms = SemanticAnalyzer.extractExtendedKeywords(firstPassRanked, keywords, 2);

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
                    
                    // 用正規化後的網址比對，「https://a.com/x」和「https://a.com/x/」才會被當成同一頁
                    Set<String> seenUrls = firstPassTrees.stream()
                            .map(t -> urlKey(t.getRoot().getUrl())).collect(Collectors.toSet());
                            
                    secondPassTrees = performSearchPass(extendedQuery, extendedMatcher, extendedCategories, seenUrls);

                    // 第二次搜尋的原排名接在第一次後面（例如第一次到 #6，第二次的 #1 顯示為 #7），
                    // 否則兩次搜尋都有 #1、#2…，畫面上會出現重複的原排名
                    int rankOffset = firstPassTrees.stream()
                            .mapToInt(t -> t.getRoot().getOriginalRank()).max().orElse(0);
                    for (Tree t : secondPassTrees) {
                        t.getRoot().setOriginalRank(t.getRoot().getOriginalRank() + rankOffset);
                    }
                    
                    // 更新第一次網頁的分數
                    for(Tree t : firstPassTrees) {
                         for (Node n : t.toList()) {
                             n.buildKeywords(extendedMatcher, extendedCategories);
                         }
                         t.computeScore();
                    }
                    
                    keywords.clear();
                    keywords.addAll(combinedKeywords);
                } else {
                    log.accept("【語意分析】未發現足夠的延伸關鍵字，保持原結果。");
                }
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
            List<Tree> filtered = ranker.filter(finalRanked, options.filter);
            
            result = new SearchResult(rawQuery, searchQuery, keywords, api.describe(), 
                    boManager.getBo().size(), ranker.topN(filtered, options.top), 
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
            CompletableFuture.allOf(jobs.toArray(new CompletableFuture[0])).join();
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