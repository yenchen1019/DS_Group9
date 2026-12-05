import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 整個搜尋結果的記憶體快取：同一個查詢、同樣的選項，在有效時間內再搜一次直接回傳，不用重新下載網頁。
 * 用 LinkedHashMap 的存取順序做 LRU（最久沒用的先丟），超過容量就移除最舊的一筆。
 * 網頁版（Stage 5）伺服器一直開著，同一個詞第二次搜尋會秒出結果；多個使用者同時搜尋也安全（synchronized）。
 */
public class ResultCache<V> {
    private final int capacity;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final LinkedHashMap<String, Entry<V>> map;

    private record Entry<V>(V value, long storedAt) { }

    public ResultCache(int capacity, long ttlMillis) {
        this(capacity, ttlMillis, System::currentTimeMillis);
    }

    /** 測試用：可以換掉時鐘，模擬時間經過 */
    ResultCache(int capacity, long ttlMillis, LongSupplier clock) {
        this.capacity = capacity;
        this.ttlMillis = ttlMillis;
        this.clock = clock;
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry<V>> eldest) {
                return size() > ResultCache.this.capacity;
            }
        };
    }

    /** 取出快取；沒有或過期時回傳 null */
    public synchronized V get(String key) {
        Entry<V> e = map.get(key);
        if (e == null) return null;
        if (clock.getAsLong() - e.storedAt() > ttlMillis) {
            map.remove(key);
            return null;
        }
        return e.value();
    }

    /** 這筆快取存了幾秒；沒有時回傳 -1 */
    public synchronized long ageSeconds(String key) {
        Entry<V> e = map.get(key);
        return e == null ? -1 : (clock.getAsLong() - e.storedAt()) / 1000;
    }

    public synchronized void put(String key, V value) {
        map.put(key, new Entry<>(value, clock.getAsLong()));
    }

    public synchronized int size() {
        return map.size();
    }

    public synchronized void clear() {
        map.clear();
    }
}
