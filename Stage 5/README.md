# Stage 5：前端介面與搜尋服務（Web Interface & Search Service）

本專案延續 **Stage 4：語意分析與擴展搜尋**，在 Stage 5 加入 React/Vite 網頁介面及 Java HTTP 搜尋服務，讓使用者可以透過瀏覽器輸入電影相關關鍵字並查看前 3 筆搜尋結果。

Stage 5 包含：

- **電影搜尋網頁**：以 React 建立標題、搜尋框、載入狀態、錯誤提示與搜尋結果列表。
- **搜尋 API**：Java `WebServer` 提供關鍵字、文字、檔案、以圖搜圖等搜尋 API，回傳 JSON（見下方「搜尋 API」）。
- **靜態網站服務**：由 Java HTTP Server 讀取 Vite 建置的 `web-dist/` 檔案。
- **完整 Stage 4 引擎**：`src/` 與 Stage 4 的搜尋引擎相同（`WebServer.java` 除外），修改搜尋引擎時兩邊要一起更新。

Stage 5 會沿用下列搜尋引擎能力：

- **拆字擦邊**：把不在字典裡的查詢詞拆成單一中文字加入計分（例如「桌墊」→ 桌 / 墊），冷門詞也能找到相關網頁；「的、有」等虛字不拆。
- **語意擴展**：從第一輪結果中找出延伸關鍵字，再做第二輪搜尋。
- **跨網域驗證**：延伸詞必須出現在 2 個以上不同網域，避免單一網站的專有名詞或殘破字混進來。
- **依序往下找，結果湊滿 10 個**：先找電影；找不到電影才找這個東西的紀錄片（例如「杯子」→ 陶藝家製作杯子的紀錄片）；紀錄片也找不到才找電影周邊（鋼鐵人桌墊、哈利波特滑鼠墊）。結果不滿 10 個時也會往下找來補，最後再用不加「電影」的原始查詢補滿。
- **依類別排列**：電影 > 相關紀錄片 > 電影周邊 > 影片（YouTube、Reels…）> 其他相關。
- **長文字、檔案、圖片搜尋**：貼上一整段文章或丟檔案時，自動找出文中的重點詞（《片名》優先）再搜尋；給圖片網址時，用 Google Lens 找相似網頁、取標題的共同詞再搜尋。
- **多語言**：支援中文、英文、西班牙文、泰文、韓文、日文，用 Unicode 判斷查詢的語言，找該語言的網頁。

## 🌏 多語言搜尋（Unicode）

Unicode 為每個字元標記了所屬的文字系統（`Character.UnicodeScript`）：

| 查詢 | 字元的文字系統 | 判斷為 | 搜尋字串 | Google 設定 |
| :--- | :--- | :--- | :--- | :--- |
| 狗 | HAN（漢字） | 中文 | 狗 電影 | zh-TW / TW |
| dog | LATIN（拉丁字母） | 英文 | dog movie | en / US |
| perro | LATIN＋西班牙文常見字 | 西班牙文 | perro película | es / ES |
| หมา | THAI | 泰文 | หมา ภาพยนตร์ | th / TH |
| 강아지 | HANGUL | 韓文 | 강아지 영화 | ko / KR |
| 犬の映画 | HAN＋HIRAGANA（平假名） | 日文 | 犬の映画 | ja / JP |

- 有平假名或片假名就是日文；只有漢字時，出現「映画」等日文專用詞也算日文，否則是中文。
- 英文和西班牙文都用拉丁字母，再看有沒有 ñ、á、é、¿ 等西班牙文特有字母或 película、el、de 等常見字。
- 每種語言各有一份計分字典（電影詞、紀錄片詞、周邊詞、購物詞），不混用：日文「監督」是導演，中文「監督」不是。
- 英文、西班牙文、韓文用空格分詞；中文、泰文用字元片段；日文依文字種類切成完整的漢字詞或片假名詞。
- 拆字擦邊只用在中文。
- **相近寫法**：結果完全沒有查詢詞時（打錯字、片假名／平假名不同），從結果標題找編輯距離最近的寫法改用，例如「ジイカワ」→「ちいかわ」、「chiikwa」→「Chiikawa」，並在結果開頭提示。

## 💻 命令列執行方式

需要 Java 21 以上，不需要任何外部套件。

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
| `--file 路徑` | 丟檔案搜尋：讀出檔案內容（txt、md、csv、html、docx），用文中的重點詞搜尋 | — |
| `--image 網址` | 以圖搜圖：用 Google Lens 找相似的網頁，取標題的共同詞（例如「柴犬」）再搜尋；需要 SerpAPI 金鑰 | — |
| `--no-expand` | 不做語意分析與第二次搜尋，每次查詢只用 1 次搜尋 API 額度（展示、大量測試時省額度） | 關閉 |

## 🌐 網頁介面執行方式

需要 Java 21 以上及 Node.js/npm。

```bash
./run.sh web 8080
```

啟動後開啟：

- 網頁：http://localhost:8080
- 搜尋 API：http://localhost:8080/api/search?q=吸管

`./run.sh web` 會先執行 `npm run build`，把 React/Vite 原始碼建置到 `web-dist/`，再啟動 Java HTTP Server。未指定埠號時預設使用 `8080`。

## 🔌 搜尋 API（給前端使用）

所有 API 都回傳 JSON，並允許跨網域呼叫（CORS）。每個搜尋 API 都可以加兩個參數：

| 參數 | 說明 | 預設 |
| :--- | :--- | :---: |
| `top` | 回傳幾筆結果（1～50） | 3 |
| `expand` | `false`：不做語意分析與往下找，只用 1 次搜尋 API 額度（測試、省額度用） | `true` |

| API | 用途 | 請求內容 |
| :--- | :--- | :--- |
| `GET /api/search?q=關鍵字` | 關鍵字搜尋；太長的文字（超過 60 字，或超過 20 字且有句號）會自動改用文中的重點詞 | — |
| `POST /api/search/text` | 貼上一段文字搜尋 | 純文字，或 `{"text": "…"}`（`Content-Type: application/json`） |
| `POST /api/search/file?name=檔名` | 丟檔案搜尋（txt、md、csv、html、docx，5 MB 以內） | 檔案的原始內容（不是 multipart） |
| `GET /api/search/image?url=圖片網址` | 以圖搜圖（Google Lens，需要 SerpAPI 金鑰） | — |
| `POST /api/search/image?name=檔名.jpg` | 上傳圖片搜尋（jpg、png、gif、webp） | 圖片的原始內容；**需要部署到公開網址並設定 `PUBLIC_BASE_URL`**，本機請改用圖片網址 |

前端呼叫範例：

```js
// 關鍵字
fetch(`/api/search?q=${encodeURIComponent(keyword)}`)
// 一段文字
fetch('/api/search/text', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ text }) })
// 檔案（<input type="file"> 選到的 file）
fetch(`/api/search/file?name=${encodeURIComponent(file.name)}`, { method: 'POST', body: file })
// 圖片網址
fetch(`/api/search/image?url=${encodeURIComponent(imageUrl)}`)
// 上傳圖片（部署後）
fetch(`/api/search/image?name=${encodeURIComponent(file.name)}`, { method: 'POST', body: file })
```

### 回傳格式

```json
{
  "rawQuery": "千尋 無臉男",
  "language": "中文",
  "languageCode": "ZH",
  "searchQuery": "千尋 無臉男 電影",
  "secondQuery": "擴展搜尋「…」、紀錄片搜尋「…」",
  "notice": "檔案「review.txt」，改用文中的重點詞搜尋：「千尋」 「無臉男」",
  "source": "SerpAPI (Google)",
  "candidateCount": 12,
  "elapsedMillis": 8123,
  "keywords": [{ "name": "千尋", "category": "查詢詞", "weight": 5.0 }],
  "results": [
    {
      "rank": 1,
      "title": "《神隱少女》宮崎駿最滿意角色竟是無臉男？",
      "url": "https://…",
      "snippet": "…",
      "score": 812.5,
      "originalRank": 3,
      "pageCount": 5,
      "type": "MOVIE",
      "typeLabel": "電影",
      "documentary": false
    }
  ]
}
```

| 欄位 | 說明 |
| :--- | :--- |
| `language` / `languageCode` | 查詢的語言（中文 ZH、英文 EN、西班牙文 ES、泰文 TH、韓文 KO、日文 JA） |
| `notice` | 要提醒使用者的訊息，例如「改用文中的重點詞搜尋」「圖片辨識為：柴犬」「找不到『ジイカワ』，改用相近的寫法『ちいかわ』」；沒有時為 `null` |
| `secondQuery` | 第一次搜尋之後又送出的搜尋（擴展、紀錄片、周邊、擴大搜尋）；沒有時為 `null` |
| `results[].type` / `typeLabel` | 結果類別，也是排列順序：`MOVIE` 電影 > `DOCUMENTARY` 相關紀錄片 > `MERCH` 電影周邊 > `VIDEO` 影片 > `OTHER` 其他相關 |
| `results[].documentary` | 是否為相關紀錄片（等同 `type == "DOCUMENTARY"`，保留給舊版前端） |

發生錯誤時回傳 `{"error": "錯誤訊息"}`：輸入有問題是 HTTP 400（例如沒有關鍵字、不支援的檔案類型），伺服器或搜尋 API 出錯是 HTTP 500。

### 部署時的環境變數

| 環境變數 | 說明 |
| :--- | :--- |
| `PORT` | 伺服器埠號（雲端平台多半會自動設定）；沒有時用 `./run.sh web 埠號` 的參數或 8080 |
| `PUBLIC_BASE_URL` | 網站的公開網址（例如 `https://xxx.onrender.com`），上傳圖片搜尋需要 |
| `SERPAPI_KEY` 等 | 搜尋 API 金鑰，可以用環境變數代替 `config.properties` |

## ⚙️ 設定搜尋 API

把本資料夾的 `config.properties.example` 複製成 `config.properties`，填入下列其中一組金鑰，或設成同名的環境變數：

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
1. QueryProcessor.buildSearchQuery()   有核心詞照原樣搜尋；像人名（常見姓氏開頭的 2～4 字，如郁方）
                                       就補「電影作品 主演」；其他（如桌墊）補「電影」
2. 拆字擦邊：不在字典裡、2 字以上的查詢詞拆成單字加入計分字典（EXTENDED 類別），虛字（的、有…）不拆
3. performSearchPass()                 呼叫 API，平行下載網頁並建立 Tree
4. 擦邊過濾：查詢詞及其拆字（查詢全是字典詞時用核心詞以外的字典詞）都沒出現的網頁直接淘汰

==== 第 2 階段：語意分析（SemanticAnalyzer） ====
5. 取第 1 階段前 5 名網頁的標題與摘要
6. 排除英文、數字、英數規格字（34cm）與停用詞，切出 2～4 字的 N-gram；頭尾是虛字的片段（了與你）淘汰，
   《片名》整個當成一個候選詞
7. 跨網域驗證：只出現在單一網域的詞直接淘汰
8. 計分 = 出現次數 × (分析網頁數 ÷ 出現網域數)，3 字以上再 ×1.2
9. 被較長候選詞包含、出現次數又沒比較多的片段（冒險喜 ⊂ 冒險喜劇）淘汰，取分數 > 1 的前 2 個詞作為延伸關鍵字

==== 第 3 階段：擴展搜尋與重新計分 ====
10. 延伸關鍵字以 EXTENDED 類別（+2）加入計分字典
11. 原查詢 + 延伸詞 → 第二次 performSearchPass()，已下載過的網址略過；原排名接在第一次之後編號
12. 第 1 階段的網頁用新字典重新計分

==== 往下找：電影 → 紀錄片 → 電影周邊 ====
   （以下用和最後顯示一樣的方式整理結果，再判斷有沒有電影、夠不夠 10 個）
   有電影而且滿 10 個 → 結束
   否則搜「查詢 紀錄片」
      有電影或紀錄片而且滿 10 個 → 結束
      否則搜「查詢 電影周邊」（人名不搜）
   還不滿 10 個 → 用不加「電影」的原始查詢再搜一次
   搜尋 API 用量：最少 2 次（有電影且滿 10 個），最多 5 次

==== 第 4 階段：最終統整與排序 ====
13. 合併兩階段通過擦邊過濾的網站
14. 依類別排列：電影 > 相關紀錄片 > 電影周邊 > 影片（YouTube、Reels…）> 其他相關，同類依分數
15. Ranker.rank() → filter() → topN()
```

## ⚖️ 計分方式

```text
主題分   = Σ(查詢詞次數 × 權重) + Σ(延伸詞／拆字 min(次數, 10) × 權重)
電影分   = Σ(其他電影詞 min(次數, 10) × 權重)          每個詞單頁最多算 10 次，長網頁不會只靠字數衝分
頁面分數 = 主題分 + 電影分 × 相關係數                  命中查詢詞 ×1、只命中延伸詞 ×0.6、只有拆字或都沒命中 ×0.3
                                                        （查詢全是字典詞時一律 ×1）
網站分數 = 根頁分數 + Σ(子樹分數 × 0.5)
篩選     = 只要有網站含完整查詢詞，就拿掉完全沒有的網站（例如查「吸管」時拿掉只沾到「吸」的吸血鬼）；
           一個都沒有時保留擦邊結果，並提示「找不到完全符合的網頁」
最終分數：電影資料網站（開眼、豆瓣、IMDb、維基百科…） = 網站分數 × 2 + 30
          新聞／八卦網站                                = 網站分數 × 0.5
```

| 類別 | 權重 | 類別 | 權重 |
| :--- | :---: | :--- | :---: |
| 核心詞（電影、導演、主演…） | 10 | 獎項與影展 | 3 |
| 電影作品與角色（漫威、鋼鐵人、哈利波特、龍貓…） | 4 | 電影周邊（電影周邊、官方授權、聯名…） | 3 |
| 類型 | 5 | 製片公司 | 2.5 |
| 查詢詞（使用者輸入、不在字典中） | 5 | 延伸詞、拆字 | 2 |
| 電影技術 | 4 | 影城名稱 | 2 |
| 上映資訊 | 3 | 評價與口碑 | 1 |
| 幕後資訊 | 3 | 劇情細節、飲食 | 1 |

計數採「最長匹配、不重疊」：「電影院」不會再多算一次「電影」。

## 📂 核心檔案說明

| 檔案 | 說明 |
| :--- | :--- |
| `SemanticAnalyzer` | **（Stage 4 新增）** 語意分析器：N-gram 萃取、跨網域驗證、延伸詞評分 |
| `SearchKeywordCommand` | **（Stage 4 重構）** 流程控制核心：拆字擦邊、語意擴展、依序往下找（電影 → 紀錄片 → 電影周邊）、結果分類與排列 |
| `ResultType` | **（Stage 4 新增）** 結果類別與排列順序：電影 > 相關紀錄片 > 電影周邊 > 影片 > 其他相關 |
| `WebServer` | **（Stage 5 新增）** 網頁伺服器：提供 React 網頁與搜尋 API（關鍵字、文字、檔案、以圖搜圖） |
| `FileText` | **（Stage 4 新增）** 把上傳的檔案轉成純文字（txt、md、csv、html、docx） |
| `Language` | **（Stage 4 新增）** 用 Unicode 文字系統判斷查詢語言（中、英、西、泰、韓、日），提供各語言的搜尋字與 Google 設定 |
| `KeywordCategory` / `Keyword` | 關鍵字類別與權重；Stage 4 新增延伸詞、拆字、電影作品與角色、電影周邊類別，核心詞權重調高為 10 |
| `KeywordDictionary` | 各類別的電影相關關鍵字 |
| `QueryProcessor` | 查詢拆字、查字典、組出實際送給 API 的搜尋字串 |
| `TermMatcher` | 最長匹配計數與斷詞 |
| `SearchApiClient` / `Json` | 呼叫搜尋 API，並以自製的輕量 Parser 解析 JSON |
| `HtmlHandler` / `UrlFilter` | 下載與解析網頁；網址正規化、去重複、擋黑名單、遵守 robots.txt |
| `Node` / `Tree` | 網頁節點與網站樹，計算頁面與網站分數 |
| `Ranker` | 網站加權、排序、篩選、取前 N 名 |
| `test/Stage4Test.java` | 離線測試（本機假網站） |
