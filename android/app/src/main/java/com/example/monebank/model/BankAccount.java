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
        if ("KYC_PENDING".equals(status) && (Long) balance == 0) {
            if ("SAVING".equals(type)) product = new JSONObject()
                    .put("principalVnd", 0).put("state", "NOT_FUNDED");
            if ("MORTGAGE".equals(type)) product = new JSONObject()
                    .put("outstandingVnd", 0).put("state", "NOT_DISBURSED");
        }
        return result.put("product", product);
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
