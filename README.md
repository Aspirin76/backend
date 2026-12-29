# 動態問卷 Java 後端

本專案使用 Java 21、Spring Boot 4.2.0 和 Gradle Wrapper 9.9.4。

## 匯入 Eclipse

使用 Eclipse 的 **File → Import → Gradle → Existing Gradle Project**，選擇桌面專案下的 backend 資料夾。使用專案的 Gradle Wrapper，將 Java／Gradle JVM 設為 JDK 21。

## 本機設定與驗收

在 backend 的 application-local.properties 填寫自己的 MySQL 帳號與密碼。這個檔案在 Git 忽略清單中。也可設定 SURVEY_DB_USERNAME、SURVEY_DB_PASSWORD 環境變數。

預設連至 127.0.0.1:3306 的 dynamic_survey，使用 MySQL TLS。若需要調整連線網址，可在本機設定檔加入 spring.datasource.url。

    .\gradlew.bat build
    .\gradlew.bat mysqlCheck

mysqlCheck 以獨立測試啟動 Spring Boot，用 JDBC 驗證 MySQL 和資料庫名稱，再比對 10 個 JPA 實體的欄位。Hibernate 使用 validate 模式，資料庫結構由 database 資料夾的 SQL 管理。測試只查詢結構，無須建立測試資料。

## 本階段的映射方式

外鍵欄位先映射為單一 ID，交由 MySQL 外鍵保證參照完整性。quiz_operation 使用複合主鍵。管理員申請的 pending_flag 由 MySQL 產生，JPA 只能讀取。

## 獨立帳號登入 API

發送 JSON 到 POST /api/login，內容為 account 與 password。帳號可在前後留空白，不區分英文字母大小寫；密碼原樣比對。

成功回傳 success、message 與 data，data 包含 token、tokenType、expiresIn、account 和 role。JWT 效期 24 小時。帳密錯誤回 401，已驗證密碼但帳號停權或信箱未驗證回 403，缺少欄位或不符合請求格式回 400。

本機的 JWT 金鑰放在 Git 忽略的 jwt-local.properties。部署時可用 SURVEY_JWT_SECRET_BASE64 指定 Base64 編碼的 32 位元組金鑰。Angular 尚待串接此 API。

## 驗證登入與登出 API

- GET /api/me 接收 Authorization: Bearer <token>，成功回 200 與目前的帳號及角色。
- POST /api/logout 使用同一個標頭，成功回 204。MySQL 記下這次 JWT 的識別碼及原到期時間，之後用該 JWT 呼叫任何受保護的 API 均回 401。
- 缺少、無效或已撤銷的 JWT 呼叫登出會回 401。同帳號的其他登入憑證可繼續使用，也可重新登入取得新的 JWT。
- 服務啟動時及之後每小時清理已到期的 JWT 撤銷紀錄。未到原 JWT 到期時間的紀錄會保留。

## 讀取與修改會員個人資料 API

GET /api/me/profile 須帶有效的 Bearer JWT。只讀取登入帳號本人的資料，成功時 data 僅包含 name、phone、birthDate 與 email。生日採 YYYY-MM-DD。未登入、憑證失效或會員目前無法登入時回 401。回應不允許快取。

PATCH /api/me/profile 須帶有效的 Bearer JWT，修改對象取自登入帳號。JSON 至少提供 name、phone、birthDate 其中一項，省略或傳入 null 時沿用原值。姓名去除前後空白後須為 1 至 100 碼，手機須為 09 開頭的 10 位數，生日採 YYYY-MM-DD，且不得晚於台灣今天。此端點只接受這三項個人資料的修改。

成功回 200，data 包含 account、name、phone、birthDate 與 UTC updatedAt。已填答的姓名、電話、Email 和年齡快照保留，之後首次填答其他問卷時會使用新資料。欄位不符規則回 400，未登入或登入憑證無效回 401。

## API 角色權限

| API | MEMBER | ADMIN | SUPER_ADMIN |
| --- | --- | --- | --- |
| GET /api/me、POST /api/logout | 可用 | 可用 | 可用 |
| GET /api/admin/access | 403 | 204 | 204 |
| GET /api/super-admin/access | 403 | 403 | 204 |

登入、註冊、Email 驗證與重寄不需要 JWT。受保護的 API 在憑證缺少或無效時回 401，憑證有效但角色權限不足時回 403，回應訊息為「權限不足」。角色以 MySQL 目前的資料為準。

兩支 access API 僅檢查角色權限。管理員 API 放在 /api/admin/，超級管理員專用的 API 放在 /api/super-admin/。問卷歸屬由問卷功能處理。

## 管理員申請 API

POST /api/admin-applications 需要一般會員的 Bearer JWT，JSON 欄位 reason 為必填，最多 500 字。帳號取自登入身分。送出成功回 201，data 包含申請 id 和 PENDING 狀態。

已有待審申請時回 409；遭拒後可再申請。ADMIN 與 SUPER_ADMIN 的有效 JWT 會收到 403，憑證缺少或無效時回 401。

## 管理員申請審核 API

POST /api/super-admin/admin-applications/{id}/review 僅限 SUPER_ADMIN。JSON 的 decision 為 APPROVED 或 REJECTED。reviewNote 最多 500 字，拒絕時必填。

審核成功回 200，包含申請 id 和更新後的狀態。審核自己的申請回 403，找不到申請回 404，已審核回 409。

核准時重查申請人是否仍為已驗證、未停權的 MEMBER。資格不符回 409，申請維持 PENDING。核准後申請人升為 ADMIN，所有舊 JWT 因登入版本更新而失效，需要重新登入。超級管理員可拒絕已不符資格的待審申請，理由由審核人填寫。

## 管理員申請清單 API

GET /api/super-admin/admin-applications 僅限 SUPER_ADMIN。status 可選 PENDING、APPROVED、REJECTED，預設 PENDING。page 從 1 開始，每頁固定 10 筆，依申請時間由早到晚排序，同時間依申請 ID 由小到大。

data 包含 items、page、pageSize、totalItems、totalPages，總筆數依所選狀態計算。頁碼超過最後一頁時回 200 和空清單。狀態或頁碼格式錯誤回 400。

## 會員清單 API

GET /api/super-admin/members 僅限 SUPER_ADMIN。可用 role 篩選 MEMBER、ADMIN 或 SUPER_ADMIN，可用 suspended=true 或 suspended=false 篩選停權狀態。省略篩選條件時列出全部會員。

page 從 1 開始，每頁固定 10 筆，依帳號排序。data 包含 items、page、pageSize、totalItems、totalPages。每筆包含帳號、姓名、角色、驗證與停權狀態、建立與最後修改時間。超出末頁回 200 和空清單，參數格式錯誤回 400。

## 會員停權與問卷接管 API

POST /api/super-admin/members/{account}/suspend 僅限 SUPER_ADMIN。省略請求內容時由操作者接管，也可用 JSON 欄位 takeoverAccount 指定另一位已驗證、未停權的超級管理員。接管帳號須與停權帳號不同。

成功回 200，data 包含停權帳號、停權狀態、接管帳號與移交問卷數。停權、登入版本遞增和問卷接管一併提交。現任管理者名下的問卷（含草稿和垃圾桶）取消發布並移交，更新問卷版本，保留原建立者、分享碼和歷史填答。已停權或接管人不合資格回 409。停權後持舊 JWT 呼叫受保護的端點回 401。

## 管理員降級與問卷接管 API

POST /api/super-admin/members/{account}/demote 僅限 SUPER_ADMIN。目標角色須為 ADMIN。可選的 JSON 欄位 takeoverAccount 可指定已驗證、未停權的超級管理員，省略時由操作者接管。

成功回 200，包含帳號、新角色 MEMBER、接管帳號與移交問卷數。降級、登入版本遞增和取消發布並移交問卷在同一交易完成。目標原有的停權狀態會保留。已降級或目標角色不符回 409。舊 JWT 回 401，符合登入資格的會員可重新登入取得 MEMBER 憑證。

## 會員解除停權 API

POST /api/super-admin/members/{account}/unsuspend 僅限 SUPER_ADMIN，無須請求內容。成功回 200，包含帳號、目前角色及 suspended=false。會員目前未停權時回 409。

解除停權時登入版本再遞增，先前的 JWT 仍會回 401，符合登入資格的會員可重新登入。問卷公開狀態及接管人維持原狀。

## 問卷交還 API

POST /api/super-admin/quizzes/{id}/return 僅限 SUPER_ADMIN，無須請求內容。以停權接管時記錄的前任管理者為交還對象，必須已驗證、目前未停權且具 ADMIN 或 SUPER_ADMIN 資格。

交還回 200，更新管理者及問卷版本，問卷維持暫停公開。不存在的問卷回 404。缺少可交還紀錄、已交還、操作期間資料有異動或對象不符資格時回 409。

## 管理端一般問卷清單 API

GET /api/admin/quizzes 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。現任管理者僅能查看自己管理的問卷，SUPER_ADMIN 可查看全部。垃圾桶問卷不在清單內。

page 預設 1，每頁固定 10 筆。依最後更新時間由新到舊排序，同時間依問卷 ID 由大到小。成功回 200，data 包含 items、page、pageSize、totalItems、totalPages。每筆包含問卷 ID、標題、建立者、現任管理者、開始與截止日期、發布旗標、狀態、分享碼、版本及 UTC 建立與更新時間。

狀態以同一個台灣日曆日判定。未發布為 DRAFT（草稿）。已發布且開始日未到為 NOT_STARTED（尚未開始），開始日到截止日之間（含首尾）為 IN_PROGRESS（進行中），截止日已過為 ENDED（已結束）。

超過末頁回空清單。未登入回 401，權限不足回 403，頁碼小於 1 或格式錯誤回 400。

## 建立問卷草稿 API

POST /api/admin/quizzes 僅限 ADMIN 與 SUPER_ADMIN。請求 JSON 包含 operationId（前端為本次操作產生的 UUID）、title、description、startDate、endDate。標題最多 200 字，日期採 YYYY-MM-DD，可建立單日問卷。

成功回 201。建立者與管理者取自登入帳號，問卷初始為 DRAFT、published=false、版本 0。回傳問卷 id、建立者、管理者、版本、分享碼與建立時間。此端點建立問卷主檔。

同帳號以同一 operationId 重送相同內容會取得原建立結果。若同一編號用於不同內容或操作則回 409。草稿與操作結果一併提交。

## 編輯問卷基本資料 API

PATCH /api/admin/quizzes/{id} 僅限現任問卷管理者與 SUPER_ADMIN。JSON 須包含 operationId（UUID）、目前的 version，以及至少一項要修改的 title、description、startDate 或 endDate。省略或傳入 null 的欄位沿用原值。標題最多 200 字，說明不得空白，日期採 YYYY-MM-DD，截止日須等於或晚於開始日。

成功回 200，data 包含 id、更新後的標題、說明、日期、published、version 及 UTC updatedAt。保留發布旗標、分享碼、題目與既有回覆。仍為已發布且已結束的問卷，將截止日延至台灣今天或之後，且已達開始日，便可透過原分享連結重新接受填答。未發布問卷須另外發布。

版本過舊、問卷在垃圾桶或操作編號已用於不同請求時回 409。相同 operationId 重送相同內容會取得原結果。資料、版本及操作結果一起提交。

## 複製問卷 API

POST /api/admin/quizzes/{id}/copy 僅限原問卷的現任管理者與 SUPER_ADMIN。JSON 包含 operationId（UUID）。問卷須存在且未移入垃圾桶。

成功回 201，data 包含新問卷 id、sourceQuizId、createdBy、ownerAccount、published（false）、status（DRAFT）、version（0）、新 shareCode 及 UTC createdAt。新問卷的建立者及管理者是登入帳號。原樣複製標題、說明、起訖日期、題目、必填設定及選項。題目和選項沿用原編號並各自產生新 ID，既有回覆保留在原問卷。

新草稿、題目、選項及操作結果在同一交易提交。同一帳號以相同 operationId 複製同一問卷時會回傳原結果。操作編號已用於不同請求，或原問卷在垃圾桶時回 409。

## 草稿問卷新增題目 API

POST /api/admin/quizzes/{id}/questions 僅限具管理資格的現任問卷管理者及 SUPER_ADMIN。請求包含 operationId（UUID）、問卷目前的 version、title、type、required 和 options。required 預設 false。題目接在末尾，選項依輸入順序編號。

type 支援 SINGLE、MULTIPLE、TEXT。選擇題須有 2 至 30 個非空選項，去除前後空白後不可重複。文字題可省略 options 或提供空陣列。題目與選項文字各最多 255 字。每份問卷最多 100 題。

成功回 201，包含題目與選項 ID、順序、更新後的問卷版本及 UTC 更新時間。題目、選項、問卷版本及操作結果一併提交。相同操作重送會回原結果。版本過舊、問卷已發布、已移到垃圾桶或已有填答回 409。

## 草稿問卷編輯題目 API

PUT /api/admin/quizzes/{id}/questions/{questionId} 使用與新增題目相同的 JSON 欄位與驗證規則。僅現任問卷管理者與 SUPER_ADMIN 可修改尚無填答的草稿。成功回 200，包含題目與選項 ID、更新後的版本及 UTC 更新時間。

options 是編輯後的完整選項清單。文字相同的既有選項會保留 ID，依清單順序重新編號。移除的選項會刪除，新文字會建立新選項。題目 ID 和題號保留。改為文字題時須傳空選項或省略 options。

題目與問卷不相符回 404，版本衝突、已有填答或同 operationId 的內容不符回 409。相同內容重送同一次編輯會回原結果。

## 草稿問卷刪除題目 API

DELETE /api/admin/quizzes/{id}/questions/{questionId}?operationId={uuid}&version={version} 僅限現任問卷管理者與 SUPER_ADMIN。只能刪除尚無填答的草稿題目，所屬選項由外鍵一併刪除。其餘題目保留原題號。

成功回 200，包含已刪題目 ID、問卷 ID、更新後的版本及 UTC 更新時間。題目不屬於指定問卷或不存在時回 404。版本衝突、已發布、在垃圾桶、已有填答或重用 operationId 送出不同操作時回 409。相同操作重送會取得原結果。

## 草稿問卷題目排序 API

PUT /api/admin/quizzes/{id}/questions/order 僅限現任問卷管理者與 SUPER_ADMIN。JSON 包含 operationId（UUID）、目前的 version 與 questionIds。例如 questionIds 為 [42, 18, 33] 時，後端按此順序從 1 重新編號。

清單須包含該問卷全部題目（1 至 100 題），每個題目 ID 恰好一次。缺漏、重複或混入其他問卷題目回 400。成功回 200，包含排序後的題目 ID、題號、更新後的版本及 UTC 更新時間。題目及選項 ID 均保留。

已有填答、已發布、在垃圾桶或版本過舊回 409。相同 operationId 重送相同排序回原結果，重用於不同內容或操作回 409。題號、版本與操作紀錄一起提交。

## 問卷發布 API

POST /api/admin/quizzes/{id}/publish 僅限現任問卷管理者（具管理資格）與 SUPER_ADMIN。JSON 包含 operationId（UUID）與目前的 version。

發布時會驗證資料庫中的問卷日期、題目及選項。問卷須有 1 至 100 題，單選與多選須有 2 至 30 個選項，同題選項去除前後空白後不得重複，文字題不得有選項。依台灣日期檢查，截止日不得早於開始日或今天。允許單日問卷與未到開始日的問卷，後者等到開始日才進入作答期間。驗證失敗回 400。

成功回 200，data 包含 id、published（true）、更新後的 version 和 UTC updatedAt。版本衝突、已發布、在垃圾桶或重用 operationId 送出不同操作時回 409。同一帳號以相同 operationId 重送相同請求會取得原結果。發布旗標、版本及操作結果一起提交。

## 問卷取消發布 API

POST /api/admin/quizzes/{id}/unpublish 僅限現任問卷管理者（具管理資格）與 SUPER_ADMIN。JSON 包含 operationId（UUID）與目前的 version。

成功回 200，data 包含 id、published（false）、更新後的 version 和 UTC updatedAt。既有填答和作答明細保留。填答送出 API 會在寫入回覆的同一筆交易中鎖定問卷，再確認發布狀態、開放期間及版本。

版本過舊、問卷未發布、在垃圾桶或重用 operationId 送出不同操作時回 409。同一帳號以相同 operationId 重送相同請求會取得原結果。取消發布、版本及操作結果一起提交。

## 問卷移入垃圾桶 API

POST /api/admin/quizzes/{id}/trash 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。JSON 包含 operationId（UUID）與目前的 version。已發布及未發布的問卷都可移入。

成功回 200，data 包含 id、published（false）、遞增後的 version、移入者 deletedBy、UTC 移入時間 deletedAt 及保留期限 expiresAt（移入時間加 30 天）。移入狀態、取消發布、版本及操作結果一起提交，停止新填答、修改回覆與 CSV 匯出。題目、選項、既有回覆及作答明細保留。到期清除由垃圾桶清理流程處理。

版本過舊、問卷已在垃圾桶或重用 operationId 送出不同操作時回 409。同一帳號重送相同操作取得原結果，版本及保留期限維持第一次操作結果。未登入回 401，權限不足回 403，問卷不存在回 404。

## 垃圾桶問卷還原 API

POST /api/admin/quizzes/{id}/restore 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。JSON 包含 operationId（UUID）與目前的 version。問卷須在垃圾桶內，且自移入時刻起未滿 30 天。

成功回 200，data 包含 id、published（false）、遞增後的 version、原 shareCode 及 UTC updatedAt。問卷回到草稿，清空移入時間及移入者，保留分享碼、題目、選項及既有填答。原分享連結會在重新發布且進入開放期間後重新接受填答。

版本過舊、問卷不在垃圾桶、已滿 30 天或重用 operationId 送出不同操作時回 409。同一帳號重送相同操作會取得原結果。還原、版本更新及操作結果一起提交。未登入回 401，權限不足回 403，問卷不存在回 404。

## 垃圾桶問卷永久刪除 API

POST /api/admin/quizzes/{id}/purge 僅限仍為現任管理者且具有管理資格的原建立者，以及 SUPER_ADMIN。JSON 包含 operationId（UUID）、目前的 version 和 confirmTitle。名稱須與目前的問卷名稱完全相同。

在單一交易內先清除填答及作答明細，再移除問卷、題目、選項及舊操作紀錄。成功回 200，data 只包含 id 及 UTC purgedAt。同一個具管理資格的帳號重送相同操作，可以在問卷已刪除後取得原收據。

名稱不符回 400，版本過舊、問卷不在垃圾桶或同一 operationId 用於不同請求時回 409。未登入回 401，權限不足回 403，找不到問卷及相符收據時回 404。

## 垃圾桶到期自動清除

Web 服務啟動完成時補查，並在每天台灣時間凌晨 3 點執行。問卷移入滿 30 天後會在下一次成功清理時永久移除。每份問卷各自使用一筆交易，鎖定後再確認期限與垃圾桶狀態，沿用手動永久刪除的資料清除順序。單筆失敗回滾，其他到期問卷繼續處理，失敗項目留待下一輪重試。

自動清除會在服務日誌記錄問卷 ID 及執行結果。Gradle 測試預設停用自動排程，可透過測試屬性為指定案例開啟，避免測試啟動時清除既有資料。

## 垃圾桶問卷清單 API

GET /api/admin/quizzes/trash。現任問卷管理者只能查看自己管理的垃圾桶問卷，SUPER_ADMIN 可查看全部。已到期但尚待清除的問卷仍列出。

page 預設 1，每頁固定 10 筆。依移入時間由新到舊排序，同時間依問卷 ID 由大到小。成功回 200，data 包含 items、page、pageSize、totalItems、totalPages。每筆包含問卷 ID、名稱、原建立者、現任管理者、版本、UTC 移入時間 deletedAt 及移入時間加 30 天的 UTC 到期時間 expiresAt。

超過末頁回空清單。未登入回 401，權限不足回 403，頁碼小於 1 或格式錯誤回 400。

## 填答頁讀取問卷 API

GET /api/quizzes 須帶有效的 Bearer JWT。只列出台灣日期在開放期間內、已發布、未進入垃圾桶，且登入者既非原建立者亦非現任管理者的問卷。開始日和截止日均包含在開放期間。

page 預設 1，每頁固定 10 筆。依截止日由近到遠排序，同一天依問卷 ID 由大到小。回傳 items、page、pageSize、totalItems、totalPages。每筆包含 id、title、description、startDate、endDate、shareCode 及 hasSubmitted。已填答問卷仍列出，hasSubmitted 只反映登入者本人的填答紀錄。超過末頁回空清單，無效頁碼回 400。

GET /api/quizzes/{shareCode}/form 使用分享網址或 QR Code 的 share_code，須帶有效的 Bearer JWT。一般會員、管理員與超級管理員皆可讀取符合填答資格的問卷。原建立者與現任管理者回 403，未登入回 401。

問卷須已發布、未移入垃圾桶，且台灣日期介於開始日與截止日之間（含首尾）。找不到分享碼或問卷未開放時一律回 404。

成功回 200，data 包含問卷 ID、標題、說明、開放日期、version、題目及選項。題目與選項依原編號排序，保留資料庫 ID，文字題的 options 為空陣列。問卷版本和題目選項來自同一個資料庫快照。

## 問卷填答送出 API

POST /api/quizzes/{shareCode}/submissions 須帶有效的 Bearer JWT。JSON 包含 operationId（UUID）、填答頁的 version 與 answers。每題最多一個答案物件，須帶 questionId。選擇題用 selectedOptionIds，文字題用 answerText。單選至多選一項，多選不可重複，選項須屬於該題。文字答案最多 2,000 個 Unicode 字元，保留原文，純空白視為未作答。必填題須有答案，選填未答略過。

首次送出成功回 201，data 包含 submissionId、quizId、送出時的問卷 version 及 UTC submittedAt。主檔保存姓名、電話、Email 及依台灣日期計算的年齡快照。主檔、明細與操作紀錄一起提交。資料庫以問卷和帳號的唯一鍵限制一份填答。

未登入回 401，原建立者或現任管理者回 403，問卷未開放或不存在回 404。答案不符規則回 400，版本過舊、已填答或同一操作編號用於不同請求時回 409。具填答資格的帳號重送已成功的相同操作會取得原收據和 201，即使問卷已截止或取消發布。題目與選項的送出順序不影響重送判定。

## 查詢本人填答紀錄 API

GET /api/me/submissions 須帶有效的 Bearer JWT。各角色只能列出自己的跨問卷填答紀錄。問卷取消發布、截止或移入垃圾桶後，仍可查到保留中的紀錄。

page 預設 1，每頁固定 10 筆，依首次送出時間由新到舊排序，同時間依填答紀錄 ID 由大到小。data 包含 items、page、pageSize、totalItems、totalPages。每筆包含 submissionId、quizId、quizTitle、shareCode、UTC submittedAt、UTC updatedAt 和 submissionVersion。可用 shareCode 呼叫下方明細 API。查無紀錄或超過末頁時 items 回空陣列，無效頁碼回 400，未登入回 401。

GET /api/quizzes/{shareCode}/submissions/me 須帶有效的 Bearer JWT。查詢以分享碼及登入帳號定位回覆，所有角色都只會取得自己的填答。未登入回 401，找不到分享碼或本人尚無紀錄時均回 404。

成功回 200，data 包含 submissionId、quizId、UTC 首次送出時間 submittedAt、回覆版本 submissionVersion 和 answers。每筆明細包含 questionId、questionNo、questionTitle、selectedOptionId、selectedOptionText 與 answerText，依題號和選項編號排序。多選每個已選選項各一筆，無明細時回空陣列。版本與答案來自同一資料庫快照。本人紀錄在問卷截止、取消發布或移入垃圾桶後仍可查詢，直至該紀錄被永久刪除。

## 修改本人回覆 API

PUT /api/quizzes/{shareCode}/submissions/me 須帶有效的 Bearer JWT。JSON 包含 operationId（UUID）、填答頁的 version、本人填答紀錄的 submissionVersion 與整份 answers。沿用首次送出的填答資格及答案規則。選填題省略或清空時會移除原答案，必填題須在本次請求中作答。

只更新登入帳號在開放問卷中的原有回覆。成功回 200，data 包含 submissionId、quizId、UTC 首次送出時間 submittedAt、更新後的 submissionVersion 與 UTC updatedAt。首次送出時間與個資快照保留。作答明細、回覆版本和操作紀錄一起提交。

問卷或回覆版本過舊，以及同一操作編號用於不同請求時回 409。查無本人回覆或問卷未開放時回 404。具填答資格的帳號重送已成功的相同操作會取得原結果。

## 問卷統計 API

GET /api/admin/quizzes/{id}/statistics 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。成功回 200，data 包含 quizId、總填答人數 totalRespondents 及 questions。未登入回 401，權限不足回 403，問卷不存在回 404。只要問卷及回覆仍保留，管理者可以查詢歷史統計，包含已截止、取消發布或移入垃圾桶的問卷。

總填答人數依回覆主檔計算。每題回傳實際作答人數 answerCount、選取次數 totalSelections、比例分母 denominator 及 options。單選題以該題作答人數為分母，多選題以該題全部選取次數為分母。選項回傳 voteCount 與 0 至 100 的百分比 percentage，四捨五入至小數兩位。分母為 0 時百分比為 0，零票選項照列。文字題只回作答人數，選項清單為空。題目與選項依原編號排序，所有統計從同一筆資料庫快照讀取。

## 管理端問卷填答紀錄清單 API

GET /api/admin/quizzes/{id}/submissions 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。page 預設 1，每頁固定 10 筆。依首次送出時間由新到舊排序，同時間依填答紀錄 ID 由大到小排序。

成功回 200，data 包含 items、page、pageSize、totalItems、totalPages。每筆包含填答紀錄 ID、帳號、填答時的姓名、UTC 首次送出時間、UTC 最後更新時間和回覆版本。超過末頁時回空清單。查詢範圍與問卷統計一致，問卷與回覆仍保留時可查看歷史紀錄。

未登入回 401，權限不足回 403，問卷不存在回 404，頁碼小於 1 或參數格式錯誤回 400。

## 管理端單筆填答紀錄明細 API

GET /api/admin/quizzes/{id}/submissions/{submissionId} 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。指定問卷不存在，或填答紀錄不存在、屬於其他問卷時回 404。未登入回 401，權限不足回 403，ID 格式錯誤回 400。

成功回 200，data 包含 submissionId、quizId、account、填答當時的 snapshot（姓名、電話、Email、年齡）、UTC 首次送出時間 submittedAt、UTC 最後更新時間 updatedAt、回覆版本 submissionVersion 與 answers。每筆答案包含題目 ID、題號、題目文字和題型，以及所選選項的 ID、文字或文字答案。多選題每個選項各一筆，依題號及選項編號排序。無作答明細時回空陣列，歷史紀錄的可查詢範圍與清單一致。

## 問卷填答紀錄 CSV 匯出 API

GET /api/admin/quizzes/{id}/submissions.csv 僅限具管理資格的現任問卷管理者與 SUPER_ADMIN。匯出只包含指定問卷的填答，一筆回覆一列，依首次送出時間及紀錄 ID 由新到舊排列。問卷沒有填答時只輸出表頭。

下載為 UTF-8 CSV（含 BOM），含填答紀錄 ID、帳號、填答時的姓名與年齡、UTC 首次送出與更新時間、回覆版本，並依題號加入答案欄。每題一欄，多選答案依選項編號用換行分隔，選填未答留空。預設省略電話與 Email 欄位。可能被試算表當成公式的儲存格加上文字前綴。

未登入回 401，權限不足回 403，問卷不存在回 404，垃圾桶內的問卷回 409。問卷截止或取消發布後仍可匯出既有填答。

## 草稿問卷明細 API

GET /api/admin/quizzes/{id} 僅限具有管理資格的現任管理者及 SUPER_ADMIN。回 200 包含問卷主檔、版本、UTC 建立及更新時間，以及依題號和選項順序排列的完整結構。前端遇到版本衝突時，可用此端點重新讀取草稿與版本。

questionsEditable 表示是否仍可變更題目。已有填答的未發布問卷仍可查看，編輯權標為 false。無權限回 403，問卷不存在回 404，已發布或已移到垃圾桶回 409。

## 會員註冊 API

POST /api/register 接收 account、password、name、phone、email、birthDate。出生日期使用 YYYY-MM-DD，不能晚於台灣當日。帳號統一轉成小寫，手機為 09 開頭的 10 位數字。新註冊的密碼須為 8～16 碼，只允許英文字母與數字，兩者至少各一個。

成功回 201，data 包含帳號、MEMBER 角色及 emailVerified=false。帳號或 Email 重複回 409，欄位格式錯誤回 400。註冊會建立待驗證的會員，並嘗試寄出驗證連結。規劃中的 survey_owner 也走同一個註冊流程。

## Email 驗證與重寄

在 Git 忽略的 resend-local.properties 填入 survey.resend.api-key 與 survey.resend.from。寄件者需是 Resend 帳號可用的寄件身分。環境變數可用 SURVEY_RESEND_API_KEY、SURVEY_RESEND_FROM。驗證頁預設以同一部電腦上的 http://127.0.0.1:8080 為入口，對外使用時設 survey.verification.public-base-url 或 SURVEY_PUBLIC_BASE_URL 為實際 HTTPS 來源。

- 註冊後寄出驗證信。回傳的 data.verificationDelivery 為 SENT、FAILED、NOT_CONFIGURED 或 SKIPPED。寄信失敗時帳號仍待驗證。
- 信中的連結會開啟驗證頁。按下確認後，頁面以 JSON 欄位 token 呼叫 POST /api/verify。連結 24 小時內有效，只能使用一次。
- POST /api/resend-verification 接收 account 和 password。只有帳密相符、尚未驗證且未停權的帳號可重寄，每帳號間隔 60 秒。回應一律用相同的 202 訊息。Resend 接受新信後才撤銷舊連結。
- mysqlCheck 會封鎖正式寄信。Email 驗證測試僅連到本機模擬 Resend，使用假金鑰和測試信箱。

## 會員 Email 更換與驗證 API

POST /api/me/email-change 須帶有效的 Bearer JWT，JSON 包含 newEmail。更新目標由登入帳號決定。寄信沿用 Resend，回 202 並在 verificationDelivery 表示 SENT、FAILED 或 NOT_CONFIGURED。申請間隔為 60 秒，過密回 429。與已使用的信箱相同回 409。

新信箱收到的連結沿用信箱驗證頁及 POST /api/verify，效期 24 小時且限使用一次。驗證成功才在同筆交易換成新信箱、標記連結已使用並撤銷舊連結。寄送失敗時保留原信箱及仍有效的舊連結。既有填答快照保留原值。

既有 MySQL 資料庫須先執行 database/add_user_token_change_email.sql，加入 CHANGE_EMAIL 的 Token 用途。

## 忘記密碼與重設密碼 API

- POST /api/forgot-password 接收 JSON 欄位 email。有效格式的申請一般回 202，寄信在背景執行。僅寄往已驗證且未停權帳號目前的信箱，每帳號間隔 60 秒。
- 信中的連結開啟 /reset-password。POST /api/reset-password 接收 token 和 newPassword，密碼沿用註冊的 8 至 16 碼英數混合規則。連結從簽發起 30 分鐘內有效且只能使用一次。
- 成功時更新密碼、撤銷既有登入憑證和其他未使用連結，須以新密碼登入。資料庫沿用 user_token 的 RESET_PASSWORD 用途。


## 登入後修改密碼 API

PATCH /api/me/password 須帶有效的 Bearer JWT，JSON 包含 currentPassword 和 newPassword。只會修改登入帳號的密碼。原密碼不符或新密碼格式不符回 400。新密碼須為 8 至 16 碼英數混合。

成功回 200。密碼、登入版本和未使用的驗證連結在同一筆交易內更新。修改前簽發的 JWT 隨即失效，須以新密碼重新登入。

## 初始化首位超級管理員

在後端本機執行一次。先用一般會員流程註冊並完成信箱驗證，再以具備專題資料庫存取權的本機設定執行：

    java -jar build/libs/dynamic-survey-backend-0.1.0.jar bootstrap-super-admin survey_owner

指令在非 Web 模式執行。當資料庫還沒有 SUPER_ADMIN，且指定帳號是已驗證、未停權的 MEMBER 時，才會一起更新角色、登入版本和異動時間。成功會印出 BOOTSTRAP_RESULT=PROMOTED。已有超級管理員時會回 BOOTSTRAP_RESULT=ALREADY_INITIALIZED 與結束碼 3。升級後請重新登入。
