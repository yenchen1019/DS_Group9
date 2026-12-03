# Stage 4：語意分析與擴展搜尋（Semantic Analysis & Query Expansion）

本專案是以純 Java 開發的電影搜尋引擎，延續 **Stage 3：改善 Google 搜尋排名**，並加入 **Stage 4：語意分析與擴展搜尋**。

系統除了透過搜尋 API 動態取得候選網頁外，還會：

- **拆字擦邊**：把查詢詞拆成單一中文字加入計分（例如「桌墊」→ 桌 / 墊），冷門詞也能找到相關網頁。
- **語意擴展**：從第一輪結果中找出延伸關鍵字，再做第二輪搜尋。
- **跨網域驗證**：延伸詞必須出現在 2 個以上不同網域，避免單一網站的專有名詞或殘破字混進來。

## 🚀 執行方式

需要 Java 17 以上，不需要任何外部套件。

```bash
./run.sh 狗                            # 搜尋一次（自動進行語意分析與擴展搜尋）
./run.sh --tree 桌墊                   # 顯示每個網站的子網頁樹與各節點關鍵字次數
./run.sh --limit 20 --filter 動畫 狗     # 取 20 個候選網站，只保留含「動畫」的
./run.sh                               # 互動模式，輸入 q 離開
./run.sh test                          # 離線測試（不需網路與金鑰）
./run.sh --help                        # 所有選項
```

Windows 沒有 bash 時：

```
javac -encoding UTF-8 -d out src/*.java
java -cp out Main 狗
```

### 所有選項

| 選項 | 說明 | 預設 |
| :--- | :--- | :---: |
| `--limit N` | 從搜尋 API 取 N 個候選網站 | 10 |
| `--children N` | 每頁最多展開 N 個子連結 | 4 |
| `--depth N` | 子頁展開層數 | 1 |
| `--top N` | 顯示前 N 名 | 10 |
| `--filter 字詞` | 只保留包含該字詞的網站（例如 `動畫`、`2024`） | — |
| `--tree` | 顯示子網頁樹與各節點關鍵字次數 | 關閉 |
| `--timeout N` | 單一網頁下載逾時秒數 | 8 |
| `--config 路徑` | 設定檔位置 | `config.properties` |
| `--quiet` | 不顯示處理過程 | 關閉 |

## ⚙️ 設定搜尋 API

在本資料夾建立 `config.properties`（格式可參考 `../Stage 3/config.properties.example`），填入下列其中一組金鑰，或設成同名的環境變數：

| 來源 | 需要的設定 |
| :--- | :--- |
| Google Custom Search JSON API | `GOOGLE_API_KEY`、`GOOGLE_CSE_ID` |
| Brave Search API | `BRAVE_API_KEY` |
| SerpAPI（Google 結果） | `SERPAPI_KEY` |

`config.properties` 已列在 `.gitignore`，**請勿把金鑰 commit 上去**。

都沒設定時，程式會讀 `seeds.txt` 裡的網址當作「搜尋結果」，方便沒有金鑰時測試（此時結果不會隨關鍵字改變）。

## 🔄 流程

```text
Main → ViewControl.onSearch()
     → QueryProcessor.parse()           拆字＋查字典給權重
     → Facade.distribute("S", …)
     → SearchKeywordCommand.execute()

==== 第 1 階段：初步搜尋與擦邊過濾 ====
1. QueryProcessor.buildSearchQuery()   有核心詞照原樣搜尋；像人名就補「電影作品 主演」；其他補「電影」
2. 拆字擦邊：查詢中的每個中文字加入計分字典（EXTENDED 類別）
3. performSearchPass()                 呼叫 API，平行下載網頁並建立 Tree
4. 擦邊過濾：連查詢詞中任一個字都沒出現的網頁直接淘汰

==== 第 2 階段：語意分析（SemanticAnalyzer） ====
5. 取第 1 階段前 5 名網頁的標題與摘要
6. 排除英文、數字與停用詞，切出 2～4 字的 N-gram
7. 跨網域驗證：只出現在單一網域的詞直接淘汰
8. 計分 = 出現次數 × (分析網頁數 ÷ 出現網域數)，3 字以上再 ×1.2
9. 取分數 > 1 的前 2 個詞作為延伸關鍵字

==== 第 3 階段：擴展搜尋與重新計分 ====
10. 延伸關鍵字以 EXTENDED 類別（+2）加入計分字典
11. 原查詢 + 延伸詞 → 第二次 performSearchPass()，已下載過的網址略過
12. 第 1 階段的網頁用新字典重新計分

==== 第 4 階段：最終統整與排序 ====
13. 合併兩階段通過擦邊過濾的網站
14. Ranker.rank() → filter() → topN()
```

## ⚖️ 計分方式

```text
頁面分數 = Σ(關鍵字出現次數 × 類別權重)
網站分數 = 根頁分數 + Σ(子樹分數 × 0.5)
最終分數：電影資料網站（開眼、豆瓣、IMDb、維基百科…） = 網站分數 × 2 + 30
          新聞／八卦網站                                = 網站分數 × 0.5
```

| 類別 | 權重 | 類別 | 權重 |
| :--- | :---: | :--- | :---: |
| 核心詞（電影、導演、主演…） | 10 | 獎項與影展 | 3 |
| 類型 | 5 | 製片公司 | 2.5 |
| 查詢詞（使用者輸入、不在字典中） | 5 | 延伸詞／拆字 | 2 |
| 電影技術 | 4 | 影城名稱 | 2 |
| 上映資訊 | 3 | 評價與口碑 | 1 |
| 幕後資訊 | 3 | 劇情細節、飲食 | 1 |

計數採「最長匹配、不重疊」：「電影院」不會再多算一次「電影」。

## 📂 核心檔案說明

| 檔案 | 說明 |
| :--- | :--- |
| `SemanticAnalyzer` | **（Stage 4 新增）** 語意分析器：N-gram 萃取、跨網域驗證、延伸詞評分 |
| `SearchKeywordCommand` | **（Stage 4 重構）** 流程控制核心：兩階段搜尋、拆字擦邊、延伸詞擴充、舊網頁重新計分 |
| `KeywordCategory` / `Keyword` | 關鍵字類別與權重；Stage 4 新增延伸詞（EXTENDED）類別、核心詞權重調高為 10 |
| `KeywordDictionary` | 各類別的電影相關關鍵字 |
| `QueryProcessor` | 查詢拆字、查字典、組出實際送給 API 的搜尋字串 |
| `TermMatcher` | 最長匹配計數與斷詞 |
| `SearchApiClient` / `Json` | 呼叫搜尋 API，並以自製的輕量 Parser 解析 JSON |
| `HtmlHandler` / `UrlFilter` | 下載與解析網頁；網址正規化、去重複、擋黑名單、遵守 robots.txt |
| `Node` / `Tree` | 網頁節點與網站樹，計算頁面與網站分數 |
| `Ranker` | 網站加權、排序、篩選、取前 N 名 |
| `test/Stage3Test.java` | 離線測試（本機假網站） |
