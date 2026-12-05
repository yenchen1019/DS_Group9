import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.*;

/**
 * Stage 4 命令列程式。
 *   java -cp out Main 狗
 *   java -cp out Main --limit 20 --children 5 --depth 1 --top 10 --tree "有狗的動畫電影"
 * 不帶關鍵字就進入互動模式。
 */
public class Main {
    private static boolean showTree = false;
    private static boolean verbose = true;

    public static void main(String[] args) throws Exception {
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(out);
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));

        SearchOptions options = new SearchOptions();
        String configPath = "config.properties";
        StringBuilder query = new StringBuilder();
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--limit": options.limit = intArg(args, ++i, "--limit"); break;
                    case "--children": options.maxChildren = intArg(args, ++i, "--children"); break;
                    case "--depth": options.depth = intArg(args, ++i, "--depth"); break;
                    case "--top": options.top = intArg(args, ++i, "--top"); break;
                    case "--timeout": options.timeoutSeconds = intArg(args, ++i, "--timeout"); break;
                    case "--filter": options.filter = textArg(args, ++i, "--filter"); break;
                    case "--config": configPath = textArg(args, ++i, "--config"); break;
                    case "--tree": showTree = true; break;
                    case "--quiet": verbose = false; break;
                    case "--no-expand": options.expand = false; break;
                    case "--no-baseline": options.baseline = false; break;
                    case "--no-cache": options.cache = false; break;
                    case "-h": case "--help": printHelp(); return;
                    default:
                        if (args[i].startsWith("--")) throw new IllegalArgumentException("沒有這個選項：" + args[i]);
                        if (query.length() > 0) query.append(' ');
                        query.append(args[i]);
                }
            }
        } catch (IllegalArgumentException e) {
            System.out.println("參數錯誤：" + e.getMessage() + "（輸入 --help 看所有選項）");
            System.exit(2);
        }

        AppConfig cfg = new AppConfig(Paths.get(configPath));
        Facade.getInstance().setSearchApiClient(SearchApiClient.fromConfig(cfg));

        if (query.length() > 0) {
            runOnce(query.toString(), options);
            System.exit(0);
        }

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.out.println("郁見電影，漫遊四方 — Stage 4（輸入關鍵字後按 Enter，輸入 q 離開）");
        while (true) {
            System.out.print("\n搜尋 > ");
            String line = in.readLine();
            if (line == null || line.trim().equalsIgnoreCase("q")) break;
            if (!line.isBlank()) runOnce(line.trim(), options);
        }
        System.exit(0);
    }

    private static void runOnce(String input, SearchOptions options) {
        run(log -> ViewControl.getInstance().onSearch(input, options, log));
    }

    /** 一種搜尋方式（關鍵字、檔案、圖片）：給它處理過程的輸出，回傳搜尋結果 */
    private interface Search {
        SearchResult run(java.util.function.Consumer<String> log) throws Exception;
    }

    private static void run(Search search) {
        try {
            print(search.run(msg -> { if (verbose) System.out.println("  · " + msg); }));
        } catch (Exception e) {
            System.out.println("搜尋失敗：" + e.getMessage());
        }
    }

    private static void print(SearchResult r) {
        String line = "─".repeat(78);
        System.out.println(line);
        System.out.println("查詢：" + r.rawQuery() + "（" + r.language().getLabel() + "）    實際搜尋：" + r.searchQuery()
                + (r.secondQuery() == null ? "" : " → " + r.secondQuery()));
        if (r.notice() != null) System.out.println("⚠ " + r.notice());
        StringBuilder kw = new StringBuilder();
        for (Keyword k : r.keywords()) {
            if (kw.length() > 0) kw.append("、");
            kw.append(k.getName()).append("(").append(k.getCategory().getLabel())
                    .append(" +").append(trim(k.getWeight())).append(")");
        }
        System.out.println("查詢關鍵字：" + kw);
        System.out.printf("候選網站 %d 個，顯示前 %d 名，耗時 %.1f 秒%n",
                r.candidateCount(), r.ranked().size(), r.elapsedMillis() / 1000.0);
        System.out.println(line);

        if (!r.ranked().isEmpty()) {
            System.out.println("依類別排列：電影 > 相關紀錄片 > 電影周邊 > 影片 > 其他相關，同類別內依總分高低");
        }
        int rank = 1;
        ResultType section = null;
        for (Tree t : r.ranked()) {
            Node root = t.getRoot();
            if (t.getType() != section) {
                section = t.getType();
                System.out.println("\n── " + section.getLabel() + " " + "─".repeat(70));
            }
            int orig = root.getOriginalRank();
            String move = orig == 0 ? "" : (orig > rank ? "↑" + (orig - rank) : orig < rank ? "↓" + (rank - orig) : "—");
            String direct = r.baselineQuery() == null ? ""
                    : r.baselineRank(t) > 0 ? "   直接搜尋 #" + r.baselineRank(t)
                    : "   直接搜尋前 " + r.baseline().size() + " 名沒有";
            System.out.printf("#%-2d 總分 %7.1f   原排名 #%-2d %s   %d 個網頁%s%n",
                                       rank, Ranker.adjustedScore(t), orig, move, t.size(), direct);
            System.out.println("    [" + t.getType().getLabel() + "] "
                    + Tree.shorten(root.getTitle().isEmpty() ? "(無標題)" : root.getTitle(), 70));
            System.out.println("    " + root.getUrl());
            if (!root.getSnippet().isEmpty()) System.out.println("    摘要：" + Tree.shorten(root.getSnippet(), 90));
            System.out.println("    命中：" + Tree.keywordSummary(root, 8)
                    + (root.isAccessible() ? "" : "  (僅以標題與摘要計分：" + root.getFetchError() + ")"));
            System.out.println("    分數：" + ScoreExplanation.of(t).summary());
            if (showTree) {
                System.out.println("    網站樹（[單頁分數 × 衰減係數]）：");
                for (String l : t.toTreeString(6).split("\n")) System.out.println("      " + l);
            }
            System.out.println();
            rank++;
        }
        if (r.ranked().isEmpty()) System.out.println("沒有符合的結果。");
        printBaseline(r);
    }

    /** 比較：直接搜尋原始查詢（不用我們的系統）時的前幾名，標出哪些也在我們的結果裡 */
    private static void printBaseline(SearchResult r) {
        if (r.baselineQuery() == null || r.baseline().isEmpty()) return;
        System.out.println("── 比較：直接搜尋「" + r.baselineQuery() + "」的前 " + r.baseline().size() + " 名 " + "─".repeat(40));
        for (Node n : r.baseline()) {
            int ours = 0;
            for (int i = 0; i < r.ranked().size(); i++) {
                if (r.baselineRank(r.ranked().get(i)) == n.getOriginalRank()) { ours = i + 1; break; }
            }
            System.out.printf("#%-2d %s%s%n", n.getOriginalRank(),
                    Tree.shorten(n.getTitle().isEmpty() ? "(無標題)" : n.getTitle(), 60),
                    ours > 0 ? "   → 我們的第 " + ours + " 名" : "");
            System.out.println("    " + n.getUrl());
        }
        System.out.println();
    }

    /** 讀取選項後面的正整數，例如 --limit 20 */
    private static int intArg(String[] args, int i, String name) {
        String v = textArg(args, i, name);
        try {
            int n = Integer.parseInt(v);
            if (n < 0) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 後面要接正整數，例如 " + name + " 10（收到「" + v + "」）");
        }
    }

    /** 讀取選項後面的文字，例如 --filter 動畫 */
    private static String textArg(String[] args, int i, String name) {
        if (i >= args.length) throw new IllegalArgumentException(name + " 後面要接一個值");
        return args[i];
    }

    private static String trim(double d) {
        return d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static void printHelp() {
        System.out.println("用法：java -cp out Main [選項] [關鍵字]\n"
                + "  --limit N      從搜尋 API 取 N 個候選網站（預設 10）\n"
                + "  --children N   每頁最多展開 N 個子連結（預設 4）\n"
                + "  --depth N      子頁展開層數（預設 1）\n"
                + "  --top N        顯示前 N 名（預設 5）\n"
                + "  --filter 字詞  只保留包含該字詞的網站（例如 動畫、2024）\n"
                + "  --tree         顯示每個網站的子網頁樹與各節點關鍵字次數\n"
                + "  --timeout N    單一網頁下載逾時秒數（預設 8）\n"
                + "  --config 路徑  設定檔（預設 config.properties）\n"
                + "  --quiet        不顯示處理過程\n"
                + "  --no-expand    不做語意分析與第二次搜尋（每次查詢只用 1 次搜尋 API 額度）\n"
                + "  --no-baseline  不取得「直接搜尋原始查詢」的排名做比較（省 1 次搜尋 API 額度）\n"
                + "  --no-cache     不用快取，一定重新呼叫搜尋 API（快取：API 結果 24 小時、整個結果 30 分鐘）");
    }
}
