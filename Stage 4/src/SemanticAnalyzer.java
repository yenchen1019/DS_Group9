import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Stage 4: 語意分析 (跨網域 DF 驗證版) */
public class SemanticAnalyzer {
    
    // 擴充停用詞表：加入網頁常見底板字、維基百科廢字
    private static final Set<String> STOPWORDS = Set.of(
        "的", "了", "和", "與", "或", "是", "在", "我", "有", "也", "就", "不", "人", "都", 
        "一", "一個", "上", "這", "為", "影片", "電影", "線上", "觀看", "可以", "我們",
        "他", "她", "它", "中", "及", "等", "被", "把", "從", "到", "向", "著",
        "a", "an", "the", "in", "on", "at", "to", "for", "of", "and", "or", "is", "are",
        "te", "da", "le", "la", "de", "el", "al", "en",
        "百科", "維基", "維基百科", "自由", "首頁", "分類", "編輯", "導覽", "搜尋", "閱讀", "檢視", "作品", "主演"
    );

    /** 書名號裡的片名，2～12 字 */
    private static final Pattern BOOK_TITLE = Pattern.compile("《([^》]{2,12})》");

    /** 常出現在切壞的 N-gram 頭尾的虛字 */
    private static final String FILLER_CHARS = "的了和與及或是在有我你他她它們這那也就都不之而以於為把被從到嗎呢吧啊個等";

    public static List<String> extractExtendedKeywords(List<Tree> topTrees, List<Keyword> existingKeywords, int limit) {
        Map<String, Integer> termFrequency = new HashMap<>(); 
        
        // 【關鍵優化】：這裡的 Set 改為儲存 Domain (網域)，而不是單一網址
        Map<String, Set<String>> domainFrequency = new HashMap<>(); 
        
        Set<String> existingNames = existingKeywords.stream()
                .map(k -> k.getName().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        int analyzeCount = Math.min(topTrees.size(), 5);
        for (int i = 0; i < analyzeCount; i++) {
            Node root = topTrees.get(i).getRoot();
            
            // 取得該網頁的網域 (例如: zh.wikipedia.org)
            String domain = getHost(root.getUrl()); 
            
            String rawText = root.getTitle() + " " + root.getSnippet();

            // 《片名》整個當成一個候選詞（例如《為了與你相遇》），不會被 N-gram 切成「了與你」
            Matcher titleMatcher = BOOK_TITLE.matcher(rawText);
            while (titleMatcher.find()) {
                String term = titleMatcher.group(1).trim().toLowerCase(Locale.ROOT);
                if (term.length() >= 2 && !STOPWORDS.contains(term) && !isExisting(term, existingNames)) {
                    termFrequency.merge(term, 1, Integer::sum);
                    domainFrequency.computeIfAbsent(term, t -> new HashSet<>()).add(domain);
                }
            }

            String text = rawText.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]", " "); 
            
            String[] parts = text.split("\\s+");
            
            for (String part : parts) {
                if (part.length() < 2) continue; 
                
                // 過濾純英文、純數字與英數混合字串（34cm、3d、2016年的 2016 等尺寸/規格字）
                if (part.matches("[a-z0-9]+")) {
                    continue; 
                }

                // 擷取 N-gram (2字到4字詞)
                for (int len = 2; len <= Math.min(part.length(), 4); len++) {
                    for (int j = 0; j <= part.length() - len; j++) {
                        String term = part.substring(j, j + len).toLowerCase(Locale.ROOT);
                        
                        if (!isNumeric(term) 
                            && !term.matches("[a-z0-9]+") 
                            && !STOPWORDS.contains(term) 
                            && !hasFillerEdge(term)
                            && !term.matches(".*[a-z0-9].*")          // 中英混在一起的殘字（物mov）
                            && !containsAny(term, ALWAYS_SEARCHED)    // 搜尋字串本來就有「電影」，不用再當延伸詞
                            && !isExisting(term, existingNames)) {
                            
                            termFrequency.put(term, termFrequency.getOrDefault(term, 0) + 1);
                            
                            // 記錄這個詞出現在哪個網域
                            domainFrequency.putIfAbsent(term, new HashSet<>());
                            domainFrequency.get(term).add(domain);
                        }
                    }
                }
            }
        }

        Map<String, Double> termScores = new HashMap<>();
        
        for (Map.Entry<String, Integer> entry : termFrequency.entrySet()) {
            String term = entry.getKey();
            int tf = entry.getValue();
            
            // 計算跨網域頻率 (DF)
            int df = domainFrequency.get(term).size();
            
            // 【終極殺手鐧】：如果分析的網頁大於 1 個，但這個詞只出現在「單一網域」(DF < 2)
            // 代表它極度可能是該網站的專有名詞 (如劉偉儀) 或是殘破句 (如本翻閱出)，直接淘汰！
            if (analyzeCount > 1 && df < 2) {
                continue; 
            }
            
            double idfWeight = (double) analyzeCount / Math.max(1, df); 
            double score = tf * idfWeight;
            
            if (term.length() >= 3) {
                score *= 1.2; 
            }
            
            termScores.put(term, score);
        }

        removeSubsumed(termScores, termFrequency);

        return termScores.entrySet().stream()
                .filter(e -> e.getValue() > 1.0) 
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey)
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * 去掉被更長候選詞完全包含、且出現次數沒有比較多的片段。
     * 例如「冒險喜」出現次數和「冒險喜劇」一樣，代表它只是「冒險喜劇」的一部分，留長的就好。
     */
    private static void removeSubsumed(Map<String, Double> termScores, Map<String, Integer> termFrequency) {
        List<String> terms = new ArrayList<>(termScores.keySet());
        terms.sort((a, b) -> b.length() - a.length());
        Set<String> kept = new LinkedHashSet<>();
        for (String t : terms) {
            boolean subsumed = false;
            for (String longer : kept) {
                if (longer.length() > t.length() && longer.contains(t)
                        && termFrequency.get(longer) >= termFrequency.get(t)) {
                    subsumed = true;
                    break;
                }
            }
            if (subsumed) termScores.remove(t);
            else kept.add(t);
        }
    }

    /** 開頭或結尾是虛字（了、與、你…）的 N-gram 多半是切壞的殘字，例如「了與你」「與你相遇」 */
    private static boolean hasFillerEdge(String term) {
        return FILLER_CHARS.indexOf(term.charAt(0)) >= 0
                || FILLER_CHARS.indexOf(term.charAt(term.length() - 1)) >= 0;
    }

    /** 搜尋時本來就會帶上的字，含有它們的片段（猜電影滑）不當延伸詞 */
    private static final String[] ALWAYS_SEARCHED = {"電影", "影片"};

    private static boolean containsAny(String term, String[] words) {
        for (String w : words) if (term.contains(w)) return true;
        return false;
    }

    private static boolean isNumeric(String str) {
        return str.matches("\\d+");
    }

    /**
     * 是否和已有的關鍵字重複（互相包含）。
     * 單字關鍵字（擦邊拆出來的「桌」「墊」）不參與比對：
     * 否則任何含有該字的詞（桌遊、影評…）都會被誤排除，導致抓不到延伸詞。
     */
    private static boolean isExisting(String term, Set<String> existingNames) {
        for (String ex : existingNames) {
            if (ex.codePointCount(0, ex.length()) < 2) continue;
            if (ex.contains(term) || term.contains(ex)) return true;
        }
        return false;
    }
    
    // 解析網址的輔助方法
    private static String getHost(String urlStr) {
        try {
            String host = java.net.URI.create(urlStr).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }
}