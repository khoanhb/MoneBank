# MoneBank

Đồ án Android dùng Java/XML/ViewBinding, Firebase Authentication, Firestore và backend FastAPI. Tiền/danh tính phục vụ thử nghiệm. VNPay sandbox PAY/IPN đã kiểm; QUERYDR bị giới hạn trên tài khoản dev tự đăng ký; ngân hàng phía nhận DemoBank là mô phỏng.

## Trạng thái

Backend kiểm Firebase ID token và hồ sơ/vai trò từ Firestore. Android có LoginActivity → forced token refresh → clientProfiles SDK server-read → shell KH/NV, BankRepository đọc hồ sơ cùng danh sách/chi tiết ba loại tài khoản qua Firestore SDK Source.SERVER, sửa địa chỉ qua API có version/audit, và luồng NV tìm/tạo KH/mở tài khoản qua Admin SDK backend. Tài khoản mới có số duy nhất và số dư 0. KH chưa được duyệt KYC bắt đầu với tài khoản KYC_PENDING. Provisioning khôi phục bằng cùng requestId khi lỗi từng phần. Không đổi Firebase session của NV. KYC có thu thập ảnh, đối chiếu khuôn mặt và NV duyệt/từ chối theo version/audit. Hồ sơ có TOTP status/enroll/activate và khôi phục enrollment đang chờ. Nghiệm thu bằng authenticator riêng và camera thật còn chờ. Engine chuyển nội bộ, savings/cash, dịch vụ tiện ích và DemoBank mô phỏng đã có luồng xác thực/tiền/history, kiểm local/emulator. Không lấy kết quả đó thay nghiệm thu thiết bị riêng hoặc triển khai cloud. Kết quả emulator và giới hạn cloud được ghi riêng trong tài liệu kiểm thử.

Đã thêm Firestore Android SDK và kiểm Rules đọc profile/account/history theo owner trên emulator. Phiên đã đọc clientProfiles bằng SDK từ server sau forced token refresh. Lệnh tiền qua API tin cậy, history whitelist được ghi cùng commit và đọc bằng SDK Source.SERVER. Rules đã triển khai cloud, ba view hồ sơ kiểm thử đã migration và backend ghi view cùng cập nhật hồ sơ. History view và index chưa triển khai. Từ trang chủ, khách hàng mở Trợ lý MoneBank để hỏi bằng tiếng Việt. Trợ lý có thể gợi ý nút mở hóa đơn, nạp điện thoại hoặc lịch sử theo tháng. Khách hàng tự chọn nút và tự thực hiện các bước xác thực trên màn hình dịch vụ.

## Cấu trúc

| Đường dẫn | Nội dung |
|---|---|
| `android/` | Java/XML/ViewBinding. Login/Main, SessionViewModel, AuthRepository, ApiClient và navigation theo role |
| `backend/main.py` | Entry point FastAPI |
| `backend/routers/` | Endpoint theo nhóm chức năng |
| `backend/database.py` | Khởi tạo Firebase Admin/Firestore |
| `backend/security.py` | Dependency xác thực và phân quyền |
| `backend/schemas.py` | Pydantic schemas. Request từ chối trường ngoài whitelist |
| `backend/tests/` | Kiểm thử tự động |
| `docs/` | Kiến trúc, minh chứng kiểm thử và báo cáo khi hoàn thiện |

## Chạy backend

Các lệnh chạy từ thư mục repository MoneBank. Dùng môi trường Python riêng và cài dependency đã pin. Python đã kiểm tra: 3.11.5.

```powershell
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r backend/requirements.txt
```

Tạo .env local theo backend/.env.example, điền project ID và credential hợp lệ. Không commit .env, service account hoặc ID token. Cloud dùng MONEBANK_MODE=cloud, không nhận biến emulator. Firestore database/rules/IAM phải được thiết lập trước. Rules trong repo không tự deploy.

```powershell
.venv/Scripts/python.exe -m uvicorn backend.main:app --env-file .env --host 127.0.0.1 --port 8000 --no-access-log
```

GET /health kiểm process sống. GET /me cần Bearer Firebase ID token và users/uid có status ACTIVE, role CUSTOMER hoặc OFFICER. GET /officer/check chỉ cho nhân viên, không sửa dữ liệu. Không có endpoint bootstrap/sửa số dư/role. API nghiệp vụ dùng prefix `/api/v1`. `/me` và `/officer/check` giữ contract phiên cũ.

Swagger UI có sẵn tại `/docs`, schema tại `/openapi.json` và ReDoc tại `/redoc` trên backend đang chạy. Postman là công cụ kiểm thử tùy chọn. Endpoint hồ sơ, tài khoản và provisioning khai báo response model và lỗi `code/requestId`. Validation không trả lại input nhạy cảm.

Đăng nhập Android dùng SĐT Việt Nam + mật khẩu qua `POST /api/v1/auth/login`. Backend chuẩn hóa SĐT về +84, tra mapping duy nhất trong `loginPhones`, kiểm mật khẩu bằng Firebase Auth rồi cấp custom token cho cùng UID. Firebase vẫn quản lý mật khẩu. Cần cấu hình local `LOGIN_PHONE_INDEX_KEY` ổn định, tối thiểu 32 byte và, khi chạy cloud, `FIREBASE_WEB_API_KEY` đúng project. Credential backend phải có khả năng ký custom token. Không đổi khóa chỉ mục tùy ý sau khi có dữ liệu. Cấu hình hoặc hồ sơ cũ chưa được chuyển đổi sẽ chưa đăng nhập bằng SĐT được.

Quên mật khẩu nhận họ tên, SĐT, loại và số giấy tờ định danh để đối chiếu. Firebase gửi link tới email khôi phục đã lưu, không nhận email đích tùy ý và không reset chỉ nhờ thông tin cá nhân. Response không phân biệt hồ sơ khớp/không khớp. Không dùng Firebase Phone Authentication/SMS cho luồng SĐT + mật khẩu này.

KYC dùng KYC_MODEL_DIR chứa YuNet/SFace đúng checksum và KYC_EVIDENCE_DIR là thư mục riêng tuyệt đối ngoài repository. Model/license và ảnh giữ trong runtime server riêng. Mỗi ảnh JPEG/PNG tối đa 2 MiB. Nộp ảnh đặt PENDING_REVIEW, NV xem bằng chứng rồi quyết định có lý do. Status/view/account/audit được cập nhật nguyên tử khi duyệt. Chi tiết model, bảo vệ ảnh và proof ở [kiến trúc](docs/architecture.md).

Để thử liveness eKYC trên Firebase Emulator, bật `KYC_LIVENESS_REQUIRED=true` ở backend và cài bộ phân tích góc cho Python. Chế độ này dùng camera trước, hai hướng ngẫu nhiên và phiên hết hạn sau 90 giây. Máy chủ kiểm các khung hình và so khớp selfie trước khi đưa hồ sơ vào hàng chờ. Đây là kiểm thử thách chuyển động dành cho môi trường demo.

1. Cài requirements backend như trên. Dùng thư mục package riêng cho MediaPipe để giữ OpenCV headless hiện có. Ví dụ trên PowerShell, chạy bằng Python của môi trường backend sau khi đặt `$posePackages` thành đường dẫn tuyệt đối ngoài repository.

   ```powershell
   python -m pip install --target $posePackages --no-deps mediapipe==0.10.32 absl-py==2.5.1 flatbuffers==25.12.19 sounddevice==0.5.6
   python -m pip install --target $posePackages matplotlib==3.11.2
   $env:PYTHONPATH = $posePackages
   ```

2. Đặt [Face Landmarker float16 v1](https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task) thành `face_landmarker.task` trong `KYC_MODEL_DIR`. Kiểm SHA-256 `64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff`.
3. Chạy backend cùng biến môi trường cấu hình emulator và mở app debug nối đúng backend. Dùng giấy tờ demo và thử trên Android có camera trước. Backend trả trạng thái yêu cầu liveness cho app khi môi trường demo đã bật.

TOTP cần TOTP_ENCRYPTION_KEY ổn định trong env server riêng. Mở Hồ sơ để đăng ký ứng dụng xác thực, nhập mã 6 số và kích hoạt. Khi mất khóa thiết lập đang chờ, tải lại trạng thái rồi chọn tạo lại khóa. Server yêu cầu đăng nhập gần đây và version hiện hành, giữ bộ đếm sai/lockout. Khóa thiết lập chỉ hiển thị lúc enrollment.

## Cấp hồ sơ nhân viên bằng lệnh local

Tạo hoặc chọn danh tính Firebase Auth riêng trước. Bootstrap chỉ tạo hồ sơ còn thiếu cho UID đó. Chạy trong terminal đã nạp đúng biến môi trường backend, bao gồm ADC riêng nếu dùng cloud. Điền project, UID và email chính xác. Hai giá trị xác nhận phải trùng target. Lệnh mặc định chỉ dry-run:

```powershell
python -m backend.seed --mode cloud --project PROJECT_ID --confirm-project PROJECT_ID --uid OFFICER_UID --confirm-uid OFFICER_UID --expected-email officer@example.test
```

Thêm `--apply` sau khi kiểm target. Lệnh không tạo Auth user, không nhận mật khẩu, không reset dữ liệu và không nâng quyền/mở khóa/ghi đè hồ sơ có sẵn. Chạy lại hồ sơ OFFICER/ACTIVE trả ALREADY_PROVISIONED. Credential chỉ đọc sẽ không ghi được. Quyền ghi cho thao tác local được quản lý riêng, không cấp qua Android/API. Emulator dùng `--mode emulator`, project `demo-monebank-test` và cả hai host loopback. Không chạy bootstrap cloud để tái tạo bài kiểm thử.

## Hồ sơ, mở khách hàng và tài khoản

API nghiệp vụ nằm trong `/api/v1`: GET/PATCH me. GET accounts và accounts/{id}. NV có GET/POST officer/customers, PATCH officer/customers/{uid}, POST officer/customers/{uid}/accounts và GET officer/provisioning/{requestId}. KH chỉ đọc tài khoản của mình, chỉ sửa địa chỉ liên hệ. Họ tên, SĐT, ngày sinh, giấy tờ và email khôi phục chỉ đọc. NV sửa địa chỉ cần lý do. Mọi PATCH hồ sơ bắt buộc version. POST provisioning và mở account bắt buộc requestId. Khi timeout phải tra/tiếp tục cùng mã. Chi tiết ở [quy tắc nghiệp vụ](docs/business-rules.md).

Dữ liệu dùng trong các lượt kiểm thử là dữ liệu giả lập, không xác minh căn cước với cơ sở dữ liệu dân cư. Form tạo KH có ngày sinh và số giấy tờ 12 chữ số. API hồ sơ trả số đã che. Home có lời chúc sinh nhật theo ngày Việt Nam khi mở app, ghi nhớ đã hiển thị theo UID/năm. Không gửi SMS hoặc thông báo nền. Login tự ghi nhớ tên/SĐT sau lần đăng nhập thành công, Tài khoản khác và Hỗ trợ. Không có đăng nhập sinh trắc học. Trang chủ KH, Đăng nhập và NV dùng nền tối. Trang chức năng KH dùng nền xanh sáng với màu chữ/icon theo màn.

App có hai bước thông tin KH → loại tài khoản → review/kết quả. Mật khẩu tạm nhập qua kênh bàn giao bảo mật, không lưu DB/audit/log hoặc vùng phục hồi local. User Auth mới được backend tạo disabled, chỉ enable sau profile/account sẵn sàng. Không thay session Firebase của NV. Mỗi account mới có 0 VND. Account của KH đã được duyệt KYC bắt đầu ở ACTIVE, các trường hợp còn lại ở KYC_PENDING. App không có ô sửa balance.

Để tạo opening ledger fixture có kiểm soát, chỉ trên emulator demo-monebank-test, dùng cùng xác nhận target của seed với tùy chọn `--demo-account-id ACCOUNT_ID` (UID/email là KH sở hữu checking rỗng). Mặc định dry-run. `--apply` tạo cố định 1.000.000 VND và capital/entries đối ứng, chạy lại không cộng thêm. Lệnh từ chối cloud và không thay KYC/status.

## Build Android

Tải `google-services.json` của app `com.example.monebank` từ Firebase Console vào `android/app/` (được ignore). Đặt SDK path trong `android/local.properties` local. Môi trường đã build: JDK 25.0.2, Gradle 9.5.0, AGP 9.3.3, compile SDK 37. Không tự nâng phiên bản khi dựng lại.

```powershell
cd android
.\gradlew.bat assembleDebug assembleDebugAndroidTest --console=plain
```

Debug chỉ cho HTTP tới loopback và địa chỉ host của Android emulator. Release chặn cleartext. Credential Admin chỉ đặt phía backend.

Debug mặc định gọi `http://10.0.2.2:8000`. Dùng `-PmonebankApiUrl=https://HOST` khi build để chọn backend HTTPS khác. Release yêu cầu URL đó. Thiếu cấu hình sẽ báo không kết nối được và không mở shell. Firebase config/ADC/env vẫn là file local được ignore.

Phiên Firebase có thể được SDK lưu trên thiết bị, nhưng role/profile không lưu để cấp quyền offline. App buộc refresh token rồi đọc clientProfiles bằng SDK từ server khi vào shell, mở lại/foreground và khi token tới hạn. Lỗi mạng có Thử lại/Đăng xuất. 401 đóng phiên, 403 chặn shell. Logout xóa state/navigation và back stack. Callback cũ bị bỏ theo generation và UID. Xoay lúc đăng nhập/tải hồ sơ giữ request trong ViewModel/repository.

## Kiểm thử với emulator

Khởi động Firebase Authentication/Firestore emulators bằng firebase.json, project demo-monebank-test. Đặt các biến môi trường trong terminal chạy test:

```powershell
$env:MONEBANK_MODE='emulator'
$env:FIREBASE_PROJECT_ID='demo-monebank-test'
$env:FIREBASE_AUTH_EMULATOR_HOST='127.0.0.1:9099'
$env:FIRESTORE_EMULATOR_HOST='127.0.0.1:8080'
.venv/Scripts/python.exe -m pytest backend/tests -q
```

Fixture chỉ chạy trên emulator có chủ ý, không seed/reset cloud. Prefix demo- là namespace emulator được kiểm để tránh trỏ nhầm cloud.

## Tài liệu cho người đọc bài

- [Kiến trúc và trách nhiệm thành phần](docs/architecture.md).
- [Các trường hợp và kết quả kiểm thử xác thực/phân quyền](docs/test-results/authentication.md).
- [Quy tắc hồ sơ, provisioning và tài khoản](docs/business-rules.md).
- [Kiểm thử hồ sơ và mở tài khoản](docs/test-results/banking.md).

Sơ đồ nguồn ban đầu: [use case người que](docs/diagrams/use-cases.puml), [kiến trúc](docs/diagrams/architecture.mmd), [class](docs/diagrams/class-diagram.mmd), [ERD](docs/diagrams/database.mmd), [sequence](docs/diagrams/transfer-sequence.mmd). Các sơ đồ phân biệt phần hiện có và dự kiến. Phải cập nhật theo source khi triển khai nghiệp vụ.

Các tài liệu này hỗ trợ đọc source và viết phần phân tích/kiểm thử của báo cáo. Báo cáo chính, ảnh chức năng và video được hoàn thiện theo đề. Tên test-results không phải mục nộp riêng do đề quy định. Những yêu cầu chưa đáp ứng phải được trình bày rõ, không suy từ test backend rằng toàn bộ app đã hoàn thành.


chuyển tiền và lịch sử local: chuyển nội bộ dùng engine/idempotency hiện có, camera/proof trên màn xác nhận và history SDK theo UID/account/tháng/cursor. History views ghi nguyên tử cùng tiền và chỉ chứa entry account của người xem. Kết quả và giới hạn tại `docs/test-results/banking.md`; nghiệm thu authenticator riêng/camera thật xác thực trên thiết bị thật vẫn chờ người dùng. Chưa commit/push/deploy chuyển tiền và lịch sử.


tiết kiệm, khoản vay và quỹ mô phỏng local: account detail có tiết kiệm mở/tất toán toàn bộ, hợp đồng/lịch vay monthly hoặc14ngày, cash checking mô phỏng qua quỹ hữu hạn; NV công bố policy version/hiệu lực qua API. SDK đọc contract/installment/policy đúng quyền. Quy tắc/cách tính tại docs/business-rules.md, nguồn dữ liệu và quỹ fixture tại docs/architecture.md. Chưa deploy Rules/index/API hoặc migration dữ liệu cloud; không thay nghiệm thu authenticator riêng/camera thật của xác thực trên thiết bị thật.

## Chạy DemoBank mô phỏng

Đặt cùng `DEMOBANK_HMAC_SECRET` riêng ở hai process server (ít nhất32ký tự, không đưa vào Android hoặc chat). `DEMOBANK_DB_PATH` trỏ tới file SQLite local được ignore, thư mục cha đã tồn tại. MoneBank dùng `DEMOBANK_BASE_URL=http://127.0.0.1:8002` khi hai process cùng máy và `DEMOBANK_WORKER_ENABLED=true`; HTTPS dùng cho kết nối ngoài loopback. Không có secret mặc định.

Nạp biến môi trường local trong terminal rồi khởi tạo fixture receiver một lần:

```powershell
.venv/Scripts/python.exe -m backend.demobank seed
.venv/Scripts/python.exe -m uvicorn backend.demobank:app --host 127.0.0.1 --port 8002 --no-access-log
```

Terminal khác chạy MoneBank theo lệnh backend hiện có với cấu hình adapter. `DEMOBANK_DB_PATH` chỉ cần cho process nhận. Fixture account nhận `200000000001` bắt đầu0đ; seed lại không đặt lại số dư. `/health` công khai chỉ báo process/mô phỏng; lookup/receive/query/history đều cần HMAC server. Chưa có migration clearing account/outbox index trên cloud trong phạm vi đã kiểm, không coi source config là đã triển khai.

Android chọn DemoBank ở màn chuyển tiền, lookup account mô phỏng → review/TOTP/proof khi cần → pending/kết quả. Pending làm giảm số dư khả dụng qua khoản giữ; timeout không tự hoàn. Worker xác minh receipt rồi chốt tiền/history, restart sẽ tiếp tục cùng ID. Đây là đối tác mô phỏng; VNPay, ngân hàng thương mại, hai chiều và nhiều đối tác chưa thuộc luồng này. Chi tiết kiểm/giới hạn tại [biên bản tích hợp](docs/test-results/integrations.md).

Để chạy receiver local sau khi đã đặt `DEMOBANK_DB_PATH` (file SQLite riêng trong thư mục đã tạo) và `DEMOBANK_HMAC_SECRET` (ít nhất32ký tự, cùng giá trị ở hai server) trong `.env` riêng:

```powershell
.venv/Scripts/python.exe -m backend.demobank seed --env-file .env
.venv/Scripts/python.exe -m uvicorn backend.demobank:app --env-file .env --host 127.0.0.1 --port 8002 --no-access-log
```

Terminal MoneBank dùng cấu hình `DEMOBANK_BASE_URL=http://127.0.0.1:8002`, cùng secret và `DEMOBANK_WORKER_ENABLED=true`, rồi chạy entry point backend đã hướng dẫn ở trên. Seed lặp giữ nguyên tài khoản/số dư đã có. Không đưa giá trị secret vào lệnh/chat hoặc Android.


Thanh toán phim có adapter VNPay PAY2.1.0 sandbox dùng chung order/xác thực/recovery/history. `VNPAY_TMN_CODE`, `VNPAY_HASH_SECRET`, `VNPAY_RETURN_URL` chỉ ở cấu hình server riêng. Return phải là HTTPS `/api/v1/vnpay/return`; đăng ký HTTPS `/api/v1/vnpay/ipn` cho đúng merchant. Không bật access log chứa query callback. Chỉ endpoint sandbox chính thức được chấp nhận; không dùng tiền/thẻ thật. Return không chốt thanh toán. Đã kiểm checkout/IPN sandbox thật, browser/Back/pending/reopen và Return HTTPS qua guard READY đến kết quả trên API37. Theo phản hồi hỗ trợ VNPay được người dùng cung cấp ngày23/11/2026, tài khoản test tự đăng ký qua link dev không được hỗ trợ API query/refund. thanh toán VNPay giữ giới hạn chưa nghiệm thu QUERYDR với tài khoản hiện tại; phản hồi99 thiếu chữ ký không làm thay đổi trạng thái đơn. Callback tự ký chỉ là bằng chứng adapter; chi tiết và giới hạn tại biên bản tích hợp. Rà Smart OTP ngày30/11 trên API37 đã kiểm PIN → hiện mã chưa cấp quyền thanh toán → bấm gửi mới pending VNPAY, không debit/hold checking hoặc ghi history lặp. Ca này dùng fixture emulator và không gọi provider; không thay bằng chứng checkout/IPN thật trước đó.

VNPAY không trừ/cộng balance MoneBank. Vé không reservation: callback đã xác minh thu tiền nhưng không đủ capacity/suất đã chiếu sẽ ghi đã trả và cần xử lý cấp vé, không tự refund. Đóng browser hoặc hết TTL vẫn giữ pending để tra lại; có đối soát server QUERYDR theo cùng ref, tối thiểu5phút mỗi đơn.


Bản đồ chi nhánh dùng MapLibre Native Java/XML/ViewBinding và OSM online, không cần Google Maps billing. Nguồn tile công cộng best-effort, tuân attribution/User-Agent/cache, không tải offline/bulk. Định tuyến đi bộ qua server với HEIGIT_API_KEY, endpoint foot-walking/shortest hiện hành; key không đưa vào Android. Branches đọc từ Firestore published=true; Rules mới cần được triển khai riêng khi được phép, không tự áp dụng cloud. Bộ POI tham chiếu emulator có 5 điểm chưa xác minh cổng vào, 4 tuyến hợp lệ và 1 điểm chưa có tuyến trong mỗi lượt kiểm ngày 23/11/2026 từ Tôn Đức Thắng và phố đi bộ Nguyễn Huệ; giao diện hiển thị kết quả một phần, không khẳng định gần nhất toàn tập. Xem biên bản tích hợp để phân biệt bằng chứng live, replay và giới hạn thiết bị.
