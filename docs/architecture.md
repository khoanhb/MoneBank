# Kiến trúc MoneBank

MoneBank dùng Android Java/XML/ViewBinding, package `com.example.monebank`, Firebase Authentication và Firestore. Luồng ứng dụng hiện tại vẫn là LoginActivity → forced token refresh → clientProfiles SDK server-read → MainActivity, với navigation guard theo vai trò. Home, chi tiết account và hồ sơ đọc qua BankRepository bằng Firestore SDK Source.SERVER. NV tìm/tạo/sửa KH, mở account và tra provisioning vẫn dùng API Admin. SDK Firestore và Firebase AI Logic đã được thêm làm nền cho chuyển đổi. Phiên đã nối SDK và ba view hồ sơ kiểm thử đã có trên cloud. Luồng chuyển tiền/lịch sử đang dở vẫn còn caller API.

Thiết kế đích: View → ViewModel → Repository → Auth/Firestore SDK cho phiên và dữ liệu đọc an toàn, AI Logic Java cho hỏi đáp. API giữ lệnh quản trị/định danh, tiền, TOTP/KYC, VNPay/DemoBank và routing có secret. SDK không ghi số dư và không thay kiểm quyền của backend Admin.

## Thành phần và trách nhiệm

| Thành phần | Trách nhiệm |
|---|---|
| `AuthRepository` | Phiên dùng chung trong process, Firebase sign-in/token, clientProfiles SDK server-read, kiểm UID/generation/thời hạn. State không chứa password/token |
| `SessionViewModel` | LiveData và thao tác signIn/resume/signOut. Không giữ View/Activity |
| `ApiClient` | HTTP ngoài main thread, Bearer, timeout, no-cache/no-redirect và kiểm contract `/me`. Không log token/body |
| `LoginActivity` | SĐT/password, ghi nhớ tên/SĐT, email reset/Hỗ trợ. Chuyển shell khi READY, không lưu password |
| `MainActivity` / Fragment | Shell ẩn khi kiểm phiên. Menu KH/NV, guard destination và xóa navigation khi quyền chưa hợp lệ |
| `ScreenNavigator` | Allowlist destination theo role server. Không cấp quyền API |
| `backend/main.py` | Tạo FastAPI app, lifespan khởi tạo/đóng tài nguyên, middleware và đăng ký router |
| `backend/routers/` | Nhận HTTP request, gắn dependency quyền, gọi chức năng phù hợp, trả response |
| `backend/config.py` | Kiểm cấu hình và tách cloud với emulator |
| `backend/database.py` | Khởi tạo Firebase Admin/Firestore. Không chứa route hoặc logic số dư |
| `backend/security.py` | Verify token, thời hạn/revoked/disabled, role từ Firestore |
| `backend/services/` | customer_service: whitelist/audit/provisioning. Account_service: reservation/account nguyên tử. Transaction_service: draft/confirm/history còn dở, chưa nghiệm thu tiền đầu cuối |
| `backend/schemas.py` | Pydantic response phiên và request hồ sơ/mở tài khoản, extra=forbid. Không echo input nhạy cảm khi lỗi validation |

Router health/users/officers/banking gắn dependency principal/officer trước khi gọi service. BankRepository dùng FirebaseApp của AuthRepository để SDK và API cùng principal. SDK chỉ đọc server với owner query, kiểm metadata, whitelist profile, kiểu integer và owner account. Generation/UID guard loại callback cũ, kể cả background rồi đăng nhập lại cùng UID. Account/ProfileViewModel xóa dữ liệu khi phiên đổi trạng thái và gỡ observer khi bị hủy. PATCH địa chỉ giữ version/audit, sau thành công đọc lại view bằng SDK. Conflict yêu cầu tải lại trước khi sửa tiếp. Chỉ refresh một lần khi API nghiệp vụ trả 401. Account/Profile/OfficerViewModel giữ state và request ngoài View. OfficerViewModel giữ requestId/payload không mật khẩu trong state và vùng lưu riêng theo UID để khôi phục cấu hình/process. Sau mở lại phải kiểm server trước khi tiếp tục. Fragment không tự tạo Firebase user.

```mermaid
flowchart LR
    Client[Android hoặc HTTP client] --> Token[Firebase ID token]
    Token --> Router[FastAPI routers]
    Router --> Verify[Kiểm token và trạng thái Auth]
    Verify --> DB[Firestore users/uid]
    DB --> Role[ACTIVE và CUSTOMER hoặc OFFICER]
    Client --> Rules[Mobile SDK: ACTIVE và owner]
    Rules --> Views[clientProfiles / accounts]
```

## Xác thực và dữ liệu

Đăng nhập SĐT + mật khẩu qua backend tra chỉ mục `loginPhones` duy nhất, kiểm mật khẩu bằng Firebase Auth REST rồi trả custom token cho cùng UID. Android đổi custom token lấy phiên Firebase, buộc refresh token rồi đọc clientProfiles từ server trước READY. Rules/view phiên đã triển khai và SDK cloud đã được kiểm trên API37. Luồng UI phiên cloud API37 đã đạt sau sửa khôi phục navigation, hồi quy API33 đạt. `/me` giữ tương thích cho caller cũ. Chỉ mục HMAC dùng khóa server riêng. Firebase tiếp tục lưu và kiểm mật khẩu. Khôi phục đối chiếu hồ sơ đăng ký rồi gửi Firebase password-reset link tới email đã đăng ký. Luồng này không dùng Phone Authentication. Các hồ sơ cũ cần migration có kiểm target. Không tự tạo danh tính thay thế.

UID lấy từ token đã verify. UID/role client gửi không cấp quyền. Backend đọc role/status từ users/uid mỗi request. Thiếu hồ sơ, hồ sơ khóa hoặc role lạ bị từ chối. Rules trong source cho đọc chọn lọc profile/account/history và chặn mọi mobile write. Chưa triển khai Rules này lên cloud. Admin SDK bỏ qua Rules nên vẫn phải kiểm IAM/quyền API.

Role chỉ tồn tại trong state READY sau forced token refresh và clientProfiles SDK server-read hợp lệ. Foreground/reopen phải kiểm lại server. SDK có thể làm mới token hết hạn. Backend 401 đóng phiên, 403 chặn shell, lỗi dịch vụ cho retry/logout. Timer ẩn shell và kiểm lại khi token tới hạn. Disable/revoke/đổi role được phát hiện ở request tiếp theo. Chưa có kênh đẩy thu hồi tức thì.

Generation tăng khi đăng nhập, logout hoặc kiểm phiên mới. Callback token/profile phải khớp generation và UID hiện tại, nên logout/login cùng UID cũng bỏ response cũ. Firebase sign-in được xếp hàng để tác vụ hủy không đổi danh tính lượt tiếp theo. LiveData gắn lifecycle. Request không giữ Activity. Logout bỏ profile, timer và navigation. MainActivity không exported, dùng FLAG_SECURE cho màn đã đăng nhập. Việc giữ state qua cấu hình dựa trên [Android ViewModel](https://developer.android.com/topic/libraries/architecture/viewmodel). Danh tính local vẫn phải được server xác minh theo [Firebase ID token verification](https://firebase.google.com/docs/auth/admin/verify-id-tokens).

Cloud không được nhận biến emulator. Emulator bắt buộc project demo- và host loopback. Anonymous credential chỉ dùng trong emulator. Cloud dùng Application Default Credentials. Không đặt service account trong Android hoặc Git.

Middleware trả Cache-Control: no-store. /health là liveness, không phải readiness DB. `/me` và `/officer/check` giữ URL/contract phiên. API nghiệp vụ dùng `/api/v1`. Mọi lỗi nghiệp vụ có code và requestId an toàn. Validation không echo password/request input.

## Dữ liệu khởi tạo và ngân hàng mô phỏng

`backend/seed.py` bootstrap một hồ sơ OFFICER/ACTIVE cho Auth user đang hoạt động, bằng lệnh local có mode/project/UID xác nhận và email đối chiếu. Mặc định dry-run. Chỉ create hồ sơ thiếu, không update hoặc xóa hồ sơ có sẵn. Không có endpoint cấp role hoặc self-register. Tùy chọn `--demo-account-id` dùng cùng xác nhận target để tạo một opening ledger cố định 1.000.000 VND trên checking rỗng, chỉ trong demo-monebank-test emulator. Có capital đối ứng không owner KH và hai entries cùng transaction. Không bật KYC, không seed/reset cloud.

`demobank.py` là ứng dụng mô phỏng ngân hàng phía nhận. `schema.sql` chỉ định nghĩa SQLite của DemoBank. Firestore MoneBank dùng thiết kế collection và kiểm tra phía server, không dùng SQL schema này. Các file ngân hàng mô phỏng chưa được tạo trong runtime hiện tại.

## Tài liệu và giới hạn

Xem [kiểm thử xác thực và phân quyền](test-results/authentication.md). Tài liệu kiến trúc/kết quả kiểm thử hỗ trợ báo cáo và người đọc source. Tên file/thư mục không phải yêu cầu riêng của đề. Báo cáo chính phải giải thích thiết kế, cách triển khai và chức năng thực có. Chỉ đóng gói phụ lục theo thông báo nộp thực tế.

Firestore cloud Standard `(default)` tại Singapore đã tạo trên Spark, deny-all rules hiện trên Console. Credential backend riêng đã kiểm đọc Auth và Firestore thành công. Bài thử Android cloud đã đạt sau đăng nhập đúng user và xử lý lệch đồng hồ phát hành token 1 giây. Backend cho phép lệch iat/auth_time tối đa 5 giây. Exp vẫn phải lớn hơn thời gian hiện tại, revoked/disabled/project/signature vẫn được kiểm.

Bộ sơ đồ nguồn: [kiến trúc](diagrams/architecture.mmd), [use case](diagrams/use-cases.puml), [class](diagrams/class-diagram.mmd), [ERD](diagrams/database.mmd), [sequence chuyển tiền](diagrams/transfer-sequence.mmd). Các sơ đồ phân biệt source hiện có và thiết kế cần nối. Engine TOTP/tiền và UI transfer có source đang dở. KYC/provider/map/chat chưa thành luồng ứng dụng. Không dùng sơ đồ hoặc spike thay nghiệm thu đầu cuối.

Android tắt backup bằng allowBackup=false/fullBackupContent=false. Với Android12 trở lên, data_extraction_rules loại trừ các miền file, database, SharedPreferences, external và device-protected storage khỏi cloud backup, chuyển máy và luồng cross-platform được khai báo. Chính sách nhằm tránh sao chép phiên đăng nhập và dữ liệu khôi phục giao dịch sang thiết bị khác. Xem [quy tắc backup Android](https://developer.android.com/identity/data/autobackup).

Nền toàn màn hình do Window tô theo vai trò/đích điều hướng. Các root layout trong suốt để tránh vẽ lặp. ContextThemeWrapper vẫn quyết định màu chữ/component theo cùng palette. Dialog xem lại dùng background theo palette và giữ shape của Material, thay cho lớp nền riêng trên nội dung.

## Căn cứ kỹ thuật

Việc tách endpoint dựa trên [APIRouter của FastAPI](https://fastapi.tiangolo.com/tutorial/bigger-applications/). Schema trả về dựa trên [response_model](https://fastapi.tiangolo.com/tutorial/response-model/) và [Pydantic BaseModel](https://docs.pydantic.dev/latest/concepts/models/). Tên main.py/schemas.py là lựa chọn tổ chức của project, không phải tên file bắt buộc của framework. Kết nối backend dùng [Firebase Admin SDK](https://firebase.google.com/docs/admin/setup). Server SDK bỏ qua [Security Rules](https://firebase.google.com/docs/firestore/security/get-started) nên kiểm quyền backend vẫn cần thiết.

## Provisioning và ranh giới dữ liệu

Auth và Firestore không chia sẻ transaction. Request server lưu desiredUid/accountId trước khi tạo Auth disabled. Firestore transaction tạo profile PROVISIONING, account KYC_PENDING/balance 0 và số TK duy nhất. Sau đó Admin enable Auth, cuối cùng transaction đổi profile ACTIVE và request DONE kèm audit. Nếu enable xong mà bước cuối lỗi, identity có thể login Firebase nhưng API vẫn từ chối profile chưa ACTIVE. Retry đọc cùng request, không xóa user tồn tại, không đặt lại password. Xem [quy tắc và trạng thái](business-rules.md).

Query API hiện dùng: accounts.ownerUid == uid, users.email == email hoặc users.phone == phone (tìm KH giới hạn 20). Hồ sơ phiên cũ thiếu email dùng exact Admin Auth lookup rồi get users/uid. Index composite transactions của engine được giữ. Index history mới chỉ là cấu hình source, chưa triển khai cloud. Emulator không kiểm bắt buộc index như cloud và không chứng minh quyền IAM.

## Hợp đồng dữ liệu đọc bằng SDK

| Đường dẫn | Trường được phép/nguồn ghi | Quyền mobile |
|---|---|---|
| `users/{uid}` | Identity, role/status/KYC và số định danh thô. Server | Private, kể cả owner |
| `clientProfiles/{uid}` | uid, role, status, displayName, phone, email, dateOfBirth, identityType, identityNumberMasked, contactAddress, version, kycStatus. Server whitelist | Chỉ owner get. Users phải ACTIVE/role CUSTOMER hoặc OFFICER. UID/role/status view phải khớp. Không list/write |
| `accounts/{accountId}` | ownerUid, accountNumber, type, status, currency, balanceVnd, reservedVnd, createdAt. Server | Owner get/query, kể cả account KYC_PENDING để xem thông tin. Không write hoặc quyền giao dịch offline |
| `clientProfiles/{uid}/history/{transactionId}` | transactionId, type, amountVnd, status, createdAt, direction, accountIds, counterpartyName, counterpartyAccountNumber, memo. Server | Owner ACTIVE get/query trong đúng subcollection. Không collection-group hoặc write |
| `transactions/{id}/entries`, operations, securityFactors, loginPhones, accountNumbers, provisioningRequests, auditEvents, outbox, kycCases, biometricProofs | Nguồn chuẩn và dữ liệu kiểm soát | Private. API lọc theo quyền |

Các collection hợp đồng/policy/bill/order/catalog/branch vẫn deny trong Rules hiện tại. Chỉ mở khi có chức năng, schema và test tương ứng. Rules không che từng field trong một document: nguồn ghi account/history phải tuân thủ whitelist, không nhét secret hoặc entry/balance của đối tác. Profile get còn kiểm hasOnly để view sai schema bị từ chối.

View profile phải được ghi cùng transaction/batch với nguồn `users` khi cập nhật, cho cả KH/NV và các boundary provisioning/recovery. Không mirror toàn DB hoặc đồng bộ bằng Functions. History dùng transactionId ổn định, ghi view cho từng UID tham gia cùng commit tiền/state/ledger. accountIds chỉ chứa account của UID đang xem. Tự chuyển giữa hai account cùng UID dùng một view có direction SELF. View chưa được server hiện tại tạo: cần migration có target/dry-run và test riêng, không tự sửa dữ liệu cloud.

Query profile dùng document get `Source.SERVER`. Account list bắt buộc `whereEqualTo("ownerUid", uid)`. Rules không lọc hộ query không owner. History dùng subcollection của UID, `array-contains accountIds` khi lọc account, khoảng tháng `[start,end)` đổi từ Asia/Ho_Chi_Minh sang UTC. Order createdAt DESC rồi documentId DESC, limit và `startAfter(snapshot)`. Composite index trong firestore.indexes.json phục vụ accountIds + createdAt + documentId. List toàn history chỉ order theo createdAt/documentId. Không dùng collection-group hoặc đọc ledger thô.

Trước khi dùng SDK trong Repository, thiết lập `MemoryCacheSettings` trước request đầu tiên. Memory cache vẫn có thể giữ dữ liệu UID cũ trong process. Không lấy cache làm quyền. Thiết kế phiên yêu cầu forced token refresh rồi profile `Source.SERVER` trước READY khi reopen/foreground, kiểm UID/generation cho callback, gỡ listener và bỏ dữ liệu khi logout/đổi UID. Luồng phiên này đã được nối trong AuthRepository. `/me` và API reads được giữ khi còn caller. Token refresh không thay recent-login/auth_time của TOTP.

Firebase AI Logic Java/Futures đã thử Gemini Developer API trên Spark: App Check debug token hợp lệ, gemini-3.5-flash-lite trả lời tiếng Việt trong3,489giây. Đây là thử nền một prompt, chưa có ChatRepository/UI/schema action. Model được chọn sau khi gemini-3.8-flash báo high demand. Không đổi backend/provider/key hoặc billing. Quota free tier của model3.5 tại thời điểm kiểm:15request/phút,500request/ngày,250.000input token/phút. Input token/ngày hiển thị Unlimited nhưng vẫn chịu giới hạn request/phút/ngày. Không dùng các dòng Paid Tier/Batch cho Spark. Quota có thể thay đổi và một request thành công không bảo đảm độ trễ/khả dụng. Xem [models](https://firebase.google.com/docs/ai-logic/models), [quota](https://firebase.google.com/docs/ai-logic/quotas).

App Check debug chỉ đóng gói ở variant debug và khởi tạo trong instrumentation để thử emulator, không đóng gói vào release. Release cần provider production và kiểm attestation theo kênh phân phối thực tế. App Check xác minh app, không thay phiên người dùng/quyền ngân hàng. Chatbot sau này vẫn cần guard phiên, context theo UID và action allowlist. Không tự tạo giao dịch. Request thử có timeout SDK30giây, future40giây và cancellation, không block main thread của ứng dụng.


## Bản đồ và định tuyến dự kiến

MapLibre Native Android MapView trong MapFragment là hướng hiển thị, dùng dữ liệu OpenStreetMap. MapViewModel/IntegrationRepository quản lý state theo lifecycle/phiên. SDK13.7.1 OpenGL đã được thêm riêng cho debug để kiểm khả thi. MapFragment/MapViewModel/IntegrationRepository chưa được nối thành luồng bản đồ của ứng dụng. Branches chỉ đọc bằng SDK sau schema/Rules phù hợp. Không WebView, wrapper riêng hoặc Google Maps/Routes.

Backend integration_service giữ key HeiGIT/openrouteservice, gọi foot-walking với preference shortest, normalize distance/duration/geometry. Endpoint api.heigit.org/openrouteservice đã trả năm tuyến foot-walking/shortest tại các POI ngân hàng TP.HCM, có distance/duration/geometry và query metadata. Cổng vào/quyền đi qua thực tế và tập chi nhánh của ứng dụng còn cần xác minh. Kết quả kỹ thuật chưa thay nghiệm thu luồng mới. So đường bộ toàn tập chi nhánh công bố, thiếu tuyến phải báo thiếu dữ liệu. Shortest theo graph/provider không bảo đảm mọi lối đi đang mở ngoài thực địa. Không fallback provider ngầm hoặc dùng Haversine thay tuyến.

MapLibre là renderer, nguồn tile cần cấu hình riêng. Với OSM public raster tiles: HTTPS, attribution luôn thấy, User-Agent nhận diện app, cache theo header hoặc tối thiểu bảy ngày nếu không đọc được header. Không bulk/offline/prefetch. Phải kiểm hành vi SDK thực trước dùng. Không đáp ứng thì chọn nguồn tile phù hợp. Dịch vụ best-effort không SLA, độ đủ dữ liệu Việt Nam cần kiểm tại địa bàn kiểm thử. Xem [MapLibre Android](https://maplibre.org/maplibre-native/android/examples/) và [OSM tile policy](https://operations.osmfoundation.org/policies/tiles/).

Firebase/Auth/Firestore/AI giữ project Spark hiện có. Hướng bản đồ này không phụ thuộc Google billing. Tài nguyên Google cũ chưa được xác nhận đã đóng và không tự thay đổi. HeiGIT chuyển dịch vụ nên cần kiểm base URL trước tích hợp, xem [thông báo provider](https://heigit.org/changes-in-the-openrouteservice-universe/). Key chỉ server/env, không APK/Git. Chỉ gọi route khi thao tác tìm hợp lệ, tránh GPS/render/rotation gọi lặp và kiểm quota hiện hành.

APK debug gom bốn ABI hiện khoảng 64,1MB, riêng native libraries khoảng41,7MB. Bản trước khi thêm SDK khoảng20,2MB. Giữ các ABI trong lượt kiểm khả thi. Ước tính chỉ arm64 khoảng 33,4MB chưa phải bản đã build. Thư viện64bit có ELF alignment16KB và APK qua zipalign16KB. AVD hiện dùng page4KB, chưa nghiệm thu runtime16KB hoặc thiết bị thật.
