package com.example.monebank.model;

import org.json.JSONObject;

public final class MoneyOperation {
    public final JSONObject data;

    public MoneyOperation(JSONObject data) {
        this.data = data;
    }

    public boolean terminal() {
        String state = data.optString("state");
        return "SUCCEEDED".equals(state) || "PAID_REVIEW".equals(state) || "PAYMENT_FAILED".equals(state) || "REJECTED".equals(state) || "EXPIRED".equals(state) ||
                "CANCELLED".equals(
                        state
                );
    }

    public static String stateLabel(String state) {
        switch (state) {
            case "PENDING_VNPAY": return "Chờ VNPay xác minh · Không trừ số dư MoneBank";
            case "PAID": return "Đã thanh toán VNPay · Xem kết quả cấp vé";
            case "PAID_REVIEW": return "Đã thanh toán VNPay · Cấp vé cần xử lý · Chưa hoàn tiền";
            case "PAYMENT_FAILED": return "VNPay xác minh giao dịch lỗi · Có thể đối soát lại";
            case "PENDING_EXTERNAL": return "Đang đối soát DemoBank · Tiền đang được giữ";
            case "SUCCEEDED":
                return "Giao dịch thành công";
            case "REJECTED":
                return "Chưa chuyển tiền";
            case "EXPIRED":
                return "Yêu cầu đã hết hạn";
            case "CANCELLED":
                return "Yêu cầu đã hủy";
            case "AWAITING_AUTH":
                return "Chờ xác thực";
            default:
                return "Chưa xác định kết quả";
        }
    }

    public static String problem(String code) {
        switch (code) {
            case "DEMOBANK_UNAVAILABLE": return "DemoBank mô phỏng chưa sẵn sàng. Giữ yêu cầu và tra lại.";
            case "DEMOBANK_REJECTED": return "DemoBank đã từ chối chắc chắn. Khoản tiền giữ đã được giải phóng.";
            case "BILL_ALREADY_PAID_OR_UNAVAILABLE": return "Hóa đơn đã thanh toán hoặc không còn hợp lệ. Tải lại dịch vụ.";
            case "BILL_NOT_FOUND": return "Không tìm thấy hóa đơn của bạn.";
            case "MOVIE_SOLD_OUT_OR_STARTED": return "Suất phim đã bắt đầu hoặc không đủ vé. Chưa thanh toán.";
            case "CATALOG_UNAVAILABLE": return "Dịch vụ hoặc mệnh giá không còn được bán.";
            case "VNPAY_NOT_AVAILABLE": return "VNPay chưa sẵn sàng. Chưa tạo đơn hoặc trừ tiền.";
            case "SMART_OTP_REQUIRED":
            case "SMART_OTP_NOT_ACTIVE":
                return "Hãy dùng điện thoại đã kích hoạt Smart OTP.";
            case "SMART_OTP_CHALLENGE_EXPIRED":
                return "Phiên xác thực đã hết hạn. Vui lòng xác nhận lại.";
            case "SMART_OTP_LOCKED":
                return "Smart OTP tạm khóa. Vui lòng thử lại sau.";
            case "SMART_OTP_INVALID":
                return "PIN hoặc thông tin xác thực thiết bị không hợp lệ.";
            case "OTP_INVALID_OR_REPLAYED":
                return "Mã không hợp lệ hoặc đã dùng. Chờ mã mới từ ứng dụng xác thực.";
            case "TOTP_LOCKED":
                return "Xác thực tạm khóa. Vui lòng chờ 5 phút và tra lại cùng yêu cầu.";
            case "TOTP_NOT_ACTIVE":
                return "Bật TOTP trong Hồ sơ trước khi xác nhận.";
            case "DEMO_FUND_INSUFFICIENT": return "Quỹ mô phỏng không đủ. Không tự cấp thêm tiền.";
            case "SAVINGS_POLICY_UNAVAILABLE": return "Chưa có chính sách tiết kiệm đang hiệu lực.";
            case "QUOTE_CHANGED_REVIEW_AGAIN": return "Báo giá/ngày hoặc chính sách đã thay đổi. Tạo yêu cầu và xem lại.";
            case "SAVINGS_ALREADY_FUNDED": return "Tài khoản tiết kiệm đã có hợp đồng. Không cấp vốn lặp.";
            case "SAVINGS_NOT_OPEN": return "Hợp đồng không còn mở. Tải lại để xem trạng thái.";
            case "PRODUCT_ACCOUNT_RESTRICTED": return "Loại hoặc trạng thái tài khoản không cho phép thao tác này.";
            case "INSUFFICIENT_FUNDS":
                return "Số dư khả dụng không đủ.";
            case "KYC_OR_ACCOUNT_RESTRICTED":
                return "Danh tính chưa được duyệt hoặc tài khoản bị hạn chế.";
            case "BIOMETRIC_PROOF_REQUIRED":
                return "Giao dịch trên 10 triệu cần chụp và xác minh ảnh cho yêu cầu này.";
            case "RECENT_LOGIN_REQUIRED":
                return "Đăng xuất và đăng nhập lại để đăng ký xác thực.";
            case "TOTP_ALREADY_ENROLLED_SUPPORT_REQUIRED":
                return "Đã đăng ký TOTP. Nếu mất thiết lập, liên hệ hỗ trợ; không thể lấy lại secret.";
            case "IDEMPOTENCY_CONFLICT":
                return "Nội dung khác yêu cầu đã lưu. Giữ mã yêu cầu và tra lại.";
            case "RATE_LIMITED":
                return "Quá nhiều yêu cầu. Chờ một phút rồi tra lại.";
            case "TOTP_KEY_UNAVAILABLE":
                return "Bảo mật TOTP chưa sẵn sàng tại máy chủ.";
            default:
                return "Không thể hoàn tất thao tác. Giữ yêu cầu hiện tại và tra lại kết quả.";
        }
    }
}
