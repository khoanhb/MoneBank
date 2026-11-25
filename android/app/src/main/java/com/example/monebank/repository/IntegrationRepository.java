package com.example.monebank.repository;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.Source;
import org.json.JSONArray;
import org.json.JSONObject;

public final class IntegrationRepository {
    public Task<JSONObject> branches() {
        return AuthRepository.getInstance().readBank(db -> db.collection("branches")
                .whereEqualTo("published", true).get(Source.SERVER).continueWith(task -> {
                    if (!task.isSuccessful()) throw task.getException();
                    JSONArray rows = new JSONArray();
                    for (com.google.firebase.firestore.DocumentSnapshot doc : task.getResult())
                        rows.put(new JSONObject(doc.getData()).put("id", doc.getId()));
                    return new JSONObject().put("branches", rows);
                }));
    }
    public Task<JSONObject> walking(double longitude, double latitude) {
        try {
            return AuthRepository.getInstance().bank("POST", "/api/v1/integrations/walking",
                    new JSONObject().put("longitude", longitude).put("latitude", latitude));
        } catch (org.json.JSONException error) { return Tasks.forException(error); }
    }
    public Task<JSONObject> checkout(String id) {
        return AuthRepository.getInstance().bank("POST", "/api/v1/orders/" + id + "/checkout", null);
    }
    public Task<JSONObject> reconcile(String id) {
        return AuthRepository.getInstance().bank("POST", "/api/v1/orders/" + id + "/reconcile", null);
    }
    public Task<JSONObject> load() {
        AuthRepository session = AuthRepository.getInstance();
        return session.readBank(db -> {
            String uid = session.state().getValue().profile.uid;
            Task<com.google.firebase.firestore.QuerySnapshot> bills = db.collection("bills").whereEqualTo("ownerUid", uid).get(Source.SERVER);
            Task<com.google.firebase.firestore.QuerySnapshot> catalog = db.collection("catalog").whereEqualTo("simulation", true).get(Source.SERVER);
            Task<com.google.firebase.firestore.QuerySnapshot> orders = db.collection("orders").whereEqualTo("ownerUid", uid)
                    .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(30).get(Source.SERVER);
            return Tasks.whenAll(bills, catalog, orders).continueWith(done -> {
                if (!done.isSuccessful()) throw done.getException();
                JSONObject data = new JSONObject();
                String[] names = {"bills", "catalog", "orders"};
                java.util.List<Task<com.google.firebase.firestore.QuerySnapshot>> reads = java.util.Arrays.asList(bills, catalog, orders);
                for (int i = 0; i < reads.size(); i++) {
                    JSONArray rows = new JSONArray();
                    for (com.google.firebase.firestore.DocumentSnapshot doc : reads.get(i).getResult()) {
                        if (i != 1 && !uid.equals(doc.getString("ownerUid"))) throw new IllegalArgumentException("Invalid service owner");
                        JSONObject row = new JSONObject(doc.getData()).put("id", doc.getId());
                        if (doc.getTimestamp("startsAt") != null) row.put("startsAt", doc.getTimestamp("startsAt").toDate().toInstant().toString());
                        rows.put(row);
                    }
                    data.put(names[i], rows);
                }
                return data;
            });
        });
    }
}
