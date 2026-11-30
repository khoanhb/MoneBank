package com.example.monebank.model;

import org.json.JSONArray;
import org.json.JSONObject;
import com.example.monebank.common.MoneyFormatter;
import com.example.monebank.ui.VerifyTransactionFragment;

/** One server-written view containing only the viewer's account entries. */
public final class TransactionRecord {
    public final JSONObject data;
    public TransactionRecord(JSONObject data) { this.data = data; }
    public String operationLabel() {
        String direction = data.optString("direction");
        String label = "IN".equals(direction) ? "Nhận tiền" : "OUT".equals(direction) ? "Chuyển tiền" : "Chuyển giữa tài khoản";
        String kind = data.optString("kind");
        if ("CASH_DEPOSIT".equals(kind)) label = "Nạp tiền mô phỏng";
        if ("CASH_WITHDRAW".equals(kind)) label = "Rút tiền mô phỏng";
        if ("SAVINGS_OPEN".equals(kind)) label = "Mở tiết kiệm";
        if ("SAVINGS_CLOSE".equals(kind)) label = "Tất toán tiết kiệm";
        if ("EXTERNAL_TRANSFER".equals(kind)) label = "Chuyển DemoBank mô phỏng";
        if ("MOVIE_PURCHASE".equals(kind))
            label = "Vé phim · " + ("VNPAY".equals(data.optString("paymentMethod")) ? "VNPay sandbox" : "Số dư MoneBank");
        if ("BILL_PAYMENT".equals(kind)) label = "Thanh toán hóa đơn";
        if ("PHONE_TOPUP".equals(kind)) label = "Nạp điện thoại";
        return label;
    }

    public String displayAmount(String selectedAccount) {
        String amount = MoneyFormatter.vnd(data.optLong("amountVnd"));
        if (!"SUCCEEDED".equals(data.optString("status")) || "VNPAY".equals(data.optString("paymentMethod"))) return amount;
        JSONArray entries = data.optJSONArray("entries");
        if (entries == null || (selectedAccount == null && entries.length() != 1)) return amount;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null || (selectedAccount != null && !selectedAccount.equals(entry.optString("accountId")))) continue;
            if (!entry.has("amountVnd") || entry.isNull("amountVnd")) return amount;
            String side = entry.optString("side");
            if ("DEBIT".equals(side) || "CREDIT".equals(side))
                return ("DEBIT".equals(side) ? "−" : "+") + MoneyFormatter.vnd(entry.optLong("amountVnd"));
        }
        return amount;
    }

    public String title() {
        String kind = data.optString("kind");
        return operationLabel() + " · " + MoneyFormatter.vnd(data.optLong("amountVnd"))
                + ("EXTERNAL_TRANSFER".equals(kind) || "VNPAY".equals(data.optString("paymentMethod")) ? " · " + MoneyOperation.stateLabel(data.optString("status")) : "");
    }
    public String detail() {
        StringBuilder text = new StringBuilder(title()).append("\n")
                .append(data.optString("sourceAccountNumber")).append(" → ")
                .append(data.optString("targetAccountNumber")).append("\n")
                .append(data.optString("recipientName")).append("\n")
                .append(data.optString("memo")).append("\n")
                .append(VerifyTransactionFragment.localTime(data.optString("createdAt")))
                .append("\n").append(MoneyOperation.stateLabel(data.optString("status")))
                .append(" · Phí mô phỏng 0 ₫\nMã giao dịch: ").append(data.optString("id"));
        if ("REJECTED".equals(data.optString("status"))) text.append("\n").append(MoneyOperation.problem(data.optString("reason")));
        JSONArray entries = data.optJSONArray("entries");
        if (entries != null) for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry != null) text.append("\n")
                    .append("DEBIT".equals(entry.optString("side")) ? "Số dư tài khoản gửi: " : "Số dư tài khoản nhận: ")
                    .append(MoneyFormatter.vnd(entry.optLong("balanceAfterVnd")));
        }
        return text.toString();
    }
}
