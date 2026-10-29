package com.example.monebank.model;

import org.json.JSONObject;

public final class BankAccount {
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
