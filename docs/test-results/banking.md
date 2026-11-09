# Kiểm thử hồ sơ, khách hàng và tài khoản

## Bổ sung ngày 27/10/2026: SĐT và hồ sơ kiểm thử

Sau đổi contract đăng nhập/hồ sơ: toàn bộ backend emulator đạt 91 ca, gồm hồi quy engine giao dịch. Kiểm lệnh migration riêng thêm 1 ca đạt (dry-run không ghi, apply đúng UID, retry không tăng version lần nữa, mật khẩu cũ vẫn đăng nhập được). Android emulator đạt 7 ca chức năng: tạo KH với DOB/giấy tờ giả lập và ba account, sửa địa chỉ, ghi nhớ/Tài khoản khác/định danh chỉ đọc, phiên hai vai trò, hồ sơ không hợp lệ, password khoảng trắng, mạng lỗi/retry, callback cũ và rotation. Một ca có thể kiểm nhiều tình huống.

Build ứng dụng và APK kiểm thử thành công. Lint 0 lỗi, 60 cảnh báo. Swagger/ReDoc HTTP 200. 8 route đăng nhập/hồ sơ/tài khoản/provisioning có success schema không rỗng và 422 dùng `code/requestId`. Đối chiếu source không thêm/xóa đường dẫn source ứng dụng. Chưa kiểm migration/signing custom token/email delivery trên cloud hoặc đầy đủ UI thủ công. Kết quả này không chứng minh toàn bộ chức năng giao dịch Android đã hoàn thiện. Các mục dưới đây giữ bằng chứng baseline ngày 26/10, không được dùng thay cho kiểm cloud của contract mới.

Kiểm ngày **26/10/2026**, gồm các lượt emulator và cloud thật được phân biệt bên dưới. Backend FastAPI hiện có và Pixel_7 Android 13/API 33. Giữ nguyên project/config/credential local. UI mới đang tạm hoãn theo phạm vi hiện hành, không được ghi là đã nghiệm thu thiết kế.

## Backend

**59/59 pytest đạt trong 34,72 giây**, không lỗi hoặc ca bỏ qua. Bộ này gồm 32 kiểm nền xác thực/phân quyền và 27 kiểm hồ sơ/provisioning/account. Build `assembleDebug assembleDebugAndroidTest lintDebug` đạt (0 lỗi lint, 25 cảnh báo). Kiểm runtime Android được ghi riêng bên dưới.

| Ca | Bằng chứng và kết quả |
|---|---|
| P01 | POST NV tạo identity/profile/account qua Admin SDK. KH mới login Auth rồi `/api/v1/me` và accounts thành công, số dư 0/KYC_PENDING. Token NV vẫn thuộc UID NV |
| P02 | Cùng requestId/payload trả cùng desiredUid/accountId. Đổi payload trả 409. Email có sẵn trả 409, identity cũ không bị xóa hoặc đổi trạng thái. Hai submit đồng thời có thể trả 503 do contention. Retry cùng mã về một kết quả và đúng một account |
| P03 | Fault injection tại create Auth, ghi AUTH_CREATED, commit profile/account, enable Auth và final commit. Mỗi lần retry giữ desiredUid/accountId. Auth disabled trước enable. Nếu enable thành công nhưng final commit lỗi, Firebase login được nhưng API trả 403 vì profile PROVISIONING |
| P04 | Hai request ép cùng accountNumber chạy đồng thời: chỉ một account/số được commit. Request còn lại trả 503, kể cả retry. Document accountNumbers chỉ tham chiếu một account. Contention được trả 503 để retry cùng ý định, không mặc định thành công |
| P05 | KH cập nhật liên hệ rồi GET lại bền vững. Stale version trả 409. NV thiếu lý do bị 422. Sửa có lý do ghi actor/changedFields/reason và profile cùng transaction |
| P06 | Tạo mới 0 VND/KYC_PENDING. Policy service từ chối KYC_PENDING/LOCKED và profile chưa APPROVED. Chưa có endpoint tiền, nên chưa phải bằng chứng kiểm commit giao dịch tài chính |
| A04 | Hai CUSTOMER khác nhau: A không đọc detail hoặc list account B. B đọc được account mình. `/me?uid=B` vẫn là A. KH không gọi PATCH NV để sửa B. API history chưa triển khai, sẽ kiểm khi có engine/lịch sử |
| A05 | KH gọi các API tạo/sửa/mở account NV hoặc tra provisioning NV bị 403, không dựa vào menu. Các guard phiên hiện có tiếp tục được kiểm |
| A06 | role, uid, balanceVnd, status, email, kycStatus, identityNumber, dateOfBirth bị từ chối qua profile. Định danh fixture APPROVED giữ nguyên. POST mở account kèm balance bị 422. Null/patch rỗng/điện thoại sai bị chặn |

Seed opening có kiểm dry-run, từ chối cloud, chạy lại không cộng thêm, capital không owner KH và hai ledger entries cân bằng. Đây là fixture mô phỏng. Không cấp tiền qua form NV và không tự mở KYC.

Các lỗi phụ thuộc và validation trả JSON code/requestId, no-store. Validation không echo input/password. Mật khẩu không xuất hiện trong provisioningRequests/audit. Kiểm direct Firestore read/list/write deny vẫn có trong bộ auth.

## Android

Kiểm cuối đạt **9/9 ca Android trong 125,059 giây** ở 360dp/font scale 1,3/light: 6 ca hồi quy phiên và 3 ca nghiệp vụ. Main xác minh phiên trước khi dựng/khôi phục Fragment nghiệp vụ. Account request chờ lần xác minh mới nếu lần cũ còn đang chạy. Guard generation/UID vẫn loại response cũ. Ba ca nghiệp vụ kiểm: NV tạo KH và mở CHECKING/SAVING/MORTGAGE qua UI. NV sửa liên hệ kèm lý do. KH mới login, đọc ba account, xem detail, sửa liên hệ/reload/logout/Back/reopen. FirebaseAuth của NV giữ nguyên UID trong lúc tạo KH/mở account. Hai bài còn lại kiểm response nghiệp vụ phiên cũ, refresh 401 đúng một lần và mất response rồi recreate/tiếp tục cùng requestId. Fault mất response được tiêm sau khi backend thật đã commit. App tra trạng thái và không sinh account thứ hai.

Kiểm process mới chạy riêng: lượt tạo yêu cầu có response bị mất **1/1 trong 8,659 giây**, force-stop app, lượt mở process mới **1/1 trong 8,393 giây**. Danh tính Firebase được SDK phục hồi nhưng phải qua `/me`. Bản phục hồi request theo UID NV mở đúng requestId/DONE. KH login chỉ có một account. Mật khẩu không được lưu trong payload phục hồi.

Ảnh View thật đã kiểm bố cục, không tràn nhãn/nút ở các trạng thái đã chụp: [NV tạo KH](../evidence/02-customer-provisioning.png), [ba loại tài khoản](../evidence/03-account-types.png). Ảnh dùng dữ liệu emulator. Ba sơ đồ architecture/class/database đã cập nhật và render Mermaid thành công. Chỉ source sơ đồ nằm trong bài nộp.

QA cùng luồng ở dark mode 360dp/font 1,3 đạt **1/1 trong 37,962 giây**. Đã xem ảnh light/dark thực tế. Đây là phạm vi màn hình/trạng thái đã kiểm, không phải mọi thiết bị.

## Query, giới hạn và cách chạy

Hồ sơ phiên cũ thiếu field email có kiểm exact Admin Auth lookup rồi get profile UID, dữ liệu trước/sau tìm kiếm giữ nguyên.

Query hồ sơ/account thực dùng: accounts.ownerUid equality. Users.email hoặc users.phone equality, giới hạn 20 kết quả tìm KH. Các query một trường này dùng index tự động. Số tài khoản duy nhất được giữ bằng document ID và transaction. Các query này đã chạy thành công trên cloud. AuditEvents.targetId equality cũng được dùng để đối chiếu audit. Composite transactions của engine và history của thiết kế SDK được ghi riêng trong firestore.indexes.json. Chưa deploy index history lên cloud.

Khởi động emulators bằng firebase.json với project demo-monebank-test, đặt MONEBANK_MODE=emulator, FIREBASE_PROJECT_ID=demo-monebank-test và hai host loopback (Auth 9099, Firestore 8080), rồi chạy:

```powershell
python -m pytest backend/tests -q
```

Backend HTTP cho Android emulator dùng host alias 10.0.2.2:8000. BankingFlowTest có ba bài `customersOfficerCreatesCustomerAndThreeAccountsUi`, `customersStaleBusinessResponseAnd401Guard`, `customersLostResponseRecreateAndResumeSameRequest`. Bật m1Emulator=true,m2Emulator=true. Bài process mới dùng thêm m1Persistence=true. Lượt lưu bật m1PersistKeep=true,m2PersistKeep=true, force-stop, rồi chạy `customersRestoreUnknownRequestAfterProcessReopen` với m2Persistence=true và không bật hai cờ Keep. Không bật cloud test cùng bài emulator.

Saving/mortgage mới chỉ là account khung chưa cấp vốn/giải ngân. Chưa có công thức lãi/hợp đồng/lịch trả. Engine tiền, TOTP và KYC review chưa được nghiệm thu. RSA thật đã có kiểm backend cloud. Natural token expiry vẫn chưa chờ một giờ, xem [kết quả xác thực](authentication.md).

## Nghiệm thu cloud thật

Sau khi chủ project cấp Cloud Datastore User và Firebase Authentication Admin cho service account hiện có, API testIamPermissions xác nhận Auth/Firestore create/update/delete đã có hiệu lực. Hai Viewer cũ được giữ. Không thay key, project, billing hoặc tự cấp IAM.

Bootstrap một NV QA mới đạt dry-run/create/replay. Không promote, đổi password hoặc xóa user cũ. Android cloud **1/1 PASS trong 53,275 giây**: đăng nhập NV bằng Firebase SDK thật, tạo KH A/B qua backend Admin SDK, mở CHECKING/SAVING/MORTGAGE cho A, sửa liên hệ có lý do, giữ UID NV. Logout rồi KH A/B đăng nhập SDK được. A thấy ba account, B thấy một account. A đọc account B bị 404. Hồ sơ KH sửa/reload được, logout/Back/reopen hoạt động. Test dùng FirebaseApp riêng có cùng cấu hình cloud, không gọi useEmulator. UID phiên Firebase mặc định trước/sau giữ nguyên. Backend local được truy cập qua ADB reverse do đường host alias ở lượt đầu không kết nối được. Lượt đầu dừng trước khi tạo KH.

Bộ backend cloud qua TestClient đạt **21/21 kiểm tra**, dùng Auth/Firestore thật và cùng fixture mới:

| Nhóm | Kết quả cloud |
|---|---|
| P02 | Replay cùng UID/account. Đổi payload 409. Đổi password trong retry không đổi password hiện có. Email trùng 409, identity giữ nguyên. Hai submit cùng request đồng thời trả 200/200 và cùng một account |
| P03 | Tiêm lỗi trong process QA tại đủ năm ranh giới Auth/Firestore. Phản hồi 503. Retry về DONE, giữ desiredUid/accountId và đúng một account. Auth disabled trước enable. Sau enable nhưng trước final commit, `/me` trả 403 |
| P04 | Hai yêu cầu ép cùng số: 200/503. Retry vẫn 200/503, chỉ một account và một reservation commit. Không ép số trong runtime sản phẩm |
| P05 | Self update bền vững, stale version 409. NV thiếu lý do 422. Lý do/actor/changedFields đúng trong audit |
| A04–A06 | Hai KH chỉ xem account của mình. Query UID không đổi principal. API NV trả 403 cho KH. Tám trường cấm bị 422 và profile giữ nguyên. Mở account kèm balance bị 422 |
| Query/rules | Email, phone, owner và audit query chạy trên cloud. Cả NV/KH bị deny direct Firestore read/list/write |
| P06 | Năm account của A/B sau kiểm collision đều balance/reserved 0, KYC_PENDING. Sau collision A có thêm một CHECKING QA, không mâu thuẫn số ba account ở lượt Android trước đó. Không seed tiền hoặc nâng KYC cloud |

Mật khẩu không có trong provisioningRequests. Token/password không ghi vào kết quả. Fixture và danh sách tài nguyên mới giữ ngoài Git để đối chiếu. Không reset cloud. Định danh APPROVED được kiểm trên emulator, không giả duyệt KYC cloud để làm bài thử. P06 chặn financial commit và A04 history sẽ được kiểm tiếp khi các endpoint tiền/lịch sử tồn tại.

Nghiệp vụ hồ sơ/provisioning/account đã nghiệm thu emulator và cloud trong phạm vi nêu trên. Thiết kế UI mới (theme/branding/card/accessibility/logo) nằm ngoài lượt nghiệm thu này, chưa được đánh đạt. Không suy từ kết quả này rằng các tính năng tiền, KYC hoặc tích hợp khác đã hoàn tất.


## Giao diện nền tối và thông tin chỉ đọc: 27/10/2026

Đã cập nhật giao diện hiện có sang tối cố định, giữ Java/XML/ViewBinding và cấu trúc thư mục. Logo giữ nguyên asset/màu/tỷ lệ. Toolbar tách biểu tượng và tên bằng khoảng12dp. Login dùng “Xin chào!”, bỏ hướng dẫn kiểm tra quyền truy cập mặc định. Chữ dùng cùng hệ sans-serif, tiêu đề20sp, nội dung16sp, nhãn14sp. Nút chính căn giữa với màu xanh/chữ trắng, phân biệt nút phụ và giữ trạng thái disabled/ripple.

Home nhấn card đầu theo thứ tự dữ liệu hiện có, không cộng gốc tiết kiệm hoặc dư nợ vào tiền khả dụng. Detail, review, kết quả và thông tin hỗ trợ chia khung nhãn–giá trị chỉ đọc. Không thêm input hoặc bước nghiệp vụ. Họ tên dùng displayName đã có của hồ sơ trong cùng phiên khi sẵn dữ liệu, chưa có thì dùng lời chào chung. Không gọi thêm API hoặc suy từ email.

Build assembleDebug/assembleDebugAndroidTest/lintDebug đạt. Lint0 lỗi và57 cảnh báo. testDebugUnitTest là NO-SOURCE, không tính là test đã qua. Backend emulator59/59 trong20,36giây. Bộ Android hiện có9/9 trong118,13giây. Sau chỉnh khoảng cách/nút kiểm lại hai luồng chức năng2/2. Sau chia khung trên APK cuối kiểm lại luồng tạo/sửa khách hàng, ba loại tài khoản, detail, hồ sơ, review và kết quả1/1 trong48,809giây. Các lượt kiểm lại có phạm vi chồng lặp, không cộng thành test mới. Bốn lượt lưu/khôi phục process phiên và provisioning đã đạt trước thay đổi layout chia khung. Không thay logic phục hồi hoặc requestId.

Các kết quả trên là kiểm chức năng của bản giao diện tại ngày ghi nhận, không thay nghiệm thu UI đầy đủ. Backend/repository/ViewModel/model và source chức năng đang dở được giữ nguyên trong đợt chỉnh giao diện. Không thay credential hoặc seed/reset cloud.

Đã xem ảnh View runtime ở360dp/font1,0 trước chia khung và khoảng411dp/font1,0 sau chia khung trên Pixel_7 API33. Chưa xác nhận đầy đủ font1,3/1,5,600dp, mọi trạng thái, IME/insets và TalkBack của bản cuối. Các mục này cần kiểm thủ công. Kết quả build/test không được coi là toàn bộ UI đã nghiệm thu. Lượt đầu dựng lại môi trường thử gặp lỗi Auth emulator chưa sẵn cổng9099. Sau khi dịch vụ sẵn đã chạy lại backend59/59, không sửa code nghiệp vụ để vượt lỗi.


## Đọc hồ sơ và tài khoản bằng Firestore SDK: 07/11/2026

Home, chi tiết tài khoản và hồ sơ dùng BankRepository với Source.SERVER, cùng FirebaseApp và principal của phiên. Query account ràng buộc ownerUid. Model kiểm metadata, owner, kiểu và giới hạn số tiền integer. ViewModel bỏ dữ liệu khi phiên đổi trạng thái và loại callback cũ theo request/generation. Sửa địa chỉ vẫn qua API với version/audit, sau thành công tải lại clientProfiles từ server. Lỗi version có hướng dẫn tải lại. NV tìm/tạo/sửa KH, mở account và tra request vẫn dùng API Admin hiện có. API reads cũ còn giữ cho caller chuyển tiền đang hoàn thiện.

Backend Auth/Firestore emulator:30/30 ca provisioning/account được chọn đạt trong34,53giây, gồm duplicate/concurrent, retry năm ranh giới, unique phone/account number, whitelist/version/reason/audit, phân quyền NV và cách ly hai KH. Không chạy lại phần tiền hoặc provider không bị ảnh hưởng.

Android API37 với Firebase cloud thật: ca đọc SDK của ba tài khoản được chỉ định đạt1/1 trong14,762giây. Đúng UID/role, forced refresh và server-read khi foreground, profile12field không có giấy tờ thô. Danh sách và từng account đọc qua repository mới, đúng owner, phiên Firebase mặc định trước/sau giữ nguyên. Không tạo/reset identity, apply migration, deploy Rules hoặc sửa số dư/KYC cloud trong lượt kiểm này.

Build app/test và lint đạt. Lint0lỗi/9cảnh báo nền. Sơ đồ class đã render sau cập nhật trách nhiệm SDK. API37/Auth+Firestore emulator đạt7/7 trong71,164giây, gồm luồng NV tạo/sửa KH và mở ba account, KH xem Home/detail/profile và lưu/tải lại địa chỉ, khôi phục cùng provisioning request sau mất response, guard SDK/generation, owner query, role/status, mobile write deny và offline/cache/UID. Sau đó luồng NV/KH trên test APK bổ sung click ô địa chỉ đạt1/1 trong50,088giây. Đây là kiểm lại cùng luồng, không cộng thành ca nghiệp vụ mới.

Đã xem ảnh View runtime của Home/account detail/profile và kết quả provisioning trên API37 ở font mặc định. Palette theo role/destination giữ nguyên, trạng thái0/KYC_PENDING và chưa cấp vốn/hợp đồng hiển thị đúng. Chưa nhận đã kiểm đầy đủ font lớn, TalkBack, máy thật hoặc toàn dải API26–37. SDK cloud độc lập UI không thay nghiệm thu đầy đủ giao diện.


Hồi quy API33 trên cùng app source: SDK/generation, hồ sơ lưu/tải lại với IME thực sự hiển thị và xoay màn hình/chặn phiên cũ đạt trong lượt160,766giây. Ca UI NV/KH của lượt đó dừng ở login vì thiếu window focus trước thao tác đưa cửa sổ ra trước. Đã chạy riêng lại đúng ca này, đạt1/1 trong115,915giây. Tổng bốn ca được chọn đã có kết quả đạt, không coi lượt đầu là4/4. Cấu hình bật bàn phím mềm khi có bàn phím cứng được trả về giá trị cũ bằng finally. Ảnh View có IME/insets đã được xem thủ công, không dùng assertion màu hoặc ma trận screenshot.


IME API37: ca profileImeCanSaveAndReloadServerView đạt1/1 trong29,142giây. Test xác nhận WindowInsets báo IME đang hiện trước thao tác lưu, tiếp tục scroll đến nút lưu, tải lại và so địa chỉ với view đọc bằng SDK server. Đã xem ảnh View/insets, không suy việc focus ô nhập là IME đã mở. Thiết lập bàn phím thử nghiệm đã được trả lại. Không dùng kết quả này để nhận đã kiểm mọi kích thước/font hoặc bàn phím của máy thật.
