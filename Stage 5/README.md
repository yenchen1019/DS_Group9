# Stage 5：線上版

內容與 Stage 4 相同的搜尋引擎與介面，加上部署設定（Dockerfile、PORT、靜態網頁）。
舊版的檔案／圖片上傳 API 沒有保留，需要時可從 git 歷史找回。

## 本機執行
    cd web && npm ci && npm run build && cd ..
    javac -encoding UTF-8 -d out src/*.java && java -cp out WebServer
開啟 http://localhost:8080

## 部署（Render）
New Web Service → Language: Docker → Root Directory: `Stage 5`，
環境變數設定 `SERPAPI_KEY`。金鑰不要寫進任何會 commit 的檔案。
