# MoneBank

Đồ án Android dùng Java/XML/ViewBinding, Firebase Authentication, Firestore và backend FastAPI. Tiền/danh tính phục vụ thử nghiệm; VNPay dự kiến dùng sandbox và ngân hàng phía nhận DemoBank là mô phỏng.

## Trạng thái

Backend kiểm Firebase ID token, hồ sơ/vai trò từ Firestore và có ba endpoint chỉ đọc. Android chính trong `android/`, package `com.example.monebank`, có LoginActivity → `/me` → MainActivity với menu khách hàng/nhân viên. Chỉ hồ sơ ACTIVE và CUSTOMER/OFFICER đúng UID mới được vào shell. Các trang nghiệp vụ hiện là khung có nhãn chưa triển khai; chưa có nghiệp vụ tiền, TOTP/KYC hoặc provider trong ứng dụng. Bài thử Android SDK → Firebase cloud của nền xác thực đã đạt; kết quả kiểm phiên mới và giới hạn xem tài liệu kiểm thử.

## Cấu trúc

| Đường dẫn | Nội dung |
|---|---|
| `android/` | Java/XML/ViewBinding; Login/Main, SessionViewModel, AuthRepository, ApiClient và navigation theo role |
| `backend/main.py` | Entry point FastAPI |
| `backend/routers/` | Endpoint theo nhóm chức năng |
| `backend/database.py` | Khởi tạo Firebase Admin/Firestore |
| `backend/security.py` | Dependency xác thực và phân quyền |
| `backend/schemas.py` | Pydantic response schema; bổ sung request schema khi cần |
| `backend/tests/` | Kiểm thử tự động |
| `docs/` | Kiến trúc, minh chứng kiểm thử và báo cáo khi hoàn thiện |

## Chạy backend

Các lệnh chạy từ thư mục repository MoneBank. Dùng môi trường Python riêng và cài dependency đã pin. Python đã kiểm tra: 3.11.5.

```powershell
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r backend/requirements.txt
```

Tạo .env local theo backend/.env.example, điền project ID và credential hợp lệ. Không commit .env, service account hoặc ID token. Cloud dùng MONEBANK_MODE=cloud, không nhận biến emulator. Firestore database/rules/IAM phải được thiết lập trước; rules trong repo không tự deploy.

```powershell
.venv/Scripts/python.exe -m uvicorn backend.main:app --env-file .env --host 127.0.0.1 --port 8000 --no-access-log
```

GET /health kiểm process sống. GET /me cần Bearer Firebase ID token và users/uid có status ACTIVE, role CUSTOMER hoặc OFFICER. GET /officer/check chỉ cho nhân viên, không sửa dữ liệu. Chưa có endpoint bootstrap/sửa số dư/role.

## Cấp hồ sơ nhân viên bằng lệnh local

Tạo hoặc chọn danh tính Firebase Auth riêng trước; bootstrap chỉ tạo hồ sơ còn thiếu cho UID đó. Chạy trong terminal đã nạp đúng biến môi trường backend, bao gồm ADC riêng nếu dùng cloud. Điền project, UID và email chính xác; hai giá trị xác nhận phải trùng target. Lệnh mặc định chỉ dry-run:

```powershell
python -m backend.seed --mode cloud --project PROJECT_ID --confirm-project PROJECT_ID --uid OFFICER_UID --confirm-uid OFFICER_UID --expected-email officer@example.test
```

Thêm `--apply` sau khi kiểm target. Lệnh không tạo Auth user, không nhận mật khẩu, không reset dữ liệu và không nâng quyền/mở khóa/ghi đè hồ sơ có sẵn. Chạy lại hồ sơ OFFICER/ACTIVE trả ALREADY_PROVISIONED. Credential chỉ đọc sẽ không ghi được; quyền ghi cho thao tác local được quản lý riêng, không cấp qua Android/API. Emulator dùng `--mode emulator`, project `demo-monebank-test` và cả hai host loopback. Không chạy bootstrap cloud để tái tạo bài kiểm thử.

## Build Android

Tải `google-services.json` của app `com.example.monebank` từ Firebase Console vào `android/app/` (được ignore). Đặt SDK path trong `android/local.properties` local. Môi trường đã build: JDK 25.0.2, Gradle 9.5.0, AGP 9.3.3, compile SDK 37. Không tự nâng phiên bản khi dựng lại.

```powershell
cd android
.\gradlew.bat assembleDebug assembleDebugAndroidTest --console=plain
```

Debug chỉ cho HTTP tới loopback và địa chỉ host của Android emulator; release chặn cleartext. Credential Admin chỉ đặt phía backend.

Debug mặc định gọi `http://10.0.2.2:8000`; dùng `-PmonebankApiUrl=https://HOST` khi build để chọn backend HTTPS khác. Release yêu cầu URL đó; thiếu cấu hình sẽ báo không kết nối được và không mở shell. Firebase config/ADC/env vẫn là file local được ignore.

Phiên Firebase có thể được SDK lưu trên thiết bị, nhưng role/profile không lưu để cấp quyền offline. App kiểm lại `/me` khi vào shell, mở lại/foreground và khi token tới hạn. Lỗi mạng có Thử lại/Đăng xuất; 401 đóng phiên, 403 chặn shell. Logout xóa state/navigation và back stack; callback cũ bị bỏ theo generation và UID. Xoay lúc đăng nhập/tải hồ sơ giữ request trong ViewModel/repository.

## Kiểm thử với emulator

Khởi động Firebase Authentication/Firestore emulators bằng firebase.json, project demo-monebank-test. Đặt các biến môi trường trong terminal chạy test:

```powershell
$env:MONEBANK_MODE='emulator'
$env:FIREBASE_PROJECT_ID='demo-monebank-test'
$env:FIREBASE_AUTH_EMULATOR_HOST='127.0.0.1:9099'
$env:FIRESTORE_EMULATOR_HOST='127.0.0.1:8080'
.venv/Scripts/python.exe -m pytest backend/tests/test_access.py -q
```

Fixture chỉ chạy trên emulator có chủ ý, không seed/reset cloud. Prefix demo- là namespace emulator được kiểm để tránh trỏ nhầm cloud.

## Tài liệu cho người đọc bài

- [Kiến trúc và trách nhiệm thành phần](docs/architecture.md).
- [Các trường hợp và kết quả kiểm thử xác thực/phân quyền](docs/test-results/authentication.md).

Sơ đồ nguồn ban đầu: [use case người que](docs/diagrams/use-cases.puml), [kiến trúc](docs/diagrams/architecture.mmd), [class](docs/diagrams/class-diagram.mmd), [ERD](docs/diagrams/database.mmd), [sequence](docs/diagrams/transfer-sequence.mmd). Các sơ đồ phân biệt phần hiện có và dự kiến; phải cập nhật theo source khi triển khai nghiệp vụ.

Các tài liệu này hỗ trợ đọc source và viết phần phân tích/kiểm thử của báo cáo. Báo cáo chính, ảnh chức năng và video được hoàn thiện theo đề; tên test-results không phải mục nộp riêng do đề quy định. Những yêu cầu chưa đáp ứng phải được trình bày rõ, không suy từ test backend rằng toàn bộ app đã hoàn thành.
