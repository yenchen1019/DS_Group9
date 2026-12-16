import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 搜尋 API 結果的檔案快取：同一個搜尋（來源 + 語言 + 筆數 + 查詢字串）在有效時間內直接讀檔，不再花 API 額度。
 * 存在 cache/ 資料夾（已加入 .gitignore），關掉程式也還在，排練 demo、跑評估時可以重複使用。
 * 每個搜尋一個檔案，檔名是 key 的 SHA-256；一行一筆：網址 \t 標題 \t 摘要（原始順序）。
 */
public class SearchCache {
    private final Path dir;
    private final Duration ttl;

    public SearchCache(Path dir, Duration ttl) {
        this.dir = dir;
        this.ttl = ttl;
    }

    /** 組出快取的 key（把各部分接起來再取 SHA-256，當作檔名） */
    public static String key(String... parts) {
        String joined = String.join("\u0001", parts);
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 讀取快取；沒有、過期或讀不出來時回傳 null。回傳的 Node 已帶有原始名次 1、2、3… */
    public List<Node> get(String key) {
        Path file = dir.resolve(key + ".tsv");
        try {
            if (!Files.isRegularFile(file) || isExpired(file)) return null;
            List<Node> out = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                if (f.length < 3) return null;   // 格式不對就當作沒有快取，重新搜尋
                Node n = new Node(f[1], f[0], f[2]);
                n.setOriginalRank(out.size() + 1);
                out.add(n);
            }
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    /** 快取存了幾分鐘；沒有或過期時回傳 -1 */
    public long ageMinutes(String key) {
        Path file = dir.resolve(key + ".tsv");
        try {
            if (!Files.isRegularFile(file) || isExpired(file)) return -1;
            return Duration.ofMillis(System.currentTimeMillis()
                    - Files.getLastModifiedTime(file).toMillis()).toMinutes();
        } catch (IOException e) {
            return -1;
        }
    }

    /** 存入快取；失敗（例如資料夾不能寫）只略過，不影響搜尋 */
    public void put(String key, List<Node> nodes) {
        StringBuilder sb = new StringBuilder();
        for (Node n : nodes) {
            sb.append(clean(n.getUrl())).append('\t').append(clean(n.getTitle())).append('\t')
                    .append(clean(n.getSnippet())).append('\n');
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, key, ".tmp");
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, dir.resolve(key + ".tsv"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // 快取只是加速用，寫不進去就算了
        }
    }

    private boolean isExpired(Path file) throws IOException {
        FileTime t = Files.getLastModifiedTime(file);
        return System.currentTimeMillis() - t.toMillis() > ttl.toMillis();
    }

    /** 欄位裡的 tab、換行換成空白，才不會破壞一行一筆的格式 */
    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\t\\r\\n]+", " ");
    }
}
