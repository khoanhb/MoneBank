package com.example.monebank.model;

import org.json.JSONObject;
import com.example.monebank.common.MoneyFormatter;

/** Public simulated bill/catalog/order presentation. Server owns all payment decisions. */
public final class ServiceOrder {
    private ServiceOrder() { }

    public static String label(JSONObject row) {
        if (row.has("customerCode")) return ("ELECTRICITY".equals(row.optString("type")) ? "Điện" : "Nước")
                + " · " + row.optString("customerCode") + " · Kỳ " + row.optString("period")
                + " · " + MoneyFormatter.vnd(row.optLong("amountVnd")) + " · "
                + ("PAID".equals(row.optString("state")) ? "Đã thanh toán" : "Chưa thanh toán");
        return row.optString("title") + " · " + MoneyFormatter.vnd(row.optLong("unitPriceVnd"))
                + ("MOVIE".equals(row.optString("type")) ? "\n" + row.optString("cinema") + " · "
                + com.example.monebank.ui.VerifyTransactionFragment.localTime(row.optString("startsAt"))
                + " · Còn " + Math.max(0, row.optInt("capacity") - row.optInt("sold")) + " vé" : "");
    }

    public static String quoteDescription(JSONObject q) {
        String kind = q.optString("kind");
        if ("BILL_PAYMENT".equals(kind)) return ("ELECTRICITY".equals(q.optString("type")) ? "Điện" : "Nước")
                + " · " + q.optString("customerCode") + " · Kỳ " + q.optString("period") + "\nINTERNAL · Dịch vụ mô phỏng";
        if ("PHONE_TOPUP".equals(kind)) return q.optString("phone") + " · " + q.optString("carrier")
                + "\nMệnh giá " + MoneyFormatter.vnd(q.optLong("unitPriceVnd")) + " · INTERNAL";
        return q.optString("title") + " · " + q.optString("cinema") + "\n"
                + com.example.monebank.ui.VerifyTransactionFragment.localTime(q.optString("startsAt"))
                + "\n" + q.optInt("quantity") + " vé × " + MoneyFormatter.vnd(q.optLong("unitPriceVnd"))
                + " · " + q.optString("paymentMethod") + "\nVé mô phỏng, chưa giữ chỗ. "
                + ("VNPAY".equals(q.optString("paymentMethod")) ? "VNPay sandbox; không trừ số dư MoneBank. Đã trả nhưng hết vé sẽ cần xử lý, không tự hoàn tiền." : "Kiểm số lượng khi xác nhận.");
    }
}
