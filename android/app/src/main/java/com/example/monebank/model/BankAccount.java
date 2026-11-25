package com.example.monebank.model;

import org.json.JSONObject;

public final class BankAccount {
    public static JSONObject fromServer(
            com.google.firebase.firestore.DocumentSnapshot snapshot, String uid
    ) throws org.json.JSONException {
        if (!snapshot.exists() || snapshot.getMetadata().isFromCache() ||
                snapshot.getMetadata().hasPendingWrites() ||
                !uid.equals(snapshot.getString("ownerUid")))
            throw new IllegalArgumentException("Invalid account owner or source");
        String type = snapshot.getString("type");
        String status = snapshot.getString("status");
        if (!("CHECKING".equals(type) || "SAVING".equals(type) || "MORTGAGE".equals(type)) ||
                !("ACTIVE".equals(status) || "KYC_PENDING".equals(status) || "LOCKED".equals(status)) ||
                !"VND".equals(snapshot.getString("currency")) ||
                snapshot.getString("accountNumber") == null ||
                !snapshot.getString("accountNumber").matches("[0-9]{12}"))
            throw new IllegalArgumentException("Invalid account fields");
        Object balance = snapshot.get("balanceVnd");
        Object reserved = snapshot.get("reservedVnd");
        if (!(balance instanceof Long) || !(reserved instanceof Long) ||
                (Long) balance < 0 || (Long) balance > 9000000000000L ||
                (Long) reserved < 0 || (Long) reserved > (Long) balance)
            throw new IllegalArgumentException("Invalid account amounts");
        JSONObject result = new JSONObject().put("id", snapshot.getId())
                .put("ownerUid", uid).put("accountNumber", snapshot.getString("accountNumber"))
                .put("type", type).put("status", status).put("currency", "VND")
                .put("balanceVnd", balance).put("reservedVnd", reserved)
                .put("availableVnd", "CHECKING".equals(type) ?
                        (Long) balance - (Long) reserved : JSONObject.NULL);
        // Product contracts are loaded separately when those products are funded.
        Object product = JSONObject.NULL;
        if ((Long) balance == 0) {
            if ("SAVING".equals(type)) product = new JSONObject()
                    .put("principalVnd", 0).put("state", "NOT_FUNDED");
            if ("MORTGAGE".equals(type)) product = new JSONObject()
                    .put("outstandingVnd", 0).put("state", "NOT_DISBURSED");
        }
        if ("SAVING".equals(type)) product = new JSONObject().put("balanceVnd", balance)
                .put("state", (Long) balance == 0 ? "NOT_FUNDED" : "FUNDED");
        return result.put("hasContract", Boolean.TRUE.equals(snapshot.getBoolean("hasContract"))).put("product", product);
    }

    private static String percent(long bps) {
        return java.math.BigDecimal.valueOf(bps, 2).stripTrailingZeros().toPlainString() + "%/năm";
    }

    public static String productDescription(JSONObject account) {
        JSONObject product = account.optJSONObject("product");
        if (product == null) return "Chưa có hợp đồng được cấp vốn. Không có lãi hoặc lịch trả giả định.";
        if ("NOT_FUNDED".equals(product.optString("state"))) return "Tài khoản tiết kiệm chưa cấp vốn. Chọn checking và kỳ hạn để mở hợp đồng.";
        if ("NOT_DISBURSED".equals(product.optString("state"))) return "Khoản vay chưa có hợp đồng/giải ngân. Không phải số dư có thể rút.";
        boolean saving = "SAVING".equals(account.optString("type"));
        StringBuilder text = new StringBuilder();
        if (saving) {
            text.append("Hợp đồng: ").append("OPEN".equals(product.optString("state")) ? "Đang gửi" :
                        "CLOSED".equals(product.optString("state")) ? "Đã tất toán" : "Chưa xác định").append("\nGốc: ")
                .append(com.example.monebank.common.MoneyFormatter.vnd(product.optLong("principalVnd")))
                .append("\nSố dư: ").append(com.example.monebank.common.MoneyFormatter.vnd(product.optLong("balanceVnd")))
                .append("\nLãi suất: ").append(percent(product.optLong("rateBps")))
                .append("\nKỳ hạn: ").append(product.optInt("termMonths")).append(" tháng")
                .append("\nMở: ").append(product.optString("openedOn")).append(" · Đáo hạn: ").append(product.optString("maturityOn"))
                .append("\nChính sách v").append(product.optLong("policyVersion"))
                .append("\nTất toán trước hạn: ").append(percent(product.optLong("earlyRateBps"))).append(" trên toàn bộ số ngày thực gửi.")
                .append("\nLãi dự kiến cả kỳ: ").append(com.example.monebank.common.MoneyFormatter.vnd(product.optLong("projectedInterestVnd")))
                .append("\nLãi đã hạch toán: ").append(com.example.monebank.common.MoneyFormatter.vnd(product.optLong("postedInterestVnd")))
                .append("\nDự kiến theo tháng (không nhập gốc; làm tròn từng dòng có thể lệch tổng cả kỳ):");
            org.json.JSONArray months = product.optJSONArray("monthlyInterest");
            if (months != null) for (int i = 0; i < months.length(); i++) {
                JSONObject row = months.optJSONObject(i);
                text.append("\n").append(row.optString("month")).append(" · ").append(row.optInt("days")).append(" ngày · ")
                    .append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("projectedInterestVnd")));
            }
            org.json.JSONArray posted = product.optJSONArray("interestPostings");
            if (posted != null) for (int i = 0; i < posted.length(); i++) {
                JSONObject row = posted.optJSONObject(i);
                text.append("\nĐã hạch toán ").append(row.optString("month")).append(": ")
                    .append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("postedInterestVnd")));
            }
        } else {
            text.append("Khoản vay mô phỏng · Không phải tiền khả dụng\nDư nợ: ")
                .append(com.example.monebank.common.MoneyFormatter.vnd(product.optLong("outstandingVnd")))
                .append("\nLãi suất: ").append(percent(product.optLong("rateBps")))
                .append("\nLịch: ").append("FORTNIGHTLY".equals(product.optString("cadence")) ? "Mỗi 14 ngày" : "Hàng tháng, neo ngày mở/cuối tháng")
                .append("\nGốc chia đều xuống đồng, dư vào kỳ cuối. Lãi trên dư nợ đầu kỳ.");
            org.json.JSONArray rows = product.optJSONArray("installments");
            boolean next = false;
            if (rows != null) for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (!next && !"PAID".equals(row.optString("status"))) {
                    text.append("\nKỳ chưa trả gần nhất: ").append(row.optString("dueOn")).append(" · ")
                        .append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("totalVnd")));
                    next = true;
                }
                text.append("\nKỳ ").append(row.optInt("sequence")).append(" · ").append(row.optString("dueOn"))
                    .append("\nGốc ").append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("principalVnd")))
                    .append(" + lãi ").append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("interestVnd")))
                    .append(" = ").append(com.example.monebank.common.MoneyFormatter.vnd(row.optLong("totalVnd")));
            }
        }
        return text.append("\nLãi = gốc hoặc dư nợ đầu kỳ × lãi suất năm × số ngày thực tế / 365. Làm tròn đến đồng, từ 0,5 làm tròn lên. Chính sách demo, chưa hỗ trợ rút một phần/trả nợ trước hạn.").toString();
    }

    public static String policyDescription(JSONObject data) {
        org.json.JSONArray rows = data.optJSONArray("policies");
        if (rows == null || rows.length() == 0) return "Chưa có chính sách tiết kiệm. Nhân viên cần công bố chính sách trước khi mở.";
        StringBuilder text = new StringBuilder("Chính sách tiết kiệm mô phỏng đã công bố:");
        for (int i = 0; i < Math.min(3, rows.length()); i++) {
            JSONObject row = rows.optJSONObject(i);
            text.append("\nv").append(row.optLong("version")).append(" · Hiệu lực ")
                .append(com.example.monebank.ui.VerifyTransactionFragment.localTime(row.optString("effectiveFrom")))
                .append("\n3/6/12 tháng: ").append(percent(row.optLong("rate3Bps"))).append(" · ")
                .append(percent(row.optLong("rate6Bps"))).append(" · ").append(percent(row.optLong("rate12Bps")));
        }
        return text.toString();
    }

    public static String quoteDescription(JSONObject op) {
        JSONObject q = op.optJSONObject("quote");
        if (q == null) return "";
        String kind = op.optString("kind");
        if ("BILL_PAYMENT".equals(kind) || "PHONE_TOPUP".equals(kind) || "MOVIE_PURCHASE".equals(kind))
            return ServiceOrder.quoteDescription(q);
        if ("SAVINGS_OPEN".equals(kind)) return "Mở tiết kiệm " + q.optInt("termMonths") + " tháng · " + percent(q.optLong("rateBps"))
                + "\nĐáo hạn " + q.optString("maturityOn") + " · Chính sách v" + q.optLong("policyVersion")
                + "\nLãi dự kiến " + com.example.monebank.common.MoneyFormatter.vnd(q.optLong("projectedInterestVnd"))
                + "\nTrước hạn " + percent(q.optLong("earlyRateBps")) + "; chỉ tất toán toàn bộ.";
        if ("SAVINGS_CLOSE".equals(kind)) return (q.optBoolean("early") ? "Tất toán trước hạn" : "Tất toán đáo hạn")
                + "\nGốc " + com.example.monebank.common.MoneyFormatter.vnd(q.optLong("principalVnd")) + " · Lãi "
                + com.example.monebank.common.MoneyFormatter.vnd(q.optLong("interestVnd")) + " · " + percent(q.optLong("appliedRateBps"));
        return "CASH_DEPOSIT".equals(kind) ? "Nạp tiền mô phỏng từ quỹ hữu hạn" : "Rút tiền mô phỏng về quỹ hữu hạn";
    }

    public final String id, number, type, status;
    public final long balanceVnd;

    public BankAccount(JSONObject data) {
        id = data.optString("id");
        number = data.optString("accountNumber");
        type = data.optString("type");
        status = data.optString("status");
        balanceVnd = data.optLong("balanceVnd");
    }
}
