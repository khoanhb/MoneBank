# Hồ sơ khách hàng và tài khoản

Firebase identity dùng để đăng nhập. Users/uid là hồ sơ nghiệp vụ. Mỗi KH có nhiều accounts. UID lấy từ token đã verify. Rules trong source đã kiểm đọc profile/account/history theo owner trên emulator. Users thô và mọi mobile write vẫn bị chặn. Rules này đã triển khai cloud. Phiên đọc clientProfiles qua SDK sau forced token refresh. Home, chi tiết tài khoản và hồ sơ đọc SDK Source.SERVER qua BankRepository với owner/generation guard. API reads cũ còn giữ cho caller chưa chuyển đổi. Lệnh sửa hồ sơ và nghiệp vụ NV vẫn qua API. Quyền và trạng thái của lệnh API tiếp tục được backend kiểm mỗi request. Admin SDK bỏ qua Rules nên không được dựa vào quyền client.

## Hồ sơ

`PATCH /api/v1/me` chỉ cho CUSTOMER sửa contactAddress và bắt buộc version hiện tại. Trường lạ, null hoặc patch rỗng bị 422. Version cũ bị 409. Họ tên đăng ký, SĐT đăng nhập, email khôi phục, ngày sinh và giấy tờ chỉ đọc. Uid, role, status, số dư, KYC không sửa qua endpoint này. Thay thông tin định danh cần hỗ trợ nhân viên và quy trình xác minh riêng, chưa có API chỉnh định danh.

SĐT nội địa và +84 được chuẩn hóa thành cùng định danh. `loginPhones` dùng document ID HMAC-SHA256 với khóa server và transaction để giữ duy nhất. Đây là chỉ mục tra cứu, không thay thuật toán băm mật khẩu của Firebase và không chứng minh sở hữu thuê bao. Dữ liệu giấy tờ trong đồ án là giả lập. Kiểm 12 chữ số không chứng minh căn cước thật. Hồ sơ trả số giấy tờ đã che, không trả số đầy đủ qua API profile/search.

NV tìm chính xác email hoặc điện thoại, tối đa 20 kết quả. Với hồ sơ phiên cũ chưa có field email, backend tra đúng email qua Admin Auth rồi kiểm profile CUSTOMER/ACTIVE. Không scan hoặc tự ghi đè hồ sơ. Thay đổi hồ sơ chưa lưu phải lưu có lý do trước khi sang bước mở tài khoản. `PATCH /api/v1/officer/customers/{uid}` dùng cùng whitelist, thêm reason dài 5-250 ký tự. Cập nhật profile/version, clientProfiles whitelist và audit cùng Firestore transaction. Audit ghi actorUid, action, targetId, changedFields, reason và thời gian server. Không copy toàn bộ request hay lưu mật khẩu/ảnh/token.

## Provisioning có thể tiếp tục

| State bền | Ý nghĩa | Khi retry |
|---|---|---|
| RESERVED | Đã reserve requestId, desiredUid và accountId | Tra Auth theo desiredUid trước khi create |
| AUTH_CREATED | Auth đã tạo disabled | Tạo profile/account/số tài khoản cùng transaction |
| PROFILE_READY | Profile PROVISIONING và account sẵn sàng | Enable Auth, sau đó hoàn tất Firestore |
| DONE | Profile ACTIVE. Có audit hoàn tất | Trả lại cùng UID/account, không tạo thêm |
| EMAIL_CONFLICT | Email thuộc identity khác | Không nhận identity đó, không xóa/đổi password/enable user có sẵn |

POST tạo KH nhận requestId do app sinh, email khôi phục, mật khẩu tạm, họ tên, SĐT, ngày sinh ISO, loại NATIONAL_ID, số giấy tờ định danh 12 chữ số, địa chỉ và loại tài khoản. Server reserve SĐT cùng desiredUid/accountId. Lưu hash các trường nghiệp vụ, không lưu mật khẩu hoặc hash mật khẩu. Cùng requestId với payload khác hoặc NV khác bị 409. Retry dùng cùng requestId và các trường nghiệp vụ đã chốt. Mật khẩu retry không thay password của identity đã tạo. Khi lỗi mạng chưa biết kết quả, tra `GET /api/v1/officer/provisioning/{requestId}` bằng phiên NV sở hữu request trước khi tạo ý định khác. SĐT bị request khác giữ trả PHONE_ALREADY_EXISTS. Email xung đột giữ reservation để không nhận nhầm danh tính.

Auth và Firestore không atomic chung. Nếu enable xong mà final commit lỗi, Firebase login có thể thành công nhưng API vẫn chặn profile PROVISIONING. Chỉ final commit đặt ACTIVE và DONE cùng audit. Không có rollback xóa user. Lỗi phụ thuộc trả 503 để tiếp tục cùng yêu cầu. State đã commit là nguồn sự thật. Firestore hết lượt retry vì tranh chấp cũng trả 503.

App giữ requestId và payload không mật khẩu trong state và vùng lưu riêng theo UID NV để khôi phục khi mở process mới. Dữ liệu phục hồi chỉ chứa các trường hồ sơ cần tiếp tục. Backup app bị tắt. Sau DONE/EMAIL_CONFLICT thì xóa bản phục hồi. Mật khẩu tạm không lưu vào SavedStateHandle, preferences, Firestore, audit hoặc log. Sau khi form bị hủy phải nhập lại nếu cần retry POST. Không gọi createUserWithEmailAndPassword trên Firebase session của NV.

## Mở tài khoản

`POST /api/v1/officer/customers/{uid}/accounts` nhận requestId và type CHECKING/SAVING/MORTGAGE. Profile KH phải ACTIVE. Server cấp số 12 chữ số và đặt chỗ bằng document accountNumbers. Reservation, account và kết quả request commit cùng transaction. Số đã dùng không thể được commit cho account khác. Double submit cùng request trả cùng accountId. Không nhận balance, status, ownerUid hoặc số tài khoản do client chọn.

Tạo mới có balanceVnd = reservedVnd = 0 và currency VND. Khi mở thêm tài khoản cho KH có KYC APPROVED, tài khoản được ACTIVE. Các trường hợp còn lại bắt đầu ở KYC_PENDING. Profile login ACTIVE khác với quyền giao dịch: chỉ profile KYC APPROVED và account ACTIVE mới vượt policy giao dịch. LOCKED/KYC_PENDING bị policy từ chối. Chưa có endpoint dịch chuyển tiền trong phiên bản này. Engine và kiểm commit tài chính phải tiếp tục dùng policy khi triển khai.

Checking hiển thị tiền khả dụng balance − reserved. Saving hiển thị gốc và trạng thái chưa cấp vốn. Mortgage hiển thị dư nợ và chưa giải ngân. Không cộng gốc tiết kiệm/dư nợ vào tiền khả dụng. Hợp đồng, công thức lãi và lịch trả chưa có trong runtime.

GET accounts chỉ query ownerUid từ token. Detail của người khác trả 404. Hồ sơ tự phục vụ luôn lấy UID từ token. Nhân viên không mặc nhiên đọc tài khoản bằng API KH. Lịch sử giao dịch chưa có API, nên owner guard lịch sử được nghiệm thu cùng engine sau này.

## Dữ liệu kiểm thử và query

Không có ô hoặc API sửa balance. Lệnh seed local có target project/UID/email xác nhận và tùy chọn `--demo-account-id` chỉ được tạo opening cố định 1.000.000 VND cho checking rỗng trong project emulator demo-monebank-test. Transaction ghi account KH, capital SYSTEM_EQUITY không owner KH, hai ledger entries đối ứng, audit và transaction mô phỏng. Chạy lại ALREADY_SEEDED. Không mở KYC hoặc bỏ quyền, không seed cloud. Balance âm chỉ thuộc tài khoản capital hệ thống của fixture, không phải tài khoản KH.

Các query runtime hiện có chỉ equality trên một trường: accounts.ownerUid, users.email hoặc users.phone. Dùng single-field index tự động. `firestore.indexes.json` không thêm composite chưa sử dụng. Unique accountNumber dùng document ID và transaction, không dựa vào query hay composite index. Emulator không xác minh việc deploy index/IAM cloud.

Tham khảo: [Firebase Admin quản lý user](https://firebase.google.com/docs/auth/admin/manage-users), [Firestore transaction](https://firebase.google.com/docs/firestore/manage-data/transactions), [Firestore indexes](https://firebase.google.com/docs/firestore/query-data/index-overview).


## Xác minh danh tính và TOTP

KH nộp hai ảnh giấy tờ demo và chân dung. NV có thể hỗ trợ nộp cho UID KH đang hoạt động. Mỗi ảnh JPEG/PNG tối đa 2 MiB, tối đa 16 triệu pixel, có đúng một khuôn mặt. Server đối chiếu YuNet/SFace với ngưỡng cosine demo 0,363. Ảnh không mặt, nhiều mặt, không khớp hoặc model thiếu/sai checksum đều bị từ chối. Đây là đối chiếu khuôn mặt trong đồ án. Quy trình chưa có OCR, liveness hoặc xác minh căn cước dân cư.

Nộp thành công đặt PENDING_REVIEW. NV đọc bằng chứng rồi duyệt hoặc từ chối với lý do 5-250 ký tự. Mỗi quyết định kiểm case/version hiện hành trong transaction, tăng kycVersion và profile version, ghi clientProfiles cùng audit. Duyệt chỉ chuyển account KYC_PENDING sang ACTIVE. Account LOCKED giữ trạng thái khóa. Hồ sơ bị từ chối có thể nộp lại theo version mới. Khi mất response, tải lại trạng thái trước khi thử tiếp. Các endpoint PATCH hồ sơ giữ whitelist địa chỉ.

Ảnh lưu trong thư mục riêng của server ngoài repository, Firestore giữ metadata. GET ảnh kiểm phiên và quyền owner/NV, trả no-store. URL và response không có đường dẫn file server. File ảnh được chuẩn hóa JPEG, bỏ metadata EXIF. Android dùng URI quyền tạm và cache riêng cho camera, xử lý EXIF khi preview, giới hạn dung lượng trước upload. Ảnh đã chọn và URI thiết lập TOTP giữ trong bộ nhớ của app. File camera tạm được xóa khi đọc xong hoặc hủy chụp.

TOTP dùng ứng dụng xác thực riêng. GET status trả trạng thái và enrollmentVersion của factor đang chờ. POST enroll trả URI một lần. Khi mất response, đọc status rồi dùng replaceVersion để tạo lại enrollment đang chờ, với auth_time trong 5 phút. Reenroll kiểm version và giữ bộ đếm sai/lockout. Factor đã confirmed cần hỗ trợ riêng. POST activate nhận otpCode cùng enrollmentVersion. Secret được Fernet mã hóa trên server, counter đã dùng bị chặn, 5 lần sai khóa 5 phút.

Selfie cho giao dịch lớn cấp proof qua operation đang chờ và KYC APPROVED hiện hành. Proof gắn ownerUid, operationId, payloadHash và kycVersion, hết hạn sau tối đa 2 phút hoặc khi operation hết hạn. Engine kiểm lại binding và consume proof cùng transaction ghi tiền. Nghiệm thu luồng tiền đầu cuối được ghi riêng khi hoàn tất các màn giao dịch.


### chuyển tiền và lịch sử: nội bộ và lịch sử (local)

- Chuyển nội bộ chỉ CHECKING/ACTIVE/VND, CUSTOMER ACTIVE và KYC APPROVED ở cả hai phía; kiểm lại tại commit. Số nguyên, số dư khả dụng, giới hạn số dư và account binding được giữ.
- Draft bất biến/idempotency key và operationId bền vững theo UID. Poll/retry không tạo lệnh thứ hai; hết TTL được đánh EXPIRED khi poll. SUCCEEDED không đổi bởi OTP hết hạn/khóa hoặc response mất.
- Transaction, hai entry, balance, factor TOTP, proof dùng một lần, operation và history view theo UID ghi cùng transaction Firestore. Lỗi history cũng rollback tiền/TOTP/proof.
- View history không chứa số dư account đối tác. Cùng chủ dùng một view SELF có hai account/entry sở hữu. Cursor stable theo createdAt DESC/documentId DESC, tháng Việt Nam [start,end), filter account qua accountIds.
- Trên 10 triệu là policy demo: cần selfie đối chiếu KYC được duyệt và proof đúng operation/payload/version/TTL, cộng TOTP authenticator. Không hạ kiểm để chạy emulator.


### tiết kiệm, khoản vay và quỹ mô phỏng: tiết kiệm, khoản vay, policy và cash

- Tiết kiệm3/6/12tháng với mẫu policy400/450/500bps là demo; NV được đổi qua version/hiệu lực/audit. Mỗi contract snapshot giữ rate/earlyRate/policy version cũ. Không gọi các mức này là quy định pháp luật.
- Lãi = principal × rateBps × ngày thực / (10000 ×365), khoảng[start,end), Decimal và HALF_UP tới đồng; leap day được tính vào tử số, mẫu số vẫn365. Lãi tháng chỉ dự kiến, chưa hạch toán/không cộng gốc; tổng cả kỳ tính độc lập, có thể lệch tổng dòng tháng do rounding. Khi tất toán, interestPostings ghi tháng thực trả.
- Mở từ checking; tất toán toàn bộ về checking của cùng UID. Trước hạn dùng earlyRate snapshot cho toàn thời gian; sau đáo hạn không cộng ngày lãi mới. Quote qua ngày hoặc policy đã đổi phải tạo/review lại. Không sửa snapshot cũ để demo.
- Khoản vay dùng lịch import đã chốt. Gốc chia nguyên đồng xuống, kỳ cuối nhận dư. MONTHLY giữ neo ngày mở/cuối tháng, FORTNIGHTLY đúng14ngày. Lãi tính dư đầu kỳ; không cho rút số dư khoản vay hoặc thêm origination/trả trước hạn.
- Cash mô phỏng chỉ checking, có quỹ finite; account đúng owner, ACTIVE, VND integer, reserved<=balance; users CUSTOMER/ACTIVE/KYC APPROVED. Không nạp vô hạn/ô sửa balance. Thiếu vốn quỹ hoặc số dư khả dụng thì không commit.
- Mọi lệnh tiền dùng cùng engine/idempotency/TOTP/proof và history cùng transaction. Trên10triệu vẫn cần selfie proof đúng UID/operation/payload/KYC version/TTL. Lỗi contract/history rollback cả balance, ledger, TOTP counter và proof.

## Dịch vụ tiện ích mô phỏng

Điện và nước lưu ở `bills`, có ownerUid, loại, mã khách hàng, kỳ, số tiền và state UNPAID/PAID. Chỉ chủ hóa đơn được đọc bằng SDK hoặc tạo lệnh thanh toán. Máy chủ đọc lại owner, loại, số tiền và trạng thái ở cả draft và confirm. Hai yêu cầu cùng hóa đơn có thể chờ xác thực, nhưng chỉ một confirm được thanh toán; yêu cầu còn lại bị từ chối, không có khoản tiền/history thành công thứ hai.

Topup dùng số di động Việt Nam chuẩn hóa +84 và mệnh giá từ catalog máy chủ, trong tập 10.000/20.000/50.000/100.000/200.000/500.000 đồng. Vé phim chọn suất, số lượng nguyên 1-10, giá đơn vị máy chủ, giờ chiếu tương lai và capacity/sold hợp lệ. Không giữ chỗ lúc chờ OTP: capacity được kiểm và tăng sold nguyên tử khi thanh toán. Hết vé/đã bắt đầu/đổi giá phải xem lại bằng yêu cầu mới. Không sơ đồ từng ghế, coupon hoặc giữ chỗ có TTL.

Order có cùng ID với operation, owner và phương thức thanh toán bất biến. Trong bản hiện tại INTERNAL là phương thức hoạt động; yêu cầu phim VNPAY bị chặn trước khi tạo order hoặc ghi tiền. Chưa có checkout/IPN VNPay. Điện/nước/topup chỉ INTERNAL. Client không gửi amount, unit price, owner hoặc trạng thái đã thanh toán. Mọi dịch vụ dùng checking đúng chủ, KYC approved, TOTP thật; trên 10 triệu vẫn cần proof ràng buộc operation/payload/KYC version/TTL.

Confirm ghi debit checking, credit quỹ đối ứng SYSTEM/SERVICES, hai ledger entries, order thành công, bill PAID hoặc sold vé, history whitelist và consume TOTP/proof trong cùng transaction. Lỗi history hoặc bất kỳ phần nào rollback tất cả. Retry cùng key/cùng payload trả cùng operation; confirm lại kết quả cuối không thu thêm tiền hoặc cấp thêm vé. Expire/reject operation đồng thời đổi state order, không thu tiền. Thiếu quỹ hoặc số dư khả dụng giữ nguyên bill/capacity/auth.

Đây là dịch vụ và dữ liệu mô phỏng, không kết nối EVN, đơn vị cấp nước, nhà mạng hoặc rạp thật. Thành công phản ánh thanh toán mô phỏng trong hệ thống, không phát hành vé thật hoặc nạp thuê bao thật. Fixture chỉ được tạo ở project emulator cô lập, không đặt lại hóa đơn đã trả, tồn vé hoặc số dư cloud.

## Chuyển tới DemoBank mô phỏng

DemoBank là process API riêng với SQLite riêng, không phải kết nối ngân hàng thương mại. HMAC server xác thực request và response theo timestamp, method/status, path và hash body. API nhận tiền không mở công khai. SQLite chốt incoming_transfers, credit account và entry trong một transaction, transferId duy nhất; cùng ID khác payloadHash bị conflict. Fixture receiver tạo account số dư0 một lần, không reset balance.

Sau KYC/TOTP/proof hợp lệ, MoneBank tăng reservedVnd, ghi operation PENDING_EXTERNAL, outbox, raw transaction và history pending cùng commit. Balance chưa bị trừ, available giảm bằng khoản giữ. Không có ledger debit thành công ở bước này. Counter/proof đã consume, không yêu cầu hoặc consume lại khi worker đối soát. Chốt tiền gửi ra ngoài không làm trong transaction Firestore có network call.

Worker lấy lease token30giây trong Firestore, có attempts/nextAttemptAt/backoff tối đa256giây. Mỗi lần xử lý tra transferId trước; chỉ khi nhận signed TRANSFER_NOT_FOUND mới gửi cùng payload/ID. Worker chết sau phía nhận commit: lease hết hạn cho worker khác tra receipt cũ. Worker cũ có token đã thay không được settle. Mất response, HTTP lỗi, sai chữ ký, sai hash/amount/target/currency/status đều giữ pending và retry, không tự hoàn hoặc sinh transfer mới.

Receipt SUCCEEDED khớp binding thì trừ balance và reserved nguồn, credit quỹ SYSTEM/EXTERNAL đối ứng, hai entries, operation/result/outbox và history thành công cùng transaction. Receipt REJECTED chắc chắn thì chỉ giải phóng reserved và cập nhật transaction/history từ chối, không ghi debit/credit. History lỗi rollback settle, lần sau query receipt rồi thử lại. Sau khi đã authorize, không hết hạn/hoàn do TTL draft; thay đổi KYC/trạng thái sau đó không phủ nhận khoản mà bên nhận đã nhận. Binding/account/quỹ lỗi giữ pending để xử lý, không tự sửa dữ liệu tài chính.

UI Transfer chọn MONEBANK hoặc DEMOBANK trên cùng form, review/Verify/result/recovery. Lookup được gắn với bank và số tài khoản, callback cũ bị bỏ khi đổi input/phiên. Pending khóa tạo intent khác trong cùng state khôi phục và có nút tra lại. History list/detail hiển thị trạng thái thật, không ghi thành công cho pending. Không frontend/logo riêng, nhiều đối tác, hai chiều hoặc dashboard. Mức mô phỏng không là bằng chứng đã tích hợp ngân hàng thương mại, còn cần giảng viên chấp thuận nếu yêu cầu thực tế khác.


## VNPay sandbox cho vé phim

- Điện/nước/topup chỉ INTERNAL. Phim có một paymentMethod bất biến INTERNAL hoặc VNPAY. Owner, catalog/suất, giá, quantity1-10, amount integer và currency VND do server chốt; client không gửi giá hoặc trạng thái.
- VNPAY dùng KYC/TOTP/proof hiện có trước checkout, consume cùng authorization và pending history. Không trừ checking, không cộng số dư MoneBank, không ghi ledger debit/credit nội bộ cho khoản provider thu.
- Không giữ capacity trước thanh toán. INTERNAL sold cùng debit; VNPAY sold chỉ cùng settlement đã xác minh. Giá đã authorized được giữ theo order; slot bị thay đổi hoặc không đủ chỗ sau khi thu tiền chuyển PAID/REVIEW_REQUIRED, không làm mất khoản đã trả và không tự hoàn tiền.
- TTL draft5phút chỉ áp dụng trước xác thực; checkout15phút chỉ giới hạn mở checkout. Đóng browser, Back, mất mạng, restart hoặc hết TTL không tự đánh thất bại. Ref giữ bền và đối soát cùng đơn. Callback payment thành công đến muộn vẫn được xử lý, kể cả sau PAYMENT_FAILED trước đó.
- Return/deep link chỉ điều hướng/hiển thị và tra server; không có quyền ghi PAID. IPN/QUERYDR đã kiểm chữ ký/merchant/ref/amount/VND/status và binding mới vào settlement transaction. IPN duplicate/đồng thời không ghi sold/history lần hai. Commit không rõ trả99 để provider retry, không ACK thành công trước khi commit.
- PAY callback không bắt buộc CurrCode trong đặc tả; ràng buộc VND từ order và signed checkout, từ chối currency mâu thuẫn. QUERYDR chỉ do owner, tối thiểu5phút mỗi đơn, không tự refund hoặc tự replay checkout.
- PAID_REVIEW hiển thị đã trả nhưng cần xử lý cấp vé; lịch sử không giả thành công cấp vé. Không có API refund, quy trình xử lý thủ công được giữ ngoài phạm vi tự động.


### Cập nhật KYC đã duyệt

Khách hàng đang ACTIVE và KYC APPROVED có thể bắt đầu cập nhật KYC qua /api/v1/kyc/renew với phiên đăng nhập trong 5 phút, version hiện hành, requestId và lý do. Mở case mới NOT_SUBMITTED và tăng kycVersion cùng users/clientProfiles/audit trong một transaction; giữ case/evidence cũ. Không ghi đè evidence, không đổi số dư, reserved, trạng thái tài khoản, factor hoặc lịch sử tiền. Trong lúc chưa được duyệt lại, giao dịch tiền bị chặn bởi kiểm KYC phía server; proof phiên bản cũ không hợp lệ. Khách hàng chụp/nộp lại, nhân viên xem ảnh và duyệt case mới theo quy trình bình thường. Case mới liên kết previousCaseId. Retry cùng requestId trả case hiện hành, không lùi trạng thái; payload khác, version cũ hoặc request đồng thời thứ hai bị từ chối. Không có tự duyệt và không có đường sửa trực tiếp số dư/KYC cho demo.


### Đổi thiết bị Smart OTP

Khách hàng có Smart OTP confirmed có thể mở phiên đổi thiết bị sau đăng nhập gần đây, nhập đúng PIN hiện tại và đáp ứng KYC APPROVED. Pending khóa mới gắn enrollment cũ, KYC case/version và thời hạn 5 phút; khóa cũ còn hoạt động đến khi hoàn tất. Máy mới lưu khóa chờ vào Android Keystore, chứng minh giữ khóa đó bằng HMAC cho replacementId và gửi selfie để server đối chiếu KYC. Thay factor và audit trong một transaction, không sửa số dư, reserved, KYC hoặc lịch sử tiền. Giữ PIN hiện tại, vô hiệu khóa và challenge theo enrollment cũ sau thành công. RequestId lặp cùng phiên phải idempotent; phiên bị thay/hết hạn hoặc đổi KYC bị từ chối. Sai PIN hoặc mã xác minh áp dụng attempts/lockout. App kiểm enrollmentId server khớp metadata khóa active trên máy, tránh gửi xác nhận từ khóa cũ. Mất phản hồi sau kích hoạt được phục hồi từ khóa chờ cùng enrollmentId, không xuất/copy khóa của máy cũ.


### Hiển thị và gửi Smart OTP theo lựa chọn người dùng

Sau review và proof khuôn mặt nếu cần, khách hàng nhập PIN để tạo Smart OTP. App hiển thị 6 số và thời gian còn lại, chưa gọi confirm/ghi tiền cho đến khi người dùng bấm Gửi Smart OTP và xác nhận. Lúc gửi, server kiểm PIN, mã HMAC của challenge gắn UID/operation/payload/enrollment, KYC/proof và các điều kiện ghi sổ như trước. Challenge có hạn tối đa 90 giây, không vượt hạn operation; API trả đúng expiresAt đã lưu. Mã và PIN chỉ ở bộ nhớ phiên xác nhận, không ghi log/SharedPreferences/SavedState; xóa khi rời màn, xoay, đăng xuất, hết hạn hoặc gửi xong. Mở lại giữ cùng operation nhưng nhập lại PIN để tạo mã mới. Mã mới thay challenge cũ; chưa bấm gửi thì không tạo bút toán tiền.
