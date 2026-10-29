# Kiểm thử xác thực và phân quyền

Tài liệu tổng hợp cách kiểm tra và kết quả backend xác thực để đối chiếu với phần bảo mật của báo cáo. Đây là minh chứng kỹ thuật hỗ trợ; không thay báo cáo chính, video hoặc yêu cầu nộp của giảng viên.

## Phạm vi

Backend kiểm Firebase ID token, trạng thái người dùng và vai trò trong Firestore. Phần kiểm nền ban đầu dùng /health, /me, /officer/check. API hồ sơ, tài khoản và provisioning được bổ sung sau, có kết quả riêng ở [kiểm thử hồ sơ và tài khoản](banking.md). Engine tiền/TOTP hiện có source đang hoàn thiện, chưa nghiệm thu đầu cuối trong ứng dụng; các kết quả lịch sử dưới đây giữ đúng phạm vi tại ngày kiểm.

Bộ hồi quy backend dùng Firebase Authentication/Firestore emulator tại loopback, project riêng demo-monebank-test. Các lượt cloud thật được ghi riêng bên dưới; không gộp kết quả emulator thành cloud pass. Prefix demo- xác định môi trường emulator, không phải nhãn tính năng hoàn thiện.

## Trường hợp kiểm tra

| Nhóm | Kỳ vọng |
|---|---|
| Thiếu token, token sai định dạng hoặc sai loại Authorization | 401 |
| Token hết hạn, sai project/issuer hoặc thời điểm phát hành không hợp lệ | 401 |
| Người dùng bị vô hiệu hóa hoặc token đã bị thu hồi | 401 |
| Thiếu hồ sơ, hồ sơ khóa hoặc role chưa được cấp | 403 |
| Khách hàng gọi endpoint nhân viên | 403; nhân viên hợp lệ được phép |
| UID/role trong query hoặc claim khác dữ liệu server | Không thay principal/quyền từ token và Firestore |
| Client đọc users thô, dữ liệu khác UID hoặc ghi trực tiếp Firestore | Rules từ chối; role trong DB không đổi. Quyền đọc owner bằng SDK được kiểm riêng ở phần bổ sung |
| Cấu hình cloud/emulator không hợp lệ hoặc trộn môi trường | Backend từ chối cấu hình |
| /health | Chỉ trả liveness, không khẳng định cloud/IAM sẵn sàng |

## Kết quả và giới hạn

Kiểm hồi quy ngày 24/10/2026 sau khi chuẩn hóa main.py, tách router và khai báo response schemas: **24/24 ca đạt** trên Firebase Authentication/Firestore emulator, không có lỗi hoặc ca bỏ qua. Ba URL /health, /me và /officer/check giữ nguyên. Đây là kiểm backend, không phải nghiệm thu Android hoặc cloud.

Bài thử project Android chính `com.example.monebank` đã đạt 1/1 ca trên Pixel_7 Android 13/API 33: SDK sign-in emulator, ID token tới backend, đúng CUSTOMER/ACTIVE, khách hàng bị chặn endpoint nhân viên, thiếu token trả 401, client đọc/ghi Firestore bị 403. Backend hồi quy đạt 24/24 ca trong 5,54 giây, không bỏ qua. Build với file Firebase chính thức đạt trong 15 giây (70 tác vụ: 12 thực thi, 58 đã cập nhật).

Cloud ngày 24/10/2026: **1/1 ca Android SDK đầu cuối PASS trong 8,33 giây**, không bỏ qua. SDK lấy ID token từ phiên demo đúng UID; `/me` trả 200 với đúng CUSTOMER/ACTIVE và no-store; khách hàng gọi `/officer/check` trả 403; thiếu token trả 401; client cloud đọc hồ sơ và ghi probe vô dữ liệu đều trả 403. Backend dùng credential riêng đọc Auth và Firestore được phép. Config Firebase chính thức đúng project/package/App ID; Spark/Standard/Singapore có ảnh Console, không bật billing. Ảnh IAM xác nhận backend riêng được cấp Cloud Datastore Viewer và Firebase Authentication Viewer; chưa API-fetch toàn bộ policy kế thừa/điều kiện. Ảnh Usage 24 giờ hiển thị 15 reads, 1 write, 6 deletes và 2 rules denies. Đây là tổng hợp gồm Console, không quy các thao tác này cho riêng bài thử. Hạn mức miễn phí công bố được đối chiếu riêng từ [Firebase quotas](https://firebase.google.com/docs/firestore/quotas), không phải mức quota còn lại đã đo.

Hai lỗi đã xử lý: phiên đăng nhập ban đầu khác user demo, nên dừng ở kiểm UID; sau đăng nhập đúng, token cloud bị từ chối vì issuer đi trước verifier 1 giây. Đã dùng clock_skew_seconds=5 của Firebase Admin và cùng giới hạn cho iat/auth_time; exp vẫn kiểm nghiêm ngặt, không gia hạn token hết hạn. Chữ ký/project/revoked/disabled vẫn được kiểm. Tham khảo [Firebase Admin verify_id_token](https://firebase.google.com/docs/reference/admin/python/firebase_admin.auth#verify_id_token).

Hồi quy backend sau sửa đạt **29/29 ca trong 5,02 giây**, không bỏ qua. Năm ca bổ sung kiểm iat/auth_time trước 1 giây được phép, trước 7 giây bị chặn, exp quá hạn 1 giây bị chặn. Kết quả 24 ca trước sửa giữ phạm vi lịch sử riêng.

Nền Auth cloud đã được kiểm đầu cuối. Spike Google Authenticator trên điện thoại đạt ngày 25/10/2026: mã mới nhập ẩn tại terminal local được xác minh, counter lưu local chặn replay và mã sai bị từ chối. Đây là khóa thử dùng một lần, chưa phải enrollment trong app hoặc chống replay nguyên tử trên Firestore. PyOTP 2.10.0, cryptography 42.0.7; fixture YuNet/SFace CPU với OpenCV 4.10.0 đã đạt cùng/khác người và no-face, chưa là KYC/liveness.

Chưa nghiệm thu quyền sở hữu tài khoản ngân hàng, giao dịch hoặc KYC. HeiGIT Basic Key đã cấp: bài thử HTTPS thật foot-walking/shortest đạt 200, tuyến 873,6 m/629 giây, 37 điểm và metadata đúng profile/preference; quota phản hồi còn 1999/2000. VNPay sandbox credential đã có; listener spike riêng kiểm chữ ký/merchant/amount/order/idempotency đạt 10 kiểm tra synthetic, HTTPS preflight đạt. Ngày 25/10/2026, người dùng thực hiện checkout thật trên VNPay sandbox 10.000 VND bằng thẻ test. Listener nhận callback server có chữ ký hợp lệ, đúng merchant/amount/ref/dual-status; trả RspCode00, đơn SQLite PAID với updates=1 và provider transaction/digest. Browser Return có chữ ký hợp lệ nhưng không đổi trạng thái. Hai unsigned preflight trả97 được ghi riêng, không tính là provider callback. Sáu callback synthetic đồng thời chỉ cập nhật một lần đã đạt; live provider duplicate chưa quan sát. Đây là nghiệm thu spike kết nối, chưa là payment engine trong app/Firestore. Ollama portable 0.40.10 chạy CPU với qwen2.5:1.5b Q4_K_M (Apache-2.0): cold 4,70 giây, warm 1,20–4,88 giây; câu trả lời tự do sai hướng dẫn nên chưa đạt chất lượng. Một lượt có menu grounding và JSON action schema trả đúng 3/3 navigation actions bằng tiếng Việt trong 1,74–4,58 giây. Đây là thử nghiệm lịch sử; đường AI hiện dùng Firebase AI Logic Java, không đưa Ollama vào runtime. Ba ví dụ chưa chứng minh chatbot hoàn chỉnh hoặc chống prompt injection. Model loaded size do api/ps báo khoảng 1,04 GiB, context 2048, VRAM 0; không phải tổng RSS. Đã unload sau thử. [Model/license](https://ollama.com/library/qwen2.5:1.5b), [API](https://docs.ollama.com/api/chat). Không suy Auth pass thành hệ thống ngân hàng hoàn chỉnh.

## Phiên Android và điều hướng theo quyền

Kiểm ngày **25/10/2026** trên Pixel_7, Android 13/API 33, Firebase Auth/Firestore emulator `demo-monebank-test` và backend hiện có. **32/32 ca pytest đạt trong 7,42 giây**, không bỏ qua. Android đạt **6/6 ca trong 73,519 giây**; thêm hai lượt instrumentation riêng đạt **1/1 + 1/1**, kiểm lưu danh tính Firebase → force-stop → mở ở process mới → kiểm lại `/me`. Các bài dùng FirebaseApp emulator riêng, không đổi danh tính/credential cloud mặc định.

| Ca | Kết quả và phạm vi |
|---|---|
| A01 | Đạt validation trống/email sai/password trống, sai mật khẩu với lỗi chung; login CUSTOMER/OFFICER đúng shell sau `/me`. Password có khoảng trắng đăng nhập được; bỏ khoảng trắng thì thất bại. |
| A02 | Đạt logout → Back → mở lại, truy cập Main trực tiếp khi signed-out bị đưa về Login, mở lại phiên còn lưu phải kiểm server; force-stop/process mới đạt. Backend từ chối disabled/revoked; UI đóng phiên khi nhận 401. |
| A03 | Backend đạt thiếu/sai token, sai scheme/project/issuer, exp hết hạn và giới hạn iat/auth_time. Emulator không kiểm chữ ký RSA như cloud; không dùng nó làm bằng chứng sửa chữ ký thật. Ca cloud nền ở phần trên là kết quả lịch sử, không chạy lại trong lượt này. |
| A04 | `/me?uid=…` vẫn trả UID đã verify; UID khác trong response bị client chặn. API profile/account/history của người khác chưa có, nên kiểm owner cho các nghiệp vụ đó chưa thực hiện. |
| A05 | KH gọi thẳng `/officer/check` bị 403, NV được 200; role giả trong query/custom claim không nâng quyền. Đổi role/status trong DB làm request tiếp theo bị từ chối. Navigation guard cũng chặn destination NV cho KH, nhưng đây không thay bằng chứng API. |
| A06 | PATCH `/me`, `/users/{uid}`, `/officer/check` với uid/role/balance/KYC không có đường ghi (404/405), dữ liệu DB giữ nguyên. Chưa nghiệm thu whitelist profile/account vì API sửa chưa triển khai. |
| A07 | Authenticated KH/NV và unauthenticated client đọc/list/ghi Firestore đều bị 403; backend vẫn kiểm quyền riêng. Bài Android SDK kiểm client read/write deny. |
| A08 | Xoay khi chờ `/me` giữ một request; logout/login B bỏ kết quả A. Logout/login cùng UID bỏ cả 401 cũ; UID response khác bị chặn. Không render profile khi mất backend hoặc token bị từ chối. |

Lỗi mạng HTTP thực (endpoint local không lắng nghe) hiện retry/logout, không vào shell; retry tới backend hoạt động vào shell sau `/me`. Thiếu profile/role, role lạ hoặc LOCKED bị chặn. Các ca race dùng Task được giữ có chủ ý trong instrumentation để điều khiển thứ tự response; 401/503 trong các ca đó là fault injection, không phải kết quả cloud. Các ca login/hai role, hồ sơ bị chặn, HTTP outage và quyền API/rules dùng SDK/backend/emulator thật.

Bootstrap NV được kiểm qua hàm và lệnh local thật: dry-run không ghi, create đúng một UID, chạy lại ALREADY_PROVISIONED, sai project/UID/email bị chặn; không nâng quyền/mở khóa/ghi đè hồ sơ có sẵn. Chỉ dùng fixture emulator. Không bootstrap hoặc tăng IAM cloud.

Build `assembleDebug assembleDebugAndroidTest lintDebug` đạt (lần cuối 6 giây). Các dependency hiện có được giữ; thêm lifecycle 2.10.0 và navigation 2.9.7. Lint: **0 lỗi, 14 cảnh báo**, gồm version/resource/layout và backup. Debug network XML khai báo rõ không cho subdomain; SDK path local chỉ sửa escape dấu `:` cho đúng Java properties, không đổi đường dẫn. Không thay Firebase config, ADC, env hoặc source project tập.

QA bổ sung tại chiều rộng **360dp, font scale 1,3**: cùng luồng UI hai role đạt light **1/1 trong 39,824 giây**, dark **1/1 trong 32,325 giây**. Đã xem ảnh render từ View thật của Login/shell KH/shell NV; nút và nhãn không tràn hoặc bị che ở các trạng thái đã chụp. Ảnh dùng danh tính emulator, nằm trong bộ QA local; chưa coi đây là nghiệm thu mọi kích thước/thiết bị.

Giới hạn: shell chưa có hồ sơ nghiệp vụ, tài khoản ngân hàng hoặc giao dịch. Chưa có push thu hồi phiên tức thì: server kiểm mỗi request, app kiểm khi foreground/reopen và token tới hạn. Chưa chờ một giờ để đo hết hạn token tự nhiên; backend có ca exp quá hạn và app có ca xử lý 401. Không suy các kết quả này thành nghiệm thu tài chính/KYC/2FA.

## Cách chạy

Khởi động Firebase emulators bằng cấu hình gốc repo, project demo-monebank-test. Đặt MONEBANK_MODE=emulator, FIREBASE_PROJECT_ID=demo-monebank-test, FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099, FIRESTORE_EMULATOR_HOST=127.0.0.1:8080, rồi chạy:

```powershell
python -m pytest backend/tests/test_access.py -q
```

Fixture chỉ tạo danh tính thử trong emulator; cấu hình được kiểm trước khi kết nối. Không chạy seed/reset cloud để tái tạo bộ test.

Sau khi fixture backend được tạo, build/cài hai APK và chạy bài SDK/phiên Android trên emulator với opt-in `m0Emulator=true`, `m1Emulator=true`. Chọn sáu phương thức `emulatorSdkTokenBackendAndClientDenial`, `sessionUiValidationBothRolesLogoutBackReopenAndGuard`, `sessionMissingLockedProfilesAndPasswordSpaces`, `sessionOldResponseSameUidOfflineRetryAndExpired`, `sessionRotationAndDelayedPreviousUserCannotEnterShell`, `sessionActualHttpOutageRetryAndDeniedUi` trong BankingFlowTest. Backend phục vụ loopback cổng 8000, Auth 9099, Firestore 8080; Android emulator dùng host alias 10.0.2.2.

Kiểm process mới chạy riêng `sessionPersistFirebaseIdentityForProcessReopen` với `m1Persistence=true,m1PersistKeep=true`, force-stop app, rồi `sessionRestoreRequiresServerAfterProcessReopen` với `m1Persistence=true` và không bật m1PersistKeep. Lượt sau đăng xuất identity emulator đó. Cloud test vẫn cần opt-in và UID riêng; không bật cùng bài kiểm emulator.

## Hồ sơ và tài khoản mở rộng

Kiểm ngày 26/10/2026: bộ backend đầy đủ đạt 59/59 ca, không bỏ qua, gồm hồi quy xác thực và kiểm whitelist/owner/provisioning/account. A04 đã kiểm hai KH khác nhau với API hồ sơ và tài khoản; A06 đã kiểm whitelist thật, gồm định danh fixture APPROVED. Owner guard history vẫn được nghiệm thu khi có API lịch sử. Đây là phần bổ sung cho các kết quả lịch sử ở trên, không đổi giới hạn RSA thật hoặc natural token expiry. Xem bảng P01–P06/A04–A06 và minh chứng Android tại [banking.md](banking.md).

Hồi quy Android hiện tại đạt 9/9 ca trong 125,059 giây tại 360dp/font1,3/light (6 ca nền phiên, 3 ca hồ sơ/account). Dark mode cùng luồng nghiệp vụ đạt 1/1 trong 37,962 giây. Hai lượt lưu yêu cầu chưa xác định → force-stop → khôi phục ở process mới đạt 1/1 + 1/1, giữ đúng requestId và không sinh account thứ hai. Không đổi credential/cloud session mặc định.

## Kiểm bổ sung chữ ký cloud

Ngày 26/10/2026, dùng credential backend hiện có và đúng UID demo đã được chọn trong bài kiểm nền: lấy ID token thật bằng REST custom-token exchange. Backend `/me` nhận token hợp lệ trả 200; thay duy nhất một byte trong chữ ký RSA, giữ nguyên header/payload, trả 401. Cùng token hợp lệ gọi `/officer/check` trả 403 và direct client GET profile Firestore trả 403.

Khoảng thiếu bằng chứng RSA thật trước đây đã được bổ sung ở phạm vi backend cloud. Riêng lượt chữ ký này không phải Android SDK cloud mới, không đổi password/role/profile hoặc session Firebase mặc định trên Android. Không tạo/sửa/xóa Auth account hoặc ghi Firestore; đăng nhập có thể cập nhật metadata đăng nhập thông thường. Không ghi token hoặc key vào kết quả. Natural expiry một giờ vẫn chưa chờ, giữ đúng giới hạn đã công bố.

## Cloud hai role và bootstrap NV

Sau khi chủ project cấp quyền ghi cho service account cũ, bootstrap một NV QA mới đạt dry-run/create/idempotent replay. Bài Android cloud hồ sơ/account đạt **1/1 trong 53,275 giây**: NV đăng nhập Firebase SDK, tạo hai KH qua backend Admin SDK mà không thay UID NV, logout rồi cả hai KH mới đăng nhập bằng SDK, `/me`/account đúng principal; logout/Back/reopen và account khác owner bị chặn. FirebaseApp riêng giữ UID phiên mặc định trước/sau. Không dùng Firebase emulators trong lượt này, không đổi key/project/config local hoặc user cũ. Direct cloud Firestore read/list/write của cả NV/KH bị 403 trong kiểm backend bổ sung. Xem phạm vi P01–P06/A04–A06 ở [banking.md](banking.md).

Nền phiên/quyền đã đạt trong phạm vi nêu trên; thiết kế UI mới nằm ngoài lượt kiểm này và chưa được nghiệm thu. Không coi natural expiry một giờ hoặc API history/financial engine chưa triển khai là đã kiểm qua lượt này.

## Quyền đọc mobile SDK và cache — 29/10/2026

FirestoreRulesTest đạt **11/11 ca trong 4,118 giây** trên Android emulator Pixel_7 API33, Auth emulator 9099 và Firestore emulator 8080, project `demo-monebank-test`. Firebase app có tên riêng, không dùng phiên Firebase mặc định hoặc credential cloud. Firebase BoM giữ 35.0.0; Firestore 27.0.0, Auth 25.0.0, AI Logic 18.0.0 và App Check debug 20.0.0. Bộ test dùng dữ liệu fixture riêng, không reset cloud.

| Phạm vi | Kết quả |
|---|---|
| Profile whitelist | Owner server-get; UID/role/status đúng; không raw identityNumber hoặc secret. View thừa field nhạy cảm/sai UID/sai role/status bị từ chối |
| Account | Owner get/query được, kể cả KYC_PENDING để xem; account người khác/hệ thống và query thiếu owner bị từ chối |
| Phiên và vai trò | Anonymous, users thiếu/LOCKED/role lạ/thiếu role bị từ chối; OFFICER chỉ đọc profile mình, không đọc dữ liệu KH bằng SDK |
| Private data | users, loginPhones, securityFactors, accountNumbers, provisioningRequests, auditEvents, outbox, operations, KYC/proof, raw transactions/entries bị từ chối; các collection chưa mở cũng deny |
| Mobile writes | Không nâng role, sửa contact view, số dư, tạo/xóa account hoặc tạo/sửa/xóa history |
| History | Đúng subcollection UID, accountIds, khoảng tháng Việt Nam, createdAt/documentId cùng chiều và cursor ổn định; foreign history/collection-group bị từ chối. View không chứa entries/balanceAfterVnd/participantUids |
| Memory cache | Listener đang active giữ view trong RAM; cache đọc được khi offline nhưng Source.SERVER thất bại. Sau gỡ listener/đổi UID, server-read của UID cũ bị từ chối |

Build `assembleDebug`, `assembleDebugAndroidTest`, `lintDebug` thành công; lint **0 lỗi, 59 cảnh báo**. App Check debug chỉ có trong debug variant; phần chuẩn bị token không phải nghiệm thu AI/model.

Giới hạn: đây là fixture và Rules local, chưa có server ghi clientProfiles/history trong nghiệp vụ, chưa deploy Rules/index cloud hoặc chuyển READY/profile/account/history của ứng dụng sang SDK. Emulator không chứng minh composite index cloud. Chưa kiểm migration phiên/UI, token revoke/foreground/listener lifecycle trong ứng dụng hoặc provider production. Kết quả cũ của API/session và bộ test này không thay kiểm đầu cuối sau chuyển đổi.

## App Check và AI Java trên Spark — 29/10/2026

Người quản lý project bật Gemini Developer API và đăng ký debug token tại máy. Bài instrumentation riêng đổi App Check token thật đạt **1/1**, trạng thái VALID; token không được ghi vào source hoặc kết quả nộp. Console xác nhận Gemini Developer API Enabled và Spark No-cost; không thay credential/key/IAM/billing bằng code.

Java dùng Firebase AI Logic18.0.0, GenerativeModelFutures, model **gemini-3.5-flash-lite**. Bài hỏi TOTP bằng tiếng Việt đạt **1/1**, thời gian toàn test5,778giây, thời gian generateContent **3.489ms**. Câu trả lời giải thích đúng TOTP dựa theo thời gian, không yêu cầu thông tin cá nhân hoặc mã xác thực. Prompt chung, không gửi dữ liệu tài khoản/định danh ngân hàng.

Giữ cả kết quả lỗi: gemini-3.8-flash có một lượt timeout60giây, sau giới hạn timeout SDK nhận ServerException báo model đang high demand. Quota đã quan sát của model3.8 là5RPM/20RPD/250.000inputTPM, chưa hết tại thời điểm đọc. Model3.5 thuộc nhóm stable/no-billing trong tài liệu Firebase. Bảng Console đối chiếu riêng gemini-3.5-flash-lite ngày29/10 cho free tier **15RPM,500RPD,250.000inputTPM**; inputTPD hiển thị Unlimited, không bỏ giới hạn request. Không dùng quota3.8 hoặc các dòng Paid Tier/Batch thay thế cho quota này. Không lặp request để vét quota hoặc ngầm chuyển sang AI backend.

Request thử giới hạn128 output token, timeout SDK30giây, chờ future tối đa40giây trên thread instrumentation và hủy future chưa xong. App Check debug chỉ có trong variant debug. Production attestation, nhiều lượt hội thoại, response schema/actions, xử lý lỗi quota/mạng/rotation/UID/context và giao diện chatbot chưa được nghiệm thu; đây không phải chức năng chatbot hoàn thành.

## Kiểm tra nền và hồi quy bổ sung — 29/10/2026

Build ứng dụng, APK instrumentation và lintDebug đạt; lint0 lỗi,59 cảnh báo. Backend hiện có chạy trên Auth/Firestore emulator demo-monebank-test đạt **92/92 ca trong59,85giây**, không bỏ qua; có11 cảnh báo. Bộ Android FirestoreRulesTest chạy lại trên Pixel_7 API33 đạt **11/11 ca trong4,52giây**. Tất cả dữ liệu ghi trong các lượt này là fixture emulator, không seed/reset cloud.

Source App Check/AI không đổi sau lượt đã ghi kết quả ở trên, nên không gọi lại provider để lặp bằng chứng. Các kết quả này xác nhận nền và hồi quy source hiện có; chưa xác nhận migration phiên/nghiệp vụ SDK, UI đầy đủ hoặc tiền/KYC/provider đầu cuối. Engine TOTP/tiền và giao diện transfer vẫn đang hoàn thiện.


## Hồi quy sau chỉnh resource và cấu hình — 29/10/2026

Build app, APK instrumentation và lint đạt, **0 lỗi/7 cảnh báo**. Các cảnh báo còn lại là sáu gợi ý nâng AGP/Lifecycle/Navigation/Firebase BoM từ metadata mới và một gợi ý qualifier v26 vì minSdk26; không thêm suppression/lint baseline hoặc nâng toolchain để ẩn số đếm. Guava Android được cập nhật từ31.0.1 lên33.7.2; Firebase BoM35.0.0 và toolchain giữ nguyên.

Trên Android13/API33 debug và Auth/Firestore emulator demo-monebank-test: **11/11 ca SDK/Rules đạt**, ca kiểm recovery giữ intent khi commit xóa thất bại đạt, và ba ca UI về hai vai trò/logout/Back/reopen, provisioning ba loại account và rotation/callback cũ đạt **3/3 trong122,559giây** sau khi xử lý hộp thoại System UI ANR của emulator. Tổng15ca được chọn đều có kết quả đạt; các lượt UI trước bị hộp thoại hệ thống chặn focus được giữ là thất bại môi trường, không cộng thành PASS. Kiểm ảnh Home/account/detail/profile cho thấy palette tối/sáng và vị trí icon-text còn đúng trong các màn đã xem; chưa thay nghiệm thu UI đầy đủ/mọi font/thiết bị.

App Check/AI/KYC/VNPay không được gọi lại để lặp bằng chứng. Kết quả AI đã ghi ở trên thuộc dependency tại thời điểm thử; chưa ghi một lượt AI cloud mới với Guava33.7.2. Bộ SDK/Rules đã chạy trên classpath mới. Google Maps native/Routes mới được cập nhật thiết kế, chưa có spike map/tuyến Google thật hoặc bằng chứng shortest ở Việt Nam.

## Cài và mở ứng dụng trên Android17/API37 — 29/10/2026

Ứng dụng debug đã cài và mở tới màn đăng nhập trên emulator Android17/API37.0, image Google Play x86_64. Ảnh thao tác thực tế và kiểm ADB xác nhận SDK37/release17, boot hoàn tất, process com.example.monebank chạy và LoginActivity là màn đang hoạt động. Giữ minSdk26/targetSdk37/compileSdk37 và môi trường API33 để hồi quy theo phần sửa.

Kết quả này chỉ xác nhận boot/cài/mở app trên API37; chưa xác nhận đăng nhập/logout, SDK/Rules, AI, camera/vị trí hoặc toàn bộ giao diện trên OS này. Các kết quả API33 ở trên giữ đúng phạm vi; build target37 không thay kiểm chạy chức năng trên API37.
