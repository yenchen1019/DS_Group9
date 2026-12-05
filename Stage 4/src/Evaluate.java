import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Stage 6 評估工具：和直接搜尋、大型語言模型比較搜尋結果的相關性（Precision@5）。
 *
 *   ./run.sh eval            跑 eval/queries.txt 的每個查詢，輸出 eval/results.csv 和 eval/prompts.txt
 *   ./run.sh score           讀 eval/results.csv 標好的 relevant 欄，算出各來源的 Precision@5
 *
 * 流程：
 * 1. eval：每個查詢記下「直接搜尋」和「本系統」的前 5 名（relevant 欄留空）
 * 2. 把 prompts.txt 的 prompt 貼給 ChatGPT、Gemini、DeepSeek，把它們給的前 5 名加進 results.csv
 *    （source 填 chatgpt、gemini、deepseek）
 * 3. 隱藏 source 欄後由組員判斷每筆是否相關：相關填 1、不相關填 0
 * 4. score：算出每個來源的平均 Precision@5
 */
public class Evaluate {
    static final String[] HEADER = {"query", "source", "rank", "title", "url", "relevant"};
    static final String SOURCE_DIRECT = "direct";   // 直接搜尋原始查詢（不用本系統）
    static final String SOURCE_OURS = "ours";       // 本系統重新排名後
    static final int K = 5;

    /** 沒有 eval/queries.txt 時用的預設查詢：電影詞、非電影詞、人名、科普詞、會拆字的詞都有 */
    static final List<String> DEFAULT_QUERIES = List.of(
            "狗", "量子力學", "郁方", "吸管", "鋼鐵人", "有狗的動畫電影", "時間旅行", "便當");

    public static void main(String[] args) throws Exception {
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(out);
        String mode = args.length > 0 ? args[0] : "run";
        Path dir = Paths.get("eval");
        if (mode.equals("score")) {
            Path csv = args.length > 1 ? Paths.get(args[1]) : dir.resolve("results.csv");
            printScores(readCsv(csv));
            return;
        }
        Path queriesFile = args.length > 1 ? Paths.get(args[1]) : dir.resolve("queries.txt");
        List<String> queries = readQueries(queriesFile);
        AppConfig cfg = new AppConfig(Paths.get("config.properties"));
        Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(cfg));
        System.out.println("評估 " + queries.size() + " 個查詢（來源：" + Facade.getInstance().getSearchApiClient().describe()
                + "）。每個查詢會用 1～5 次搜尋 API，有快取的不花額度。");

        List<String[]> rows = new ArrayList<>();
        for (String q : queries) {
            System.out.println("· 搜尋「" + q + "」…");
            SearchOptions options = new SearchOptions();
            options.top = K;
            options.baseline = true;
            try {
                SearchResult r = ViewControl.getInstance().onSearch(q, options, null);
                rows.addAll(resultRows(q, r));
            } catch (Exception e) {
                System.out.println("  搜尋失敗，略過：" + e.getMessage());
            }
        }
        Files.createDirectories(dir);
        Path csv = dir.resolve("results.csv");
        writeCsv(csv, rows);
        Path prompts = dir.resolve("prompts.txt");
        StringBuilder sb = new StringBuilder();
        for (String q : queries) sb.append(prompt(q)).append("\n\n").append("=".repeat(60)).append("\n\n");
        Files.writeString(prompts, sb.toString(), StandardCharsets.UTF_8);
        System.out.println("\n已輸出 " + csv + "（" + rows.size() + " 筆，relevant 欄待標記）");
        System.out.println("已輸出 " + prompts + "（貼給 ChatGPT、Gemini、DeepSeek，結果加進 results.csv）");
        System.out.println("標記完成後執行：./run.sh score");
    }

    /** 一個查詢的評估資料：直接搜尋前 5 名 + 本系統前 5 名 */
    static List<String[]> resultRows(String query, SearchResult r) {
        List<String[]> rows = new ArrayList<>();
        List<Node> direct = r.baseline();
        for (int i = 0; i < Math.min(K, direct.size()); i++) {
            Node n = direct.get(i);
            rows.add(new String[]{query, SOURCE_DIRECT, String.valueOf(i + 1), n.getTitle(), n.getUrl(), ""});
        }
        List<Tree> ours = r.ranked();
        for (int i = 0; i < Math.min(K, ours.size()); i++) {
            Node n = ours.get(i).getRoot();
            rows.add(new String[]{query, SOURCE_OURS, String.valueOf(i + 1), n.getTitle(), n.getUrl(), ""});
        }
        return rows;
    }

    /**
     * 給大型語言模型的 prompt：把本系統的搜尋技巧與評分規則寫進去（Stage 6 的要求），
     * 請它回答前 5 名，格式固定才好填進 results.csv。
     */
    static String prompt(String query) {
        StringBuilder w = new StringBuilder();
        for (KeywordCategory c : KeywordCategory.values()) {
            if (c == KeywordCategory.QUERY) continue;
            if (w.length() > 0) w.append("、");
            w.append(c.getLabel()).append(c.getWeight() > 0 ? " +" : " ").append(trim(c.getWeight()));
        }
        return "你是一個以電影為主題的搜尋引擎。使用者輸入的關鍵字是：「" + query + "」\n"
                + "請找出和這個關鍵字最相關的「電影相關網頁」前 " + K + " 名。即使關鍵字本身不是電影詞，"
                + "也要找出以它為主題或重要元素的電影；找不到電影時，可以改找相關的紀錄片或電影周邊。\n"
                + "評分規則：\n"
                + "1. 網頁中出現關鍵字（每次 +5）與電影相關詞彙會加分，各類詞彙的權重：" + w + "\n"
                + "2. 關鍵字出現在標題比出現在內文重要（標題一次 = 內文三次）\n"
                + "3. 沒有提到關鍵字、只是電影詞很多的網頁要大幅降低排名\n"
                + "4. 電影資料庫網站（開眼電影網、IMDb、豆瓣、維基百科）優先，新聞八卦網站降低排名\n"
                + "5. 盜版線上看、博弈、色情網站不要列入\n"
                + "請只回答真實存在的網頁，每行一筆，格式：名次｜網頁標題｜網址";
    }

    // ================== Precision@5 ==================

    /** 每個來源的平均 Precision@5：每個查詢算「前 5 筆中相關的筆數 ÷ 5」，再對查詢取平均 */
    static Map<String, Double> precisionAtK(List<String[]> rows) {
        Map<String, Map<String, int[]>> bySource = new LinkedHashMap<>();   // source → query → {相關數, 已標記數}
        for (String[] r : rows) {
            if (r.length < 6 || r[5].isBlank()) continue;
            int rank;
            try {
                rank = Integer.parseInt(r[2].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (rank > K) continue;
            int[] c = bySource.computeIfAbsent(r[1].trim(), s -> new LinkedHashMap<>())
                    .computeIfAbsent(r[0].trim(), q -> new int[2]);
            if (r[5].trim().equals("1")) c[0]++;
            c[1]++;
        }
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, int[]>> e : bySource.entrySet()) {
            double total = 0;
            for (int[] c : e.getValue().values()) total += c[0] / (double) K;
            out.put(e.getKey(), total / e.getValue().size());
        }
        return out;
    }

    static void printScores(List<String[]> rows) {
        int unlabeled = 0;
        for (String[] r : rows) if (r.length < 6 || r[5].isBlank()) unlabeled++;
        Map<String, Double> p = precisionAtK(rows);
        if (p.isEmpty()) {
            System.out.println("results.csv 還沒有標記 relevant 欄（相關填 1、不相關填 0）。");
            return;
        }
        System.out.println("來源           平均 Precision@" + K);
        for (Map.Entry<String, Double> e : p.entrySet()) {
            System.out.printf("%-14s %.2f%n", label(e.getKey()), e.getValue());
        }
        if (unlabeled > 0) System.out.println("（還有 " + unlabeled + " 筆沒標記，沒有算進去）");
    }

    static String label(String source) {
        return switch (source) {
            case SOURCE_DIRECT -> "直接搜尋";
            case SOURCE_OURS -> "本系統";
            default -> source;
        };
    }

    // ================== 檔案 ==================

    static List<String> readQueries(Path file) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "# 每行一個查詢，# 開頭是註解。評估期間不要更動，結果才能比較\n"
                    + String.join("\n", DEFAULT_QUERIES) + "\n", StandardCharsets.UTF_8);
            System.out.println("沒有 " + file + "，已建立預設查詢清單。");
        }
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String q = line.replace("﻿", "").trim();
            if (!q.isEmpty() && !q.startsWith("#")) out.add(q);
        }
        return out;
    }

    /** 寫 CSV：UTF-8 加 BOM，Excel 直接打開中文才不會亂碼 */
    static void writeCsv(Path file, List<String[]> rows) throws IOException {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append(csvLine(HEADER)).append("\r\n");
        for (String[] r : rows) sb.append(csvLine(r)).append("\r\n");
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    static String csvLine(String[] fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) sb.append(',');
            String f = fields[i] == null ? "" : fields[i];
            if (f.contains(",") || f.contains("\"") || f.contains("\n") || f.contains("\r")) {
                f = "\"" + f.replace("\"", "\"\"") + "\"";
            }
            sb.append(f);
        }
        return sb.toString();
    }

    /** 讀 CSV（支援引號、逗號、雙引號跳脫、欄位內換行）；第一列是標題列，略過 */
    static List<String[]> readCsv(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8).replace("﻿", "");
        List<String[]> rows = parseCsv(text);
        if (!rows.isEmpty() && rows.get(0).length > 0 && rows.get(0)[0].trim().equals("query")) rows.remove(0);
        return rows;
    }

    static List<String[]> parseCsv(String text) {
        List<String[]> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') { f.append('"'); i++; }
                else if (c == '"') quoted = false;
                else f.append(c);
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(f.toString()); f.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(f.toString()); f.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row.toArray(new String[0]));
                row = new ArrayList<>();
            } else {
                f.append(c);
            }
        }
        if (f.length() > 0 || !row.isEmpty()) {
            row.add(f.toString());
            rows.add(row.toArray(new String[0]));
        }
        return rows;
    }

    private static String trim(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
    }
}
