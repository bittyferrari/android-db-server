<img src="docs/icon.png" width="96" alt="DbServer icon">

# DbServer

把 Android 手機變成區網裡的資料庫伺服器。電腦或其他裝置可以用一般的 **MySQL** 或 **MongoDB** 客戶端直接連線，例如 `mysql`、DBeaver、mongosh、Compass、Node.js、Python、Java 都可以。

資料存放在手機內建的 SQLite。MySQL 與 MongoDB 的連線協定是自己用 Kotlin 實作的，**沒有包含 MySQL 或 MongoDB 的任何程式碼**，所以整個 App 可以用 MIT 授權開源。

## 功能

- **MySQL 相容伺服器**（預設 port 3306）
  - 驗證：`caching_sha2_password`（MySQL 8 預設）和 `mysql_native_password`
  - 文字協定與預備語句（binary protocol），可以一次送多個語句，也支援交易（`BEGIN` / `COMMIT` / `ROLLBACK`、`autocommit=0`）
  - 自動把 MySQL 語法翻成 SQLite，包括：`AUTO_INCREMENT`、`ENGINE=`、`ENUM`、`KEY idx (...)`、`ON DUPLICATE KEY UPDATE`、`INSERT IGNORE`、`UPDATE/DELETE ... LIMIT`、`NOW()`、`CONCAT()`、`IF()`、`DATE_FORMAT()`、`DATE_ADD()`、`LAST_INSERT_ID()` 等
  - `SHOW DATABASES / TABLES / COLUMNS / INDEX / CREATE TABLE / VARIABLES / PROCESSLIST`、`DESCRIBE`，以及模擬的 `information_schema`（DBeaver、Workbench、ORM 要讀結構時會用到）
  - 每個 MySQL 資料庫對應一個 SQLite 檔
- **MongoDB 相容伺服器**（預設 port 27017）
  - OP_MSG / OP_QUERY，驗證用 SCRAM-SHA-256 和 SCRAM-SHA-1
  - CRUD：`insert`、`find`（filter / sort / skip / limit / projection / cursor）、`update`（含 upsert、`$` 位置運算子）、`delete`、`findAndModify`、`count`、`distinct`、`bulkWrite`
  - 查詢運算子：`$eq $ne $gt $gte $lt $lte $in $nin $exists $type $regex $size $all $elemMatch $not $and $or $nor $mod $expr`
  - 更新運算子：`$set $unset $inc $mul $min $max $rename $setOnInsert $currentDate $push($each/$position/$slice/$sort) $addToSet $pop $pull $pullAll $bit`
  - 聚合：`$match $project $addFields/$set $unset $group $sort $skip $limit $count $unwind $lookup $replaceRoot $sortByCount $sample $facet $bucket $out $merge`，以及常用的運算式
  - 索引：`createIndexes` / `listIndexes` / `dropIndexes`，**會強制檢查唯一索引**（`unique`、`sparse`、`partialFilterExpression`）
- **前景服務**：App 切到背景、螢幕關掉也會繼續跑，通知列可以直接停止
- **安全**：第一次開啟時會產生隨機密碼；預設只接受區網（私有 IP）來的連線
- **資料頁**：瀏覽資料庫、資料表 / 集合和筆數，可以用表格預覽前 50 筆，也可以新增或刪除資料庫
- **紀錄頁**：顯示連線、登入失敗、錯誤等事件（也可以開啟「記錄每一次寫入」）
- **多國語言**：English、繁體中文、简体中文、日本語、한국어、Español、Français、Deutsch、Português (Brasil)。預設跟隨系統，也可以在「設定」頁切換；系統語言不在清單裡時顯示英文

## 使用方式

1. 手機和電腦連同一個 Wi-Fi（或讓電腦連手機的熱點）
2. 打開 App，按「啟動」
3. 「伺服器」頁會顯示 IP、帳號、密碼和可以直接複製的連線字串

```bash
# MySQL
mysql -h 192.168.1.23 -P 3306 -u root -p

# MongoDB
mongosh "mongodb://admin:密碼@192.168.1.23:27017/"
```

```js
// Node.js
const mysql = require('mysql2/promise');
const conn = await mysql.createConnection({ host: '192.168.1.23', user: 'root', password: '…', database: 'shop' });

const { MongoClient } = require('mongodb');
const client = new MongoClient('mongodb://admin:…@192.168.1.23:27017/');
```

## 已知限制

- **不支援 SSL/TLS**。如果客戶端預設要求加密，請設定 `ssl-mode=DISABLED`（mysql CLI）或 `useSSL=false`（JDBC）。
- MySQL：預存程序、觸發程序、事件、`LOAD DATA`、全文檢索、多表 `UPDATE/DELETE` 都不支援。`ALTER TABLE ... MODIFY` 只會被接受，不會真的改型別（SQLite 的欄位型別本來就是動態的）。
- MySQL：可以用 `db`.`table` 指定資料庫，但一條語句只能用到一個資料庫，不支援跨資料庫的 JOIN。
- MySQL 交易相當於 SERIALIZABLE：同一時間只有一個連線能寫入，其他連線會等待，最多等 2.5 秒。
- MongoDB：查詢會掃描整個集合，一般的索引只存定義，不會加速查詢；唯一索引則會實際檢查。`$text`、`$where`、地理查詢、change streams、多文件交易、複寫和分片都不支援。
- 這個 App 的定位是開發、測試、教學、小型區網應用，不適合拿來跑正式環境的大量資料。

## 建置

用 Android Studio 打開這個資料夾，Sync 之後 Run。

- AGP 8.7.3 / Kotlin 2.0.21 / Gradle 8.11.1（和 GitServer 一樣）
- Compose BOM 2024.12.01、Material 3
- minSdk 26、targetSdk 35
- 沒有任何第三方執行期依賴，只用 AndroidX 和 Compose
- 介面圖示是 [Material Symbols](https://fonts.google.com/icons)（Apache License 2.0），放在 `res/drawable/ic_*.xml`

單元測試（在電腦上跑，使用 sqlite-jdbc）：`app/src/test/.../TranslatorTest.kt`

## 新增或修改翻譯

- 文字都在 `app/src/main/res/values*/strings.xml`，`values/` 是英文（預設）
- 新增語言要改三個地方：`res/values-xx/`、`res/xml/locales_config.xml`、`AppLocale.kt` 的 `languages`
- 連線紀錄在 `core/` 只記事件種類（`LogText`），由 `ui/LogScreen.kt` 轉成目前語言的文字

## 程式結構

```
app/src/main/java/com/bittyferrari/dbserver/
├── core/                      ← 純 Kotlin，不依賴 Android（電腦上也能跑、能測試）
│   ├── Common.kt              設定、紀錄事件、區網判斷
│   ├── sql/SqlBackend.kt      SQLite 抽象層
│   ├── mysql/
│   │   ├── MySqlServer.kt     連線、握手、封包、結果集
│   │   ├── Auth.kt            caching_sha2 / native 密碼驗證
│   │   ├── SqlLexer.kt        MySQL 語法 tokenizer
│   │   ├── MySqlTranslator.kt MySQL → SQLite 語法翻譯
│   │   ├── DbRefs.kt         找出語句用到哪個資料庫（`db`.`table`）
│   │   ├── SqlExecutor.kt     執行、SHOW / DESCRIBE、變數、錯誤碼對應
│   │   ├── InfoSchema.kt      模擬 information_schema
│   │   └── MySqlCatalog.kt    資料庫 = SQLite 檔
│   └── mongo/
│       ├── MongoServer.kt     連線、OP_MSG / OP_QUERY
│       ├── MongoCommands.kt   所有指令
│       ├── Bson.kt            BSON 編解碼
│       ├── Values.kt          比較、相等、路徑
│       ├── Query.kt           查詢比對、更新、投影、排序
│       ├── Aggregate.kt       聚合管線與運算式
│       ├── MongoStore.kt      集合 = SQLite 表格，唯一索引
│       └── Scram.kt           SCRAM-SHA-1 / 256
├── AndroidSqlite.kt           Android 的 SQLite 實作
├── AppLocale.kt               顯示語言（切換、套用）
├── ServerManager.kt           設定、狀態、紀錄（StateFlow）
├── DbServerService.kt         前景服務 + WakeLock / WifiLock
├── MainActivity.kt            底部四個分頁
└── ui/                        Compose 畫面（伺服器、資料、紀錄、設定、關於），配色在 Theme.kt，共用元件在 Common.kt
```

## 授權

MIT，見 [LICENSE](LICENSE)。

MySQL 是 Oracle 及其關係企業的商標；MongoDB 是 MongoDB, Inc. 的商標。本專案與它們沒有任何關係，也沒有經過它們的認可或贊助。文中提到這些名稱只是為了說明相容的連線協定。
