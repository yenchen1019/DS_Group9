import java.util.*;
import java.util.regex.Pattern;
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

    private final Language language;   // 查詢的語言（用 Unicode 文字系統判斷），決定搜尋設定與搜尋字
    private SearchResult result;
    private Exception error;
    private String secondQuery;   // 第二次搜尋送出的字串（顯示用），沒有第二次搜尋時為 null
    private String notice;        // 要提醒使用者的訊息（例如第二次搜尋失敗）
    /** 每個搜尋字串的搜尋引擎原始結果（複本、原始順序）；比較用的「直接搜尋」結果已經搜過時直接拿來用，不多花 API */
    private final Map<String, List<Node>> apiResults = new HashMap<>();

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
        this.language = queryProcessor.getLanguage();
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
            log.accept("【語言】" + language.getLabel() + "（依 Unicode 文字系統判斷），搜尋 " + language.getHl()
                    + " / " + language.getGl().toUpperCase(Locale.ROOT) + " 的結果");
            log.accept("【初次搜尋】送出搜尋：「" + searchQuery + "」 (來源：" + api.describe() + ")");
            
            // ================== 建立計分字典 (支援擦邊拆字) ==================
            Map<String, KeywordCategory> initialCategories = new LinkedHashMap<>();
            dictionary.entries().forEach(initialCategories::put);
            for (Keyword k : keywords) {
                // 使用者搜的詞本身是負面詞時（搜「博弈」），網頁裡的這個詞要加分，不能扣分
                if (initialCategories.get(k.getName()) == KeywordCategory.NEGATIVE) initialCategories.put(k.getName(), k.getCategory());
                else initialCategories.putIfAbsent(k.getName(), k.getCategory());
            }
            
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
                    .map(k -> k.getName().toLowerCase(Locale.ROOT)).collect(Collectors.toCollection(ArrayList::new));

            for (String single : charsToSplit(keywords)) {
                initialCategories.putIfAbsent(single, KeywordCategory.SPLIT);
                // 加入 keywords 列表，讓終端機能印出命中次數
                if (keywords.stream().noneMatch(k -> k.getName().equals(single))) {
                    keywords.add(new Keyword(single, KeywordCategory.SPLIT, 0));
                }
            }

            TermMatcher initialMatcher = new TermMatcher(initialCategories.keySet());

            // 比較用的「直接搜尋」和第一次搜尋同時送出，不用等到最後才多等一次搜尋 API
            String earlyCompare = queryProcessor.normalize(rawQuery);
            CompletableFuture<List<Node>> baselineJob = null;
            if (options.baseline && earlyCompare != null && !earlyCompare.isBlank() && !earlyCompare.equals(searchQuery)) {
                baselineJob = CompletableFuture.supplyAsync(() -> fetchBaseline(earlyCompare));
            }

            // 執行第一次搜尋並取得候選網頁
            List<Tree> firstPassTrees = performSearchPass(searchQuery, initialMatcher, initialCategories, new HashSet<>());

            // 【相近寫法】結果完全沒有查詢詞時（打錯字、片假名／平假名不同），搜尋引擎多半已經自動修正。
            // 從結果標題找最接近的寫法（ジイカワ → ちいかわ），之後的過濾、計分與搜尋都改用它
            String searchBase = queryProcessor.normalize(rawQuery);
            String compareQuery = searchBase;   // 比較用的「直接搜尋」：使用者輸入的原始查詢（不用相近寫法、不補「電影」）
            if (!queryWords.isEmpty() && firstPassTrees.stream().noneMatch(t -> containsQueryWord(t, queryWords))) {
                String alias = null;
                for (String w : List.copyOf(queryWords)) {
                    alias = findSimilarSpelling(firstPassTrees, w);
                    if (alias != null) {
                        addNotice("找不到「" + w + "」，改用相近的寫法「" + alias + "」");
                        break;
                    }
                }
                if (alias != null) {
                    String low = alias.toLowerCase(Locale.ROOT);
                    queryWords.add(low);
                    relatedTerms.add(low);
                    initialCategories.put(alias, KeywordCategory.QUERY);
                    keywords.add(new Keyword(alias, KeywordCategory.QUERY, 0));
                    initialMatcher = new TermMatcher(initialCategories.keySet());
                    for (Tree t : firstPassTrees) {
                        for (Node n : t.toList()) n.buildKeywords(initialMatcher, initialCategories);
                        t.computeScore();
                    }
                    searchBase = alias;
                }
            }
            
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
            String base = searchBase;   // 往下找（紀錄片、周邊、擴大搜尋）用的查詢；有相近寫法時用相近寫法

            // 第二次之後的搜尋失敗（API 額度用完、網路不穩…）時保留已取得的結果，不讓整個搜尋失敗
            // 第一次搜尋就已經有 top 筆「提到查詢詞的電影網頁」：結果夠了，不做語意分析和延伸搜尋，省時間也省 API 額度
            long firstPassMovies = keepOnlyRelated(buildResults(firstPassTrees, relatedTerms, queryWords, true), queryWords)
                    .stream().filter(t -> t.getType() == ResultType.MOVIE).count();
            boolean enoughMovies = !queryWords.isEmpty() && firstPassMovies >= options.top;

            if (!options.expand) {
                log.accept("【語意分析】已關閉擴展搜尋（--no-expand），只用第一次搜尋的結果。");
            } else if (enoughMovies) {
                log.accept("【語意分析】第一次搜尋已經有 " + firstPassMovies + " 筆提到「" + base + "」的電影網頁，不需要延伸搜尋。");
            } else {
                // 第 1 步：找電影（語意分析找延伸詞，再搜一次）
                try {
                    // 第一次搜尋已經有 top 筆提到查詢詞的電影網頁就夠了，不做延伸搜尋（省時間也省搜尋 API）
                    long movieHits = buildResults(firstPassTrees, relatedTerms, queryWords, true).stream()
                            .filter(t -> t.getType() == ResultType.MOVIE && containsQueryWord(t, queryWords))
                            .count();
                    if (!firstPassRanked.isEmpty() && movieHits >= options.top) {
                        log.accept("【語意分析】第一次搜尋已有 " + movieHits + " 筆電影網頁，不需要延伸搜尋");
                    } else if (!firstPassRanked.isEmpty()) {
                        log.accept("【語意分析】第一次搜尋只有 " + movieHits + " 筆電影網頁，開始從初步結果擷取延伸關鍵字...");
                        List<String> extendedTerms = new ArrayList<>(SemanticAnalyzer.extractExtendedKeywords(
                                treesForAnalysis(firstPassRanked, queryWords), keywords, 2, language));

                        extendedTerms.removeIf(dictionary::contains);   // 字典裡已經有的詞（comedy）不用再當延伸詞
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
                    }
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    addNotice("擴展搜尋失敗（" + e.getMessage() + "）");
                }

                // 第 2～4 步：電影找不到才找紀錄片，紀錄片也找不到才找電影周邊；結果不滿 top 個時也繼續往下找來補
                // 「有沒有電影」只算含完整查詢詞的結果：查冷門人名（申惟旻）時，只沾到拆字「申」的電影網頁
                // （我們的電影）不算數，否則會以為已經找到電影而不往下找，真正提到這個人的網頁就找不到
                int target = options.top;
                List<Tree> current = buildResults(concat(firstPassTrees, secondPassTrees), relatedTerms, queryWords, true);
                boolean exact = hasExactMatch(current, queryWords);
                boolean hasMovie = exact && hasType(current, ResultType.MOVIE);
                if (!hasMovie || current.size() < target) {
                    log.accept(hasMovie
                            ? "【紀錄片搜尋】結果只有 " + current.size() + " 個，補找相關紀錄片"
                            : exact
                                ? "【紀錄片搜尋】沒有找到相關電影，改找「" + base + "」的紀錄片"
                                : "【紀錄片搜尋】沒有網頁提到完整的「" + base + "」，改找「" + base + "」的紀錄片");
                    searchMore(base + " " + language.getDocumentaryWord(), "紀錄片搜尋", scoringMatcher, scoringCategories,
                            firstPassTrees, secondPassTrees, searched);
                    current = buildResults(concat(firstPassTrees, secondPassTrees), relatedTerms, queryWords, true);
                    exact = hasExactMatch(current, queryWords);
                    hasMovie = exact && hasType(current, ResultType.MOVIE);
                    boolean hasDoc = exact && hasType(current, ResultType.DOCUMENTARY);

                    // 人名（郁方）不找電影周邊
                    if (!personQuery && ((!hasMovie && !hasDoc) || current.size() < target)) {
                        log.accept(hasMovie || hasDoc
                                ? "【周邊搜尋】結果只有 " + current.size() + " 個，補找電影周邊"
                                : "【周邊搜尋】沒有找到相關電影或紀錄片，改找「" + base + "」的電影周邊");
                        searchMore(base + " " + language.getMerchWord(), "周邊搜尋", scoringMatcher, scoringCategories,
                                firstPassTrees, secondPassTrees, searched);
                        current = buildResults(concat(firstPassTrees, secondPassTrees), relatedTerms, queryWords, true);
                        exact = hasExactMatch(current, queryWords);
                    }

                    // 還不滿 top 個，或還沒有網頁提到完整查詢詞：用不加「電影」的原始查詢再找一次
                    if ((current.size() < target || !exact) && !base.equals(searchQuery)) {
                        log.accept(exact
                                ? "【擴大搜尋】結果只有 " + current.size() + " 個，用「" + base + "」再找一次"
                                : "【擴大搜尋】還沒有網頁提到完整的「" + base + "」，用「" + base + "」再找一次");
                        searchMore(base, "擴大搜尋", scoringMatcher, scoringCategories,
                                firstPassTrees, secondPassTrees, searched);
                    }
                }

                // 第 5 步：找完還是沒有電影時，從目前所有結果找出「相關主題」再找它的電影
                // 例如「烏拉呀哈」本身沒有電影，但網頁都在講「烏薩奇」「吉伊卡哇」→ 搜「烏薩奇 電影」
                // 人名不做（冷門人名容易被拆字帶到無關的主題）
                current = buildResults(concat(firstPassTrees, secondPassTrees), relatedTerms, queryWords, true);
                if (!personQuery && !queryWords.isEmpty() && !hasType(keepOnlyRelated(current, queryWords), ResultType.MOVIE)) {
                    List<Tree> analysisPool = new ArrayList<>(concat(firstPassTrees, secondPassTrees));
                    analysisPool.addAll(titleOnlyTrees(analysisPool, scoringMatcher, scoringCategories));
                    List<Tree> pool = treesForAnalysis(dedupeByTitle(ranker.rank(analysisPool), true), queryWords);
                    List<String> topics = new ArrayList<>(SemanticAnalyzer.extractExtendedKeywords(pool, keywords, 5, language));
                    topics.removeIf(dictionary::contains);
                    String topic = chooseTopic(pool, topics);
                    if (topic != null) {
                        addNotice("「" + base + "」沒有直接相關的電影，改找相關主題「" + topic + "」的電影");
                        Map<String, KeywordCategory> topicCategories = new LinkedHashMap<>(scoringCategories);
                        topicCategories.putIfAbsent(topic, KeywordCategory.EXTENDED);
                        TermMatcher topicMatcher = new TermMatcher(topicCategories.keySet());
                        String low = topic.toLowerCase(Locale.ROOT);
                        queryWords.add(low);       // 講相關主題電影的網頁不一定提到原查詢詞，也要留下
                        relatedTerms.add(low);
                        keywords.add(new Keyword(topic, KeywordCategory.EXTENDED, 0));
                        for (Tree t : concat(firstPassTrees, secondPassTrees)) {
                            for (Node n : t.toList()) n.buildKeywords(topicMatcher, topicCategories);
                            t.computeScore();
                        }
                        scoringMatcher = topicMatcher;
                        scoringCategories = topicCategories;
                        searchMore(topic + " " + language.getMovieWord(), "相關主題搜尋", scoringMatcher, scoringCategories,
                                firstPassTrees, secondPassTrees, searched);
                    }
                }
            }

            // ================== 最終統整與排序 ==================
            boManager.clear();
            for (Tree t : concat(firstPassTrees, secondPassTrees)) boManager.add(t);
            List<Tree> finalRanked = buildResults(boManager.getBo(), relatedTerms, queryWords, false);

            // ================== 比較用：直接搜尋原始查詢的前幾名 ==================
            List<Node> baseline = List.of();
            if (options.baseline) {
                List<Node> early = null;
                if (baselineJob != null && earlyCompare.equals(compareQuery)) {
                    try {
                        early = baselineJob.get(25, TimeUnit.SECONDS);
                    } catch (TimeoutException | ExecutionException e) {
                        baselineJob.cancel(true);
                    }
                }
                baseline = early != null ? early.subList(0, Math.min(options.top, early.size())) : baselineFor(compareQuery);
            }

            boolean noMovieAtAll = !finalRanked.isEmpty() && finalRanked.stream().limit(options.top).noneMatch(t ->
                    t.getType() == ResultType.MOVIE || t.getType() == ResultType.DOCUMENTARY || t.getType() == ResultType.MERCH);
            if ((noMovieAtAll || finalRanked.isEmpty()) && !baseline.isEmpty()) {
                // 真的找不到跟電影有關的結果：不硬排，直接用 Google 的搜尋結果（順序和右邊一樣）
                finalRanked = googleOrder(baseline, concat(firstPassTrees, secondPassTrees), scoringMatcher, scoringCategories, queryWords);
                addNotice("找不到跟「" + base + "」有關的電影、紀錄片或電影周邊，以下直接列出 Google 的搜尋結果");
            } else if (!finalRanked.isEmpty() && keepOnlyRelated(finalRanked, queryWords).isEmpty()) {
                addNotice("找不到完全符合「" + base + "」的網頁，以下是擦邊相關的結果");
            } else if (noMovieAtAll) {
                // 沒有對照結果可用時，老實說：下面列的只是跟這個詞最相關的網頁
                addNotice("找不到跟「" + base + "」有關的電影、紀錄片或電影周邊，以下是跟「" + base + "」最相關的網頁");
            } else if (finalRanked.isEmpty()) {
                // 連可以拿來墊檔的 Google 結果都沒有：畫面會是空的，要說清楚不是當掉
                addNotice("找不到跟「" + base + "」有關的網頁，也取不到 Google 的搜尋結果，請換個說法再試一次");
            }

            // 「候選網站數」只算我們自己找到的，不含底下補的 Google 結果
            int ownCount = finalRanked.size();

            // 自己找到的不滿 top 筆時，底下用 Google 的結果補滿（跳過已經出現過的網址）。
            // 使用者下了篩選條件時不補，否則補上的網頁不符合條件，等於把篩選取消掉
            boolean noFilter = options.filter == null || options.filter.isBlank();
            if (noFilter && finalRanked.size() < options.top && !baseline.isEmpty()) {
                finalRanked = fillWithGoogle(finalRanked, baseline, concat(firstPassTrees, secondPassTrees),
                        scoringMatcher, scoringCategories, queryWords, options.top);
                int added = finalRanked.size() - ownCount;
                if (added > 0 && !noMovieAtAll && ownCount > 0) {
                    addNotice("跟「" + base + "」有關的結果只有 " + ownCount + " 筆，下面 " + added
                            + " 筆直接用 Google 的搜尋結果補上");
                }
            }

            result = new SearchResult(rawQuery, language, searchQuery, secondQuery, notice, keywords, api.describe(),
                    ownCount, ranker.topN(finalRanked, options.top),
                    System.currentTimeMillis() - startTime,
                    options.baseline ? compareQuery : null, baseline);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = e;
        } catch (Exception e) {
            error = e;
        }
    }

    /**
     * 照 Google 的順序列出結果：已經下載過的網頁沿用算好的分數和分類，
     * 沒下載過的只用標題和摘要計分（不再另外連線，避免拖慢）。原排名設成 Google 的名次，畫面會顯示「＝0」。
     */
    /**
     * 語意分析用的補充網頁：搜尋 API 回傳過、但沒有被下載成網頁的網址（社群網站在黑名單裡不爬）。
     * 只拿它們的標題與摘要找主題詞，不下載、不計分、也不會出現在結果裡。
     * 例如「烏拉呀哈」的搜尋結果有時幾乎都是 Instagram，不補這些就抽不出「烏薩奇」，
     * 步驟 5（改找相關主題）等於永遠不會啟動。
     */
    private List<Tree> titleOnlyTrees(List<Tree> fetched, TermMatcher matcher, Map<String, KeywordCategory> categories) {
        Set<String> seen = seenUrlKeys(fetched);
        List<Tree> out = new ArrayList<>();
        for (List<Node> raw : apiResults.values()) {
            for (Node n : raw) {
                if (n.getTitle() == null || n.getTitle().isBlank()) continue;
                if (!seen.add(urlKey(n.getUrl()))) continue;
                Node root = new Node(n.getTitle(), n.getUrl(), n.getSnippet());
                root.buildKeywords(matcher, categories);
                Tree t = new Tree(root, urlFilter);
                t.computeScore();
                out.add(t);
            }
        }
        return out;
    }

    /**
     * 自己找到的結果不滿 top 筆時，照 Google 的順序把剩下的位子補滿，已經出現過的網址跳過。
     * 補上的放在自己的結果後面，使用者看得出哪些是我們排的、哪些是補的。
     */
    private List<Tree> fillWithGoogle(List<Tree> ranked, List<Node> google, List<Tree> fetched,
                                      TermMatcher matcher, Map<String, KeywordCategory> categories,
                                      List<String> queryWords, int top) {
        List<Tree> out = new ArrayList<>(ranked);
        Set<String> used = new HashSet<>();
        for (Tree t : out) used.add(SearchResult.compareKey(t.getRoot().getUrl()));
        Map<String, Tree> byUrl = new HashMap<>();
        for (Tree t : fetched) byUrl.putIfAbsent(SearchResult.compareKey(t.getRoot().getUrl()), t);
        for (int i = 0; i < google.size() && out.size() < top; i++) {
            Node g = google.get(i);
            String key = SearchResult.compareKey(g.getUrl());
            if (!used.add(key)) continue;
            Tree t = byUrl.get(key);
            if (t == null) {
                Node root = new Node(g.getTitle(), g.getUrl(), g.getSnippet());
                root.buildKeywords(matcher, categories);
                t = new Tree(root, urlFilter);
                t.computeScore();
            }
            t.getRoot().setOriginalRank(i + 1);
            t.setType(classify(t, queryWords));
            out.add(t);
        }
        return out;
    }

    private List<Tree> googleOrder(List<Node> google, List<Tree> fetched, TermMatcher matcher,
                                   Map<String, KeywordCategory> categories, List<String> queryWords) {
        Map<String, Tree> byUrl = new HashMap<>();
        for (Tree t : fetched) byUrl.putIfAbsent(SearchResult.compareKey(t.getRoot().getUrl()), t);
        List<Tree> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < google.size(); i++) {
            Node g = google.get(i);
            String key = SearchResult.compareKey(g.getUrl());
            if (!used.add(key)) continue;
            Tree t = byUrl.get(key);
            if (t == null) {
                Node root = new Node(g.getTitle(), g.getUrl(), g.getSnippet());
                root.buildKeywords(matcher, categories);
                t = new Tree(root, urlFilter);
                t.computeScore();
            }
            t.getRoot().setOriginalRank(i + 1);
            t.setType(classify(t, queryWords));
            out.add(t);
        }
        return out;
    }

    /** 不拿來擦邊計分的虛字（在一般中文網頁出現頻率極高） */
    private static final String FILLER_CHARS = "的了和與及或是在有我你他她它們這那也就都不一個之而以於為把被從到嗎呢吧啊";

    /** 從查詢詞中挑出要拆成單字擦邊計分的中文字（不重複、依出現順序） */
    /**
     * 太常見、幾乎每個網頁都有的實字，拆出來只會讓無關網頁加分、通過擦邊過濾，所以不拆。
     * 例如「量子力學」只拆出「量」「力」，不拆「子」「學」。
     * 取自中文常用字頻前段，刻意不收狗、貓、桌、管這類具體名詞（拆出來仍有意義）。
     */
    static final String COMMON_CHARS =
            "人大小上下中來去出入說要會能可得對多少好很還沒再又而所自己子學生年日月時天後前今新老長高"
            + "家國地方面心手頭身口事物東西經過發現開關成行作用做看見想知道理動種樣點些分全同"
            + "公司民主義實情明意思部正名定問機給等起然只當最間裡外內打本加化性員場";

    /** 拆字擦邊只用在短的詞（人名、物品名，6 個字以內） */
    private static final int MAX_SPLIT_CHARS = 6;

    static List<String> charsToSplit(List<Keyword> keywords) {
        Set<String> out = new LinkedHashSet<>();
        for (Keyword k : keywords) {
            if (k.getCategory() != KeywordCategory.QUERY) continue;
            String name = k.getName();
            int len = name.codePointCount(0, name.length());
            if (len < 2) continue;                 // 單字查詢詞本身就會計分，不用再拆
            if (len > MAX_SPLIT_CHARS) continue;   // 一整句話不拆：拆出「搜、尋、引、擎」只會讓不相關的網頁得分
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (String.valueOf(c).matches("[\\u4e00-\\u9fa5]") && FILLER_CHARS.indexOf(c) < 0
                        && COMMON_CHARS.indexOf(c) < 0) {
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
                if (k.getCategory() != KeywordCategory.CORE && k.getCategory() != KeywordCategory.NEGATIVE) {
                    terms.add(k.getName().toLowerCase(Locale.ROOT));
                }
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
        logCacheHit(query, options.limit);
        List<Node> raw = api.search(query, options.limit, language, options.cache);
        apiResults.put(query, copyRanked(raw));
        List<Node> candidates = dedupe(raw);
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
            
            // 所有網站同時下載，共用同一個截止時間：最慢只等 siteTimeoutSeconds，
            // 不會因為一個一個等而累加成好幾分鐘
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(options.siteTimeoutSeconds);
            for (int i = 0; i < futures.size(); i++) {
                try {
                    long remaining = Math.max(0, deadline - System.nanoTime());
                    Tree tree = futures.get(i).get(remaining, TimeUnit.NANOSECONDS);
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
    private List<Tree> dedupeByTitle(List<Tree> trees) { return dedupeByTitle(trees, false); }

    private List<Tree> dedupeByTitle(List<Tree> trees, boolean quiet) {
        Set<String> seenTitles = new HashSet<>();
        List<Tree> out = new ArrayList<>();
        for (Tree t : trees) {
            String key = titleKey(t.getRoot().getTitle());
            if (key.length() >= 4 && !seenTitles.add(key)) {
                if (!quiet) log.accept("略過重複標題：" + t.getRoot().getTitle() + " (" + t.getRoot().getUrl() + ")");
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
     * 語意分析只看標題/摘要有完整查詢詞的網頁，而且至少要有 2 個。
     * 否則查「吸管」時，前幾名的「吸血鬼」「吸毒人生」這種只沾到「吸」的網頁，會讓延伸詞變成「人生」。
     * 不到 2 個時回傳空清單（不做擴展搜尋）：查冷門人名（申惟旻）時，前幾名都是無關的電影網頁，
     * 拿它們找延伸詞只會找到「人知」「原因」這種一般詞，把第二次搜尋帶偏（query drift）。
     * 也不能只給 1 個網頁：SemanticAnalyzer 只分析 1 個網頁時不做跨網域驗證，雜訊詞會全部通過。
     */
    static List<Tree> treesForAnalysis(List<Tree> ranked, List<String> queryWords) {
        if (queryWords.isEmpty()) return ranked;
        List<Tree> about = new ArrayList<>();
        for (Tree t : ranked) {
            String head = (t.getRoot().getTitle() + " " + t.getRoot().getSnippet()).toLowerCase(Locale.ROOT);
            if (queryWords.stream().anyMatch(head::contains)) about.add(t);
        }
        return about.size() >= 2 ? about : new ArrayList<>();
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

    /**
     * 把取得的網站整理成最後要顯示的清單：擦邊過濾 → 依分數排序 → 去掉重複標題 →
     * 拿掉沒有完整查詢詞的（一個都沒有時保留擦邊結果）→ 篩選條件 → 依類別排列。
     * 搜尋過程中也用它來檢查「有沒有電影」「結果夠不夠 10 個」，所以和最後顯示的一致。
     */
    private List<Tree> buildResults(List<Tree> trees, List<String> relatedTerms, List<String> queryWords, boolean quiet) {
        List<Tree> candidates = new ArrayList<>();
        for (Tree t : trees) if (isBorderlineRelated(t, relatedTerms)) candidates.add(t);
        // 一個網頁都沒有查詢詞時（例如泰文「จิอิกาวะ」，網頁寫的是「จิคาวะ」：同一個詞有不同拼法），
        // 不要全部丟掉，保留搜尋引擎找到的結果，交給分數排序
        if (candidates.isEmpty()) candidates.addAll(trees);
        List<Tree> ranked = dedupeByTitle(ranker.rank(candidates), quiet);
        List<Tree> related = keepOnlyRelated(ranked, queryWords);
        if (!related.isEmpty()) ranked = related;
        return orderByType(ranker.filter(ranked, options.filter), queryWords);
    }

    /** 太籠統、不能當「相關主題」的詞（學校、公司這類，搜「大學 電影」只會跑偏） */
    private static final Set<String> TOPIC_BLOCKLIST = Set.of(
            "大學", "學校", "學生", "同學", "老師", "教授", "學院", "學系", "系所", "研究所", "碩士", "博士", "學年度",
            "入學", "畢業", "公司", "集團", "企業", "新聞", "報導", "網站", "社團", "學會", "協會", "政府", "台灣", "臺灣");

    /**
     * 從候選詞挑一個「相關主題」：要出現在至少 2 個不同網站的網頁「標題」裡，而且不是籠統的詞。
     * 例如烏拉呀哈的網頁標題都寫著「烏薩奇」→ 選烏薩奇；「大學」只出現在摘要或是籠統詞 → 不選。都不合格時回傳 null。
     */
    static String chooseTopic(List<Tree> pool, List<String> candidates) {
        for (String c : candidates) {
            if (TOPIC_BLOCKLIST.contains(c)) continue;
            String low = c.toLowerCase(Locale.ROOT);
            Set<String> hosts = new HashSet<>();
            for (Tree t : pool) {
                String title = t.getRoot().getTitle() == null ? "" : t.getRoot().getTitle().toLowerCase(Locale.ROOT);
                if (title.contains(low)) hosts.add(Node.hostOf(t.getRoot().getUrl()));
            }
            if (hosts.size() >= 2) return c;
        }
        return null;
    }

    /** 在背景取得直接搜尋的前幾名；失敗時回傳 null，最後再由 baselineFor 重試一次 */
    private List<Node> fetchBaseline(String query) {
        try {
            return copyRanked(api.search(query, options.top, language, options.cache));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 比較用：直接在搜尋引擎搜原始查詢（不補「電影」）時的前 top 名，也就是使用者不用我們的系統會看到的結果。
     * 擴大搜尋或第一次搜尋已經搜過同一個字串時直接沿用，不多花 API；失敗時回傳空清單，不影響搜尋結果。
     */
    private List<Node> baselineFor(String query) {
        if (query == null || query.isBlank()) return List.of();
        List<Node> raw = apiResults.get(query);
        if (raw == null) {
            log.accept("【比較】送出搜尋：「" + query + "」（直接搜尋的原始排名）");
            try {
                logCacheHit(query, options.top);
                raw = copyRanked(api.search(query, options.top, language, options.cache));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return List.of();
            } catch (Exception e) {
                log.accept("【比較】取得直接搜尋結果失敗（" + e.getMessage() + "），略過比較");
                return List.of();
            }
        }
        return raw.subList(0, Math.min(options.top, raw.size()));
    }

    /** 這個搜尋有快取時提示一下（不花 API 額度） */
    private void logCacheHit(String query, int limit) {
        if (!options.cache) return;
        long age = api.cachedAgeMinutes(query, limit, language);
        if (age >= 0) log.accept("【快取】「" + query + "」使用 " + age + " 分鐘前的搜尋結果，不花 API 額度");
    }

    /** 搜尋引擎結果的複本，原始名次 1、2、3…（之後調整樹的名次不會影響它） */
    private static List<Node> copyRanked(List<Node> nodes) {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes) {
            Node c = new Node(n.getTitle(), n.getUrl(), n.getSnippet());
            c.setOriginalRank(out.size() + 1);
            out.add(c);
        }
        return out;
    }

    /** 結果裡是否有網站含完整查詢詞（查詢全是字典詞、沒有查詢詞時視為有） */
    static boolean hasExactMatch(List<Tree> trees, List<String> queryWords) {
        return queryWords.isEmpty() || !keepOnlyRelated(trees, queryWords).isEmpty();
    }

    private static boolean hasType(List<Tree> trees, ResultType type) {
        return trees.stream().anyMatch(t -> t.getType() == type);
    }

    private static List<Tree> concat(List<Tree> a, List<Tree> b) {
        List<Tree> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /** 再送一次搜尋，結果加進 secondPassTrees；失敗只提醒，不影響已取得的結果 */
    private void searchMore(String query, String label, TermMatcher matcher, Map<String, KeywordCategory> categories,
                            List<Tree> firstPassTrees, List<Tree> secondPassTrees, List<String> searched)
            throws InterruptedException {
        log.accept("【" + label + "】送出搜尋：「" + query + "」");
        try {
            List<Tree> fetched = concat(firstPassTrees, secondPassTrees);
            List<Tree> found = performSearchPass(query, matcher, categories, seenUrlKeys(fetched));
            offsetOriginalRanks(fetched, found);
            secondPassTrees.addAll(found);
            searched.add(label + "「" + query + "」");
            secondQuery = String.join("、", searched);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            addNotice(label + "失敗（" + e.getMessage() + "）");
        }
    }

    private static boolean containsQueryWord(Tree tree, List<String> queryWords) {
        for (Node n : tree.toList()) {
            String text = (n.getTitle() + " " + n.getSnippet() + " " + n.getBody()).toLowerCase(Locale.ROOT);
            if (queryWords.stream().anyMatch(text::contains)) return true;
        }
        return false;
    }

    /**
     * 在結果的標題與摘要裡找和查詢詞最接近的寫法（片假名、平假名視為相同，大小寫不分）：
     * 長度相近、編輯距離（差幾個字）在 1 以內（5 字以上可差 2），而且出現在至少 2 個網站。
     * 例如「ジイカワ」→「ちいかわ」（只差一個字）、「チイカワ」→「ちいかわ」（只差片假名／平假名）、
     * 「chiikwa」→「chiikawa」。找不到回傳 null。
     */
    static String findSimilarSpelling(List<Tree> trees, String queryWord) {
        String q = foldKana(queryWord.toLowerCase(Locale.ROOT));
        int len = q.codePointCount(0, q.length());
        if (len < 2 || len != q.length()) return null;          // 太短、或含罕用字（surrogate）時不猜
        int maxDist = len <= 4 ? 1 : 2;
        Map<String, Set<String>> sites = new HashMap<>();         // 候選寫法 → 出現在哪些網站
        Map<String, Integer> distance = new HashMap<>();
        Set<String> wholeWord = new HashSet<>();                  // 曾以完整的詞出現（前後是邊界）
        for (Tree t : trees) {
            String text = t.getRoot().getTitle() + " " + t.getRoot().getSnippet();
            String folded = foldKana(text.toLowerCase(Locale.ROOT));
            if (folded.length() != text.length()) continue;
            for (int w = Math.max(2, len - 1); w <= len + 1; w++) {
                for (int i = 0; i + w <= folded.length(); i++) {
                    String window = folded.substring(i, i + w);
                    if (!window.codePoints().allMatch(Character::isLetterOrDigit)) continue;
                    int d = editDistance(q, window);
                    if (d > maxDist) continue;
                    String original = text.substring(i, i + w);
                    if (original.equalsIgnoreCase(queryWord)) continue;   // 就是查詢詞本身
                    sites.computeIfAbsent(original, k -> new HashSet<>()).add(Node.hostOf(t.getRoot().getUrl()));
                    distance.merge(original, d, Math::min);
                    if (isBoundary(text, i - 1, text.charAt(i)) && isBoundary(text, i + w, text.charAt(i + w - 1))) {
                        wholeWord.add(original);
                    }
                }
            }
        }
        // 優先順序：差最少字 → 長度最接近查詢詞 → 是完整的詞（不是從詞中間切出來的）→ 出現在最多網站
        return sites.entrySet().stream()
                .filter(e -> e.getValue().size() >= 2)
                .min(Comparator.<Map.Entry<String, Set<String>>>comparingInt(e -> distance.get(e.getKey()))
                        .thenComparingInt(e -> Math.abs(e.getKey().length() - len))
                        .thenComparing(e -> !wholeWord.contains(e.getKey()))
                        .thenComparing(e -> -e.getValue().size()))
                .map(Map.Entry::getKey).orElse(null);
    }

    /** text 的第 pos 個字是不是詞的邊界：超出範圍、不是文字，或和 edge 是不同的文字系統（「画」和「ち」） */
    private static boolean isBoundary(String text, int pos, char edge) {
        if (pos < 0 || pos >= text.length()) return true;
        char c = text.charAt(pos);
        if (!Character.isLetterOrDigit(c)) return true;
        return Character.UnicodeScript.of(c) != Character.UnicodeScript.of(edge);
    }

    /** 片假名轉平假名（ジイカワ → じいかわ），長度不變 */
    static String foldKana(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) sb.append(c >= 'ァ' && c <= 'ヶ' ? (char) (c - 0x60) : c);
        return sb.toString();
    }

    /** 編輯距離：把 a 改成 b 最少要增、刪、換幾個字 */
    static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        return prev[b.length()];
    }

    /** 紀錄片的寫法 */
    private static final String[] DOCUMENTARY_WORDS = {"紀錄片", "纪录片", "記錄片", "documentary", "紀實",
            "documental", "สารคดี", "다큐멘터리", "다큐", "ドキュメンタリー"};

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
        if (isVideoUrl(root.getUrl())) return isMovieVideo(root) ? ResultType.MOVIE : ResultType.VIDEO;
        // 商品頁要跟電影有關才是「電影周邊」（八方雲集的冷凍水餃、雞蛋糕店的商品都不算）
        if (isProductPage(root)) return isMovieMerch(root) ? ResultType.MERCH : ResultType.OTHER;
        // 只在正文提到紀錄片的，先看是不是電影頁（「十大狗狗電影」清單裡剛好有一部紀錄片，仍是電影頁）
        if (isMoviePage(root)) return ResultType.MOVIE;
        // 新聞網站的報導只在正文順帶提到一次「紀錄片」，這篇本身不是紀錄片（和電影的判斷一致：
        // 新聞網站要標題寫得明白才算），否則科學、社會新聞會被當成紀錄片
        if (documentary && Ranker.isNewsSite(root.getUrl())
                && !mentionsDocumentary(Objects.toString(root.getTitle(), "") + " " + Objects.toString(root.getSnippet(), ""))) {
            return ResultType.OTHER;
        }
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

    /** 預告片、電影宣傳短片這種「在講某部電影」的影片算電影：標題有《片名》，標題或摘要也提到電影詞 */
    private static final String[] MOVIE_VIDEO_WORDS = {"電影", "預告", "導演", "上映", "主演", "院線", "trailer", "movie", "film"};

    /** 影片標題直接寫著這些詞，就是在講電影（英文影片標題通常沒有《》） */
    private static final Pattern MOVIE_VIDEO_TITLE = Pattern.compile(
            "(?i).*(電影|电影|預告|预告|劇場版|剧场版|電影版|电影版|ภาพยนตร์|มูฟวี่|cinéma|bande-annonce|фильм|кино|мультфильм|трейлер|\\bmovie\\b|\\bfilm\\b|\\btrailer\\b).*");

    static boolean isMovieVideo(Node root) {
        String title = root.getTitle() == null ? "" : root.getTitle();
        if (MOVIE_VIDEO_TITLE.matcher(title).matches()) return true;
        if (!title.matches("(?s).*《[^》]+》.*")) return false;
        String head = (title + " " + root.getSnippet()).toLowerCase(Locale.ROOT);
        return Arrays.stream(MOVIE_VIDEO_WORDS).anyMatch(head::contains);
    }

    /** 影城網站（威秀、秀泰、國賓、喜樂時代、美麗華）：網頁幾乎都是電影的節目頁 */
    private static final String[] CINEMA_SITES = {
            "vscinemas.com.tw", "showtimes.com.tw", "ambassador.com.tw", "u-movie.com.tw", "miramarcinemas.tw"
    };

    static boolean isCinemaSite(String url) {
        String host = Node.hostOf(url);
        for (String s : CINEMA_SITES) {
            if (host.equals(s) || host.endsWith("." + s)) return true;
        }
        return false;
    }

    /** 標題或摘要寫著「劇場版」「電影版」（例如《劇場版吉伊卡哇人魚島的秘密》） */
    static boolean mentionsFilmVersion(Node root) {
        String head = (root.getTitle() == null ? "" : root.getTitle()) + " " + (root.getSnippet() == null ? "" : root.getSnippet());
        return head.contains("劇場版") || head.contains("電影版");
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
    /** 商品頁有提到電影：核心電影詞、電影作品與角色、電影周邊詞，或標題寫著劇場版、電影版 */
    static boolean isMovieMerch(Node root) {
        if (mentionsFilmVersion(root)) return true;
        return root.getKeywords().stream().anyMatch(k -> k.getCount() > 0 && (k.getCategory() == KeywordCategory.CORE
                || k.getCategory() == KeywordCategory.FRANCHISE || k.getCategory() == KeywordCategory.MERCH));
    }

    /**
     * 標題或摘要直接在講電影（不靠內文的電影詞數量）：
     * - 標題：寫著電影、首映、上映、影評、影展、票房、導演、movie、film…（「看電影」「電影院」先拿掉，生活新聞才不會被算進來）
     * - 摘要：要更明確的詞（首映、上映、影評、影展、票房、片長、movie…，或《片名》加電影詞），只寫「電影很好看」不算
     * - 新聞網站只看標題，因為新聞摘要常常順便提到電影
     */
    private static final Pattern MOVIE_TITLE = Pattern.compile(
            "(?i).*(電影|电影|影評|影评|影展|電影節|首映|上映|試映|票房|預告|预告|劇照|殺青|開拍|院線|主演|導演|导演"
            + "|奧斯卡|金馬|坎城|ภาพยนตร์|มูฟวี่|cinéma|bande-annonce|фильм|кино|мультфильм|трейлер|\\bmovies?\\b|\\bfilms?\\b|\\btrailer\\b).*");
    private static final Pattern MOVIE_SNIPPET = Pattern.compile(
            "(?is).*(影評|影评|影展|電影節|首映|上映|試映|票房|片長|院線|\\bmovie\\b|\\bfilm\\b|\\btrailer\\b"
            + "|《[^》]{1,30}》[^。]{0,40}(電影|电影|導演|主演|上映|預告)"
            + "|(電影|电影)[^。]{0,10}《[^》]{1,30}》).*");

    static boolean mentionsMovie(Node root) {
        String title = root.getTitle() == null ? "" : root.getTitle().replace("看電影", "").replace("電影院", "");
        if (MOVIE_TITLE.matcher(title).matches()) return true;
        if (Ranker.isNewsSite(root.getUrl())) return false;
        String snippet = root.getSnippet() == null ? "" : root.getSnippet();
        return MOVIE_SNIPPET.matcher(snippet).matches();
    }

    static boolean isMoviePage(Node root) {
        if (Ranker.isMovieSite(root.getUrl())) {
            return root.getKeywords().stream().anyMatch(k -> k.getCategory() == KeywordCategory.CORE);
        }
        // 網頁內容沒下載到（逾時）時只剩標題和摘要，電影詞不夠多也要認得出來：
        // 影城網站的節目頁，或標題、摘要直接寫著「劇場版」「電影版」的網頁，都是在講電影
        if (isCinemaSite(root.getUrl()) || mentionsFilmVersion(root)) return true;
        if (mentionsMovie(root)) return true;
        if (Ranker.isNewsSite(root.getUrl()) && !root.getTitle().contains("《")) return false;
        int hits = 0;
        Set<KeywordCategory> categories = EnumSet.noneOf(KeywordCategory.class);
        for (Keyword k : root.getKeywords()) {
            switch (k.getCategory()) {
                case QUERY, EXTENDED, SPLIT, MERCH, NEGATIVE -> { }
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
            "商品", "規格", "庫存", "NT$", "加購", "宅配", "超商取貨",
            "add to cart", "checkout", "shipping", "in stock", "price",            // 英文
            "carrito", "envío", "precio", "comprar",                              // 西班牙文
            "ตะกร้า", "จัดส่ง", "ราคา", "สั่งซื้อ",                                // 泰文
            "장바구니", "배송", "가격", "구매",                                     // 韓文
            "カート", "送料", "価格", "購入", "在庫"                                // 日文
    };
    private static final int SHOPPING_WORDS_PER_PAGE = 3;

    /**
     * 出現在標題或摘要就幾乎可以確定是商品的字。蝦皮這類動態網頁讀不到正文，
     * 只有標題和摘要，很難湊到 3 個購物詞，所以另外用標題/摘要判斷。
     */
    private static final String[] PRODUCT_TITLE_WORDS = {
            "比價", "價格", "售價", "特價", "免運", "現貨", "限定", "正版", "周邊", "週邊", "特典", "開箱",
            "官方授權", "購買", "團購", "預購",
            "price", "buy", "for sale", "on sale", "free shipping", "merch",        // 英文
            "precio", "comprar", "envío gratis", "oferta",                          // 西班牙文
            "ราคา", "ลดราคา", "ส่งฟรี", "สั่งซื้อ",                                 // 泰文
            "가격", "할인", "무료배송", "최저가", "굿즈",                            // 韓文
            "価格", "送料無料", "通販", "グッズ"                                     // 日文
    };

    /**
     * 標題常見的商品寫法：尺寸（31.5 x 11.8、60x34cm）、容量／長度單位（887ml、30oz、80公分）、印刷／防水等規格。
     * 不收 mm，避免「70mm IMAX 場次」這種電影放映格式被當成商品。
     */
    private static final Pattern PRODUCT_TITLE_PATTERN = Pattern.compile(
            "(?i)\\d+(\\.\\d+)?\\s*[x×*]\\s*\\d+|\\d+(\\.\\d+)?\\s*(cm|公分|ml|oz|吋)(?![a-z])|印刷|防水|加厚|超大號");

    /** 這個網頁是不是商品頁：正文有 3 個以上購物詞，或標題/摘要有明顯的商品詞或規格寫法 */
    static boolean isProductPage(Node root) {
        String head = (root.getTitle() + " " + root.getSnippet()).toLowerCase(Locale.ROOT);
        if (Arrays.stream(PRODUCT_TITLE_WORDS).anyMatch(head::contains)) return true;
        if (PRODUCT_TITLE_PATTERN.matcher(root.getTitle()).find()) return true;
        return looksLikeShoppingPage(head + " " + root.getBody());
    }

    /** 這段文字看起來是不是購物頁面 */
    static boolean looksLikeShoppingPage(String text) {
        if (text == null) return false;
        text = text.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String w : SHOPPING_WORDS) {
            if (text.contains(w.toLowerCase(Locale.ROOT)) && ++hits >= SHOPPING_WORDS_PER_PAGE) return true;
        }
        return false;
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