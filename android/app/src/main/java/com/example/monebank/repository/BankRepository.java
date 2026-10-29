package com.example.monebank.repository;

import com.google.android.gms.tasks.Task;

import org.json.JSONObject;

/**
 * Uses the same verified identity and stale-response guard as the session shell.
 */
public final class BankRepository {
    public Task<JSONObject> call(String method, String path, JSONObject body) {
        return AuthRepository.getInstance().bank(method, "/api/v1" + path, body);
    }
}
