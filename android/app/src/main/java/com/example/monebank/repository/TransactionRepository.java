package com.example.monebank.repository;

import com.google.android.gms.tasks.Task;

import org.json.JSONObject;

/**
 * Shared operation and authentication transport for financial intents.
 */
public final class TransactionRepository {
    public Task<JSONObject> call(String method, String path, JSONObject body) {
        return AuthRepository.getInstance().bank(method, "/api/v1" + path, body);
    }

    public Task<JSONObject> draft(String key, JSONObject body) {
        return AuthRepository.getInstance().bank("POST", "/api/v1/operations", body, key);
    }
}
