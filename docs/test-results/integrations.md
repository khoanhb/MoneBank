> Chốt rà M6 ngày30/11: ca ảnh hưởng Smart OTP API37 PASS1/15,834giây; phần QUERYDR vẫn PARTIAL_PROVIDER_CAPABILITY_LIMIT. M3 dừng kiểm bổ sung theo user, skip không PASS. Các phần release/báo cáo chuyển M9 khi được giao, chưa triển khai M9.

> Cập nhật19/11: bản đồ native/quyền/vị trí và HTTP tile đã kiểm trên emulator. Walking còn partial3/5, cổng chưa xác minh; QUERYDR không được hỗ trợ cho tài khoản dev theo phản hồi VNPay23/11; thiết bị riêng vẫn chờ. Xem phần bản đồ cuối tài liệu.

# Kiểm thử dịch vụ tiện ích mô phỏng

Ngày kiểm: 17/11/2026. Môi trường: Firebase Auth + Firestore Emulator, project demo-monebank-test; Android debug instrumentation trên AVD API37 và API33. Không gọi dịch vụ EVN, cấp nước, nhà mạng, rạp hoặc thanh toán thật. Không dùng kết quả emulator để nhận đã nghiệm thu camera/authenticator trên thiết bị riêng.

## Phạm vi và cách kiểm

- U01: điện và nước đúng chủ, số tiền/kỳ/mã lấy từ bill máy chủ, hai draft cùng bill chỉ một thành công, retry không thu lần hai; history chỉ chứa entry sở hữu.
- U02: chuẩn hóa số di động Việt Nam, chặn số sai, mệnh giá phải có trong catalog và trong tập cho phép; không tin amount/price/owner/state client gửi.
- U03: số lượng vé nguyên 1-10, suất chưa bắt đầu, giá máy chủ, tranh chấp vé cuối, hết vé và thiếu tiền; không giữ chỗ trước OTP. KYC/TOTP/proof giữ đầy đủ, order không thành công khi xác thực chưa đủ.
- U04: phương thức INTERNAL bất biến, VNPAY chưa hoạt động nên bị chặn trước tạo đơn; đổi phương thức với cùng key bị conflict. Confirm song song cùng order chỉ một sale/debit. Lỗi dựng history rollback balance, bill, order, operation, ledger và counter.

Tiền đi qua engine draft/confirm dùng chung, không có endpoint cộng tiền trực tiếp hoặc callback tự tạo để nhận provider đã thanh toán. Order/bill hoặc sold, ledger, history whitelist, operation, TOTP/proof cùng commit. Kết quả thành công là kết quả mô phỏng trong hệ thống.

## Giới hạn nghiệm thu

VNPay checkout/IPN chưa tích hợp. Không tích hợp nhà cung cấp thật; chưa vé từng ghế/coupon, reservation TTL hoặc cấp vé thật. Danh sách Services hiện tối đa 30 đơn mới nhất; lịch sử tài khoản tiếp tục dùng phân trang hiện có. Composite index orders/ownerUid/createdAt mới chỉ nằm trong source, chưa deploy cloud; emulator không chứng minh index cloud đã có.

Authenticator riêng, camera/quyền/cancel trên thiết bị thật, accessibility/font lớn và nghiệm thu release vẫn cần kiểm riêng. Không thay đổi số dư/KYC cloud. Không commit, push hoặc deploy trong lượt triển khai này.

## Kết quả tự động

| Hạng mục | Kết quả |
|---|---|
| Backend toàn suite bản cuối | 145 passed, 2 skipped, 116,01 giây. Hai probe opt-in bỏ qua, không tính pass. Trong suite có 32 ca dịch vụ U01-U04; không cộng trùng các lượt chạy trước |
| API37 bốn dịch vụ | 1/1, 79,092 giây. Điện 325.000đ, nước 125.000đ, topup 50.000đ, 2 vé × 90.000đ; tất cả qua TOTP, confirm lặp không trừ thêm; SDK số dư/history khớp |
| API33 bốn dịch vụ | 1/1, 86,4 giây. Cùng phạm vi bằng fixture hóa đơn/catalog/checking riêng, không reset hóa đơn đã trả hoặc số dư để chạy lại |
| API37 Rules | 13/13, 6,274 giây. Query owner bill/order, catalog mô phỏng; chặn UID khác, NV đọc bill/order KH và mọi mobile write vào giá/state/sold/method |
| API33 Rules | 13/13, 10,363 giây, cùng các điều kiện đọc/ghi |
| API33 pending/recovery bản cuối | Hai process, mỗi ca 1/1: 6,553 và 5,254 giây; cùng operation/order, chặn new intent khi còn pending; recreation giữ destination và màu chữ đúng theme |
| Build và lint | assembleDebug/assembleDebugAndroidTest/lintDebug đạt, 0 lỗi, 9 cảnh báo nền; không suppression mới. testDebugUnitTest là NO-SOURCE, không coi là các ca unit test đã chạy |

Backend kiểm owner/KYC lại ở confirm; thiếu/sai proof của giao dịch trên 10 triệu không ghi tiền. Proof hợp lệ dùng fixture engine cô lập để kiểm consume cùng tiền/order/history, không phải bằng chứng camera thật. KYC ảnh public fixture đã được thử qua endpoint riêng, không dùng fixture engine để thay nghiệm thu thiết bị.

Lượt API33 đầu bị System UI ANR chiếm focus trước khi gửi lệnh tiền. Đã xác minh cửa sổ ANR, xử lý rồi chạy lại đạt; không tính lượt lỗi là pass. Các lượt đầu của API37 gồm timeout đường emulator đến host và kiểm chạm trước layout xong; đã sửa môi trường/chờ layout, không đổi điều kiện KYC/TOTP/proof. Bộ kiểm dùng ADB reverse loopback cho API/Auth/Firestore.

Kiểm ảnh API33 phát hiện Services thiếu trong danh sách giữ theme/destination qua recreation của MainActivity. Đã bổ sung vào cơ chế dùng chung và thêm assertion màu chữ; bản cuối API33 đã qua và ảnh sau rotation đã được xem. Ảnh ghi nhận dữ liệu mô phỏng, không có OTP hoặc secret enrollment.

API37 source UI cuối: pending và khôi phục hai process đều đạt 1/1 trong 20,162 và 17,864 giây, gồm assertion màu chữ sau recreation. Cold boot của lượt cuối có System UI ANR khiến runner process bị ngắt; đã xử lý đúng hộp thoại, chạy lại và ghi riêng lượt lỗi. Chưa lấy kết quả này làm nghiệm thu thiết bị thật.

Đã dừng các runtime kiểm thử local sau khi lưu bằng chứng. Rà candidate theo manifest đạt, không phát hiện giá trị credential local trùng trong source text; diff check đạt, index Git rỗng. Không commit, push, deploy hoặc thay dữ liệu cloud.

## Chuyển khác ngân hàng qua DemoBank mô phỏng - 17/11/2026

Phạm vi kiểm: hai process API riêng, Firestore MoneBank và SQLite DemoBank; toàn bộ dữ liệu/tài khoản/tiền là fixture cô lập. Không kết nối ngân hàng thương mại, chưa chứng minh yêu cầu kết nối thương mại; mức mô phỏng còn cần giảng viên chấp thuận nếu yêu cầu nghiệm thu thực tế khác. Không có frontend/logo riêng, nhiều đối tác hoặc hai chiều.

| Hạng mục | Kết quả quan sát |
|---|---|
| Backend toàn suite đầu | 157 passed, 2 skipped, 59,01giây; hai probe opt-in skip không tính PASS |
| Backend source cuối | 157 passed, 2 skipped, 61,31giây; gồm 12ca E01-E04 và hồi quy điện/nước/topup/phim, engine nội bộ, cash/savings/KYC/TOTP/proof |
| Mất HTTP response và restart thật | 4lần khởi động process (hai bên, trước/sau restart). Proxy bỏ response sau receiver commit. Một POST, một credit100.000, sender chỉ debit100.000, reserved về0, history khớp; query receipt đã có sau restart, không gửi lại khoản nhận |
| API37 xác thực/hold | 1/1,14,749giây. Chọn DEMOBANK trên Transfer, lookup tên máy chủ, review, TOTP fixture; balance1triệu chưa trừ, reserved100.000, history PENDING_EXTERNAL, OTP đã xóa khỏi input |
| API37 force-stop/reopen | 1/1,5,858giây. Cùng operationId, không tạo mới khi pending; recreation giữ đúng destination/theme, SDK đọc cùng khoản giữ và history pending |
| API37 settle sau restart backend/bật worker | 1/1,5,669giây. Cùng operation thành SUCCEEDED; SDK balance900.000, reserved0, history có một entry sở hữu; receiver balance100.000 và đúng một credit |
| API33 hồi quy | 2/2,48,961giây. DemoBank draft/recreation, SDK đọc history đã settle từ API37; đổi DEMOBANK→MONEBANK phải xóa lookup cũ và lookup lại trước draft nội bộ. Không confirm/gửi thêm khoản nhận DemoBank để lặp provider theo OS |
| API37 probe phiên SDK cô lập | 1/1,0,919giây. API login và SDK exchange custom-token, không log credential |
| Build/lint | assembleDebug/assembleDebugAndroidTest/lintDebug đạt,0lỗi/3cảnh báo nền. testDebugUnitTest NO-SOURCE, không coi là ca unit Android |

E01-E04 bao gồm hold và settlement cùng history/authentication transaction, đúng owner/KYC/type/số dư khả dụng, proof giao dịch lớn, rollback khi history lỗi ở cả lúc giữ và settle, hai confirm/worker đồng thời, receiver duplicate/hash conflict, timestamp/chữ ký sai, body bị đổi, receipt không xác minh hoặc sai binding giữ pending, từ chối chắc chắn giải phóng một lần, lease hết hạn và fencing worker cũ. Fixture receiver và clearing của ca engine tách riêng; không reset quỹ hoặc số dư cloud. Proof lớn dùng fixture engine, không thay camera/authenticator riêng.

Worker được tạm dừng bằng cấu hình trong hai bước Android pending/reopen, sau đó bật và restart backend để chứng minh job bền tự tiếp tục. Không có bypass KYC/TOTP/proof hoặc endpoint test trong source để ép thành công. Lỗi/timeout không tự release, kể cả quá TTL xác thực ban đầu. TOTP/proof consume tại commit giữ tiền, không consume lại khi worker settle. Hai bên không thể commit phân tán cùng lúc; pending/reservation/outbox và receipt bền bảo vệ giai đoạn giữa hai commit.

Lượt Android đầu chưa READY do môi trường emulator bị dừng/chưa ổn định; helper chụp ảnh khi chưa có Activity làm che lỗi gốc. Đã khởi động lại emulator, kiểm riêng API/SDK và sửa helper. Các lượt lỗi này không tính PASS. Một lượt backend dưới tải có154pass/2skip và3ca đồng thời nhận503 TRANSACTION_BUSY_RETRY_SAME_REQUEST (pay-once điện, confirm/worker và recovery TOTP). Sau dừng AVD/build/render, toàn suite chạy lại157pass/2skip; không thay kiểm tiền/bảo mật hoặc nuốt503 để lấy kết quả.

Đã xem ảnh pending/reopen/result API37 và draft API33. Màn Transfer dùng chung nhãn Chuyển tiền, chọn MONEBANK/DEMOBANK; pending/result dùng nút xem trạng thái, không yêu cầu lại TOTP. History không hiển thị pending là thành công. Outbox/operations/raw ledger vẫn private theo Rules hiện có; index outbox state/nextAttemptAt chỉ có trong source, chưa deploy cloud.

Giới hạn còn chờ: authenticator riêng/camera thật và thiết bị release; thử accessibility/font lớn; mức mô phỏng với giảng viên; mọi deployment/index/migration cloud. Không sửa số dư/KYC cloud, chưa commit/push/deploy. VNPay chưa triển khai trong lượt này.

Sau kiểm đã dừng backend/receiver, Auth/Firestore Emulator, AVD và Gradle daemon của lượt này; không còn listener hoặc AVD thử nghiệm. Giữ cấu hình bảo mật/SQLite/bằng chứng local. Rà cuối148candidate đều thuộc manifest,134file text không trùng giá trị credential local, diff check đạt/index rỗng. Không commit, push hoặc deploy.


## VNPay sandbox - code và kiểm độc lập, chưa nghiệm thu đầy đủ (18/11/2026)

PAY2.1.0 checkout, GET IPN/Return và server QUERYDR hiện có trong integration_service/banking router/config. Phương thức phim INTERNAL/VNPAY bất biến, giá và VND do server. VNPAY xác thực bằng KYC/TOTP/proof chung, không debit/credit/reserve balance MoneBank. Authorization pending/history/factor/proof atomic. Return/deep link chỉ điều hướng và tra server; không bao giờ ghi PAID.

Policy NO_HOLD: chỉ payment success đã xác minh mới bán capacity cùng order/fulfillment/history. Late callback không bị bỏ vì TTL. Đã thu tiền nhưng suất đã chiếu/thiếu vé/đổi catalog giữ PAID + REVIEW_REQUIRED, operation/history PAID_REVIEW; không tự refund. DB/history failure rollback và ACK99 để retry. QUERYDR ngoài transaction, owner-only, ít nhất5phút, xác minh checksum riêng. PAY không bắt buộc CurrCode trên callback, nên kiểm VND trong checkout/order và từ chối extension trái currency.

| Kiểm | Kết quả thực tế |
|---|---|
| Backend source cuối | 182 PASS, 2 SKIP, 11 warnings,146,15giây. Có hồi quy engine/sản phẩm/dịch vụ/DemoBank |
| Adapter integrations | 69 PASS, gồm25ca VNPay; callback ký bằng secret test riêng, không tính IPN sandbox thật |
| Hai KYCskip | Suite thiếu KYC_TEST_MODEL_DIR; hai ca face comparison và submission/review/evidence/proof chạy riêng model/ảnh public có sẵn đạt2PASS/10,33giây. Không tính skip làPASS, không thay thiết bị thật |
| Build app/test/lint source cuối | PASS21giây;0lỗi/11cảnh báo; không dùng build để suy UIđạt |
| HTTPS callback-only | Return200, unsigned IPN97; business API và health404. Public preflight đã qua, không là callback provider |
| API37 UI | ChưaPASS: lỗi cờ/endpoint fixture lúc đầu đã nhận diện; sau sửa loopback, Launcher/System UI ANR giữ focus. Test chưa hoàn tất authorize/browser/Back/return/reopen/result |
| API33 | Chưa chạy; chưa nhân đôi provider call theo OS |
| Merchant/IPN thật | Có private sandbox config và spikeSQLite cũ; terminal/IPN mới chưa xác minh/cấu hình, chưa checkout/IPN thật qua engine này |

Bộ adapter kiểm signature/merchant/ref/amount/currency/status/payDate/orderInfo/transactionNo sai; fake Return; IPN đồng thời/lặp/muộn; fulfillment thiếu capacity/suất đã chiếu; rollback history; auth/proof/KYC và account0; QUERYDR checksum/binding/status/timeout; late success sau lỗi provider xác minh. Một lượt đầy đủ trước có2FAIL (contention directIPN503 và fixture proof đã consume); sửa test HTTPACK99/retry đúng giao thức và proof binding, không hạ engine để qua test. Suite source cuối đã qua như bảng.

Người dùng cho phép tunnel tạm chỉ hai GET callback và tự đăng nhập portal. Chưa chỉnh terminal không được xác minh; browser automation đã dừng vì không xác định chắc currentURL. Không có thanh toán/thẻ thật, không sửa cloud KYC/balance, không deploy/commit/push. Luồng thanh toán qua cổng VNPay và giao diện sandbox đầu cuối vẫn chờ kiểm. Bằng chứng spike cũ không thay luồng mới. Các runtime/tunnel của đợt kiểm phải dừng sau lưu bằng chứng, giữ cấu hình/evidence local.

Tham chiếu chính thức đã tra: [PAY checkout, IPN và Return](https://sandbox.vnpayment.vn/apis/docs/thanh-toan-pay/pay.html), [QUERYDR/refund contract](https://sandbox.vnpayment.vn/apis/docs/truy-van-hoan-tien/querydr%26refund.html), [phân biệt Return/IPN](https://sandbox.vnpayment.vn/apis/docs/faqs/). Chỉ triển khai query, không tự mở API refund.


Chốt cuối18/11: đã dừng backend thanh toán VNPay, callback proxy/tunnel, Auth/Firestore Emulator, AVD API37 và Gradle daemon. Đọc lại không còn listener8001/8004/8080/9099/4400/4500/9150 hoặc ADB device. Giữ source/config/evidence local. Scanner148candidate trong manifest176 đạt, không trùng credential local; diff check đạt/index rỗng. Năm sơ đồ đã cập nhật/render; sequence có lỗi cú pháp Note ở lần đầu đã sửa và render lại. thanh toán VNPay CHƯA hoàn tất toàn bộ, xác thực trên thiết bị thật vẫn chờ; chưa commit/push/deploy.


### Chốt lượt tiếp thanh toán VNPay ngày18/11/2026 - kiểm Android độc lập đã tiến thêm

| Phần | Bằng chứng mới |
|---|---|
| API37 authorize/pending | 1/1,24,025giây (bằng chứng local lưu riêng). Services chọn VNPAY, review/TOTP, pending; checking0, history entries0. Lượt22,388giây trước có cùng ca đã PASS nhưng không cộng trùng |
| API37 process và forged return | 2/2,23,362giây (bằng chứng local lưu riêng). Restart backend thật + force-stop app, đọc cùng order; deep link có success/PAID giả qua Login/READY đến Services vẫn pending. Chỉ thêm test vào BankingFlowTest hiện có |
| API33 hồi quy | 1/1,25,984giây (bằng chứng local lưu riêng). Draft VNPAY, recreate cùng ID, checking0; không confirm, checkout hay gọi provider |
| Build test/lint | PASS97giây,0lỗi/11cảnh báo. Backend/app production không đổi trong lượt tiếp, không chạy lại182ca chỉ để lặp baseline |
| Đối chiếu server | Hai authorization attempts tạo2đơn pending emulator, mỗi order có đúng history tương ứng và entries0/checking0. Không mất đơn khi test logout; chưa order nào từ lượt này được gửi checkout provider |
| Browser/IPN thật | User tự login VNPay trong tab ngay trong chat. Dashboard đọc được; chuyển account-detail và tab khôi phục đều timeout CDP. Chưa xác minh/cập nhật terminal hoặc merchant IPN; không mở tunnel mới, không checkout/provider callback thật |

Cold boot cả hai AVD vẫn có Launcher/SystemUI ANR. Đã đóng đúng popup hệ thống được quan sát, sau đó focus bình thường và ca chạy lại mới PASS; không tính lượt ANR/timeout làPASS. Ca reopen đầu dùng cleanup logout đã xóa local recovery đúng policy; dùng cờ cờ kiểm emulator có sẵn để kiểm process death, không thay clearOperations hoặc hạ xác thực. API33 lượt đầu CHECKING/NONE timeout lúc có ANR, lượt sau ổn định mới qua. Ảnh pending/reopen/forged-return API37 và draft/recreate API33 đã xem, không OTP/secret. Không nhận ảnh view chụp trong lượt ANR là UIđạt.

API37 browser/Back qua checkout sandbox, Return HTTPS thực, PAID/result/fulfillment/history từ IPN provider vẫn CHƯA nghiệm thu; fake deep link chỉ chứng minh browser không có quyền chốt PAID. Bộ callback tự ký trước vẫn chỉ adapter. Thanh toán qua cổng VNPay CHƯA hoàn tất toàn bộ; xác thực trên thiết bị thật vẫn chờ authenticator riêng/camera thật, hai KYCskip giữ kết quả riêng2PASS fixture như biên bản trước. Không mở mốc sau hoặc deploy cloud.

Đã dừng backend, Auth/Firestore Emulator, API37/API33 AVD của lượt tiếp; Gradle dùng daemon một lượt đã thoát. Không mở tunnel mới trong lượt này. Kiểm không listener8001/8004/8080/9099/4400/4500/9150 và không ADB device. Source/config/evidence local được giữ. Không commit/push/deploy; index Git rỗng.

Tiến độ thanh toán VNPay 19/11 - đã có sandbox thật: portal lưu/đọc lại IPN HTTPS lượt mới (bằng chứng local lưu riêng, ảnh cờ kiểm emulator-19-merchant-ipn.jpg), GET/HMACSHA512. Preflight IPN/Return200, API nghiệp vụ/health404; unsigned IPN97 chỉ là reachability. API37 authorize/pending PASS1/25,979giây; export fixture và order trước provider thành công (cờ kiểm emulator-19-snapshot-pre, cờ kiểm emulator-19-order-before-provider). Chrome ban đầu đen do GPU/Skia; đổi AVD renderer swiftshader, không wipe, xử lý ANR hệ thống đúng quan sát. Các lượt timeout/ANR/401 helper đều FAIL, không cộng PASS. Test polling khi Main paused đã sửa dùng owner Firestore read-only, không hạ guard AuthRepository.

Đã thanh toán đúng một order Test90.000VND bằng thẻ/OTP NCB công khai trên sandbox.vnpayment.vn, người dùng xác nhận Điều khoản sandbox tại thời điểm bấm. ReturnHTTPS03:28:55.203Z và IPNHTTPS03:28:55.263Z ngày19/11 có cùng queryDigest trong bằng chứng local lưu riêng; IPN trả ACK00, không callback tự ký bằng secret merchant. Order ab8369ce92bab71cd5298f338f1ce6a1cc8929d1a4e55d05ede6726f5346d782 PAID/FULFILLED, providerStatus/Response00, operation/historySUCCEEDED, quantity1/catalogSold1, entries0/checking0/reserved0 (bằng chứng local lưu riêng). Bản export PAID đầy đủ Auth/Firestore đã thành công tại snapshot local lưu riêng Link Return thật mở lại Login có guard; ca instrumentation đăng nhập/reopen cùng ID đọc server PAID PASS1/6,086giây (bằng chứng local lưu riêng, ảnh bằng chứng local lưu riêng). Chưa gộp ca live instrumentation lỗi thành PASSend-to-end. Browser/Back pending và ca result/restart bổ sung đang kiểm; chưa chốt thanh toán VNPay hoàn tất toàn bộ. xác thực trên thiết bị thật vẫn chờ, baseline182PASS/2SKIP và hai KYCskip kiểm riêng2PASS giữ nguyên. Chưa commit/push/deploy.


### Chốt thanh toán VNPay ngày 19/11/2026 - sandbox thật đã thanh toán, chưa nghiệm thu toàn bộ

Đã có đúng một thanh toán VNPay sandbox Test90.000VND qua Chrome/API37, thẻ/OTP NCB công khai. Merchant IPN GET/HMACSHA512 được lưu/đọc lại; IPN HTTPS thật trả ACK00 lúc03:28:55Z. Server chốt PAID/FULFILLED, operation/historySUCCEEDED, quantity1/catalogSold1, checking/reserved0 và historyentries0. Return HTTPS chỉ hiển thị link; không tự cập nhật PAID. Ảnh/link/log nằm trong bằng chứng local lưu riêng và bằng chứng local lưu riêng dưới AI-chat/qa. Không dùng callback tự ký để thay bằng chứng này.

API37: authorize/pending1PASS25,979giây; reopen paid1PASS6,086giây; restart backend+force-stop app/reopen/result UI và owner Firestore read1PASS8,931giây; cùng pending order checkout/Back/resume/không debit1PASS10,821giây; reopen sau import/cooldown4091PASS4,959giây; forged Returnsuccess vẫn pending1PASS4,791giây. Đây là các ca có log riêng, không cộng lại baseline. API33 giữ hồi quy trước1PASS25,984giây, không gọi provider chỉ để đủ OS. Backend production không đổi trong lượt này: giữ baseline182PASS/2SKIP và integrations69PASS; hai KYC từng skip kiểm riêng2PASSfixture, không phải xác thực trên thiết bị thậtthiết bị. Build test cuốiPASS25giây. Audit manifest/credential và diff/index kiểm riêng sau cập nhật.

Các lượt FAIL giữ nguyên: Chrome GPU/Skia đen; cold-boot ANR SystemUI/processsystem; live harness gọi helper READY khi Mainpaused gây timeout/401; test Back quan sát accessibility chậm bấm dư. Đã đổi AVD sang swiftshader không wipe, sửa instrumentation dùng lifecycleMain và read-only Firestore trực tiếp, tái sử dụng helperBack. Không sửa guardproduction. Test live một phiên checkout→PAID→Return chưa có log PASSliền mạch; quan sát manual Return mở Login có guard, sau đăng nhập/reopen test đọc đúng paid/result. Không gộp các bằng chứng đó thành một test tự độngPASS.

Đối soát pending thực đã gọi QUERYDR một lần sau5phút nhưng API trả503VNPAY_QUERY_UNCERTAIN; chưa có phản hồi QUERYDR thật được xác minh thành công. Ca ban đầu kỳ vọng200FAIL, không tính PASS. Kiểm tiếp guard409VNPAY_QUERY_WAIT và GET/history/checking vẫn pending đạt. Không gọi lặp provider để làm đẹp kết quả, không đổi pending thành failed do đóng browser/TTL. Ca Back dùng một orderpending riêng sau reset factor của đúng test-customer trên emulator demo và enrollment/activate/TOTPđầy đủ; paidorder/KYC/capacity không bị reset. Không tác động cloud.

Đã export PAIDtrước dừng, rồi export/import lại Auth+Firestore thật giữ đúng cả paid và pending/sold1/history/checking0. Snapshot cuối snapshot local lưu riêng; con trỏ bằng chứng local lưu riêng. Đơnpaid vẫn tồn tại dù checkoutTTL đã hết. Snapshot không đưa vào Git. Đã dừng đúng tunnel/proxy/backend/Firebase/API37 của lượt này; không commit/push/deploy. IPNmerchant vẫn trỏ URLtunnel thử vừa dừng vì tabportal đã đóng, chưa restoreURLtrước đó; backup bằng chứng local lưu riêng giữlocal. Lượt sau phải import snapshot và cấu hình lại callbackHTTPS, không tạo lại order để giả recovery. Tênmerchant vẫnMoneBankDemo vì form chỉ cho sửaIPN, chưa đổi tên/đăng kýlại.

Thanh toán qua cổng VNPay tiến thêm bằng chứng sandbox thật nhưng CHƯA đánh hoàn tất toàn bộ: còn nghiệm thu Return/quayapp liền phiên và phản hồi đối soát thật được xác minh. V02-V04 sai trường/lặp/đồng thời/muộn/rollback vẫn dựa trên69caadapter có phân biệt, không tuyên bố đã gửi tất cả biến thể đó từ VNPay. xác thực trên thiết bị thật vẫn chờ authenticator riêng/camera thật; không mở mốc sau và không hạKYC/TOTP/proof.

Xác nhận dọn cuối19/11: không còn listener8001/8004/8080/9099/4400/4500/9150, ADBkhông device, không JavaGradleDaemon. Audit148candidate/manifest176PASS/findingsrỗng, diffcheckPASS/indexrỗng. Chưacommit/push/deploy.



### Chốt lượt tiếp thanh toán VNPay ngày 19/11 - Return đã đạt, QUERYDR còn chờ VNPay

Đã đọc manifest 176 và import snapshot cờ kiểm emulator-19-final trước sửa. Không dựng lại hoặc sửa trạng thái hai đơn cũ. Truy vấn pending qua service hiện có và một probe chỉ đọc trên order PAID đều nhận HTTP 200 với đúng hai trường vnp_ResponseCode=99, vnp_Message=Unexpected error, thiếu chữ ký/merchant/ref/amount/status. Probe PAID có thêm TransactionNo lấy từ order thật, không settle hoặc ghi order. Mã/phản hồi đã lọc ở bằng chứng local lưu riêng và bằng chứng local lưu riêng; không ghi secret, signature, raw request hay credential. Server trả 503 VNPAY_QUERY_UNCERTAIN và giữ trạng thái là đúng; chưa có cơ sở đổi validator hoặc kết luận merchant/IP sai. Tài liệu chính thức QUERYDR đã đọc lại: https://sandbox.vnpayment.vn/apis/docs/truy-van-hoan-tien/querydr&refund.html . Đã soạn hướng dẫn/nội dung hỏi VNPay tại bằng chứng local lưu riêng; chưa gửi email hoặc liên hệ thay người dùng.

Đã có thêm một thanh toán Test 90.000 VND để kiểm ca Return, không chạy thêm cho API33. Ca authorize qua enrollment/KYC/TOTP đầy đủ PASS 13,377 giây. Reset duy nhất factor fixture test-customer trên emulator để enrollment lại; KYC và các order đã trả giữ nguyên, recovery cũ được sao lưu local. IPN HTTPS thật ACK00 lúc 05:05:18.556Z; Return HTTPS lúc 05:05:18.703Z cùng digest. Order a84344d7d78f2e148b7f517620d10dcbd1e3f1354baf92ac5a7767092da7c7b7 PAID/FULFILLED; operation/history SUCCEEDED, entries0. Tổng hiện có hai order PAID và một pending cũ đã hết checkout TTL, sold2, checking/reserved0 (bằng chứng local lưu riêng). Không có đơn bị đánh failed do TTL hoặc đóng browser.

Test theo dõi checkout liền phiên có deadline 5 phút đã FAIL sau 307,031 giây trước khi thao tác thanh toán hoàn tất, giữ nguyên log bằng chứng local lưu riêng; không tính thành PASS. Đã chỉnh thời gian giám sát instrumentation theo 15 phút checkout và thêm chế độ chỉ kiểm Return của order đã được IPN thật xác minh. Không thanh toán lần ba. Ca Return HTTPS → Chrome → bấm Quay lại MoneBank → Login/Main READY → cùng order SUCCEEDED từ server/owner Firestore → result UI PASS 44,261 giây (bằng chứng local lưu riêng, ảnh bằng chứng local lưu riêng). Ca này mở lại endpoint Return không có query, không tự ký hoặc giả provider callback; bằng chứng checkout/IPN thật nằm riêng, không gọi là một ca checkout-to-result tự động PASS duy nhất.

Chỉ đổi BankingFlowTest trong phạm vi source lần tiếp này; production backend/app không đổi. Build test PASS 49 giây. Giữ baseline backend182PASS/2SKIP, integrations69PASS và hai KYC từng skip kiểm riêng2PASS; không cộng skip thành PASS, không thay nghiệm thu xác thực trên thiết bị thật. API33 giữ hồi quy đã có, không gọi provider lặp chỉ để đếm máy. V02-V04 malformed/duplicate/concurrent/late/rollback vẫn là bằng chứng adapter phân biệt với hai thanh toán sandbox thật.

Đã export snapshot cuối đầy đủ Auth/Firestore tại snapshot local lưu riêng; bằng chứng local lưu riêng đã trỏ vào snapshot này. IPN merchant đã phục hồi đúng bằng chứng local lưu riêng, GET/HMACSHA512, lưu và đọc lại restored=true; ảnh cờ kiểm emulator-next-ipn-restored.jpg. Đó là URL thử nghiệm cũ được phục hồi, không khẳng định endpoint cũ đang chạy. Các cấu hình HTTPS mới và bằng chứng vẫn giữ local. Đã dừng đúng callback tunnel/proxy/backend/Firebase/API37 của lượt tiếp; kiểm listener/ADB và audit cuối ghi riêng. Chưa commit, push, deploy Rules/index/API hoặc mở mốc sau.

thanh toán VNPay chưa đánh hoàn tất toàn bộ: phần Return/quay app/result đã có PASS; giới hạn còn chờ là phản hồi QUERYDR sandbox hợp lệ/có chữ ký hoặc hướng dẫn cấu hình chính thức từ VNPay. Không yêu cầu secret trong chat. xác thực trên thiết bị thật vẫn chờ authenticator riêng/camera thật; KYC/TOTP/proof giữ nguyên.

Xác nhận dọn lượt tiếp19/11: không còn listener8001/8004/8080/9099/4400/4500/9150 hoặc ADBdevice/JavaGradleDaemon. Audit148candidate/manifest176PASS/findingsrỗng; diffcheckPASS/indexrỗng. Đã xem ảnh Return/result và IPNrestore. Chưacommit/push/deploy.


Quyết định người dùng 19/11: giữ nguyên tên merchant MoneBank Demo, hủy yêu cầu đổi tên; đây không còn là việc chờ hoặc điều kiện thanh toán VNPay. Đã bỏ mục đổi tên khỏi mẫu hỗ trợ VNPay. Phần thanh toán VNPay còn chờ duy nhất là nghiệm thu phản hồi QUERYDR thật hợp lệ; endpoint hiện trả99 Unexpected error thiếu chữ ký cho cả pending và PAID, chưa xác định nguyên nhân. Người dùng chỉ cần trả lời email cấp merchant bằng mẫu bằng chứng local lưu riêng và chia sẻ phản hồi kỹ thuật không chứa secret. Khi có hướng dẫn, tiếp tục cấu hình/sửa trong phạm vi được phép và kiểm trên snapshot hiện có; không tạo lại đơn cũ. Không khởi động runtime hay gọi provider thêm trong lượt cập nhật này. xác thực trên thiết bị thật vẫn chờ thiết bị riêng.


Tra cứu bổ sung19/11: đã đọc contact/FAQ/PAY/QUERYDR chính thức. Không bắt buộc chờ mail cấp merchant: có thể gửi mới kythuatctt@vnpay.vn, hoặc gọi *3388/02438291291 để chuyển kỹ thuật tích hợp; hotro@vnpay.vn là CSKH. https://sandbox.vnpayment.vn/apis/contact/ . Mã99 chỉ là lỗi khác, chưa xác định nguyên nhân. Một probe QUERYDR chỉ đọc trên cùng orderPAID với IP public egress đúng nghĩa tài liệu vẫn HTTP200/provider99 Unexpected error thiếu chữ ký; không sửa validator, không thanh toán/settle lại. Bằng chứng bằng chứng local lưu riêng, IP và credential không in. Chỉ mở Auth/Firestore demo từ cờ kiểm emulator-next-final để đọc, không backend/tunnel/AVD; dữ liệu không đổi, snapshot giữ nguyên. Đã cập nhật mẫu hỗ trợ với nhiều kênh, chưa gửi email/gọi điện. thanh toán VNPay còn chờ nghiệm thu QUERYDR; tên merchant giữ nguyên theo user, xác thực trên thiết bị thật vẫn chờ thiết bị riêng.


Kết quả thử lại theo user lúc20:10:22 GMT+7 ngày19/11: đúng một QUERYDR chỉ đọc trên cùng PAID order, requestId mới và IP public, nhận HTTP200 sau131ms; body vẫn provider99 Unexpected error, thiếu chữ ký và các trường binding. Không có timeout/network exception trong lần này, nên chưa có bằng chứng mạng yếu gây lỗi; chưa kết luận nguyên nhân99. Order giữPAID, không thanh toán/settle mới. Bằng chứng bằng chứng local lưu riêng có timestamp/roundtrip, không credential/IPraw. Đã dừng đúng Auth/Firestore emulator của lượt thử; không mở tunnel/backend/AVD, snapshot cờ kiểm emulator-next-final không đổi. thanh toán VNPay còn chờ QUERYDR hợp lệ, xác thực trên thiết bị thật giữ nguyên; không yêu cầu người dùng gửi email trong lượt này và chưa gửi thay. Chưa commit/push/deploy.


Kết quả kiểm SIT19/11 sau user tự đăng nhập: đã chọn đúng terminal MoneBank Demo/TMN hiện có. Hướng dẫn SIT yêu cầu2giao dịch dừngOTP để chuẩn bị case callback/IPN; không tạo thêm giao dịch và không bấm Tiến hành kiểm tra. Danh sách giao dịch và DS GD đã test trống, menu Tìm kiếm giao dịch có sẵn trả Whitelabel403Forbidden (20:30:22ICT), đã Back bình thường, không thử bypass. Chưa thấy công cụ xử lý QUERYDR trong các menu/hướng dẫn được phép truy cập; không suy SIT không có chức năng nào khác. Lưu cờ kiểm emulator-sit-instructions.txt, cờ kiểm emulator-sit-search-403.txt, cờ kiểm emulator-sit-tested-list.txt và ảnh cờ kiểm emulator-sit-tested-list.jpg. Chụp403 ban đầu không được nên không có ảnh403; không thay bằng ảnh giả. Đã bổ sung mẫu thư. Bước tiếp: user gửi thư MỚI To support.vnpayment@vnpay.vn (mail cấp sandbox), Cc kythuatctt@vnpay.vn (contact kỹ thuật chính thức); chưa gửi thay user. Không mở runtime, sửa IPN, thanh toán hay chạySITcase. thanh toán VNPay QUERYDR/xác thực trên thiết bị thật vẫnpending theo bằng chứng.



## Bản đồ, vị trí và tuyến đi bộ - 19/11/2026

Đã nối Branch, MapViewModel, MapFragment/fragment_map, IntegrationRepository và API/server hiện có trong allowlist. MapLibre Native 13.7.1 OpenGL dùng Java/XML/ViewBinding, OSM raster HTTPS; attribution luôn thấy, User-Agent MoneBank, native cache theo HTTP headers, prefetchZoomDelta=0, không bulk/offline hoặc disk cache phụ. Key HeiGIT chỉ env server; so khớp credential trong APK không có phát hiện. Không Google Maps/Routes/billing, WebView/Leaflet hoặc engine/wrapper riêng.

Firestore branches đọc toàn tập published=true; Rules chỉ cho phiên active đọc published và cấm client ghi. Create-only seed chỉ dùng emulator demo. Bộ 5 điểm là POI ngân hàng tham chiếu OSM tại TP.HCM, không phải chứng nhận chi nhánh MoneBank thật; tất cả entranceVerified=false. Origin emulator [106.695,10.776]. Backend kiểm Firebase principal, tự lấy tập branches, foot-walking/shortest, metadata binding, LineString/distance/duration và snap tối đa20m. Cache RAM/cooldown/in-flight/ngân sách/ngắt timeout/quota không thay tối ưu đường bộ; không Haversine/fastest/đường thẳng thay tuyến.

Hai lượt live có mục đích riêng: lượt service đọc tập Firestore và lượt Android→API→HeiGIT có guard/LocationManager, mỗi lượt đúng5 request, tổng10; không retry khi thiếu tuyến. Cả hai nhận3/5 tuyến hợp lệ, hai đích BIDV/Sea Bank NO_ROUTE với radiuses20m. Metadata trả foot-walking/shortest; graph/provider10.1.1. Quota cuối1990/2000. nearestBranchId=null, chỉ vẽ tuyến tham khảo và hiện PARTIAL. Cổng vào/quyền đi qua và toàn tập chi nhánh thực tế chưa xác minh, nên chưa nghiệm thu yêu cầu gần nhất/shortest toàn tập.

Android test dùng Firebase demo cô lập, vị trí emulator là giả lập. Precise/approximate/denied/GPS-off, null/stale, callback cũ, double-click/cooldown, rotation/foreground và reopen có kết quả bên dưới. Approximate dùng quyền thật với fix inject sai số1000m để kiểm chặn tuyến; fix GPS khác đi qua LocationManager/geo fix, không phải GPS thiết bị thật. UI replay đọc kết quả provider đã lưu; ca live-server dùng mạng/API/provider thật và kiểm rotation chỉ một request API. Test chụp framebuffer chỉ clear FLAG_SECURE trên Activity fixture; production giữ nguyên.

| Ca Android | Kết quả |
|---|---|
| api37-native-final | PASS, 20.516 giây |
| api37-approximate | PASS, 12.454 giây |
| api37-denied | PASS, 12.012 giây |
| api37-gps-off | PASS, 13.832 giây |
| api37-callbacks-final | PASS, 4.773 giây |
| api37-provider-final | PASS, 16.701 giây |
| api33-native-verified | PASS, 33.787 giây |
| api33-provider-final | PASS, 27.107 giây |
| api33-callbacks | PASS, 28.751 giây |
| api33-session-guard | PASS, 32.417 giây |
| api33-live-server | PASS, 27.807 giây |
| api33-dns-native | PASS, 52.42 giây |

Backend toàn suite:198PASS/2SKIP/1FAIL; FAIL do runner cwd khiến subprocess backend.seed không import được, kiểm riêng sau sửa runner1PASS. Bộ routing/Rules cuối20PASS,69deselected, gồm auth/input, published-only/deny writes, so toàn tập theo distance, shortest/profile/origin binding, geometry/snap, thiếu tuyến, timeout/429/quota0, cache/in-flight/budget. Không cộng các lượt kiểm lại thành tổng PASS mới. Hai KYCskip không thay nghiệm thu thiết bị riêng. Không gọi VNPay thật trong lượt bản đồ; các adapter cũ chỉ là hồi quy mock.

Build/lint production cuối PASS,0 lỗi/20cảnh báo; test APK build riêng PASS. APK gom4ABI: ELF arm64/x86_64 và zip offsets native đạt16KB; ELF32bit MapLibre là4KB. Runtime API37/API33 chỉ x86_64/page4096, không nhận runtime16KB, arm64 hoặc máy thật PASS. Ba sơ đồ ảnh hưởng đã render; ERD/sequence tiền không đổi.

Bằng chứng nền: API37 thấy OSM/nhãn Việt Nam từ cache native. API33 ca live thấy markers/tuyến nhưng nền đen, không tính raster PASS. Các lượt HTTP observer ban đầu0request mạng, nên không dùng số0 để khẳng định User-Agent/header/cache live mới đã đạt; bằng chứng HTTP304/headers của spike trước giữ phạm vi riêng. AVD33 ping tile.openstreetmap.org báo unknown host; đã thử khởi động lại Wi-Fi một lần và cold boot với DNS explicit, kết quả cập nhật ở phần cuối. Có cảnh báo nền trống/chưa đủ ngay trên màn hình.

Các FAIL giữ log riêng: JAVA_HOME cũ không tồn tại; Gradle cache bị sandbox chặn trước khi dùng quyền phù hợp; pytest cwd; test init HTTP observer trước MapLibre; AVD10.0.2.2 timeout (chuyển ADB reverse loopback); SystemUI ANR trên cả hai AVD; screenshot sau rotation gặp FLAG_SECURE; GPS emulator không đặt isMock, đã ghi nhãn ranchu/goldfish mà không thay xác thực. Không lấy ảnh/log trong lượt lỗi làm PASS. Desktop capture cửa sổ AVD ngoài monitor thất bại; đã xử lý popup qua Android harness sau khi quan sát framebuffer, không đổi bảo mật Windows.

xác thực trên thiết bị thật vẫn chờ authenticator riêng/camera thật, không hạ KYC/TOTP/proof. thanh toán VNPay QUERYDR99 giữ pending, không gọi lại sandbox payment/query. Rules/index/API không deploy; số dư/KYC cloud không đổi. thanh toán VNPay snapshot cũ giữ nguyên, snapshot bản đồ lưu riêng khi dừng. Chưa commit/push/deploy hoặc mở chatbot/đóng gói phát hành.


Kết quả khắc phục DNS cuối: cold boot API33 với -dns-server 1.1.1.1,8.8.8.8 đã phân giải tile và kết nối được. Ca native sau DNS PASS52,420giây; observer gắn thêm vào đúng HTTP client factory production ghi14HTTP,5HTTP304,0vi phạm HTTPS/User-Agent MoneBank/no-cache/response cache headers/conditional validators. Nền OSM/nhãn Việt Nam/markers/tuyến và attribution đã xem trong framebuffer. Không xóa native cache hoặc ép tải tile; chỉ viewport người dùng đang xem. Không nâng quota/provider hoặc gọi routing thêm cho lượt này.

Ảnh docs/evidence/13-walking-route.png là native render sau DNS với replay kết quả provider đã lưu, vị trí ghi rõ giả lập; không gán ảnh đó thành một lượt provider mới. Bằng chứng Android→API→HeiGIT thật có log PASS27,807giây, JSON chuẩn hóa riêng và ảnh trước sửa DNS (nền đen được giữ, không tính raster PASS). Bằng chứng OSM + routing đã được kiểm theo các pha có phân biệt; không ghép ảnh hoặc chỉnh ảnh để giả một ca live liền phiên.

Đã export Auth/Firestore bản đồ riêng thành công trước dừng, giữ snapshot thanh toán trước không đổi. Đã dừng đúng AVD/backend/Auth/Firestore/ADB của lượt này, listener kiểm cuối ghi ở biên bản local. Source/config/evidence local được giữ, index rỗng, chưa commit/push/deploy. Yêu cầu vị trí/markers/permission trong phạm vi emulator đã có bằng chứng; walking nearest/shortest toàn tập vẫn PARTIAL vì2NO_ROUTE và cổng chưa xác minh, không đổi nghĩa yêu cầu.


Kiểm dọn cuối: không còn qemu/emulator, GradleDaemon hoặc listener8001/8004/8080/9099/4400/4500/9150/5037. Snapshot riêng đã export; source/config/evidence giữ local. Nút Cài đặt dẫn tới GPS khi GPS tắt và tới quyền app khi approximate/denied; chỉ điều hướng, không tự cấp quyền. Thay đổi điều hướng cuối kiểm build/lint, không nhận đã thao tác cấp quyền trên máy thật. Audit155candidate/manifest176 không phát hiện credential; diffcheckPASS, indexrỗng. Chưa commit/push/deploy.


Rà dữ liệu công khai bổ sung19/11: năm POI OSM chưa có entrance tag; các gate gần không chứng minh là cổng ngân hàng và có gate private/no-access. KEB Hana có nguồn chính thức không thống nhất: [trang giới thiệu mobile](https://global.1qbank.com/lounge/hochiminh/et/introapp/) còn địa chỉ93NguyễnDu, còn [điều kiện thẻ hiệu lực14/03/2025, trang14](https://global.1qbank.com/lounge/hochiminh/et/common/download/Terms%20and%20Conditions%20FOR%20DEBIT%20CARD_IND_VN-revised%2003.2025__.pdf) ghi The Hallmark15TrầnBạchĐằng. Điểm tên Bank POI chỉ có nhãn OSM tiếng Anh Exim từ2019, chưa xác minh chi nhánh hiện hành. Vì vậy vẫn chưa chốt cổng/nearest toàn tập; cần rà catalog theo địa bàn demo, không chỉ gọi lại tuyến hoặc nới snap. Không thay dữ liệu đầu vào trong lượt rà này, không có live routing mới.


### Xác nhận giới hạn VNPay ngày 23/11/2026

Người dùng đã cung cấp nguyên văn phản hồi hỗ trợ: VNPay không hỗ trợ API query/refund cho thông tin test tự đăng ký qua link dev; muốn hỗ trợ đầy đủ phải làm việc qua kinh doanh và cung cấp thông tin đăng ký kinh doanh. Nguồn là nội dung email người dùng chuyển vào chat, chưa đọc độc lập email/header; lưu tại bằng chứng local lưu riêng. Phản hồi này xác nhận giới hạn loại tài khoản, không tiếp tục coi QUERYDR99 là lỗi mạng hoặc lỗi còn có thể giải quyết bằng retry không đổi cấu hình. Không kết luận riêng nguyên nhân SIT403 vì thư không giải thích phần đó.

thanh toán VNPay: PAY/checkout, IPN HTTPS thật, PAID/fulfillment/history không debit checking và browser/Back/pending/reopen/Return/result đã có bằng chứng như biên bản19/11. QUERYDR code/adapter có kiểm tự động nhưng không nghiệm thu được trên merchant tự đăng ký hiện tại. Trạng thái là PARTIAL_PROVIDER_CAPABILITY_LIMIT, không đánh thanh toán VNPay hoàn tất toàn bộ và không đổi các ca FAIL/SKIP lịch sử thành PASS. Không hạ kiểm chữ ký hoặc lấy dữ liệu browser/portal để tự chốt tiền. Giữ snapshot, đơn đã trả và pending.

Không cần gọi lại QUERYDR hoặc thanh toán thêm bằng tài khoản này để tìm cách hết99. Không tự đăng ký merchant mới, liên hệ kinh doanh, gửi giấy đăng ký kinh doanh, đổi key, dùng tiền/thẻ thật hoặc deploy. Chỉ xem xét nghiệm thu QUERYDR khi người dùng giao riêng và có quyền/cấu hình được provider hỗ trợ. bản đồ và tuyến đi bộ tiếp tục theo bằng chứng và tiến độ riêng hiện có; không mở hoặc đánh hoàn tất thêm mốc. xác thực trên thiết bị thật vẫn chờ authenticator riêng/camera thật. Lượt cập nhật này chỉ sửa tài liệu/bằng chứng, không mở runtime, gọi provider hoặc sửa cloud/source production; chưa commit/push/deploy.


## Kiểm bản đồ tại Tôn Đức Thắng và phố đi bộ Nguyễn Huệ, 23/11/2026

Bộ dữ liệu hiện tại gồm năm điểm tham chiếu: Vietcombank Mỹ Toàn, VPBank Hưng Vượng, VietinBank chi nhánh TP.HCM, VPBank chi nhánh TP.HCM và Bangkok Bank chi nhánh TP.HCM. Địa chỉ đối chiếu nguồn ngân hàng và vị trí tham chiếu OpenStreetMap; đây không phải năm chi nhánh thật của ứng dụng. Cả năm cửa vào vẫn chưa được xác minh. Catalog cũ được giữ để truy nguyên, ngừng công bố trong emulator; thao tác thay bộ dữ liệu kiểm có transaction, kiểm bảo vệ dữ liệu ngoài catalog và chạy lại không tạo trùng. Không thay dữ liệu cloud.

| Điểm xuất phát giả lập | Kết quả tra cứu toàn bộ năm điểm | Tuyến tham khảo có khoảng cách nhỏ nhất trong phần có dữ liệu |
|---|---|---|
| Ngoài cổng 1 Đại học Tôn Đức Thắng, phía Nguyễn Hữu Thọ | 4/5 tuyến, 5 request, khoảng 26,772 giây cho bài kiểm Android | Vietcombank Mỹ Toàn, 1.288,9 m, 928 giây |
| Phố đi bộ Nguyễn Huệ, phía nam tượng đài Hồ Chí Minh | 4/5 tuyến, 5 request, khoảng 21,600 giây cho bài kiểm Android | Bangkok Bank, 694,5 m, 500 giây |

Hai lượt đi qua ứng dụng Android, xác thực phiên, máy chủ local và HeiGIT thật, mỗi lượt chỉ một request từ ứng dụng. Rotation không phát sinh request thứ hai. Khoảng cách và thời lượng lấy từ dịch vụ với `foot-walking` và `shortest`; kiểm metadata ràng buộc tọa độ, geometry và độ lệch nối đường tối đa 20 m. Không dùng khoảng cách thẳng hoặc chế độ nhanh nhất để thay kết quả. Trong cả hai lượt, VPBank Hưng Vượng chưa có tuyến ở ngưỡng này. Không tăng ngưỡng, loại điểm khỏi tập so sánh hoặc tự xác nhận cửa vào để làm đủ kết quả. `nearestBranchId` vẫn null và giao diện ghi kết quả một phần.

Dữ liệu định tuyến trả phiên bản 10.1.1, nguồn OpenStreetMap ngày 15/11/2026 và graph ngày 16/11/2026. Đây không phải dữ liệu giao thông hoặc rào chắn thời gian thực. Sau mười request, header báo còn 1.990/2.000 trong cửa sổ hạn mức của tài khoản. Không gọi dịch vụ định tuyến thêm để chụp ảnh hoặc sửa hiển thị.

Lượt kiểm Tôn Đức Thắng đầu tiên hết hạn chờ vị trí trên AVD mới khởi động, chưa đến bước tìm tuyến; giữ log thất bại và không tính là đạt. Lượt sau nhận vị trí qua LocationManager và đạt. Mọi vị trí đều giả lập, chưa chứng minh GPS ngoài thực địa. Khi xem ảnh phát hiện khung bản đồ bị thu hẹp bởi thông báo dài. Đã sửa căn khung sau layout, bảo vệ callback theo view/route hiện hành. Kiểm replay xác nhận toàn bộ geometry nằm trong viewport, giữ kết quả khi rotation và không gọi định tuyến lặp. Ảnh minh chứng cuối là native render từ kết quả thật đã lưu, không phải lần gọi provider mới.

Hai mươi mốt kiểm tra máy chủ về quyền, dữ liệu, định tuyến, timeout, HTTP 429, hạn mức, cache, yêu cầu đang chạy và thay catalog đạt; 69 kiểm tra không thuộc lượt chọn này. Không lấy số này thay tổng kiểm tra lịch sử. Bộ quyền chính xác/gần đúng/từ chối, GPS tắt, vị trí null/cũ và lifecycle trước đó giữ phạm vi emulator như biên bản. Cấu trúc APK 64 bit có căn chỉnh ELF và vị trí native trong ZIP phù hợp 16 KB; thư viện MapLibre 32 bit vẫn căn chỉnh ELF 4 KB. Chưa kiểm runtime 16 KB, arm64 hoặc thiết bị thật. Không tìm thấy key định tuyến trong mã Dalvik hoặc tài nguyên APK khi so trong bộ nhớ.

Nguồn bản đồ dùng MapLibre Native 13.7.1. [HeiGIT thông báo ngày 22/10/2026](https://heigit.org/changes-in-the-openrouteservice-universe/) thay hai web client và đóng URL API cũ; ứng dụng dùng `api.heigit.org/openrouteservice`, không dùng URL cũ. Điều này không phải thông báo ngừng dịch vụ. Máy chủ tile OpenStreetMap vẫn [phục vụ theo khả năng, không có cam kết uptime](https://operations.osmfoundation.org/policies/tiles/). Cần kiểm kết nối và hạn mức trước buổi trình bày 04/12; không thể cam kết trước tình trạng dịch vụ ngày đó.

Kết luận nghiệm thu: bản đồ, đánh dấu, vị trí và vẽ tuyến đã có bằng chứng emulator; tìm chi nhánh gần nhất theo đường đi bộ còn một phần vì thiếu một tuyến và chưa xác minh cửa vào. Xác thực trên thiết bị riêng vẫn chờ; giới hạn query/refund VNPay theo phản hồi hỗ trợ ngày 23/11 giữ nguyên, không gọi lại VNPay. Chưa commit, push hoặc deploy.


Để nghiệm thu đúng cửa vào: đối chiếu từng điểm trong danh sách năm địa chỉ hiện tại bằng ảnh mặt tiền hoặc nguồn công khai cho thấy cửa dành cho khách và vị trí cửa trên bản đồ. Cần phân biệt cửa ngân hàng với cổng tòa nhà, kiểm quyền đi bộ và đường tiếp cận công cộng. Chưa cần đi kiểm tra năm điểm cũ. Không cung cấp vị trí nhà hoặc secret. Nếu chỉ có tọa độ trung tâm tòa nhà/nhãn ngân hàng thì vẫn ghi chưa xác minh. Sau khi có bằng chứng cửa, cập nhật đúng tọa độ cửa vào và kiểm lại toàn bộ tập công bố khi hạn mức cho phép; chỉ hoàn tất khi có đủ tuyến hợp lệ, chứng minh chế độ ngắn nhất và không còn cửa chưa xác minh.


Kiểm cuối ngày 23/11: build ứng dụng và bộ kiểm Android, lint đạt trong 54 giây. Ca căn khung/replay, lifecycle/rotation đạt trên API37 trong 22,530 giây và API33 trong 33,581 giây; kiểm callback cũ trên API37 đạt 6,657 giây. Observer tile ghi API37 có 8 request/8 phản hồi 304, API33 có 10 request/2 phản hồi 304, không phát hiện vi phạm đã kiểm. Ảnh 13 là replay native Nguyễn Huệ đã sửa căn khung; ảnh hai lượt gọi thật trước sửa được giữ riêng, không nhận ảnh replay là lượt gọi dịch vụ mới. Đã xuất snapshot Auth/Firestore riêng cho bản đồ, giữ nguyên snapshot thanh toán. Cấu hình, source và bằng chứng lưu local.


Xác minh dọn cuối: không còn tiến trình thử bản đồ, AVD, Gradle hoặc listener local trên các cổng đã kiểm; runtime thử đã dừng, snapshot/source/cấu hình/bằng chứng local vẫn được giữ. Index Git rỗng, chưa commit/push/deploy.


## Rà nguồn cửa vào chi nhánh ngày 24/11/2026

Đã đối chiếu thêm dữ liệu nhúng trong [mạng lưới chính thức VPBank](https://www.vpbank.com.vn/chi-nhanh-va-atm). Vị trí chi nhánh Hưng Vượng tại 17 Bùi Bằng Đoàn lệch khoảng 22 m so với điểm OSM đang dùng; vị trí chi nhánh Hàm Nghi lệch khoảng 12 m. Đây là chênh lệch vị trí tham chiếu, không phải khoảng cách tuyến đi bộ. Trang không xác nhận pin là cửa dành cho khách; các điểm chi nhánh và máy giao dịch có thể dùng chung vị trí. Vì vậy chưa thay tọa độ hoặc xác nhận cửa chỉ để đạt ngưỡng nối đường.

Phép kiểm cục bộ trên đoạn đường trong dữ liệu OSM đã lưu cho thấy điểm Hưng Vượng cách đường Bùi Bằng Đoàn khoảng 20,9 m, vượt ngưỡng 20 m của lần tìm tuyến trước. Đây là dấu hiệu để kiểm vị trí cửa, không phải bằng chứng kết luận nguyên nhân lỗi từ dịch vụ. Không dùng phép đo này để xếp hạng chi nhánh, thay tuyến đi bộ hoặc vẽ đường thẳng dẫn khách đến cửa.

[Thông báo di dời VPBank](https://www.vpbank.com.vn/tin-tuc/tin-vpbank/2021/thong-bao-vpbank-tan-hung-chinh-thuc-doi-ten-thanh-vpbank-hung-vuong-vat-hay-doi-dia-diem-hoat-dong) xác nhận địa chỉ, nhưng ảnh đính kèm chỉ là bảng thông báo chữ, không cho thấy cửa thực tế. Vietcombank Mỹ Toàn có nguồn di dời và nhãn địa chỉ OSM phù hợp, song chưa có bằng chứng cửa. VietinBank vẫn dùng vị trí tâm tòa nhà. Bangkok Bank có [địa chỉ G01/tầng trệt và lầu 1 tại 35 Nguyễn Huệ](https://www.bangkokbank.com/en/fragments/accordions/fragments/accordions/vietnam-contact-details), nhưng nhãn số nhà không chứng minh cửa. Các node cửa gần đó thuộc Bitexco; node cửa chính gần VPBank Hàm Nghi thuộc Bảo tàng Mỹ thuật. Đã loại các cửa này khỏi bằng chứng xác nhận ngân hàng.

Kết quả rà chưa đủ để chứng nhận năm cửa vào hoặc sửa điểm đến. Giữ bộ công bố và các cờ chưa xác minh; kết quả tìm đường thật gần nhất vẫn là lần kiểm ngày 23/11 với bốn trong năm tuyến ở mỗi khu vực. Lượt rà này không gọi định tuyến/VNPay, không mở emulator/máy chủ, không sửa code, dữ liệu cloud hoặc snapshot. Chưa commit, push hoặc deploy. Cần ảnh/nguồn hiện hành ghép được đúng ngân hàng, số nhà, cửa dành cho khách và vị trí cửa, sau đó mới cập nhật tọa độ và kiểm lại toàn tập.

## Trợ lý MoneBank trên Android - 24/11/2026

Khách hàng mở trợ lý từ trang chủ. Câu hỏi chung bằng tiếng Việt đi qua Firebase AI Logic Java Futures tới Gemini Developer API. Ứng dụng kiểm cấu trúc JSON, chỉ chấp nhận ba hành động mở màn hình và đối chiếu lại phiên khi bấm nút. Lịch sử nhận kỳ theo định dạng YYYY-MM, từ năm 2000 đến 2100. Nút mở dịch vụ chỉ chọn sẵn loại dịch vụ. Khách hàng tự thực hiện mọi bước lập yêu cầu, kiểm tra và xác nhận.

Trên Android 17 (API 37), bốn lượt gọi thật đã trả lời câu hỏi về mã xác thực theo thời gian, mở hóa đơn điện, mở nạp điện thoại và mở lịch sử tháng 10 năm 2026. Bộ lọc trên màn lịch sử hiển thị đúng 2026-10. Tài khoản kiểm thử đăng nhập qua dịch vụ cục bộ. App Check dùng thông tin đăng ký debug của ứng dụng. [Ảnh ba hành động trong hội thoại](../evidence/14-chat-actions.png).

Hạn mức miễn phí của gemini-3.5-flash-lite trên project ngày 24/11/2026 là 15 yêu cầu/phút, 500 yêu cầu/ngày và 250.000 token đầu vào/phút. Ứng dụng có trạng thái chờ và thông báo lỗi riêng cho mạng, hạn mức, chứng thực ứng dụng và phản hồi không hợp lệ. [Model được hỗ trợ](https://firebase.google.com/docs/ai-logic/models), [hạn mức Firebase AI Logic](https://firebase.google.com/docs/ai-logic/quotas), [cấu trúc JSON](https://firebase.google.com/docs/ai-logic/generate-structured-output) và [App Check](https://firebase.google.com/docs/ai-logic/app-check).

Chỉ câu hỏi chung và tối đa hai lượt hỏi đáp trước được dùng làm ngữ cảnh. Bộ lọc trên thiết bị giới hạn từ vựng và chỉ chấp nhận chữ số trong cụm tháng hoặc năm. Một câu hỏi hợp lệ có thể cần diễn đạt lại. Trợ lý không đọc kho ảnh định danh, lịch sử tài chính hay thông tin đăng nhập. Bản phát hành đã biên dịch với Play Integrity. Chứng thực bản phát hành trên thiết bị và kênh phân phối thực tế còn chờ kiểm.

Trên Android 17 và Android 13, kiểm thử có kiểm soát đã xác nhận nút Gửi bị khóa khi đang chờ, hội thoại giữ được khi xoay dọc/ngang, và các phản hồi JSON sai hoặc yêu cầu chuyển tiền bị từ chối. Cả hai phiên bản đã kiểm đăng xuất và thay trực tiếp UID Firebase khi còn yêu cầu đang chờ. Yêu cầu cũ bị hủy và hội thoại bị xóa. Ca lỗi mạng và hạn mức dùng ngoại lệ mô phỏng. Android 13 dùng phản hồi có kiểm soát cho các bước mở màn hình.

Một lượt gọi thật trên Android 17 trả lời đúng nội dung bằng tiếng Việt không dấu. Ca kiểm tiếng Việt có dấu ghi nhận lỗi. Lời nhắc hệ thống sau đó được điều chỉnh để yêu cầu đầy đủ dấu tiếng Việt.

Sau khi sửa lời nhắc, lần kiểm lại trên Android 17 đạt đủ bốn lượt. Phản hồi giải thích mã xác thực có dấu tiếng Việt. Ba nút mở đúng hóa đơn điện, nạp điện thoại và lịch sử tháng 10 năm 2026. Toàn ca kéo dài 18,898 giây.

## Hồi quy dịch vụ nội bộ với Smart OTP — 30/11/2026

Kiểm trên API37 với Firebase Emulator cô lập: điện 325.000đ, nước 125.000đ, nạp điện thoại 50.000đ và hai vé phim INTERNAL tổng 180.000đ. Mỗi dịch vụ dùng chung luồng nhập PIN → hiện 6 số → bấm gửi: khi mã đang hiện số dư chưa đổi và chưa có history; gửi thành công ghi đúng số tiền; confirm lại cùng operation không trừ tiền lần hai. Có kiểm số điện thoại sai, khôi phục review hóa đơn điện sau recreation và đọc history SDK cuối đủ bốn giao dịch.

Lượt đầu lỗi focus do System UI ANR trước giao dịch. Lượt sau điện đã qua các assertion, nhưng ca dừng ở điều hướng sang dịch vụ kế. Chỉ sửa bộ kiểm dùng nút Đổi dịch vụ; chạy tiếp nước/topup/vé trên cùng fixture, giữ giao dịch điện đã ghi: OK (1 test), 35,307 giây. Các lượt lỗi không tính PASS. Không sửa code nghiệp vụ hoặc dependency; build app/test đạt riêng, không dùng build làm bằng chứng runtime.

Đối soát: đúng bốn giao dịch thành công, checking từ 1.000.000đ còn 320.000đ, quỹ dịch vụ 680.000đ, khoản giữ 0; ledger khớp số dư, các entry cân bằng, history chỉ chứa entry của owner. Hai hóa đơn PAID và số vé đã bán tăng đúng 2. Giữ KYC/proof, quyền truy cập và cơ chế atomic/idempotent đã kiểm trước. Lượt này không kiểm mới proof giá trị cao, camera/authenticator thật hoặc toàn bộ suite. Không chạy thêm API33 do chỉ thay test; kết quả Smart OTP chung API33 của luồng tiền được dẫn lại từ biên bản ngân hàng, không tính thành kiểm dịch vụ API33 mới.

Các dịch vụ là mô phỏng, chưa kết nối EVN, đơn vị nước, nhà mạng hoặc rạp thật. Không gọi provider/AI thật; không dùng hoặc sửa số dư/KYC/Smart OTP khách hàng cloud, không dùng Samsung. Không mở rộng tích hợp khác; chưa commit, push hoặc deploy. Source, cấu hình và evidence được giữ local; runtime thử nghiệm được dừng sau kiểm.

## Hồi quy chuyển DemoBank với Smart OTP — 30/11/2026

Tái sử dụng hai ca kiểm Android hiện có trên API37, Firebase Emulator cô lập và DemoBank process/SQLite riêng. Không sửa code nghiệp vụ hay dependency. Giữ KYC/proof, quyền owner, HMAC và cơ chế tiền/outbox/ledger/history hiện có.

| Ca kiểm | Kết quả mới |
| --- | --- |
| PIN → hiện mã → gửi | 1/1, 16,874 giây. Trước gửi: balance 1.000.000đ, reserved 0, chưa có history. Sau gửi: cùng operation PENDING_EXTERNAL, reserved 100.000đ; confirm lặp không giữ thêm tiền |
| Force-stop/mở lại pending | 1/1, 6,262 giây. Cùng transferId và khoản giữ, recreation vẫn pending; không yêu cầu xác thực lần hai, chưa có entry tiền phía nhận |
| Restart hai API, worker và result | 1/1, 7,467 giây. Giữ cùng Firestore/SQLite, bật worker, mở lại thấy SUCCEEDED; SDK/history đúng, confirm lặp không debit/hold lại |

Đối soát cuối sau confirm lặp: đúng một external operation; sender 900.000đ, reserved 0; receiver 100.000đ với đúng một entry. Ledger bên gửi cân bằng và khớp số dư, history chỉ entry của owner, outbox DONE. DemoBank response được xác minh qua adapter HMAC hiện có.

Một lượt đầu kiểm authorization đạt nhưng cleanup của test đăng xuất, xóa recovery trước bước mở lại. Lượt reopen đó lỗi và không tính PASS. Chạy lại đúng chuỗi với cờ giữ phiên có sẵn trên fixture mới, không reset tiền/factor cũ. Log lỗi giữ riêng. Build app/test cuối đạt sau sửa qualifier assert trong test; build không thay bằng chứng runtime.

Không chạy suite rộng hoặc lặp lại E01–E04 backend đã có cho hash conflict, concurrency, timeout/mất response, từ chối và đối soát. Không chạy API33 mới do không sửa production; giữ baseline Smart OTP chung API33 trong biên bản ngân hàng và M5b API33 cũ, không coi là kết quả M5b Smart OTP API33 mới. Chưa kiểm mới proof giá trị cao hoặc release/thiết bị thật trong lượt này. DemoBank là đối tác mô phỏng; không gọi ngân hàng/provider/AI thật, không sửa số dư/KYC/Smart OTP cloud. Không mở mốc khác; chưa commit/push/deploy. Runtime thử nghiệm được dừng và evidence giữ local.


### Chốt rà M6 với Smart OTP mới — 30/11/2026

Đã đọc manifest hiện hành và bằng chứng M6/M4/M5 trước sửa. M6 có ảnh hưởng trực tiếp bởi UI PIN → hiện 6 số OTP → người dùng bấm gửi: Services/VerifyTransactionFragment dùng TransactionViewModel chung; confirm(PIN) chỉ tạo challenge và mã cục bộ, sendSmartOtp mới gọi confirm server. Server vẫn kiểm owner, KYC, binding/quote/amount, proof giá trị cao và Smart OTP/challenge trước nhánh authorize_vnpay. Challenge used, factor counter, order/transaction/history pending được chốt cùng transaction; nhánh VNPAY không ghi ledger/account hoặc giữ checking. Return/browser không được quyền chốt PAID. Không sửa production hoặc validator để bỏ qua điều kiện này.

Ca m6MovieAuthorizePendingBrowserBack cũ dùng TOTP, nên đã tái sử dụng chính ca đó với cờ m6SmartOtp và helper enrollment/send hiện có. Chạy đúng một ca đại diện API37 trên Firebase Emulator demo-monebank-test mới, backend local8016, m6Browser=false. Không dùng KH A/B cloud/Samsung hoặc nhập secret provider thật. VNPay config chỉ là fixture giả; HTTP ngoài localhost bị chặn. KYC ảnh công khai được nộp/duyệt qua API như fixture M4/M5, không reset balance/factor của fixture cũ và không coi đây là mở lại nghiệm thu M3/camera/liveness.

Kết quả: OK1test trong15,834giây (m6-smart-api37.log). PIN tạo/hiện mã thì operation server vẫn AWAITING_AUTH, chưa transaction/history, checking/reserved0. Chỉ sau bấm gửi mới PENDING_VNPAY. Confirm lặp cùng ID giữ pending, không tạo transaction/history lần hai. Đối soát cuối: một movie operation/order VNPAY90.000VND, owner test-customer, một history entries0, ledgerentries0, checking/reserved0, sold0, KYC APPROVED, factor SMART_OTP confirmed và challenge used=true. Chưa checkout/provider payment hoặc cấp vé; ảnh m6-smart-api37-pending.png đã xem, không có PIN/OTP. JSON đối soát m6-smart-reconciliation.local.json. Build app/test PASS1m33s; không chạy suite rộng hoặc lint lại vì chỉ đổi instrumentation. Cold boot151,978giây có SystemUI ANR; đã đóng popup được quan sát trước khi chạy nghiệp vụ, ca nghiệp vụ duy nhất PASS. Không gộp build/boot thành ca nghiệp vụ.

Tái sử dụng, không chạy lại: bằng chứng PAY/IPN HTTPS thật và hai order PAID/FULFILLED19/11; browser/Back10,821giây; HTTPS Return→guard READY→cùng order/result44,261giây; pending/reopen/forged return và các adapter signature/merchant/ref/amount/currency/status/concurrency/late/atomic rollback đã ghi. Log integration69PASS là baseline module cũ, không mô tả thành69ca Smart OTP mới. M4/M5a/M5b đã kiểm Smart OTP chung; M6 chỉ bổ sung ranh giới authorize_vnpay riêng. Không chạy thêm API33 vì không sửa production; dẫn lại baseline Smart OTP chung API33 của M4 và M6 API33 cũ, không gọi đó là ca M6 Smart OTP API33 mới. Proof giá trị cao/KYC/owner/race vẫn giữ guard và bằng chứng cũ; không nhận ca90.000đ là kiểm mới proof/camera hoặc mọi race.

Chốt phạm vi đồ án: rà ảnh hưởng Smart OTP M6 đã hoàn tất, không còn lỗi trực tiếp chặn cần sửa trong lượt này. QUERYDR giữ nguyên PARTIAL_PROVIDER_CAPABILITY_LIMIT: phản hồi hỗ trợ VNPay23/11 xác nhận thông tin test tự đăng ký không hỗ trợ query/refund. Không đánh M6/R18 toàn bộ PASS, không gọi lại QUERYDR, thanh toán thêm hoặc tạo merchant để tìm cách vượt giới hạn. Các ca FAIL/SKIP lịch sử được giữ nguyên; M3 dừng kiểm bổ sung theo quyết định user30/11, không mở lại và không tính ca bỏ qua là PASS. Không tự biến các ca M3 đã dừng thành yêu cầu bắt buộc tại M9.

Chuyển sang M9 khi được giao riêng: đối chiếu báo cáo/ảnh/video/APK release với UI Smart OTP hiện hành và lịch sử bằng chứng PAY/IPN/Return; ghi rõ vé/catalog mô phỏng, không trừ checking khi VNPAY, pending không đồng nghĩa thất bại, PAID chưa fulfillment phải cần xử lý/chưa refund. Tổng hợp hồi quy release/tương thích trên bộ nộp theo mức ảnh hưởng, tái sử dụng bằng chứng hiện có để tiết kiệm quota; không tự gọi provider/AI, bắt Samsung hoặc chạy lại toàn bộ M6. Giữ giới hạn QUERYDR trong báo cáo, không mở kinh doanh/query/refund nếu user chưa giao và chưa có quyền provider hỗ trợ. M9 chưa triển khai trong lượt này.

Snapshot fixture Smart OTP riêng: AI-chat/runtime/m6-smart-closeout-final; snapshot thanh toán thật m6-next-final và bằng chứng cũ không bị ghi đè. Đã dừng đúng backend/Firebase/API37 của lượt này sau export; không chạm runtime demo khác. Không sửa dữ liệu/số dư/KYC/Smart OTP KH A/B cloud. Chưa commit/push/deploy hoặc mở mốc sau. Kiểm dọn listener và audit cuối ghi riêng.

Xác minh dọn/chốt cuối30/11 cho M6: không còn PID backend/Firebase/AVD đã lưu hoặc listener8016/8080/9099/4400/4500/9150 của lượt kiểm. Không có HTTP ngoài bị chặn, không có provider/AI thật. Audit164candidatePASS/findingsrỗng; diffcheckPASS/indexrỗng. Snapshot riêng và ảnh pending đã lưu/kiểm; source/cấu hình/bằng chứng local giữ nguyên. Dừng sau M6; chưa triển khai M9, commit, push hoặc deploy.
