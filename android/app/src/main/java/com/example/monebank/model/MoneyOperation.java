package com.example.monebank.model;

import org.json.JSONObject;

public final class MoneyOperation {
    public final JSONObject data;

    public MoneyOperation(JSONObject data) {
        this.data = data;
    }

    public boolean terminal() {
        String state = data.optString("state");
        return "SUCCEEDED".equals(state) || "REJECTED".equals(state) || "EXPIRED".equals(state) ||
                "CANCELLED".equals(
                        state
                );
    }

    public static String stateLabel(String state) {
        switch (state) {
            case "SUCCEEDED":
                return "Đã chuyển tiền";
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
            case "OTP_INVALID_OR_REPLAYED":
                return "Mã không hợp lệ hoặc đã dùng. Chờ mã mới từ ứng dụng xác thực.";
            case "TOTP_LOCKED":
                return "Xác thực tạm khóa. Vui lòng chờ 5 phút và tra lại cùng yêu cầu.";
            case "TOTP_NOT_ACTIVE":
                return "Bật TOTP trong Hồ sơ trước khi xác nhận.";
            case "INSUFFICIENT_FUNDS":
                return "Số dư khả dụng không đủ.";
            case "KYC_OR_ACCOUNT_RESTRICTED":
                return "Danh tính chưa được duyệt hoặc tài khoản bị hạn chế.";
            case "BIOMETRIC_PROOF_REQUIRED":
                return "Giao dịch trên 10 triệu cần xác minh mặt. Chức năng này chưa được triển khai.";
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
