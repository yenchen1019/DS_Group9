import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * 透過符合使用條款的搜尋 API 動態取得候選網頁，不依賴固定網頁清單。
 * 支援 Google Custom Search JSON API、Brave Search API、SerpAPI；
 * 都沒有設定金鑰時，改讀 seeds.txt（離線測試用）。
 */
public class SearchApiClient {
    public enum Provider { GOOGLE, BRAVE, SERPAPI, SEEDS }

    private final Provider provider;
    private final String apiKey;
    private final String cx;
    private final String endpoint;
    private final Path seedsFile;
    /** 搜尋結果的檔案快取（離線清單 seeds.txt 不用快取）；設定 CACHE_HOURS=0 時為 null */
    private SearchCache cache;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private SearchApiClient(Provider provider, String apiKey, String cx, String endpoint, Path seedsFile) {
        this.provider = provider;
        this.apiKey = apiKey;
        this.cx = cx;
        this.endpoint = endpoint;
        this.seedsFile = seedsFile;
    }

    /** 依設定自動選擇搜尋來源（快取設定見 fromConfig） */
    private static SearchApiClient create(AppConfig cfg) {
        String chosen = cfg.get("SEARCH_PROVIDER", "").toUpperCase(Locale.ROOT);
        Path seeds = Paths.get(cfg.get("SEEDS_FILE", "seeds.txt"));
        String gKey = cfg.get("GOOGLE_API_KEY"), gCx = cfg.get("GOOGLE_CSE_ID");
        String braveKey = cfg.get("BRAVE_API_KEY"), serpKey = cfg.get("SERPAPI_KEY");

        if (chosen.isEmpty()) {
            if (gKey != null && gCx != null) chosen = "GOOGLE";
            else if (braveKey != null) chosen = "BRAVE";
            else if (serpKey != null) chosen = "SERPAPI";
            else chosen = "SEEDS";
        }
        switch (chosen) {
            case "GOOGLE":
                require(gKey, "GOOGLE_API_KEY");
                require(gCx, "GOOGLE_CSE_ID");
                return new SearchApiClient(Provider.GOOGLE, gKey, gCx,
                        "https://www.googleapis.com/customsearch/v1", seeds);
            case "BRAVE":
                require(braveKey, "BRAVE_API_KEY");
                return new SearchApiClient(Provider.BRAVE, braveKey, null,
                        "https://api.search.brave.com/res/v1/web/search", seeds);
            case "SERPAPI":
                require(serpKey, "SERPAPI_KEY");
                return new SearchApiClient(Provider.SERPAPI, serpKey, null, "https://serpapi.com/search.json", seeds);
            case "SEEDS":
                return new SearchApiClient(Provider.SEEDS, null, null, null, seeds);
            default:
                throw new IllegalArgumentException("未知的 SEARCH_PROVIDER：" + chosen);
        }
    }

    /**
     * 依設定建立搜尋來源，並開啟檔案快取（CACHE_DIR 預設 cache、CACHE_HOURS 預設 24；0 = 不快取）。
     * 離線清單 seeds.txt 不快取（本來就不花 API 額度，測試時改了清單也要立刻生效）。
     */
    public static SearchApiClient fromConfig(AppConfig cfg) {
        SearchApiClient client = create(cfg);
        double hours;
        try {
            hours = Double.parseDouble(cfg.get("CACHE_HOURS", "24"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("CACHE_HOURS 要是數字（小時），例如 24");
        }
        if (client.provider != Provider.SEEDS && hours > 0) {
            client.cache = new SearchCache(Paths.get(cfg.get("CACHE_DIR", "cache")),
                    Duration.ofMinutes(Math.round(hours * 60)));
        }
        return client;
    }

    /** 是否有開啟檔案快取 */
    public boolean hasCache() { return cache != null; }

    private static void require(String v, String name) {
        if (v == null) throw new IllegalArgumentException("缺少設定 " + name + "（請設環境變數或寫在 config.properties）");
    }

    public Provider getProvider() { return provider; }

    public String describe() {
        switch (provider) {
            case GOOGLE: return "Google Custom Search API";
            case BRAVE: return "Brave Search API";
            case SERPAPI: return "SerpAPI (Google)";
            default: return "離線清單 " + seedsFile + "（未設定搜尋 API 金鑰）";
        }
    }

    /** 動態取得候選網頁；回傳的 Node 已帶有標題、網址、摘要與原始名次 */
    private static final int MAX_QUERY_CHARS = 200;

    /** 用中文（台灣）的搜尋設定 */
    public List<Node> search(String query, int limit) throws IOException, InterruptedException {
        return search(query, limit, Language.ZH);
    }

    /** 依查詢的語言設定搜尋的語言與地區（泰文查詢找泰國的 Google 結果…）；有快取時先用快取 */
    public List<Node> search(String query, int limit, Language lang) throws IOException, InterruptedException {
        return search(query, limit, lang, true);
    }

    /** useCache = false 時一定呼叫 API（--no-cache），結果仍會存進快取 */
    public List<Node> search(String query, int limit, Language lang, boolean useCache)
            throws IOException, InterruptedException {
        query = clip(query);
        String key = cacheKey(query, limit, lang);
        if (useCache && key != null) {
            List<Node> cached = cache.get(key);
            if (cached != null) {
                if (!hasGoogleRedirect(cached)) return cached;
                List<Node> fixed = resolveGoogleRedirects(cached);   // 舊快取裡的 google.com/goto 網址也換掉
                cache.put(key, fixed);
                return fixed;
            }
        }
        List<Node> nodes = resolveGoogleRedirects(fetch(query, limit, lang));
        if (key != null) cache.put(key, nodes);
        return nodes;
    }

    // ================== Google 轉址網址 ==================
    // SerpAPI 有時回傳 https://www.google.com/goto?url=CAES… 這種 Google 轉址網址，不是網頁真正的網址。
    // 不換掉的話，所有結果的網站都變成 google.com：電影資料網站加權、新聞網站判斷、
    // 語意分析的「跨網站」驗證都會失效，結果就變得很少、很不準。

    /** 已經查過的轉址（同一次執行中不重複連線） */
    private static final Map<String, String> REDIRECT_MEMO = new java.util.concurrent.ConcurrentHashMap<>();
    private static final HttpClient NO_REDIRECT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private static final java.util.regex.Pattern REDIRECT_TARGET = java.util.regex.Pattern.compile(
            "(?i)(?:url=|href=)[\"']?(https?://[^\"'<>\\s]+)");

    static boolean isGoogleRedirect(String url) {
        if (url == null) return false;
        String host = Node.hostOf(url);
        if (!(host.equals("google.com") || host.endsWith(".google.com") || host.matches("(www\\.)?google\\.[a-z.]+"))) return false;
        String path;
        try {
            path = URI.create(url.replace(" ", "%20")).getPath();
        } catch (IllegalArgumentException e) {
            path = url.replaceFirst("^https?://[^/]+", "").replaceFirst("[?#].*$", "");
        }
        return path != null && (path.equals("/goto") || path.equals("/url"));
    }

    private static boolean hasGoogleRedirect(List<Node> nodes) {
        return nodes.stream().anyMatch(n -> isGoogleRedirect(n.getUrl()));
    }

    /** /url?q=https://… 這種網址本身就帶著目標，直接解出來；/goto?url=CAES… 是編碼過的，要連線才知道 */
    static String unwrapPlainRedirect(String url) {
        int q = url.indexOf('?');
        if (q < 0) return null;
        String query = url.substring(q + 1).replaceFirst("#.*$", "");
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            String name = pair.substring(0, eq);
            if (!name.equals("q") && !name.equals("url")) continue;
            String value = java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            if (value.startsWith("http://") || value.startsWith("https://")) return value;
        }
        return null;
    }

    /** 從轉址回應（Location 標頭或轉址頁面的 HTML）找出真正的網址 */
    static String targetFromResponse(String location, String body) {
        if (location != null && location.startsWith("http") && !isGoogleRedirect(location)
                && !Node.hostOf(location).endsWith("google.com")) return location;
        if (body == null) return null;
        java.util.regex.Matcher m = REDIRECT_TARGET.matcher(body);
        while (m.find()) {
            String u = m.group(1).replace("&amp;", "&");
            if (!Node.hostOf(u).contains("google.") && !Node.hostOf(u).contains("gstatic.")) return u;
        }
        return null;
    }

    private static String resolveOne(String url) {
        String plain = unwrapPlainRedirect(url);
        if (plain != null) return plain;
        return REDIRECT_MEMO.computeIfAbsent(url, u -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(u)).timeout(Duration.ofSeconds(5))
                        .header("User-Agent", HtmlHandler.USER_AGENT).GET().build();
                HttpResponse<String> res = NO_REDIRECT.send(req, HttpResponse.BodyHandlers.ofString());
                String target = targetFromResponse(res.headers().firstValue("location").orElse(null), res.body());
                return target != null ? target : u;
            } catch (Exception e) {
                return u;   // 換不到就保留原本的網址，至少標題和摘要還能用
            }
        });
    }

    /** 把結果裡的 Google 轉址網址換成真正的網址（同時連線，最多等幾秒） */
    static List<Node> resolveGoogleRedirects(List<Node> nodes) {
        if (!hasGoogleRedirect(nodes)) return nodes;
        List<java.util.concurrent.CompletableFuture<String>> jobs = new ArrayList<>();
        for (Node n : nodes) {
            String url = n.getUrl();
            jobs.add(isGoogleRedirect(url)
                    ? java.util.concurrent.CompletableFuture.supplyAsync(() -> resolveOne(url))
                    : java.util.concurrent.CompletableFuture.completedFuture(url));
        }
        List<Node> out = new ArrayList<>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            String url = jobs.get(i).join();
            if (url.equals(n.getUrl())) { out.add(n); continue; }
            Node fixed = new Node(n.getTitle(), url, n.getSnippet());
            fixed.setOriginalRank(n.getOriginalRank());
            out.add(fixed);
        }
        return out;
    }

    /** 這個搜尋的快取存了幾分鐘；沒有快取時回傳 -1（給畫面顯示「使用快取」） */
    public long cachedAgeMinutes(String query, int limit, Language lang) {
        String key = cacheKey(clip(query), limit, lang);
        return key == null ? -1 : cache.ageMinutes(key);
    }

    private String cacheKey(String query, int limit, Language lang) {
        if (cache == null) return null;
        return SearchCache.key(provider.name(), lang.name(), String.valueOf(limit), query);
    }

    /** 搜尋字串太長時 API 會回 HTTP 400（Google 本來也只看前 32 個詞），保險起見最多送 200 字 */
    private static String clip(String query) {
        if (query.codePointCount(0, query.length()) > MAX_QUERY_CHARS) {
            return query.substring(0, query.offsetByCodePoints(0, MAX_QUERY_CHARS));
        }
        return query;
    }

    private List<Node> fetch(String query, int limit, Language lang) throws IOException, InterruptedException {
        List<Node> nodes;
        switch (provider) {
            case GOOGLE: nodes = searchGoogle(query, limit, lang); break;
            case BRAVE: nodes = searchBrave(query, limit, lang); break;
            case SERPAPI: nodes = searchSerpApi(query, limit, lang); break;
            default: nodes = readSeeds(limit);
        }
        for (int i = 0; i < nodes.size(); i++) nodes.get(i).setOriginalRank(i + 1);
        return nodes;
    }

    // Google 每次最多 10 筆，用 start 參數翻頁
    private List<Node> searchGoogle(String query, int limit, Language lang) throws IOException, InterruptedException {
        List<Node> out = new ArrayList<>();
        int start = 1;
        while (out.size() < limit && start <= 91) {
            int num = Math.min(10, limit - out.size());
            String url = endpoint + "?key=" + enc(apiKey) + "&cx=" + enc(cx) + "&q=" + enc(query)
                    + "&num=" + num + "&start=" + start + "&hl=" + lang.getHl() + "&gl=" + lang.getGl();
            Map<String, Object> json = Json.obj(Json.parse(get(url, Map.of())));
            List<Object> items = Json.arr(json.get("items"));
            if (items.isEmpty()) break;
            for (Object o : items) {
                Map<String, Object> it = Json.obj(o);
                out.add(new Node(Json.str(it, "title"), Json.str(it, "link"), Json.str(it, "snippet")));
            }
            start += items.size();
        }
        return out;
    }

    private List<Node> searchBrave(String query, int limit, Language lang) throws IOException, InterruptedException {
        String url = endpoint + "?q=" + enc(query) + "&count=" + Math.min(20, limit)
                + (lang == Language.ZH ? "" : "&country=" + lang.getGl());
        Map<String, Object> json = Json.obj(Json.parse(get(url, Map.of("X-Subscription-Token", apiKey))));
        List<Node> out = new ArrayList<>();
        for (Object o : Json.arr(Json.obj(json.get("web")).get("results"))) {
            Map<String, Object> it = Json.obj(o);
            out.add(new Node(HtmlHandler.clean(Json.str(it, "title")), Json.str(it, "url"),
                    HtmlHandler.clean(Json.str(it, "description"))));
        }
        return out.subList(0, Math.min(limit, out.size()));
    }

    private List<Node> searchSerpApi(String query, int limit, Language lang) throws IOException, InterruptedException {
        String url = endpoint + "?engine=google&q=" + enc(query) + "&num=" + limit
                + "&hl=" + lang.getHl().toLowerCase(Locale.ROOT) + "&gl=" + lang.getGl() + "&api_key=" + enc(apiKey);
        Map<String, Object> json = Json.obj(Json.parse(get(url, Map.of())));
        List<Node> out = new ArrayList<>();
        for (Object o : Json.arr(json.get("organic_results"))) {
            Map<String, Object> it = Json.obj(o);
            out.add(new Node(Json.str(it, "title"), Json.str(it, "link"), Json.str(it, "snippet")));
        }
        return out.subList(0, Math.min(limit, out.size()));
    }

    /** seeds.txt 格式：每行「網址」或「網址 | 標題 | 摘要」，# 開頭為註解 */
    private List<Node> readSeeds(int limit) throws IOException {
        if (!Files.exists(seedsFile)) {
            throw new IOException("沒有設定搜尋 API 金鑰，也找不到 " + seedsFile.toAbsolutePath()
                    + "。請參考 README 設定 GOOGLE_API_KEY / BRAVE_API_KEY / SERPAPI_KEY。");
        }
        List<Node> out = new ArrayList<>();
        for (String line : Files.readAllLines(seedsFile, StandardCharsets.UTF_8)) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\\s*\\|\\s*", 3);
            out.add(new Node(parts.length > 1 ? parts[1] : "", parts[0], parts.length > 2 ? parts[2] : ""));
            if (out.size() >= limit) break;
        }
        return out;
    }

    private String get(String url, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json");
        headers.forEach(b::header);
        HttpResponse<String> res = http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() != 200) {
            String body = res.body() == null ? "" : res.body();
            throw new IOException("搜尋 API 回傳 HTTP " + res.statusCode() + "："
                    + body.substring(0, Math.min(300, body.length())));
        }
        return res.body();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
