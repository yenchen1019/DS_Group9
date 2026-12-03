import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 後端入口（Singleton）：接收 ViewControl 的 Signal，派送對應的 Command。 */
public class Facade {
    private static Facade instance;

    /** 每種語言一份字典與查詢處理器（用到才建立） */
    private final Map<Language, QueryProcessor> processors = new EnumMap<>(Language.class);
    private final Ranker ranker = new Ranker();
    private SearchApiClient api;

    private Facade() { }

    public static synchronized Facade getInstance() {
        if (instance == null) instance = new Facade();
        return instance;
    }

    public void setSearchApiClient(SearchApiClient api) { this.api = api; }

    public SearchApiClient getSearchApiClient() { return api; }

    /** 中文的查詢處理器 */
    public QueryProcessor getQueryProcessor() { return getQueryProcessor(Language.ZH); }

    public synchronized QueryProcessor getQueryProcessor(Language language) {
        return processors.computeIfAbsent(language, l -> new QueryProcessor(new KeywordDictionary(l)));
    }

    public KeywordDictionary getDictionary() { return getDictionary(Language.ZH); }

    public KeywordDictionary getDictionary(Language language) {
        return getQueryProcessor(language).getDictionary();
    }

    /** signal 'S' = 搜尋並重新排名 */
    public SearchResult distribute(String signal, String rawQuery, List<Keyword> keywords,
                                   SearchOptions options, Consumer<String> log) throws Exception {
        if (api == null) throw new IllegalStateException("尚未設定 SearchApiClient");
        switch (signal.charAt(0)) {
            case 'S': {
                QueryProcessor qp = getQueryProcessor(Language.detect(rawQuery));
                // 每次搜尋用自己的 BoManager：網頁版同時有多人搜尋時，結果才不會互相干擾
                SearchKeywordCommand cmd = new SearchKeywordCommand(rawQuery, keywords, options, qp.getDictionary(),
                        qp, api, new BoManager(), ranker, log);
                cmd.execute();
                if (cmd.getError() != null) throw cmd.getError();
                return cmd.getResult();
            }
            default:
                throw new IllegalArgumentException("未知的 signal：" + signal);
        }
    }
}
