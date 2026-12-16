import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stage 5 的 HTTP 入口：提供電影搜尋 JSON，並提供前端靜態檔（web/dist）；埠號可用環境變數 PORT 指定。不提供檔案或圖片上傳。 */
public class WebServer {
    private static final int DEFAULT_TOP = 5;

    public static void main(String[] args) throws Exception {
        String envPort = System.getenv("PORT");   // 雲端平台用 PORT 指定埠號
        int port = envPort != null ? Integer.parseInt(envPort) : 8080;
        String configPath = "config.properties";
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else if ("--config".equals(args[i]) && i + 1 < args.length) configPath = args[++i];
        }

        AppConfig cfg = new AppConfig(Paths.get(configPath));
        Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(cfg));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/search", new SearchHandler());
        server.createContext("/api/health", exchange -> sendJson(exchange, 200, "{\"ok\":true}"));
        server.createContext("/", WebServer::serveStatic);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        System.out.println("WebServer started at http://localhost:" + port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
    }

    /** 部署用：提供 Vite 建置好的前端檔案（web/dist） */
    static void serveStatic(HttpExchange exchange) throws IOException {
        java.nio.file.Path root = Paths.get("web", "dist").toAbsolutePath().normalize();
        String path = exchange.getRequestURI().getPath();
        java.nio.file.Path file = root.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
        if (!file.startsWith(root) || !java.nio.file.Files.isRegularFile(file)) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        String name = file.getFileName().toString();
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".js") ? "text/javascript; charset=utf-8"
                : name.endsWith(".css") ? "text/css; charset=utf-8"
                : name.endsWith(".svg") ? "image/svg+xml"
                : name.endsWith(".png") ? "image/png" : "application/octet-stream";
        byte[] body = java.nio.file.Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    static class SearchHandler implements com.sun.net.httpserver.HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            addCors(exchange);
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"僅支援 GET 搜尋\"}");
                return;
            }

            String query = queryParam(exchange.getRequestURI(), "q");
            if (query == null || query.isBlank()) {
                sendJson(exchange, 400, "{\"error\":\"請提供 q 搜尋參數\"}");
                return;
            }

            SearchOptions options = new SearchOptions();
            options.top = DEFAULT_TOP;
            options.limit = Math.max(10, DEFAULT_TOP);

            AtomicBoolean usedCache = new AtomicBoolean(false);
            long start = System.currentTimeMillis();
            try {
                SearchResult result = ViewControl.getInstance().onSearch(query.trim(), options,
                        message -> { if (message != null && message.contains("【快取】")) usedCache.set(true); });
                String json = searchJson(result, usedCache.get(), System.currentTimeMillis() - start);
                sendJson(exchange, 200, json);
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                sendJson(exchange, 500, "{\"error\":" + quote(message) + "}");
            }
        }
    }

    static String searchJson(SearchResult result, boolean usedCache, long elapsedMillis) {
        StringBuilder json = new StringBuilder("{");
        field(json, "searchQuery", result.searchQuery() == null ? result.rawQuery() : result.searchQuery());
        appendComma(json, "secondQuery", result.secondQuery());
        appendArrayStrings(json, "extendedTerms", extendedTerms(result));
        appendNumber(json, "candidateCount", result.candidateCount());
        appendNumber(json, "elapsedMillis", elapsedMillis);
        appendBoolean(json, "cached", usedCache);
        appendResults(json, result);
        appendBaseline(json, result);
        appendComma(json, "notice", result.notice());
        json.append('}');
        return json.toString();
    }

    static void appendResults(StringBuilder json, SearchResult result) {
        json.append(',').append("\"results\":[");
        int rank = 1;
        for (Tree tree : result.ranked()) {
            if (rank > DEFAULT_TOP) break;
            if (rank > 1) json.append(',');
            Node root = tree.getRoot();
            ScoreExplanation explanation = ScoreExplanation.of(tree);
            json.append('{');
            appendNumberDirect(json, "rank", rank);
            appendNumber(json, "originalRank", root.getOriginalRank());
            appendNumber(json, "baselineRank", result.baselineRank(tree));
            appendComma(json, "title", root.getTitle());
            appendComma(json, "url", root.getUrl());
            appendComma(json, "snippet", root.getSnippet());
            appendComma(json, "typeLabel", typeLabel(tree.getType()));
            appendKeywords(json, root.getKeywords());
            appendNumber(json, "score", Ranker.adjustedScore(tree));
            appendScoreExplanation(json, explanation);
            json.append('}');
            rank++;
        }
        json.append(']');
    }

    static void appendBaseline(StringBuilder json, SearchResult result) {
        json.append(',').append("\"baseline\":[");
        int i = 0;
        for (Node node : result.baseline()) {
            if (i >= DEFAULT_TOP) break;
            if (i > 0) json.append(',');
            json.append('{');
            appendCommaDirect(json, "title", node.getTitle());
            appendComma(json, "url", node.getUrl());
            appendComma(json, "typeLabel", baselineTypeLabel(node, result));
            json.append('}');
            i++;
        }
        json.append(']');
    }

    static void appendScoreExplanation(StringBuilder json, ScoreExplanation e) {
        json.append(',').append("\"scoreExplanation\":{" );
        appendNumberDirect(json, "topic", e.topic());
        appendNumber(json, "movie", e.movie());
        appendNumber(json, "title", e.title());
        appendNumber(json, "negative", e.negative());
        appendNumber(json, "children", e.children());
        appendComma(json, "siteRule", e.siteRule());
        appendComma(json, "summary", e.summary());
        json.append('}');
    }

    static void appendKeywords(StringBuilder json, List<Keyword> keywords) {
        json.append(',').append("\"keywords\":[");
        int i = 0;
        for (Keyword keyword : keywords) {
            if (i > 0) json.append(',');
            json.append('{');
            appendCommaDirect(json, "name", keyword.getName());
            appendNumber(json, "count", keyword.getCount());
            json.append('}');
            i++;
        }
        json.append(']');
    }

    static List<String> extendedTerms(SearchResult result) {
        List<String> terms = new ArrayList<>();
        for (Keyword keyword : result.keywords()) {
            if (keyword.getCategory() == KeywordCategory.EXTENDED) terms.add(keyword.getName());
        }
        return terms;
    }

    static String typeLabel(ResultType type) {
        if (type == null) return "其他";
        switch (type) {
            case MOVIE: return "電影";
            case DOCUMENTARY: return "紀錄片";
            case MERCH: return "周邊";
            case VIDEO: return "影片";
            default: return "其他";
        }
    }

    /** 同一個網頁也在本系統的結果裡時，直接用本系統的分類，兩邊才公平（例如 Frozen 官方網站兩邊都算電影） */
    static String baselineTypeLabel(Node node, SearchResult result) {
        String key = SearchResult.compareKey(node.getUrl());
        for (Tree tree : result.ranked()) {
            if (SearchResult.compareKey(tree.getRoot().getUrl()).equals(key)) return typeLabel(tree.getType());
        }
        return baselineTypeLabel(node);
    }

    static String baselineTypeLabel(Node node) {
        String title = node.getTitle() == null ? "" : node.getTitle().trim();
        String snippet = node.getSnippet() == null ? "" : node.getSnippet().trim();
        String url = node.getUrl() == null ? "" : node.getUrl().trim();
        String text = (title + " " + snippet).toLowerCase(Locale.ROOT);
        String lowerUrl = url.toLowerCase(Locale.ROOT);

        // 影片網站：講電影的影片（標題寫著電影、預告、movie…）跟本系統一樣算「電影」，其他是一般影片
        if (SearchKeywordCommand.isVideoUrl(url) || lowerUrl.matches(".*(youtube\\.com|youtu\\.be|reels|bilibili\\.com).*")) {
            return SearchKeywordCommand.isMovieVideo(node) ? "電影" : "影片";
        }
        if (text.matches(".*(預告片|official trailer|影集片段|online watch|線上看).*")) return "影片";
        if (text.matches(".*(documentary|紀錄片|紀實).*")) return "紀錄片";
        // 商品要跟電影有關才算周邊（八方雲集的冷凍水餃不算）
        boolean product = text.matches(".*(周邊|商品|公仔|dvd|blu-ray|藍光|桌墊|滑鼠墊|聯名|購買).*")
                || lowerUrl.matches(".*(shop|store|product|mall|購物).*");
        boolean aboutMovie = text.matches(".*(電影|电影|劇場版|動畫|角色|官方授權|dvd|blu-ray|藍光|movie|film|disney|迪士尼|marvel|漫威|皮克斯|pixar|吉卜力|ghibli).*");
        if (product) return aboutMovie ? "周邊" : "其他";

        boolean wikiMovie = lowerUrl.matches(".*zh\\.wikipedia\\.org/.*")
                && (title.contains("《") || title.matches(".*(電影|動畫片|動畫長片|電影列表|影集列表|紀錄片).*"));
        boolean explicitBiography = !wikiMovie && (
                text.matches(".*(人物簡介|藝人資料|演員經歷|女演員|男演員|主持人|經紀人|本名|出生於|生日).*")
                || (lowerUrl.contains("zh.wikipedia.org")
                    && !text.matches(".*(電影|片名|上映|導演|主演).*")));

        // 標題或摘要直接在講電影的，跟本系統用同一條規則（兩邊公平比較）
        if (SearchKeywordCommand.mentionsMovie(node)) return "電影";
        if (explicitBiography) return "其他";

        boolean knownMoviePage = lowerUrl.matches(".*(imdb\\.com/title/|douban\\.com/subject/|movie\\.douban\\.com/subject/|catchplay\\.com/tw/video/|atmovies\\.com\\.tw/.*film.*|tmdb\\.org/movie/|themoviedb\\.org/movie/|letterboxd\\.com/film/|mtime\\.com/movie/).*");
        boolean titledAsFilm = title.contains("《") && title.contains("》")
                && text.matches(".*(電影|電影版|片名|上映|主演|導演|劇情).*");
        boolean exactMovieSource = text.matches(".*(電影名稱|movie review|film review|電影評論|上映日期|片長|類型：).*");

        if (wikiMovie || knownMoviePage || titledAsFilm || exactMovieSource) return "電影";
        return "其他";
    }

    static String queryParam(URI uri, String name) {
        if (uri == null || uri.getRawQuery() == null) return null;
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            if (!name.equals(java.net.URLDecoder.decode(key, StandardCharsets.UTF_8))) continue;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            return java.net.URLDecoder.decode(value, StandardCharsets.UTF_8);
        }
        return null;
    }

    static void addCors(HttpExchange exchange) {
        var headers = exchange.getResponseHeaders();
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Headers", "Content-Type");
        headers.set("Access-Control-Allow-Methods", "GET, OPTIONS");
        headers.set("Content-Type", "application/json; charset=UTF-8");
    }

    static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
    }

    static void field(StringBuilder json, String key, String value) {
        json.append(quote(key)).append(':').append(quote(value));
    }

    static void appendComma(StringBuilder json, String key, String value) {
        json.append(',').append(quote(key)).append(':').append(quote(value));
    }

    static void appendCommaDirect(StringBuilder json, String key, String value) {
        json.append(quote(key)).append(':').append(quote(value));
    }

    static void appendNumber(StringBuilder json, String key, long value) {
        json.append(',').append(quote(key)).append(':').append(value);
    }

    static void appendNumber(StringBuilder json, String key, double value) {
        json.append(',').append(quote(key)).append(':').append(Double.isFinite(value) ? value : 0);
    }

    static void appendNumberDirect(StringBuilder json, String key, long value) {
        json.append(quote(key)).append(':').append(value);
    }

    static void appendNumberDirect(StringBuilder json, String key, double value) {
        json.append(quote(key)).append(':').append(Double.isFinite(value) ? value : 0);
    }

    static void appendBoolean(StringBuilder json, String key, boolean value) {
        json.append(',').append(quote(key)).append(':').append(value);
    }

    static void appendArrayStrings(StringBuilder json, String key, List<String> values) {
        json.append(',').append(quote(key)).append(':').append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) json.append(',');
            json.append(quote(values.get(i)));
        }
        json.append(']');
    }

    static String quote(String value) {
        if (value == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
