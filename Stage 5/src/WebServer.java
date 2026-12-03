import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * 提供 Figma 網頁介面及搜尋 API。
 *
 * <pre>
 * GET  /api/search?q=關鍵字[&top=3][&expand=false]   關鍵字搜尋（太長的文字會自動改用文中的重點詞）
 * POST /api/search/text                             文字搜尋：body 是純文字，或 JSON {"text": "..."}
 * POST /api/search/file?name=檔名.docx               檔案搜尋：body 是檔案內容（txt、md、csv、html、docx）
 * GET  /api/search/image?url=圖片網址                 以圖搜圖（Google Lens，需要 SerpAPI 金鑰）
 * POST /api/search/image?name=檔名.jpg               上傳圖片搜尋：存到 /uploads/ 再交給 Google Lens，
 *                                                   需要部署在公開網址並設定 PUBLIC_BASE_URL
 * </pre>
 * 每個搜尋 API 都可以加 top（顯示幾筆，預設 3）與 expand=false（不做第二次搜尋，省搜尋 API 額度）。
 */
public class WebServer {
    /** 前端預設顯示的筆數 */
    private static final int DEFAULT_TOP = 3;
    /** 上傳檔案、圖片的大小上限 */
    private static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    private static final Path UPLOAD_DIR = Paths.get("uploads").toAbsolutePath().normalize();

    public static void main(String[] args) throws Exception {
        String envPort = System.getenv("PORT");   // 雲端平台多半用 PORT 環境變數指定埠號
        int port = args.length > 0 ? Integer.parseInt(args[0]) : envPort != null ? Integer.parseInt(envPort) : 8080;
        Path webRoot = Paths.get("web-dist").toAbsolutePath().normalize();

        AppConfig cfg = new AppConfig(Paths.get("config.properties"));
        Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(cfg));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/search/text", exchange -> handle(exchange, "POST", WebServer::searchText));
        server.createContext("/api/search/file", exchange -> handle(exchange, "POST", WebServer::searchFile));
        server.createContext("/api/search/image", exchange -> handle(exchange, null, WebServer::searchImage));
        server.createContext("/api/search", exchange -> handle(exchange, "GET", WebServer::searchKeyword));
        server.createContext("/uploads/", exchange -> handleStatic(exchange, UPLOAD_DIR, "/uploads/"));
        server.createContext("/", exchange -> handleStatic(exchange, webRoot, "/"));
        // 多執行緒：搜尋要花 10～30 秒，不能讓其他人的搜尋和網頁檔案都卡著等
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();

        System.out.println("前端已啟動：http://localhost:" + port);
        System.out.println("目前搜尋來源：" + SearchApiClient.fromConfig(cfg).describe());
    }

    /** 一個搜尋 API：讀請求、回傳搜尋結果 */
    private interface SearchHandler {
        SearchResult search(HttpExchange exchange, SearchOptions options) throws Exception;
    }

    private static void handle(HttpExchange exchange, String method, SearchHandler handler) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        // CORS：讓前端在別的網址（例如 Vite 開發伺服器、部署在不同網域）也能呼叫
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        if (method != null && !method.equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "{\"error\":" + quote("僅支援 " + method + " 請求") + "}");
            return;
        }
        try {
            SearchOptions options = new SearchOptions();
            options.top = intParameter(exchange.getRequestURI(), "top", DEFAULT_TOP);
            options.limit = 10;
            options.maxChildren = 4;
            options.depth = 1;
            options.expand = !"false".equalsIgnoreCase(queryParameter(exchange.getRequestURI(), "expand"));

            send(exchange, 200, searchJson(handler.search(exchange, options)));
        } catch (IllegalArgumentException e) {
            send(exchange, 400, "{\"error\":" + quote(e.getMessage()) + "}");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            send(exchange, 500, "{\"error\":" + quote(message) + "}");
        }
    }

    /** GET /api/search?q=關鍵字 */
    private static SearchResult searchKeyword(HttpExchange exchange, SearchOptions options) throws Exception {
        String query = queryParameter(exchange.getRequestURI(), "q");
        if (query == null || query.isBlank()) throw new IllegalArgumentException("請輸入搜尋關鍵字");
        return ViewControl.getInstance().onSearch(query, options, message -> {});
    }

    /** POST /api/search/text：純文字，或 JSON {"text": "..."} */
    private static SearchResult searchText(HttpExchange exchange, SearchOptions options) throws Exception {
        String body = new String(readBody(exchange), StandardCharsets.UTF_8).trim();
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json")) {
            Map<String, Object> json = Json.obj(Json.parse(body));
            body = Json.str(json, "text");
        }
        if (body == null || body.isBlank()) throw new IllegalArgumentException("請輸入要搜尋的文字");
        return ViewControl.getInstance().onSearch(body, options, message -> {});
    }

    /** POST /api/search/file?name=檔名：body 是檔案內容 */
    private static SearchResult searchFile(HttpExchange exchange, SearchOptions options) throws Exception {
        String name = queryParameter(exchange.getRequestURI(), "name");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("請在網址加上 name=檔名（例如 name=影評.txt）");
        return ViewControl.getInstance().onSearchFile(name, readBody(exchange), options, message -> {});
    }

    /** GET /api/search/image?url=圖片網址，或 POST /api/search/image?name=檔名（body 是圖片） */
    private static SearchResult searchImage(HttpExchange exchange, SearchOptions options) throws Exception {
        String imageUrl;
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            imageUrl = queryParameter(exchange.getRequestURI(), "url");
            if (imageUrl == null || imageUrl.isBlank()) throw new IllegalArgumentException("請在網址加上 url=圖片網址");
        } else if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            imageUrl = saveUpload(exchange);
        } else {
            throw new IllegalArgumentException("僅支援 GET 或 POST 請求");
        }
        return ViewControl.getInstance().onSearchImage(imageUrl, options, message -> {});
    }

    /**
     * 把上傳的圖片存到 uploads/，回傳它的公開網址給 Google Lens 下載。
     * Google 必須連得到這個網址，所以只能在部署到公開網址後使用（設定 PUBLIC_BASE_URL，例如 https://xxx.onrender.com）。
     */
    private static String saveUpload(HttpExchange exchange) throws IOException {
        String base = System.getenv("PUBLIC_BASE_URL");
        if (base == null || base.isBlank()) {
            throw new IllegalArgumentException("上傳圖片需要把網站部署到公開網址，並設定環境變數 PUBLIC_BASE_URL；"
                    + "在本機請改用圖片網址（GET /api/search/image?url=…）");
        }
        String name = queryParameter(exchange.getRequestURI(), "name");
        String ext = name != null && name.matches("(?i).+\\.(jpe?g|png|gif|webp)")
                ? name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT) : null;
        if (ext == null) throw new IllegalArgumentException("請上傳 jpg、png、gif 或 webp 圖片，並在網址加上 name=檔名");
        byte[] data = readBody(exchange);
        if (data.length == 0) throw new IllegalArgumentException("圖片是空的");
        Files.createDirectories(UPLOAD_DIR);
        String fileName = UUID.randomUUID() + ext;
        Files.write(UPLOAD_DIR.resolve(fileName), data);
        return base.replaceAll("/+$", "") + "/uploads/" + fileName;
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] data = in.readNBytes(MAX_UPLOAD_BYTES + 1);
            if (data.length > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("檔案太大（上限 5 MB）");
            return data;
        }
    }

    private static String searchJson(SearchResult r) {
        StringBuilder json = new StringBuilder("{");
        field(json, "rawQuery", r.rawQuery(), true);
        field(json, "language", r.language().getLabel(), false);
        field(json, "languageCode", r.language().name(), false);
        field(json, "searchQuery", r.searchQuery(), false);
        field(json, "secondQuery", r.secondQuery(), false);
        field(json, "notice", r.notice(), false);
        field(json, "source", r.source(), false);
        json.append(',');
        json.append("\"candidateCount\":").append(r.candidateCount()).append(',');
        json.append("\"elapsedMillis\":").append(r.elapsedMillis()).append(',');

        json.append("\"keywords\":[");
        for (int i = 0; i < r.keywords().size(); i++) {
            Keyword k = r.keywords().get(i);
            if (i > 0) json.append(',');
            json.append('{').append("\"name\":").append(quote(k.getName()))
                    .append(',').append("\"category\":").append(quote(k.getCategory().getLabel()))
                    .append(',').append("\"weight\":").append(k.getWeight()).append('}');
        }
        json.append("],\"results\":[");

        List<Tree> ranked = r.ranked();   // 已經是前 top 筆
        for (int i = 0; i < ranked.size(); i++) {
            Tree tree = ranked.get(i);
            Node node = tree.getRoot();
            if (i > 0) json.append(',');
            json.append('{')
                    .append("\"rank\":").append(i + 1).append(',')
                    .append("\"title\":").append(quote(node.getTitle())).append(',')
                    .append("\"url\":").append(quote(node.getUrl())).append(',')
                    .append("\"snippet\":").append(quote(node.getSnippet())).append(',')
                    .append("\"score\":").append(Ranker.adjustedScore(tree)).append(',')
                    .append("\"originalRank\":").append(node.getOriginalRank()).append(',')
                    .append("\"pageCount\":").append(tree.size()).append(',')
                    .append("\"type\":").append(quote(tree.getType().name())).append(',')
                    .append("\"typeLabel\":").append(quote(tree.getType().getLabel())).append(',')
                    .append("\"documentary\":").append(tree.getType() == ResultType.DOCUMENTARY)
                    .append('}');
        }
        json.append("]}");
        return json.toString();
    }

    private static void field(StringBuilder json, String key, String value, boolean first) {
        if (!first) json.append(',');
        json.append('"').append(key).append("\":").append(quote(value));
    }

    private static String quote(String value) {
        if (value == null) return "null";
        String s = value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\b", "\\b")
                .replace("\f", "\\f")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
        StringBuilder safe = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c < 0x20) safe.append(String.format("\\u%04x", (int) c));
            else safe.append(c);
        }
        return safe.append('"').toString();
    }

    private static String queryParameter(URI uri, String name) {
        String raw = uri.getRawQuery();
        if (raw == null) return null;
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0 && name.equals(java.net.URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8))) {
                return java.net.URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static int intParameter(URI uri, String name, int defaultValue) {
        String v = queryParameter(uri, name);
        if (v == null || v.isBlank()) return defaultValue;
        try {
            int n = Integer.parseInt(v.trim());
            if (n < 1 || n > 50) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 要是 1～50 的整數");
        }
    }

    private static void handleStatic(HttpExchange exchange, Path root, String prefix) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        Path file = root.resolve(path.substring(prefix.length())).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            send(exchange, 404, "Not found");
            return;
        }

        String contentType = path.endsWith(".html") ? "text/html; charset=UTF-8"
                : path.endsWith(".css") ? "text/css; charset=UTF-8"
                : path.endsWith(".js") ? "application/javascript; charset=UTF-8"
                : path.endsWith(".svg") ? "image/svg+xml"
                : path.endsWith(".png") ? "image/png"
                : path.endsWith(".jpg") || path.endsWith(".jpeg") ? "image/jpeg"
                : path.endsWith(".gif") ? "image/gif"
                : path.endsWith(".webp") ? "image/webp"
                : path.endsWith(".woff2") ? "font/woff2"
                : "application/octet-stream";
        exchange.getResponseHeaders().set("Content-Type", contentType);
        byte[] bytes = Files.readAllBytes(file);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
