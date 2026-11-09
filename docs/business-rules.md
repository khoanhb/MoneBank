# Hồ sơ khách hàng và tài khoản

Firebase identity dùng để đăng nhập. Users/uid là hồ sơ nghiệp vụ. Mỗi KH có nhiều accounts. UID lấy từ token đã verify. Rules trong source đã kiểm đọc profile/account/history theo owner trên emulator. Users thô và mọi mobile write vẫn bị chặn. Rules này đã triển khai cloud. Phiên đọc clientProfiles qua SDK sau forced token refresh. Home, chi tiết tài khoản và hồ sơ đọc SDK Source.SERVER qua BankRepository với owner/generation guard. API reads cũ còn giữ cho caller chưa chuyển đổi. Lệnh sửa hồ sơ và nghiệp vụ NV vẫn qua API. Quyền và trạng thái của lệnh API tiếp tục được backend kiểm mỗi request. Admin SDK bỏ qua Rules nên không được dựa vào quyền client.

## Hồ sơ

`PATCH /api/v1/me` chỉ cho CUSTOMER sửa contactAddress và bắt buộc version hiện tại. Trường lạ, null hoặc patch rỗng bị 422. Version cũ bị 409. Họ tên đăng ký, SĐT đăng nhập, email khôi phục, ngày sinh và giấy tờ chỉ đọc. Uid, role, status, số dư, KYC không sửa qua endpoint này. Thay thông tin định danh cần hỗ trợ nhân viên và quy trình xác minh riêng, chưa có API chỉnh định danh.

SĐT nội địa và +84 được chuẩn hóa thành cùng định danh. `loginPhones` dùng document ID HMAC-SHA256 với khóa server và transaction để giữ duy nhất. Đây là chỉ mục tra cứu, không thay thuật toán băm mật khẩu của Firebase và không chứng minh sở hữu thuê bao. Dữ liệu giấy tờ trong đồ án là giả lập. Kiểm 12 chữ số không chứng minh căn cước thật. Hồ sơ trả số giấy tờ đã che, không trả số đầy đủ qua API profile/search.

NV tìm chính xác email hoặc điện thoại, tối đa 20 kết quả. Với hồ sơ phiên cũ chưa có field email, backend tra đúng email qua Admin Auth rồi kiểm profile CUSTOMER/ACTIVE. Không scan hoặc tự ghi đè hồ sơ. Thay đổi hồ sơ chưa lưu phải lưu có lý do trước khi sang bước mở tài khoản. `PATCH /api/v1/officer/customers/{uid}` dùng cùng whitelist, thêm reason dài 5–250 ký tự. Cập nhật profile/version, clientProfiles whitelist và audit cùng Firestore transaction. Audit ghi actorUid, action, targetId, changedFields, reason và thời gian server. Không copy toàn bộ request hay lưu mật khẩu/ảnh/token.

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

Tạo mới luôn balanceVnd = reservedVnd = 0, currency VND, status KYC_PENDING. Profile login ACTIVE khác với quyền giao dịch: chỉ profile KYC APPROVED và account ACTIVE mới vượt policy giao dịch. LOCKED/KYC_PENDING bị policy từ chối. Chưa có endpoint dịch chuyển tiền trong phiên bản này. Engine và kiểm commit tài chính phải tiếp tục dùng policy khi triển khai.

Checking hiển thị tiền khả dụng balance − reserved. Saving hiển thị gốc và trạng thái chưa cấp vốn. Mortgage hiển thị dư nợ và chưa giải ngân. Không cộng gốc tiết kiệm/dư nợ vào tiền khả dụng. Hợp đồng, công thức lãi và lịch trả chưa có trong runtime.

GET accounts chỉ query ownerUid từ token. Detail của người khác trả 404. Hồ sơ tự phục vụ luôn lấy UID từ token. Nhân viên không mặc nhiên đọc tài khoản bằng API KH. Lịch sử giao dịch chưa có API, nên owner guard lịch sử được nghiệm thu cùng engine sau này.

## Dữ liệu kiểm thử và query

Không có ô hoặc API sửa balance. Lệnh seed local có target project/UID/email xác nhận và tùy chọn `--demo-account-id` chỉ được tạo opening cố định 1.000.000 VND cho checking rỗng trong project emulator demo-monebank-test. Transaction ghi account KH, capital SYSTEM_EQUITY không owner KH, hai ledger entries đối ứng, audit và transaction mô phỏng. Chạy lại ALREADY_SEEDED. Không mở KYC hoặc bỏ quyền, không seed cloud. Balance âm chỉ thuộc tài khoản capital hệ thống của fixture, không phải tài khoản KH.

Các query runtime hiện có chỉ equality trên một trường: accounts.ownerUid, users.email hoặc users.phone. Dùng single-field index tự động. `firestore.indexes.json` không thêm composite chưa sử dụng. Unique accountNumber dùng document ID và transaction, không dựa vào query hay composite index. Emulator không xác minh việc deploy index/IAM cloud.

Tham khảo: [Firebase Admin quản lý user](https://firebase.google.com/docs/auth/admin/manage-users), [Firestore transaction](https://firebase.google.com/docs/firestore/manage-data/transactions), [Firestore indexes](https://firebase.google.com/docs/firestore/query-data/index-overview).
