import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/** 提供 Figma 網頁介面及搜尋 API。 */
public class WebServer {
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path webRoot = Paths.get("web-dist").toAbsolutePath().normalize();

        AppConfig cfg = new AppConfig(Paths.get("config.properties"));
        Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(cfg));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/search", exchange -> handleSearch(exchange));
        server.createContext("/", exchange -> handleStatic(exchange, webRoot));
        server.setExecutor(null);
        server.start();

        System.out.println("前端已啟動：http://localhost:" + port);
        System.out.println("目前搜尋來源：" + SearchApiClient.fromConfig(cfg).describe());
    }

    private static void handleSearch(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");

        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "{\"error\":\"僅支援 GET 請求\"}");
            return;
        }

        String query = queryParameter(exchange.getRequestURI(), "q");
        if (query == null || query.isBlank()) {
            send(exchange, 400, "{\"error\":\"請輸入搜尋關鍵字\"}");
            return;
        }

        try {
            SearchOptions options = new SearchOptions();
            options.top = 3;
            options.limit = 10;
            options.maxChildren = 4;
            options.depth = 1;

            SearchResult result = ViewControl.getInstance().onSearch(query, options, message -> {});
            send(exchange, 200, searchJson(result));
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            send(exchange, 500, "{\"error\":" + quote(message) + "}");
        }
    }

    private static String searchJson(SearchResult r) {
        StringBuilder json = new StringBuilder("{");
        field(json, "rawQuery", r.rawQuery(), true);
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

        List<Tree> ranked = r.ranked();
        int limit = Math.min(3, ranked.size());
        for (int i = 0; i < limit; i++) {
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
                    .append("\"documentary\":").append(tree.isDocumentary())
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

    private static void handleStatic(HttpExchange exchange, Path webRoot) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        Path file = webRoot.resolve(path.substring(1)).normalize();
        if (!file.startsWith(webRoot) || !Files.isRegularFile(file)) {
            send(exchange, 404, "Not found");
            return;
        }

        String contentType = path.endsWith(".html") ? "text/html; charset=UTF-8"
                : path.endsWith(".css") ? "text/css; charset=UTF-8"
                : path.endsWith(".js") ? "application/javascript; charset=UTF-8"
                : path.endsWith(".svg") ? "image/svg+xml"
                : path.endsWith(".png") ? "image/png"
                : path.endsWith(".jpg") || path.endsWith(".jpeg") ? "image/jpeg"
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
