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

Backend HTTP cho Android emulator dùng host alias 10.0.2.2:8000. BankingFlowTest có ba bài `customersOfficerCreatesCustomerAndThreeAccountsUi`, `customersStaleBusinessResponseAnd401Guard`, `customersLostResponseRecreateAndResumeSameRequest`. Bật cờ kiểm emulator,cờ kiểm emulator. Bài process mới dùng thêm cờ kiểm emulator. Lượt lưu bật cờ kiểm emulator,cờ kiểm emulator, force-stop, rồi chạy `customersRestoreUnknownRequestAfterProcessReopen` với cờ kiểm emulator và không bật hai cờ Keep. Không bật cloud test cùng bài emulator.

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
| A04-A06 | Hai KH chỉ xem account của mình. Query UID không đổi principal. API NV trả 403 cho KH. Tám trường cấm bị 422 và profile giữ nguyên. Mở account kèm balance bị 422 |
| Query/rules | Email, phone, owner và audit query chạy trên cloud. Cả NV/KH bị deny direct Firestore read/list/write |
| P06 | Năm account của A/B sau kiểm collision đều balance/reserved 0, KYC_PENDING. Sau collision A có thêm một CHECKING QA, không mâu thuẫn số ba account ở lượt Android trước đó. Không seed tiền hoặc nâng KYC cloud |

Mật khẩu không có trong provisioningRequests. Token/password không ghi vào kết quả. Fixture và danh sách tài nguyên mới giữ ngoài Git để đối chiếu. Không reset cloud. Định danh APPROVED được kiểm trên emulator, không giả duyệt KYC cloud để làm bài thử. P06 chặn financial commit và A04 history sẽ được kiểm tiếp khi các endpoint tiền/lịch sử tồn tại.

Nghiệp vụ hồ sơ/provisioning/account đã nghiệm thu emulator và cloud trong phạm vi nêu trên. Thiết kế UI mới (theme/branding/card/accessibility/logo) nằm ngoài lượt nghiệm thu này, chưa được đánh đạt. Không suy từ kết quả này rằng các tính năng tiền, KYC hoặc tích hợp khác đã hoàn tất.


## Giao diện nền tối và thông tin chỉ đọc: 27/10/2026

Đã cập nhật giao diện hiện có sang tối cố định, giữ Java/XML/ViewBinding và cấu trúc thư mục. Logo giữ nguyên asset/màu/tỷ lệ. Toolbar tách biểu tượng và tên bằng khoảng12dp. Login dùng “Xin chào!”, bỏ hướng dẫn kiểm tra quyền truy cập mặc định. Chữ dùng cùng hệ sans-serif, tiêu đề20sp, nội dung16sp, nhãn14sp. Nút chính căn giữa với màu xanh/chữ trắng, phân biệt nút phụ và giữ trạng thái disabled/ripple.

Home nhấn card đầu theo thứ tự dữ liệu hiện có, không cộng gốc tiết kiệm hoặc dư nợ vào tiền khả dụng. Detail, review, kết quả và thông tin hỗ trợ chia khung nhãn-giá trị chỉ đọc. Không thêm input hoặc bước nghiệp vụ. Họ tên dùng displayName đã có của hồ sơ trong cùng phiên khi sẵn dữ liệu, chưa có thì dùng lời chào chung. Không gọi thêm API hoặc suy từ email.

Build assembleDebug/assembleDebugAndroidTest/lintDebug đạt. Lint0 lỗi và57 cảnh báo. testDebugUnitTest là NO-SOURCE, không tính là test đã qua. Backend emulator59/59 trong20,36giây. Bộ Android hiện có9/9 trong118,13giây. Sau chỉnh khoảng cách/nút kiểm lại hai luồng chức năng2/2. Sau chia khung trên APK cuối kiểm lại luồng tạo/sửa khách hàng, ba loại tài khoản, detail, hồ sơ, review và kết quả1/1 trong48,809giây. Các lượt kiểm lại có phạm vi chồng lặp, không cộng thành test mới. Bốn lượt lưu/khôi phục process phiên và provisioning đã đạt trước thay đổi layout chia khung. Không thay logic phục hồi hoặc requestId.

Các kết quả trên là kiểm chức năng của bản giao diện tại ngày ghi nhận, không thay nghiệm thu UI đầy đủ. Backend/repository/ViewModel/model và source chức năng đang dở được giữ nguyên trong đợt chỉnh giao diện. Không thay credential hoặc seed/reset cloud.

Đã xem ảnh View runtime ở360dp/font1,0 trước chia khung và khoảng411dp/font1,0 sau chia khung trên Pixel_7 API33. Chưa xác nhận đầy đủ font1,3/1,5,600dp, mọi trạng thái, IME/insets và TalkBack của bản cuối. Các mục này cần kiểm thủ công. Kết quả build/test không được coi là toàn bộ UI đã nghiệm thu. Lượt đầu dựng lại môi trường thử gặp lỗi Auth emulator chưa sẵn cổng9099. Sau khi dịch vụ sẵn đã chạy lại backend59/59, không sửa code nghiệp vụ để vượt lỗi.


## Đọc hồ sơ và tài khoản bằng Firestore SDK: 07/11/2026

Home, chi tiết tài khoản và hồ sơ dùng BankRepository với Source.SERVER, cùng FirebaseApp và principal của phiên. Query account ràng buộc ownerUid. Model kiểm metadata, owner, kiểu và giới hạn số tiền integer. ViewModel bỏ dữ liệu khi phiên đổi trạng thái và loại callback cũ theo request/generation. Sửa địa chỉ vẫn qua API với version/audit, sau thành công tải lại clientProfiles từ server. Lỗi version có hướng dẫn tải lại. NV tìm/tạo/sửa KH, mở account và tra request vẫn dùng API Admin hiện có. API reads cũ còn giữ cho caller chuyển tiền đang hoàn thiện.

Backend Auth/Firestore emulator:30/30 ca provisioning/account được chọn đạt trong34,53giây, gồm duplicate/concurrent, retry năm ranh giới, unique phone/account number, whitelist/version/reason/audit, phân quyền NV và cách ly hai KH. Không chạy lại phần tiền hoặc provider không bị ảnh hưởng.

Android API37 với Firebase cloud thật: ca đọc SDK của ba tài khoản được chỉ định đạt1/1 trong14,762giây. Đúng UID/role, forced refresh và server-read khi foreground, profile12field không có giấy tờ thô. Danh sách và từng account đọc qua repository mới, đúng owner, phiên Firebase mặc định trước/sau giữ nguyên. Không tạo/reset identity, apply migration, deploy Rules hoặc sửa số dư/KYC cloud trong lượt kiểm này.

Build app/test và lint đạt. Lint0lỗi/9cảnh báo nền. Sơ đồ class đã render sau cập nhật trách nhiệm SDK. API37/Auth+Firestore emulator đạt7/7 trong71,164giây, gồm luồng NV tạo/sửa KH và mở ba account, KH xem Home/detail/profile và lưu/tải lại địa chỉ, khôi phục cùng provisioning request sau mất response, guard SDK/generation, owner query, role/status, mobile write deny và offline/cache/UID. Sau đó luồng NV/KH trên test APK bổ sung click ô địa chỉ đạt1/1 trong50,088giây. Đây là kiểm lại cùng luồng, không cộng thành ca nghiệp vụ mới.

Đã xem ảnh View runtime của Home/account detail/profile và kết quả provisioning trên API37 ở font mặc định. Palette theo role/destination giữ nguyên, trạng thái0/KYC_PENDING và chưa cấp vốn/hợp đồng hiển thị đúng. Chưa nhận đã kiểm đầy đủ font lớn, TalkBack, máy thật hoặc toàn dải API26-37. SDK cloud độc lập UI không thay nghiệm thu đầy đủ giao diện.


Hồi quy API33 trên cùng app source: SDK/generation, hồ sơ lưu/tải lại với IME thực sự hiển thị và xoay màn hình/chặn phiên cũ đạt trong lượt160,766giây. Ca UI NV/KH của lượt đó dừng ở login vì thiếu window focus trước thao tác đưa cửa sổ ra trước. Đã chạy riêng lại đúng ca này, đạt1/1 trong115,915giây. Tổng bốn ca được chọn đã có kết quả đạt, không coi lượt đầu là4/4. Cấu hình bật bàn phím mềm khi có bàn phím cứng được trả về giá trị cũ bằng finally. Ảnh View có IME/insets đã được xem thủ công, không dùng assertion màu hoặc ma trận screenshot.


IME API37: ca profileImeCanSaveAndReloadServerView đạt1/1 trong29,142giây. Test xác nhận WindowInsets báo IME đang hiện trước thao tác lưu, tiếp tục scroll đến nút lưu, tải lại và so địa chỉ với view đọc bằng SDK server. Đã xem ảnh View/insets, không suy việc focus ô nhập là IME đã mở. Thiết lập bàn phím thử nghiệm đã được trả lại. Không dùng kết quả này để nhận đã kiểm mọi kích thước/font hoặc bàn phím của máy thật.


## eKYC, TOTP và proof

Kiểm từ 09-16/11/2026 trên Firebase Emulator cô lập và Firebase cloud bằng ba tài khoản thử hiện có. Backend chạy local kết nối Firebase, ảnh demo công khai được lưu riêng ngoài repository.

| Phạm vi | Kết quả đã kiểm |
|---|---|
| Backend | 38/38 ca trong 39,43 giây. Ảnh sai type/size/no-face/multi-face/mismatch/model thiếu, owner/NV, từ chối/nộp lại/duyệt, account pending/locked, audit/version, proof binding/TTL và consume cùng engine |
| TOTP backend | Enroll/activate bằng mã TOTP tính ở fixture, encryption, sai/hết hạn/replay/lockout/recent-login, pending recovery có version, factor legacy, hai recovery đồng thời chỉ một request thắng |
| Android API37 | eKYC chọn ảnh/hủy picker, FileProvider, preview/rotation, nộp và NV duyệt đạt 1/1 trong 44,868 giây. Nhóm KYC/TOTP/lifecycle/phiên/Rules đạt 5/5 trong 113,29 giây |
| Android API37 sau chỉnh toolbar | KYC rotation/foreground và hai ca phiên đạt 3/3 trong 96,764 giây |
| Android API33 | Bốn ca KYC/TOTP/phiên đạt 4/4 trong 103,317 giây. Test APK cuối sau bỏ assert màu mới đạt 2/2 ca KYC/TOTP trong 28,31 giây |
| Android SDK với cloud | 1/1 trong 25,613 giây. Ba tài khoản giữ UID/role, hai KH đọc clientProfiles Source.SERVER với KYC APPROVED và TOTP chưa đăng ký |
| API local kết nối cloud | KH A từ chối/nộp lại rồi NV duyệt, KH B nộp rồi NV duyệt. Ảnh chỉ owner/NV, KH đối tác bị từ chối. Account balance/reserved giữ nguyên. Có cấp proof cho draft lớn, không confirm tiền |
| Build và lint | App/test APK build đạt. Lint cuối 0 lỗi, 9 cảnh báo nền |

Ảnh runtime đã được xem thủ công trên API37 và API33 ở font mặc định. Đã sửa màu chữ khi khôi phục màn KYC/Hồ sơ trong lúc kiểm phiên, cùng tint nút Back của MaterialToolbar. Các assert màu thêm trong ca KYC đã được bỏ theo quy trình kiểm giao diện thủ công. Sơ đồ class đã cập nhật và render kiểm cú pháp.

Các lượt trước có timeout mạng emulator và hộp thoại ANR Launcher/System UI giữ focus. Sau adb reverse và đóng hộp thoại, các ca nêu trên đã chạy đạt. Test rate-limit dùng IP fixture riêng theo lượt để tránh dữ liệu limiter của clock cố định bị trùng khi chạy lại.

Tại thời điểm kiểm 09–16/11, authenticator riêng, camera thật/cấp-từ chối quyền/cancel trên máy thật, font lớn và TalkBack còn chờ. Hai tài khoản cloud lúc đó chưa enroll/confirmed TOTP. Kết quả cập nhật cho KH A ngày 27/11 được ghi bên dưới. Bằng chứng giao dịch dùng TOTP fixture được ghi riêng với nghiệm thu authenticator của người dùng.


## chuyển tiền và lịch sử - chuyển nội bộ và lịch sử, 16/11/2026

Triển khai theo plan hiện hành, độc lập với phần người dùng còn nghiệm thu xác thực trên thiết bị thật. Giữ nguyên KYC/TOTP/proof; không commit, push, deploy hoặc ghi dữ liệu cloud.

| Phạm vi | Kết quả |
|---|---|
| Backend toàn bộ | 102 passed, 2 skipped (64,50 giây), Firebase demo-monebank-test. Hai skip thuộc probe có opt-in riêng; không quy thành pass |
| Engine source cuối | 29/29 (11,98 giây). Thêm SELF cùng owner, cursor timestamp trùng, poll expiry, rollback history giữ nguyên tiền/TOTP/proof |
| Build/lint cuối | assembleDebug/assembleDebugAndroidTest/lintDebug đạt; 0 lỗi, 9 cảnh báo nền, không baseline/suppression mới |
| API37 tiền/history/proof | 1/1 (52,129 giây, source cuối). Form/lookup/draft/review, recreation giữ operationId, xác nhận TOTP fixture, 1.000.000/200.000 chuyển 100.000 → 900.000/300.000, detail chỉ entry sở hữu, SDK account/month/history. Giao dịch 11 triệu khóa confirm khi chưa proof, đối chiếu ảnh demo thật qua model, cấp proof rồi TOTP, số dư nguồn 9 triệu |
| API37 Rules | 11/11 (5,247 giây). UID/account/month/cursor, deny raw ledger/private collections/mobile writes/UID khác |
| Manifest/secret | Candidate thuộc allowlist176; scanner không thấy marker và không trùng giá trị secret local trong RAM; index Git rỗng |

Evidence local nằm ngoài repository: bằng chứng local lưu riêng, bằng chứng local lưu riêng, bằng chứng local lưu riêng, bằng chứng local lưu riêng, bằng chứng local lưu riêng. Sơ đồ class đã cập nhật và render kiểm cú pháp ra bằng chứng local lưu riêng.

Các lần kiểm đầu gặp host alias API37 không tới API local, đã dùng adb reverse. Process-recovery probe ban đầu thất bại vì cleanup mặc định signOut xóa recovery; kiểm giữ phiên cần cờ kiểm emulator ở lượt trước force-stop. AVD API33 phải chờ sys.boot_completed và service package trước cài APK; lần cài quá sớm không được tính là kết quả ứng dụng.

Kiểm proof Android sử dụng ảnh demo công khai david2.jpg đã dùng ở xác thực trên thiết bị thật, KYC customer duyệt qua API local; TOTP được sinh trong bộ test và không lưu/log/chụp URI/OTP. Đây không phải nghiệm thu authenticator riêng hoặc camera thật. Không fixture APPROVED/số dư trên cloud. Chưa deploy index history; emulator không chứng minh composite index cloud. History cũ chưa có view không được backfill tự động.


Hồi quy API33 đã đạt1/1 trong44,928giây cho tiền nhỏ + proof11triệu. Process pending qua hai lần chạy với force-stop đạt1/1 (9,012giây) và1/1 (7,112giây), giữ cùng operationId. Lần đầu probe proof trên API33 phát hiện parse expiry offset bằng Instant.parse không tương thích; đã đổi OffsetDateTime. Xem ảnh phát hiện theme restoration và spinner adapter dùng context Activity; đã mở rộng guard giữ màn chuyển tiền và lịch sử khi CHECKING (shell vẫn ẩn đến READY) và dùng context theo màn. History đã dùng TransactionAdapter/item_transaction theo manifest, cùng style card hiện có; không thay palette. API33 đã kiểm luồng nghiệp vụ trước chỉnh trình bày card cuối; bản trình bày cuối kiểm trên API37.


API37 source cuối: ca tiền nhỏ/proof/history đạt1/1 trong52,129giây; pending trước force-stop đạt1/1 trong23,319giây và process mới restore đạt1/1 trong17,709giây. Một lượt cuối bị báo Process crashed (không lấy được Java crash); lượt sau Espresso mất focus, dumpsys xác nhận Application Not Responding của com.android.systemui. Sau chọn Wait trên đúng hộp thoại hệ thống, ca tiền/proof chạy riêng đã đạt. Không bỏ assert, tăng quyền hoặc hạ kiểm nghiệp vụ để qua test.


Ca riêng chế độ kiểm emulator riêng trên API37 đạt1/1 trong24,118giây, chờ SDK có hàng cả trước/sau recreation. Đã xem ảnh bằng chứng local lưu riêng: spinner/month, card giao dịch/số tiền/đối tác/thời gian đọc được, dùng palette hiện hành. Ảnh cũ chụp trong loading không được dùng để kết luận danh sách trống. Source cuối và test APK build/lint đạt,9cảnh báo nền. Scanner cuối139candidate,125file text so secret RAM không trùng, diff check đạt và index rỗng. Evidence/ảnh/model/key giữ local ngoài Git; runtime thử nghiệm đã dừng sau kiểm.


## tiết kiệm, khoản vay và quỹ mô phỏng - sản phẩm và quỹ hữu hạn, 17/11/2026

Phạm vi local/emulator theo chỉ thị người dùng: savings mở/tất toán toàn bộ, snapshot policy version/hiệu lực, mortgage hợp đồng/lịch import MONTHLY/FORTNIGHTLY, cash checking qua quỹ đối ứng hữu hạn. Tái sử dụng chốt confirm/TOTP/proof/ledger/history của chuyển tiền và lịch sử. Chưa commit/push/deploy; không đổi số dư/KYC cloud, không đánh dấu nghiệm thu thiết bị riêng xác thực trên thiết bị thật hoàn tất.

| Kiểm | Kết quả quan sát |
|---|---|
| Backend toàn bộ trước lượt source cuối | 112 passed, 2 skipped, 68,25 giây (`bằng chứng local lưu riêng`). Hai skip là probe opt-in, không tính pass |
| Engine chuyển tiền và lịch sử hồi quy | 29/29,32,31 giây (`bằng chứng local lưu riêng`). Lượt đầu emulator còn contention có3ca503; chạy lại sau ổn định đã đạt, không đổi cửa sổ TOTP/retry boundary |
| B01-B05/account source cuối | 16/16,8,41 giây (`bằng chứng local lưu riêng`); lãi độc lập/leap/half-up, policy snapshot, early/maturity cap, quote qua ngày, owner/KYC/type, finite fund và rollback contract/history/auth |
| Source cuối sau restart emulator | 90 passed,2skip,22lỗi setup vì Auth9099 chưa ready. Sau xác nhận Auth ready, chạy lại toàn bộ access đạt37/37,4giây (`bằng chứng local lưu riêng`); có15ca trùng lượt90, không cộng thành127ca riêng |
| Cash race bổ sung | Hai lệnh800.000 trên quỹ1triệu: chỉ một thành công; quỹ còn200.000, checking1.800.000; counter mới cho lệnh còn lại bị từ chối vì quỹ thiếu (`bằng chứng local lưu riêng`) |
| Android API37 sản phẩm | 1/1,103,728giây. Nạp200.000 → mở saving500.000 → tất toán toàn bộ → rút100.000, cả4lệnh đều TOTP, SDK contract/history/loan và rotation |
| Android API37 policy | 1/1,16,649giây. NV công bố policy mới bằng UI; đăng nhập KH đọc lại contract giữ nguyên policyId/version/rate |
| API37 Rules | 12/12,5,952giây. Owner contract/type/account/schedule, policy đọc công bố; deny UID khác, NV đọc contract KH, mọi mobile write, quỹ/raw ledger |
| Build/lint | assembleDebug/assembleDebugAndroidTest/lintDebug đạt;9cảnh báo nền, không suppression/baseline mới |

Ví dụ độc lập:1triệu,400bps,[29/02/2024,31/03/2024) có31ngày →3.397đ.1825đ,1000bps,1ngày →0,5đ làm tròn1đ. [31/01/2024,30/04/2024) chia tháng có1/29/31/29ngày, dự kiến110/3178/3397/3178đ. Loan1.000.003đ,1200bps,3kỳ từ31/01/2024: due29/02,31/03,30/04; gốc333334/333334/333335; lãi9534/6795/3288. Fortnightly từ31/01 đúng14/02,28/02,13/03, không phải nửa tháng.

Đã xem ảnh API37 savings/loan/policy trong AI-chat/qa/cờ kiểm emulator-api37-*.png. Lượt source cuối giữ nhãn rate NV khi ô có giá trị và dùng trạng thái/công thức tiếng Việt. Năm sơ đồ đã cập nhật, PNG render nằm tại AI-chat/qa/cờ kiểm emulator-{architecture,class-diagram,database,transfer-sequence,use-cases}.png.

Lượt API33 trước tạm dừng: sản phẩm/policy báo RootViewWithoutFocusException; Rules12/12 trong5,644giây. Không tính hai ca mất focus là pass. Khi tiếp tục, kiểm runtime đã dừng rồi khởi động lại emulator/fixture local, xác nhận boot và focus trước chạy lại.

Giới hạn: loan chỉ là contract/schedule import mô phỏng, không origination/repayment/trả trước hạn. Không savings rút một phần hoặc tái dùng account đã đóng; mở account mới theo hồ sơ và tài khoản. Lãi tháng dự kiến không là lãi đã hạch toán; lãi chỉ trả khi tất toán, có interestPostings theo tháng thực trả. Quỹ lãi thiếu thì giữ contract/money/auth, không tự cấp vốn. Chưa deploy Rules/index/API hoặc migration cloud; emulator không chứng minh index cloud. Authenticator riêng/camera thật và font lớn/TalkBack vẫn cần nghiệm thu riêng.


**Chốt sau tiếp tục:** API33 bản cuối đạt sản phẩm1/1 trong89,147giây (`bằng chứng local lưu riêng`) và policy giữ snapshot1/1 trong17,14giây (`bằng chứng local lưu riêng`). Đã lấy/xem ảnh savings và policy API33: số dư/rate/kỳ hạn/snapshot và nhãn field luôn hiện đúng theme. API33 Rules đã đạt12/12 trong5,644giây ở lượt trước. Cash race bổ sung đạt1/1; nguồn quỹ riêng theo UID fixture, không dùng quỹ Android để kiểm race. Tổng phạm vi đã qua gồm112ca của suite trước và1ca cash race mới; các lượt source cuối/chạy lại nêu rõ ở bảng, không cộng các lượt trùng. Scanner139candidate/manifest176,125file text không trùng secret local; diff check đạt, index Git rỗng. Runtime kiểm đã dừng, giữ source/log/evidence/key local. tiết kiệm, khoản vay và quỹ mô phỏng hoàn tất phạm vi code và emulator; chưa nghiệm thu thiết bị thật hoặc cloud/deploy.


## Kích hoạt TOTP bằng authenticator riêng, 27/11/2026

Người dùng dùng Google Authenticator trên điện thoại riêng để lấy mã và nhập trực tiếp vào MoneBank trên máy ảo API37. Lần đầu bị yêu cầu đăng nhập gần đây. Sau đăng xuất/đăng nhập lại, tạo lại enrollment đang chờ và dùng khóa mới, màn Hồ sơ hiện “TOTP đã kích hoạt”. Sau chuyển Trang chủ rồi quay lại Hồ sơ, ảnh người dùng cung cấp vẫn hiện trạng thái đã kích hoạt và ẩn khóa/ô nhập mã.

Đối chiếu độc lập qua API local kết nối Firebase cloud xác nhận KH A enrolled=true, confirmed=true, KYC APPROVED. KH B enrolled=false, confirmed=false, KYC APPROVED. Chỉ đọc trạng thái, không enroll/activate hoặc thay factor bằng công cụ trong lượt đối chiếu. Người dùng xác nhận đã xóa mục authenticator cũ và đổi tên mục đã kích hoạt thành “MoneBank KH A”.

Nguồn bằng chứng gồm thao tác người dùng báo lại, ảnh màn hình sau thành công và API status. Không sao chép ảnh enrollment chứa khóa vào hồ sơ nghiệm thu. Phần đã đạt là đăng ký/kích hoạt thực tế của KH A và trạng thái giữ khi đổi màn. Chưa kiểm lại mã Google Authenticator trong một giao dịch đầu cuối. Camera thật cùng cấp/từ chối quyền, hủy chụp và xoay màn hình trên điện thoại Android vẫn chờ. Font lớn/TalkBack cũng chưa được nghiệm thu trong lượt này.

## KYC camera máy thật, 29/11/2026

Samsung Galaxy A53 SM_A536E, Android13, app debug trên Firebase Emulator/backend test local. Sau khi cáp USB được cắm lại, ADB reverse bị mất và app báo chưa kiểm tra được hồ sơ; nối lại các cổng test và mở phiên instrumentation mới đã khôi phục trang KYC. Người dùng chụp giấy tờ demo và selfie rồi nộp một lần. Màn hình xác nhận “Đang chờ xét duyệt” và “Hai ảnh khớp theo đối chiếu khuôn mặt”; `manualPhysicalCameraAcceptance` hoàn tất `OK (1 test)`. Chỉ fixture `test-customer`/Nguyễn Minh An được sử dụng; không tác động KH A/B cloud. Backend emulator giữ evidence trong kho test riêng; không sao chép ảnh vào hồ sơ nghiệm thu hoặc ảnh chụp màn hình.

Kết quả này xác nhận camera vật lý đến bước gửi và pending review. Đối chiếu là hai ảnh tĩnh; không có oval preview, bắt xoay đầu hoặc kiểm tra liveness. M3 hiện hành loại liveness/OCR/xác minh dân cư thật. Camera dùng ứng dụng chụp mặc định Android. Hủy camera và xử lý permission deny/grant đã kiểm trong lượt trước; ảnh lớn hơn2MiB đã qua nhánh chuẩn hóa và được nộp thành công. Ca NV duyệt riêng trên emulator đã có ở phần KYC phía trên; ảnh camera thực của lượt này chưa qua NV duyệt. TOTP bằng authenticator riêng KH A đã đạt 27/11; việc dùng TOTP/proof trong giao dịch Android đầu cuối vẫn phụ thuộc M4a. Không commit/push/deploy.
