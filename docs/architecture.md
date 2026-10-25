# Kiến trúc MoneBank

MoneBank dùng Android Java/XML/ViewBinding, Firebase Authentication và backend FastAPI truy cập Firestore. Android chính ở `android/`, package `com.example.monebank`, có LoginActivity → `/me` → MainActivity và một navigation graph có guard theo role. Trang chủ/dịch vụ/lịch sử/công việc là shell có nhãn chưa triển khai nghiệp vụ; hồ sơ hiển thị danh tính phiên server. Project tập giữ riêng ngoài source nộp.

## Thành phần và trách nhiệm

| Thành phần | Trách nhiệm |
|---|---|
| `AuthRepository` | Phiên dùng chung trong process, Firebase sign-in/token, `/me`, kiểm UID/generation/thời hạn; state không chứa password/token |
| `SessionViewModel` | LiveData và thao tác signIn/resume/signOut; không giữ View/Activity |
| `ApiClient` | HTTP ngoài main thread, Bearer, timeout, no-cache/no-redirect và kiểm contract `/me`; không log token/body |
| `LoginActivity` | Validation email/password, giữ nguyên password; render loading/error/retry và chuyển shell khi READY |
| `MainActivity` / Fragment | Shell ẩn khi kiểm phiên; menu KH/NV, guard destination và xóa navigation khi quyền chưa hợp lệ |
| `ScreenNavigator` | Allowlist destination theo role server; không cấp quyền API |
| `backend/main.py` | Tạo FastAPI app, lifespan khởi tạo/đóng tài nguyên, middleware và đăng ký router |
| `backend/routers/` | Nhận HTTP request, gắn dependency quyền, gọi chức năng phù hợp, trả response |
| `backend/config.py` | Kiểm cấu hình và tách cloud với emulator |
| `backend/database.py` | Khởi tạo Firebase Admin/Firestore; không chứa route hoặc logic số dư |
| `backend/security.py` | Verify token, thời hạn/revoked/disabled, role từ Firestore |
| `backend/services/` | Vị trí dự kiến cho nghiệp vụ hồ sơ, tài khoản, giao dịch, KYC và tích hợp |
| `backend/schemas.py` | Pydantic response schema cho health, phiên đăng nhập và kiểm quyền nhân viên; bổ sung request schema khi có nghiệp vụ ghi |

Hiện tạo router health, users và officers vì đã có endpoint tương ứng. Các router/service khác chỉ được tạo khi chức năng cần đến, không sinh file trống.

```mermaid
flowchart LR
    Client[Android hoặc HTTP client] --> Token[Firebase ID token]
    Token --> Router[FastAPI routers]
    Router --> Verify[Kiểm token và trạng thái Auth]
    Verify --> DB[Firestore users/uid]
    DB --> Role[ACTIVE và CUSTOMER hoặc OFFICER]
    Client --> Rules[Firestore trực tiếp bị rules chặn]
```

## Xác thực và dữ liệu

UID lấy từ token đã verify; UID/role client gửi không cấp quyền. Backend đọc role/status từ users/uid mỗi request. Thiếu hồ sơ, hồ sơ khóa hoặc role lạ bị từ chối. Deny-all Firestore rules bảo vệ đường client; Admin SDK vẫn cần IAM và kiểm quyền backend.

Role chỉ tồn tại trong state READY sau `/me` hợp lệ. Foreground/reopen phải kiểm lại server. SDK có thể làm mới token hết hạn; backend 401 đóng phiên, 403 chặn shell, lỗi dịch vụ cho retry/logout. Timer ẩn shell và kiểm lại khi token tới hạn. Disable/revoke/đổi role được phát hiện ở request tiếp theo; chưa có kênh đẩy thu hồi tức thì.

Generation tăng khi đăng nhập, logout hoặc kiểm phiên mới. Callback token/profile phải khớp generation và UID hiện tại, nên logout/login cùng UID cũng bỏ response cũ. Firebase sign-in được xếp hàng để tác vụ hủy không đổi danh tính lượt tiếp theo. LiveData gắn lifecycle; request không giữ Activity. Logout bỏ profile, timer và navigation. MainActivity không exported, dùng FLAG_SECURE cho màn đã đăng nhập. Việc giữ state qua cấu hình dựa trên [Android ViewModel](https://developer.android.com/topic/libraries/architecture/viewmodel); danh tính local vẫn phải được server xác minh theo [Firebase ID token verification](https://firebase.google.com/docs/auth/admin/verify-id-tokens).

Cloud không được nhận biến emulator. Emulator bắt buộc project demo- và host loopback. Anonymous credential chỉ dùng trong emulator; cloud dùng Application Default Credentials. Không đặt service account trong Android hoặc Git.

Middleware trả Cache-Control: no-store. /health là liveness, không phải readiness DB. Các endpoint hiện có giữ nguyên URL khi tách router; chưa chuyển prefix API hoặc thêm nghiệp vụ.

## Dữ liệu khởi tạo và ngân hàng mô phỏng

`backend/seed.py` hiện chỉ bootstrap một hồ sơ OFFICER/ACTIVE cho Auth user đang hoạt động, bằng lệnh local có mode/project/UID xác nhận và email đối chiếu. Mặc định dry-run; chỉ create hồ sơ thiếu, không update hoặc xóa hồ sơ có sẵn. Không có endpoint cấp role hoặc self-register. `fixtures/data.json` cho dữ liệu nghiệp vụ vẫn chưa tạo.

`demobank.py` là ứng dụng mô phỏng ngân hàng phía nhận. `schema.sql` chỉ định nghĩa SQLite của DemoBank. Firestore MoneBank dùng thiết kế collection và kiểm tra phía server, không dùng SQL schema này. Các file ngân hàng mô phỏng chưa được tạo trong runtime hiện tại.

## Tài liệu và giới hạn

Xem [kiểm thử xác thực và phân quyền](test-results/authentication.md). Tài liệu kiến trúc/kết quả kiểm thử hỗ trợ báo cáo và người đọc source; tên file/thư mục không phải yêu cầu riêng của đề. Báo cáo chính phải giải thích thiết kế, cách triển khai và chức năng thực có; chỉ đóng gói phụ lục theo thông báo nộp thực tế.

Firestore cloud Standard `(default)` tại Singapore đã tạo trên Spark, deny-all rules hiện trên Console. Credential backend riêng đã kiểm đọc Auth và Firestore thành công; bài thử Android cloud đã đạt sau đăng nhập đúng user và xử lý lệch đồng hồ phát hành token 1 giây. Backend cho phép lệch iat/auth_time tối đa 5 giây; exp vẫn phải lớn hơn thời gian hiện tại, revoked/disabled/project/signature vẫn được kiểm.

Bộ sơ đồ nguồn: [kiến trúc](diagrams/architecture.mmd), [use case](diagrams/use-cases.puml), [class](diagrams/class-diagram.mmd), [ERD](diagrams/database.mmd), [sequence chuyển tiền](diagrams/transfer-sequence.mmd). Đã kiểm/render bản đầu; bản use case người que đã kiểm cú pháp, ảnh render tương ứng chưa cập nhật. Chưa có tài khoản ngân hàng, chuyển tiền, TOTP/KYC hoặc tích hợp thanh toán/bản đồ/chatbot trong ứng dụng. Phần thiết kế dự kiến phải được đối chiếu khi triển khai.

## Căn cứ kỹ thuật

Việc tách endpoint dựa trên [APIRouter của FastAPI](https://fastapi.tiangolo.com/tutorial/bigger-applications/); schema trả về dựa trên [response_model](https://fastapi.tiangolo.com/tutorial/response-model/) và [Pydantic BaseModel](https://docs.pydantic.dev/latest/concepts/models/). Tên main.py/schemas.py là lựa chọn tổ chức của project, không phải tên file bắt buộc của framework. Kết nối backend dùng [Firebase Admin SDK](https://firebase.google.com/docs/admin/setup); server SDK bỏ qua [Security Rules](https://firebase.google.com/docs/firestore/security/get-started) nên kiểm quyền backend vẫn cần thiết.
