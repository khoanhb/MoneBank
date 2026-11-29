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
| `MainActivity` / Fragment | Shell ẩn khi kiểm phiên. Menu KH/NV và guard destination. Giữ màn Hồ sơ/KYC ẩn trong lúc kiểm lại cùng phiên sau camera/authenticator, xóa navigation khi bị từ chối hoặc đổi principal |
| `ScreenNavigator` | Allowlist destination theo role server. Không cấp quyền API |
| `backend/main.py` | Tạo FastAPI app, lifespan khởi tạo/đóng tài nguyên, middleware và đăng ký router |
| `backend/routers/` | Nhận HTTP request, gắn dependency quyền, gọi chức năng phù hợp, trả response |
| `backend/config.py` | Kiểm cấu hình và tách cloud với emulator |
| `backend/database.py` | Khởi tạo Firebase Admin/Firestore. Không chứa route hoặc logic số dư |
| `backend/security.py` | Verify token, thời hạn/revoked/disabled, role từ Firestore |
| `backend/services/` | customer_service: whitelist/audit/provisioning. Account_service: reservation/account nguyên tử. Transaction_service: immutable draft/confirm/poll, atomic money/ledger/history views; nghiệm thu emulator chuyển tiền và lịch sử, thiết bị riêng còn chờ |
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

UID lấy từ token đã verify. UID/role client gửi không cấp quyền. Backend đọc role/status từ users/uid mỗi request. Thiếu hồ sơ, hồ sơ khóa hoặc role lạ bị từ chối. Rules trong source cho đọc chọn lọc profile/account/history và chặn mọi mobile write. Rules profile/account đã được phát hành trên cloud. History view/index còn theo luồng giao dịch chưa nghiệm thu. Admin SDK bỏ qua Rules nên vẫn phải kiểm IAM/quyền API.

Role chỉ tồn tại trong state READY sau forced token refresh và clientProfiles SDK server-read hợp lệ. Foreground/reopen phải kiểm lại server. SDK có thể làm mới token hết hạn. Backend 401 đóng phiên, 403 chặn shell, lỗi dịch vụ cho retry/logout. Timer ẩn shell và kiểm lại khi token tới hạn. Disable/revoke/đổi role được phát hiện ở request tiếp theo. Chưa có kênh đẩy thu hồi tức thì.

Generation tăng khi đăng nhập, logout hoặc kiểm phiên mới. Callback token/profile phải khớp generation và UID hiện tại, nên logout/login cùng UID cũng bỏ response cũ. Firebase sign-in được xếp hàng để tác vụ hủy không đổi danh tính lượt tiếp theo. LiveData gắn lifecycle. Request không giữ Activity. Logout bỏ profile, timer và navigation. MainActivity không exported, dùng FLAG_SECURE cho màn đã đăng nhập. Việc giữ state qua cấu hình dựa trên [Android ViewModel](https://developer.android.com/topic/libraries/architecture/viewmodel). Danh tính local vẫn phải được server xác minh theo [Firebase ID token verification](https://firebase.google.com/docs/auth/admin/verify-id-tokens).

Cloud không được nhận biến emulator. Emulator bắt buộc project demo- và host loopback. Anonymous credential chỉ dùng trong emulator. Cloud dùng Application Default Credentials. Không đặt service account trong Android hoặc Git.

Middleware trả Cache-Control: no-store. /health là liveness, không phải readiness DB. `/me` và `/officer/check` giữ URL/contract phiên. API nghiệp vụ dùng `/api/v1`. Mọi lỗi nghiệp vụ có code và requestId an toàn. Validation không echo password/request input.

## Dữ liệu khởi tạo và ngân hàng mô phỏng

`backend/seed.py` bootstrap một hồ sơ OFFICER/ACTIVE cho Auth user đang hoạt động, bằng lệnh local có mode/project/UID xác nhận và email đối chiếu. Mặc định dry-run. Chỉ create hồ sơ thiếu, không update hoặc xóa hồ sơ có sẵn. Không có endpoint cấp role hoặc self-register. Tùy chọn `--demo-account-id` dùng cùng xác nhận target để tạo một opening ledger cố định 1.000.000 VND trên checking rỗng, chỉ trong demo-monebank-test emulator. Có capital đối ứng không owner KH và hai entries cùng transaction. Không bật KYC, không seed/reset cloud.

`demobank.py` là ứng dụng mô phỏng ngân hàng phía nhận. `schema.sql` chỉ định nghĩa SQLite của DemoBank. Firestore MoneBank dùng thiết kế collection và kiểm tra phía server, không dùng SQL schema này. Các file ngân hàng mô phỏng chưa được tạo trong runtime hiện tại.

## Tài liệu và giới hạn

Xem [kiểm thử xác thực và phân quyền](test-results/authentication.md). Tài liệu kiến trúc/kết quả kiểm thử hỗ trợ báo cáo và người đọc source. Tên file/thư mục không phải yêu cầu riêng của đề. Báo cáo chính phải giải thích thiết kế, cách triển khai và chức năng thực có. Chỉ đóng gói phụ lục theo thông báo nộp thực tế.

Firestore cloud Standard `(default)` tại Singapore đã tạo trên Spark, Rules đọc profile/account theo quyền đã được phát hành. Credential backend riêng đã kiểm đọc Auth và Firestore thành công. Bài thử Android cloud đã đạt sau đăng nhập đúng user và xử lý lệch đồng hồ phát hành token 1 giây. Backend cho phép lệch iat/auth_time tối đa 5 giây. Exp vẫn phải lớn hơn thời gian hiện tại, revoked/disabled/project/signature vẫn được kiểm.

Bộ sơ đồ nguồn: [kiến trúc](diagrams/architecture.mmd), [use case](diagrams/use-cases.puml), [class](diagrams/class-diagram.mmd), [ERD](diagrams/database.mmd), [sequence chuyển tiền](diagrams/transfer-sequence.mmd). Các sơ đồ phân biệt source hiện có và thiết kế cần nối. Engine TOTP/tiền và UI transfer có source đang dở. KYC có luồng thu thập/duyệt và TOTP có status/enroll/activate. Trợ lý MoneBank dùng Firebase AI Logic và mở các màn hình nghiệp vụ qua bộ điều hướng. Không dùng sơ đồ hoặc spike thay nghiệm thu đầu cuối.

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
| `clientProfiles/{uid}/history/{transactionId}` | id/transactionId, operationId, kind/type, amountVnd, currency, status, createdAt/completedAt, direction, accountIds, counterpartyName/AccountNumber, sourceAccountNumber/targetAccountNumber, recipientName, memo, feeVnd, simulation, entries chỉ account của UID. Server | Owner ACTIVE get/query trong đúng subcollection. Không collection-group hoặc write |
| `transactions/{id}/entries`, operations, securityFactors, loginPhones, accountNumbers, provisioningRequests, auditEvents, outbox, kycCases, biometricProofs | Nguồn chuẩn và dữ liệu kiểm soát | Private. API lọc theo quyền |

tiết kiệm, khoản vay và quỹ mô phỏng mở get hợp đồng tiết kiệm/vay theo owner của account chuẩn, đúng type và ownerUid của hợp đồng; lịch vay đọc trong subcollection installments. Policies chỉ đọc cho phiên ACTIVE và kind công bố. Mọi write vẫn deny. Bills/order/catalog/branch chưa mở. Rules không che từng field trong một document: nguồn ghi account/history phải tuân thủ whitelist, không nhét secret hoặc entry/balance của đối tác. Profile get còn kiểm hasOnly để view sai schema bị từ chối.

View profile phải được ghi cùng transaction/batch với nguồn `users` khi cập nhật, cho cả KH/NV và các boundary provisioning/recovery. Không mirror toàn DB hoặc đồng bộ bằng Functions. History dùng transactionId ổn định, ghi view cho từng UID tham gia cùng commit tiền/state/ledger. accountIds chỉ chứa account của UID đang xem. Tự chuyển giữa hai account cùng UID dùng một view có direction SELF. chuyển tiền và lịch sử đã ghi view whitelist trong cùng transaction tiền, cùng ID ổn định. API detail/history cũng đọc view này. Không backfill dữ liệu cloud trong lượt chuyển tiền và lịch sử; dữ liệu cũ chưa có view cần migration có target/dry-run riêng.

Query profile dùng document get `Source.SERVER`. Account list bắt buộc `whereEqualTo("ownerUid", uid)`. Rules không lọc hộ query không owner. History dùng subcollection của UID, `array-contains accountIds` khi lọc account, khoảng tháng `[start,end)` đổi từ Asia/Ho_Chi_Minh sang UTC. Order createdAt DESC rồi documentId DESC, limit và `startAfter(snapshot)`. Composite index trong firestore.indexes.json phục vụ accountIds + createdAt + documentId. List toàn history chỉ order theo createdAt/documentId. Không dùng collection-group hoặc đọc ledger thô.

Trước khi dùng SDK trong Repository, thiết lập `MemoryCacheSettings` trước request đầu tiên. Memory cache vẫn có thể giữ dữ liệu UID cũ trong process. Không lấy cache làm quyền. Thiết kế phiên yêu cầu forced token refresh rồi profile `Source.SERVER` trước READY khi reopen/foreground, kiểm UID/generation cho callback, gỡ listener và bỏ dữ liệu khi logout/đổi UID. Luồng phiên này đã được nối trong AuthRepository. `/me` và API reads được giữ khi còn caller. Token refresh không thay recent-login/auth_time của TOTP.

Trợ lý MoneBank dùng Firebase AI Logic Java Futures với Gemini Developer API và gemini-3.5-flash-lite. Ứng dụng gửi câu hỏi tiếng Việt về chức năng ngân hàng và tối đa hai lượt hỏi đáp trước trong cùng phiên. Ảnh định danh, tài khoản và dữ liệu giao dịch nằm ngoài ngữ cảnh gửi đi. Hạn mức miễn phí của model trên project khi kiểm ngày 24/11/2026 là 15 yêu cầu/phút, 500 yêu cầu/ngày và 250.000 token đầu vào/phút. [Danh sách model](https://firebase.google.com/docs/ai-logic/models) và [hạn mức](https://firebase.google.com/docs/ai-logic/quotas).

Bản debug dùng App Check debug. Bản phát hành dùng Play Integrity, còn chờ kiểm chứng thực trên thiết bị và kênh phân phối thực tế. Ứng dụng kiểm App Check trước khi tạo nội dung. Phản hồi JSON chỉ được tạo nút sau khi qua kiểm cấu trúc, hành động và kỳ lịch sử. Khi người dùng bấm nút, ứng dụng đối chiếu lại UID và phiên khách hàng. Hội thoại chỉ lưu trong bộ nhớ và bị xóa khi đăng xuất hoặc đổi người dùng.


## Bản đồ và định tuyến

MapFragment/fragment_map dùng MapLibre Native 13.7.1 OpenGL Java/XML/ViewBinding ở cả debug/release. MapViewModel giữ trạng thái khi cấu hình đổi, bỏ callback theo request/generation/phiên; IntegrationRepository đọc toàn tập branches published=true qua Firestore SDK Source.SERVER. Quyền foreground precise/approximate/denied và GPS off/null/stale được tách rõ. Chỉ lấy vị trí khi bấm, không lưu tọa độ thiết bị vào đĩa. Marker có tên/nguồn/tình trạng cổng trong danh sách, vị trí có sai số và tuyến native. MapView forward lifecycle và lưu camera, prefetchZoomDelta=0, attribution luôn hiện. Rules branches mới chỉ source/emulator, chưa triển khai cloud.

Backend integration_service giữ key HeiGIT/openrouteservice, gọi foot-walking với preference shortest, normalize distance/duration/geometry. Endpoint api.heigit.org/openrouteservice đã trả năm tuyến foot-walking/shortest tại các POI ngân hàng TP.HCM, có distance/duration/geometry và query metadata. Cổng vào/quyền đi qua thực tế và tập chi nhánh của ứng dụng còn cần xác minh. Hai luồng Android gọi máy chủ và dịch vụ định tuyến thật ngày 23/11/2026 đã kiểm với bộ năm điểm quanh Tôn Đức Thắng và Nguyễn Huệ, Hàm Nghi. Mỗi luồng có bốn tuyến hợp lệ, một điểm thiếu tuyến; chưa kết luận gần nhất toàn tập. So đường bộ toàn tập chi nhánh công bố, thiếu tuyến phải báo thiếu dữ liệu. Shortest theo graph/provider không bảo đảm mọi lối đi đang mở ngoài thực địa. Không fallback provider ngầm hoặc dùng Haversine thay tuyến.

MapLibre là renderer, nguồn tile cần cấu hình riêng. Với OSM public raster tiles: HTTPS, attribution luôn thấy, User-Agent nhận diện app, cache theo header hoặc tối thiểu bảy ngày nếu không đọc được header. Không bulk/offline/prefetch. Phải kiểm hành vi SDK thực trước dùng. Không đáp ứng thì chọn nguồn tile phù hợp. Dịch vụ best-effort không SLA, độ đủ dữ liệu Việt Nam cần kiểm tại địa bàn kiểm thử. Xem [MapLibre Android](https://maplibre.org/maplibre-native/android/examples/) và [OSM tile policy](https://operations.osmfoundation.org/policies/tiles/).

Firebase/Auth/Firestore/AI giữ project Spark hiện có. Hướng bản đồ này không phụ thuộc Google billing. Tài nguyên Google cũ chưa được xác nhận đã đóng và không tự thay đổi. HeiGIT chuyển dịch vụ nên cần kiểm base URL trước tích hợp, xem [thông báo provider](https://heigit.org/changes-in-the-openrouteservice-universe/). Key chỉ server/env, không APK/Git. Chỉ gọi route khi thao tác tìm hợp lệ, tránh GPS/render/rotation gọi lặp và kiểm quota hiện hành.

APK debug gom bốn ABI hiện khoảng 64,1MB, riêng native libraries khoảng41,7MB. Bản trước khi thêm SDK khoảng20,2MB. Giữ các ABI trong lượt kiểm khả thi. Ước tính chỉ arm64 khoảng 33,4MB chưa phải bản đã build. Thư viện64bit có ELF alignment16KB và APK qua zipalign16KB. AVD hiện dùng page4KB, chưa nghiệm thu runtime16KB hoặc thiết bị thật.


KycFragment/KycViewModel giữ ảnh tạm và case/version theo cùng principal. Camera dùng FileProvider chỉ chia sẻ thư mục cache chụp ảnh. OpenDocument chỉ đọc URI được chọn, không giữ quyền dài hạn. Rotation giữ state trong ViewModel. Process mới phải tải lại trạng thái server. ProfileViewModel giữ enrollment trong RAM và gỡ secret khỏi UI sau activate hoặc khi factor/version đổi. FLAG_SECURE và chính sách tắt backup của app áp dụng cho các màn này.

kyc_service xử lý ảnh ngoài Firestore transaction, lưu ảnh đã chuẩn hóa vào thư mục riêng trước khi tạo case. Quyết định NV cập nhật case/profile/clientProfiles/account/audit cùng commit. Nếu commit có kết quả không xác định, server giữ file để tránh mất bằng chứng của case đã commit. File không có case tham chiếu không được endpoint cấp quyền truy cập. Cần đối soát file mồ côi khi vận hành server lâu dài.

Model YuNet và SFace được nạp từ KYC_MODEL_DIR, kiểm SHA256 trước khi dùng. Hash YuNet là 8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4. Hash SFace là 0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79. Model/license lưu trong runtime ngoài Git. Thuật toán alignCrop/feature/cosine dùng API OpenCV. [Tài liệu OpenCV](https://docs.opencv.org/4.x/d0/dd4/tutorial_dnn_face.html)

API ảnh dùng JSON base64 có giới hạn streaming, chỉ dùng để truyền HTTP. Dữ liệu ảnh nằm trong file riêng, Firestore giữ case và proof metadata. KYC_EVIDENCE_DIR phải là đường dẫn tuyệt đối ngoài repository. Thiếu storage/model/key trả lỗi dịch vụ để tải lại. Key TOTP cần giữ ổn định ở cấu hình server riêng.


## chuyển tiền và lịch sử local (16/11/2026)

History SDK dùng Source.SERVER, UID/generation guard của phiên, accountIds array-contains, tháng Việt Nam và cursor snapshot kiểm đúng tháng/account. View SELF giữ cả hai entry khi cả hai tài khoản cùng chủ; OUT/IN chỉ giữ entry sở hữu. Không trả owner UID/participantUids của raw ledger. Nguồn account của màn chuyển cũng dùng SDK. Không mở raw transactions/entries hoặc mobile writes trong Rules.

GET operation chuyển AWAITING_AUTH đã quá TTL sang EXPIRED bằng transaction; SUCCEEDED giữ nguyên cho retry. Durable recovery chỉ giữ key/payload/operationId theo UID; không lưu OTP/proof/ảnh. Chụp ảnh proof dùng cùng kiểm JPEG/PNG, kích thước và preview/orientation của KYC. Server ràng buộc UID/operation/payload/KYC version/TTL; proof và counter TOTP được consume cùng commit tiền/history. Khi mất proof trong recreation có thể xác minh ảnh lại cho cùng operation, không tạo lệnh tiền mới.

Môi trường kiểm là demo-monebank-test và Android emulator. Không deploy Rules/index/API hoặc thay dữ liệu cloud. Index cloud và authenticator/camera thiết bị riêng chưa được nghiệm thu bởi kết quả emulator.


## tiết kiệm, khoản vay và quỹ mô phỏng - sản phẩm và quỹ mô phỏng

`account_service.py` giữ hàm lịch/ngày/lãi thuần, publish policy và `product_plan` chỉ đọc/validate/báo giá. `transaction_service.py` dùng chung một confirm cho INTERNAL_TRANSFER, CASH_DEPOSIT, CASH_WITHDRAW, SAVINGS_OPEN và SAVINGS_CLOSE. Không gọi provider hoặc ghi tiền riêng sau commit. Lệnh sản phẩm lưu requestHash cho retry request gốc, payloadHash của payload canonical server đã bổ sung số tiền/đích, cùng quoteHash. Tại confirm đọc lại policy/hợp đồng/account, kiểm số tài khoản và quote; đổi ngày/policy thì REJECTED cần review lại. KYC/TOTP/proof vẫn cùng chốt chuyển tiền và lịch sử, proof trên 10 triệu tính theo tổng tiền thực nhận/chuyển, không tin boolean từ client.

Tiết kiệm dùng account SAVING có sẵn, chưa có hợp đồng, balance/reserved bằng0. Mở từ checking và tạo `savingsContracts/{accountId}` cùng commit debit/credit, account.hasContract, ledger, factor/proof, operation và history. Contract giữ principal/balance, termMonths, openedOn/maturityOn, rateBps/earlyRateBps, policyId/version/effectiveFrom, ACTUAL_365/HALF_UP, monthlyInterest dự kiến và postedInterest riêng. Chưa tái sử dụng một account đã tất toán: mở account mới theo luồng hồ sơ và tài khoản. Không tất toán một phần.

Tất toán trước hạn dùng lãi trước hạn snapshot trên toàn bộ ngày thực gửi; tới/sau đáo hạn dùng lãi kỳ hạn, chặn phát sinh lãi thêm sau maturity. Không nhập lãi vào gốc hàng tháng. Thanh toán gốc từ savings và lãi từ quỹ hữu hạn, credit checking bằng tổng; có thể có3entry. Ledger cân bằng, history chỉ chứa entry account của người xem. Contract đóng và interestPostings theo tháng hạch toán cùng commit. Quỹ lãi thiếu thì không đóng hợp đồng/consume auth/đổi tiền.

Cash chỉ checking; `accounts/demo-cash-vault` là SYSTEM/CASH, `demo-interest-vault` là SYSTEM/INTEREST, owner hệ thống __bank__. Mobile không đọc được fund/capital. `seed.demo_product_funds` chỉ chạy khi settings là emulator/demo-monebank-test, mặc định dry-run, một opening ledger cân bằng cho quỹ cash50triệu/lãi5triệu. ID opening ổn định; không reset hoặc top-up lại. Đây là vốn fixture hữu hạn, không endpoint cộng tiền. Nguồn checking demo dùng opening ledger1triệu có sẵn của hồ sơ và tài khoản.

`policies/savings-<command digest>` là version bất biến; `policies/savings-head` là con trỏ CAS private về mặt lệnh ghi. NV publish qua API, server đọc lại users OFFICER/ACTIVE trong transaction, expectedVersion, requestId/hash và audit. Ngày hiệu lực không trước hôm nay VN, hôm nay có hiệu lực từ server stamp; ngày tương lai bắt đầu0giờ VN. Phiên bản sau không có hiệu lực sớm hơn bản trước. Policy đang hiệu lực được chọn kind/effectiveFrom/version; hợp đồng cũ không đọc ngược rate mới. Hai composite index policies giữ trong source, chưa deploy cloud.

Khoản vay chỉ đọc/import hợp đồng mô phỏng đã chốt trong `loanContracts/{accountId}` và `installments/{sequence}`. Gốc chia đều xuống đồng, dư vào kỳ cuối; lãi trên dư nợ đầu kỳ theo số ngày thực/365, HALF_UP. MONTHLY neo ngày mở, nếu mở cuối tháng thì mọi kỳ cuối tháng; FORTNIGHTLY đúng14ngày. UI hiện dư nợ, kỳ chưa trả gần nhất và toàn bộ lịch. Không có endpoint origination, trả trước hạn, cơ cấu nợ, hoặc dùng loan làm nguồn chuyển/rút.

BankRepository dùng Source.SERVER và guard UID/generation cho contract/policy/installment như account/history. Account list lấy snapshot hợp đồng để hiển thị đúng balance/outstanding, account detail thêm lịch theo sequence (tối đa360kỳ). AccountDetail tái sử dụng TransactionViewModel/recovery/review/Verify/result; Main giữ đúng destination và theme qua CHECKING, shell chỉ hiện khi READY. Policy NV dùng requestId/payload bền vững riêng theo UID, retry response mất cùng command; không xóa state khi commit recovery thất bại. Draft bị từ chối chắc chắn trước tạo operation (400/403/404/422) được giữ thành kết quả local REJECTED, có nút tạo yêu cầu mới; lỗi mạng/503/429 hoặc kết quả chưa biết giữ key cũ để poll/retry.

## Luồng dịch vụ mô phỏng

ServicesFragment → ServiceViewModel → IntegrationRepository đọc bills/catalog/orders qua Firestore Source.SERVER; nguồn checking tiếp tục qua BankRepository. Bills/orders query theo ownerUid, catalog chỉ các bản ghi simulation. Rules cho selective read và cấm mọi mobile write, kể cả state PAID, giá, sold, paymentMethod hoặc tạo order. Không mở raw ledger/quỹ. Request generation của ServiceViewModel và UID/generation guard của AuthRepository loại callback từ phiên cũ; view xóa dữ liệu khi phiên không READY.

Services tái sử dụng TransactionViewModel, durable intent theo UID, review, VerifyTransactionFragment, TOTP/proof, result và recovery hiện có. Payload đầu vào chỉ gồm ID bill/catalog, source checking, phone hoặc quantity và paymentMethod. Draft API trong banking router dùng schema phân biệt kind, cấm extra fields. integration_service.service_plan chỉ đọc/validate và đề xuất writes, không tự commit tiền hoặc gọi nhà cung cấp. Engine thêm số tiền canonical từ server, payloadHash/requestHash/quoteHash rồi tạo operation và order cùng transaction.

Tại confirm, engine đọc lại bill/catalog/order/account và các điều kiện nghiệp vụ trước mọi write; giá/chi tiết quote thay đổi khiến lệnh cũ bị từ chối. Order INTERNAL không chuyển thành VNPAY. Điện/nước pay-once bằng đọc và update bill trong transaction tiền; phim kiểm và update sold trong transaction đó, không có reservation trước OTP. Các writes order/bill/catalog được ghép vào ledger/history/authentication commit duy nhất. Quỹ demo-service-clearing chỉ nhận đối ứng của các khoản thanh toán mô phỏng.

VNPay PAY sandbox có adapter checkout/IPN/QUERYDR trong integration_service và banking router; nghiệm thu thanh toán/IPN thật của luồng ứng dụng còn chờ. Các dịch vụ/rạp vẫn mô phỏng. Rules/API mới chỉ được kiểm local/emulator; không triển khai cloud. Việc kiểm emulator không thay nghiệm thu authenticator riêng và camera thiết bị thật.

## Ranh giới hai hệ thống khi chuyển DemoBank

`backend.demobank` là FastAPI process nhận riêng; `schema.sql` là SQLite accounts/incoming_transfers/entries riêng. Không đọc Firestore hoặc Auth của MoneBank. `DemoBankClient` trong integration_service ký/kiểm HMAC cả hai chiều; secret và URL chỉ config server. Source không có test hook cấp tiền hoặc bỏ qua xác thực. Lookup đích ở draft thực hiện ngoài DB transaction; confirm chỉ dùng intent immutable và đọc lại các điều kiện nguồn chuẩn.

Engine có EXTERNAL_TRANSFER trên cùng operations API. Confirm dùng cùng customer/account/available/TOTP/proof boundary, rồi hold + PENDING_EXTERNAL/outbox/history atomic. Outbox chứa payload người nhận canonical, hash và transferId cùng operation ID, owner/source account, lease token/expiry, attempts/nextAttemptAt. Composite index state/nextAttemptAt giữ trong source; chưa deploy cloud. Mọi read/write outbox, raw transaction và clearing account tiếp tục private trong Rules.

Worker nền của lifespan bật bằng DEMOBANK_WORKER_ENABLED=true khi adapter được cấu hình. Job claim có lease, query trước send và backoff bền. Không network call trong Firestore transaction hoặc retry callback. Settlement chỉ cập nhật khi leaseToken còn đúng và receipt đã xác minh; financial/history/outbox final commit không tách rời. Lease/nextAttemptAt sống qua process restart. Shutdown dừng nhận job mới và đợi job đang chạy trước đóng DB client.

TransferFragment tái sử dụng TransactionViewModel/durable intent, VerifyTransactionFragment và history SDK. Form khóa sau draft và hiện canonical snapshot; pending vẫn giữ intent khi process đóng/mở. Không nhận client tự gửi PAID/SUCCEEDED hoặc tự yêu cầu release khoản giữ. DemoBank CLI seed create-only đọc fixture mô phỏng; không public bootstrap/topup endpoint. Cấu hình/token/SQLite/log nằm ngoài source nộp và không được in secret.


## Thanh toán phim qua VNPay sandbox

Services/ServiceOrder/IntegrationRepository/ServiceViewModel và TransactionViewModel dùng chung draft, review, Verify, recovery theo UID và history. Phương thức INTERNAL/VNPAY nằm trong payloadHash và quote từ server, không đổi bằng retry. Server chốt owner, catalog, suất, quantity, giá, amountVnd và VND. VNPAY xác thực qua cùng KYC/TOTP/proof boundary; commit consume factor/proof, order/operation PENDING_VNPAY và pending transaction/history, không debit/credit/reserve bất kỳ balance MoneBank nào. Checking chỉ liên kết quyền sở hữu và history.

Checkout chỉ sau authorization, server ký HMAC-SHA512 PAY2.1.0, ref cùng operationId, amount nhân100, thời gian GMT+7, TTL15phút. Endpoint provider cố định sandbox; Return HTTPS và nút deep link chỉ mở lại app. App revalidate phiên và đọc server, không nhận kết quả success từ browser. Intent khôi phục tồn tại qua restart; đọc operation chỉ hết hạn AWAITING_AUTH, không hết hạn pending đã xác thực. Checkout quá hạn không ký lượt mới cho cùng đơn; giữ đơn để tra/đối soát.

IPN GET kiểm duplicate query keys, checksum trước đọc order, merchant/ref/immutable binding/amount/currency/status/transaction number/pay date/order info. PAY không bắt buộc trả CurrCode: currency phải VND trong checkout đã ký và order; extension có giá trị khác bị từ chối. Return không gọi settlement. ACK00/02 kết thúc retry; lỗi binding/chữ ký/amount/trạng thái hoặc commit không rõ trả01/97/04/99 tương ứng. QUERYDR có endpoint owner POST riêng, throttle ít nhất5phút mỗi đơn, network ngoài transaction, kiểm HMAC của response theo checksum QUERYDR riêng trước cùng settlement.

Không reservation cho phim: INTERNAL kiểm/update sold cùng money commit; VNPAY chưa bán vé ở authorization. Khi payment success đã xác minh, transaction đọc lại catalog/capacity/suất, cập nhật sold/order PAID/fulfillment/operation/transaction/history cùng commit. Nếu hết vé, suất đã chiếu/đổi hoặc catalog thiếu, vẫn PAID nhưng fulfillment REVIEW_REQUIRED và operation/history PAID_REVIEW. Không tự refund. Callback trễ không bị bỏ vì TTL; duplicate không cấp vé/history lần hai. Lỗi DB/history rollback toàn bộ, IPN99 giữ quyền retry; đối soát lại cùng ref phục hồi. Trạng thái02 xác minh PAYMENT_FAILED khác với local timeout; success xác minh đến sau vẫn ghi PAID cho đơn cũ. Trạng thái chưa hoàn tất/đảo/nghi ngờ giữ pending để xử lý.


API POST /api/v1/integrations/walking nhận longitude/latitude hữu hạn, từ chối trường ngoài schema, kiểm Firebase principal. Server đọc toàn bộ tập published từ Firestore, không nhận danh sách branch/preference từ client hoặc cắt top-k. Tập rỗng, schema sai hoặc trên 20 điểm được từ chối rõ. Mỗi đích được gọi foot-walking/shortest qua endpoint HeiGIT hiện hành, radiuses 20 m, không retry tự động. Request metadata phải khớp origin/đích/profile/preference; LineString, khoảng cách/thời gian hữu hạn dương và snap tối đa 20 m mới được nhận. Khoảng cách xếp hạng chỉ lấy từ provider; phép chiếu phẳng cục bộ chỉ kiểm snap. Thiếu tuyến, metadata hoặc cổng vào chưa xác minh trả PARTIAL với nearestBranchId=null; candidate chỉ là tuyến tham khảo. Không nối đường thẳng thay tuyến.

Server giữ cache kết quả trong RAM tối đa 5 phút (partial 60 giây), khóa in-flight/cooldown 60 giây theo UID, ngân sách tối đa 100 lượt/ngày/process và tối đa 11 giây cho tập so sánh. Client không gọi theo GPS/render/rotation; đổi quyền hoặc fix cũ sẽ bỏ tuyến. Request đã gửi có thể hoàn tất ở server nhưng callback cũ không được cập nhật UI. Không có retry/failover ngầm. Giới hạn trong RAM mất khi process server khởi động lại; quota provider vẫn là ràng buộc ngoài. Key HEIGIT_API_KEY chỉ ở env server, không APK. OSM HTTPS, User-Agent MoneBank, native resource cache giữ Cache-Control/Expires/validators; không thêm disk cache phụ hoặc bulk/offline.

Schema branches: name, coordinates=[longitude,latitude], published, entranceVerified, source, version, simulation. Tập fixtures gồm 5 POI ngân hàng công khai OSM tại TP.HCM, entranceVerified=false; không đại diện các chi nhánh MoneBank có thật. Hàm seed create-only bị giới hạn vào emulator demo, không công bố cloud. Kiểm trực tuyến mới có 3/5 tuyến qua snap 20 m; hai đích NO_ROUTE. Chưa nghiệm thu cổng vào/quyền đi bộ thực tế hay tối ưu tuyệt đối ngoài hiện trường.
