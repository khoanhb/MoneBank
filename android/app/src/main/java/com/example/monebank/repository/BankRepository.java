package com.example.monebank.repository;

import com.google.android.gms.tasks.Task;
import com.example.monebank.model.BankAccount;
import com.example.monebank.model.UserProfile;
import com.google.firebase.firestore.Source;

import org.json.JSONArray;

import org.json.JSONObject;

/**
 * Uses the same verified identity and stale-response guard as the session shell.
 */
public final class BankRepository {
    private final AuthRepository session;

    public BankRepository() {
        this(AuthRepository.getInstance());
    }

    public BankRepository(AuthRepository session) {
        this.session = session;
    }

    public Task<JSONObject> loadProfile() {
        return session.readBank(db -> {
            String uid = session.state().getValue().profile.uid;
            return db.collection("clientProfiles").document(uid).get(Source.SERVER)
                    .continueWith(task -> {
                        if (!task.isSuccessful()) throw task.getException();
                        UserProfile.fromServer(task.getResult());
                        return new JSONObject(task.getResult().getData());
                    });
        });
    }

    public Task<JSONObject> loadAccounts(String id) {
        return session.readBank(db -> {
            String uid = session.state().getValue().profile.uid;
            if (id != null) return db.collection("accounts").document(id).get(Source.SERVER)
                    .continueWith(task -> {
                        if (!task.isSuccessful()) throw task.getException();
                        return BankAccount.fromServer(task.getResult(), uid);
                    });
            return db.collection("accounts").whereEqualTo("ownerUid", uid).get(Source.SERVER)
                    .continueWith(task -> {
                        if (!task.isSuccessful()) throw task.getException();
                        JSONArray rows = new JSONArray();
                        for (com.google.firebase.firestore.DocumentSnapshot account : task.getResult())
                            rows.put(BankAccount.fromServer(account, uid));
                        return new JSONObject().put("accounts", rows);
                    });
        });
    }

    public Task<JSONObject> call(String method, String path, JSONObject body) {
        return session.bank(method, "/api/v1" + path, body);
    }
}
