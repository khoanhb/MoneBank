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

    private static java.security.KeyStore deviceKeys() throws Exception {
        java.security.KeyStore store = java.security.KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static android.content.SharedPreferences keyMetadata() {
        return com.google.firebase.FirebaseApp.getInstance().getApplicationContext()
                .getSharedPreferences("smart-device-keys", android.content.Context.MODE_PRIVATE);
    }

    private static String activeAlias(String uid) {
        return keyMetadata().getString(uid + ":alias", "monebank-smart-otp:" + uid);
    }

    public static boolean hasSmartOtpKey(String uid) {
        if (uid == null) return false;
        try {
            return deviceKeys().containsAlias(activeAlias(uid));
        } catch (Exception failure) {
            return false;
        }
    }

    public static boolean hasSmartOtpKey(String uid, String enrollmentId) {
        return hasSmartOtpKey(uid) && enrollmentId != null && !enrollmentId.isEmpty()
                && enrollmentId.equals(keyMetadata().getString(uid + ":version", ""));
    }

    public static void storeSmartOtpKey(String uid, String secret) throws Exception {
        importSmartOtpKey("monebank-smart-otp:" + uid, secret);
        if (!keyMetadata().edit().putString(uid + ":alias", "monebank-smart-otp:" + uid).commit())
            throw new java.io.IOException("Device metadata unavailable");
    }

    public static void storePendingSmartOtpKey(String uid, String id, String secret) throws Exception {
        if (!id.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid enrollment");
        importSmartOtpKey("monebank-smart-otp:" + uid + ":" + id, secret);
    }

    public static void activatePendingSmartOtpKey(String uid, String id) throws Exception {
        String alias = "monebank-smart-otp:" + uid + ":" + id;
        if (!deviceKeys().containsAlias(alias)) throw new IllegalStateException("Missing pending key");
        if (!keyMetadata().edit().putString(uid + ":alias", alias).putString(uid + ":version", id).commit())
            throw new java.io.IOException("Device metadata unavailable");
    }

    public static void recoverSmartOtpKey(String uid, String id) throws Exception {
        if (id != null && id.matches("[a-f0-9]{32}")
                && deviceKeys().containsAlias("monebank-smart-otp:" + uid + ":" + id))
            activatePendingSmartOtpKey(uid, id);
    }

    public static void saveSmartOtpMove(String uid, String id) throws Exception {
        if (!keyMetadata().edit().putString(uid + ":pending-move", id).commit())
            throw new java.io.IOException("Device metadata unavailable");
    }

    public static String pendingSmartOtpMove(String uid) {
        return keyMetadata().getString(uid + ":pending-move", null);
    }

    public static void clearSmartOtpMove(String uid) {
        keyMetadata().edit().remove(uid + ":pending-move").commit();
    }

    private static void importSmartOtpKey(String alias, String secret) throws Exception {
        if (!secret.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid device key");
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(secret.substring(i * 2, i * 2 + 2), 16);
        }
        try {
            var key = new javax.crypto.spec.SecretKeySpec(bytes, "HmacSHA256");
            var protection = new android.security.keystore.KeyProtection.Builder(
                    android.security.keystore.KeyProperties.PURPOSE_SIGN)
                    .setDigests(android.security.keystore.KeyProperties.DIGEST_SHA256).build();
            deviceKeys().setEntry(alias,
                    new java.security.KeyStore.SecretKeyEntry(key), protection);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    public static String smartOtp(String uid, String message) throws Exception {
        return signSmartOtp(activeAlias(uid), message);
    }

    public static String pendingSmartOtp(String uid, String id, String message) throws Exception {
        return signSmartOtp("monebank-smart-otp:" + uid + ":" + id, message);
    }

    private static String signSmartOtp(String alias, String message) throws Exception {
        var key = deviceKeys().getKey(alias, null);
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(key);
        byte[] tag = mac.doFinal(message.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        long number = Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(tag).getInt());
        return String.format(java.util.Locale.ROOT, "%06d", number % 1_000_000);
    }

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
                    .onSuccessTask(snapshot -> {
                        java.util.List<Task<JSONObject>> reads = new java.util.ArrayList<>();
                        for (com.google.firebase.firestore.DocumentSnapshot doc : snapshot) {
                            JSONObject account = BankAccount.fromServer(doc, uid);
                            if (!account.optBoolean("hasContract")) reads.add(com.google.android.gms.tasks.Tasks.forResult(account));
                            else {
                                String collection = "SAVING".equals(account.optString("type")) ? "savingsContracts" : "loanContracts";
                                reads.add(db.collection(collection).document(doc.getId()).get(Source.SERVER).continueWith(task -> {
                                    if (!task.isSuccessful()) throw task.getException();
                                    com.google.firebase.firestore.DocumentSnapshot product = task.getResult();
                                    if (!product.exists() || !uid.equals(product.getString("ownerUid"))
                                            || !doc.getId().equals(product.getString("accountId")))
                                        throw new IllegalArgumentException("Invalid product owner");
                                    return account.put("product", new JSONObject(product.getData()));
                                }));
                            }
                        }
                        return com.google.android.gms.tasks.Tasks.<JSONObject>whenAllSuccess(reads).continueWith(task -> {
                            if (!task.isSuccessful()) throw task.getException();
                            JSONArray rows = new JSONArray();
                            for (JSONObject account : task.getResult()) rows.put(account);
                            return new JSONObject().put("accounts", rows);
                        });
                    });
        });
    }

    public Task<JSONObject> loadAccountDetail(String id) {
        return loadAccounts(id).onSuccessTask(account -> {
            if (!account.optBoolean("hasContract")) return com.google.android.gms.tasks.Tasks.forResult(account);
            return session.readBank(db -> {
                String collection = "SAVING".equals(account.optString("type")) ? "savingsContracts" : "loanContracts";
                com.google.firebase.firestore.DocumentReference ref = db.collection(collection).document(id);
                return ref.get(Source.SERVER).onSuccessTask(doc -> {
                    String uid = session.state().getValue().profile.uid;
                    if (!doc.exists() || !uid.equals(doc.getString("ownerUid")) || !id.equals(doc.getString("accountId")))
                        throw new IllegalArgumentException("Invalid product contract");
                    JSONObject product = new JSONObject(doc.getData());
                    if ("SAVING".equals(account.optString("type")))
                        return com.google.android.gms.tasks.Tasks.forResult(account.put("product", product));
                    return ref.collection("installments").orderBy("sequence").limit(360).get(Source.SERVER)
                            .continueWith(task -> {
                                if (!task.isSuccessful()) throw task.getException();
                                JSONArray rows = new JSONArray();
                                for (com.google.firebase.firestore.DocumentSnapshot row : task.getResult()) rows.put(new JSONObject(row.getData()));
                                product.put("installments", rows);
                                return account.put("product", product);
                            });
                });
            });
        });
    }

    public Task<JSONObject> loadPolicies() {
        return session.readBank(db -> db.collection("policies").whereEqualTo("kind", "SAVING")
                .orderBy("version", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .limit(100).get(Source.SERVER).continueWith(task -> {
                    if (!task.isSuccessful()) throw task.getException();
                    JSONArray rows = new JSONArray();
                    long version = 0;
                    for (com.google.firebase.firestore.DocumentSnapshot doc : task.getResult()) {
                        JSONObject row = new JSONObject(doc.getData()).put("id", doc.getId());
                        row.put("effectiveFrom", doc.getTimestamp("effectiveFrom").toDate().toInstant().toString());
                        version = Math.max(version, row.optLong("version"));
                        rows.put(row);
                    }
                    return new JSONObject().put("policies", rows).put("version", version);
                }));
    }

    public Task<JSONObject> loadHistory(String month, String accountId, String cursor) {
        return session.readBank(db -> {
            if (!month.matches("[0-9]{4}-(0[1-9]|1[0-2])"))
                throw new IllegalArgumentException("INVALID_MONTH");
            java.time.YearMonth selected = java.time.YearMonth.parse(month);
            if (selected.getYear() < 2000 || selected.getYear() > 2100)
                throw new IllegalArgumentException("INVALID_MONTH");
            java.time.ZoneId zone = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
            java.util.Date start = java.util.Date.from(selected.atDay(1).atStartOfDay(zone).toInstant());
            java.util.Date end = java.util.Date.from(selected.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant());
            String uid = session.state().getValue().profile.uid;
            com.google.firebase.firestore.CollectionReference history = db.collection("clientProfiles")
                    .document(uid).collection("history");
            com.google.firebase.firestore.Query query = history
                    .whereGreaterThanOrEqualTo("createdAt", start).whereLessThan("createdAt", end)
                    .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
                    .orderBy(com.google.firebase.firestore.FieldPath.documentId(),
                            com.google.firebase.firestore.Query.Direction.DESCENDING);
            if (accountId != null) query = query.whereArrayContains("accountIds", accountId);
            final com.google.firebase.firestore.Query base = query;
            com.google.android.gms.tasks.Task<com.google.firebase.firestore.QuerySnapshot> page;
            if (cursor == null) page = base.limit(21).get(Source.SERVER);
            else page = history.document(cursor).get(Source.SERVER).onSuccessTask(document -> {
                java.util.Date stamp = document.getDate("createdAt");
                java.util.List<?> ids = (java.util.List<?>) document.get("accountIds");
                if (!document.exists() || stamp == null || stamp.before(start) || !stamp.before(end)
                        || (accountId != null && (ids == null || !ids.contains(accountId))))
                    throw new IllegalArgumentException("INVALID_CURSOR");
                return base.startAfter(document).limit(21).get(Source.SERVER);
            });
            return page.continueWith(task -> {
                if (!task.isSuccessful()) throw task.getException();
                JSONArray rows = new JSONArray();
                java.util.List<com.google.firebase.firestore.DocumentSnapshot> docs = task.getResult().getDocuments();
                for (int i = 0; i < Math.min(20, docs.size()); i++) rows.put(historyJson(docs.get(i)));
                return new JSONObject().put("transactions", rows)
                        .put("nextCursor", docs.size() > 20 ? docs.get(19).getId() : JSONObject.NULL);
            });
        });
    }

    public Task<JSONObject> loadTransaction(String id) {
        return session.readBank(db -> db.collection("clientProfiles")
                .document(session.state().getValue().profile.uid).collection("history")
                .document(id).get(Source.SERVER).continueWith(task -> {
                    if (!task.isSuccessful()) throw task.getException();
                    if (!task.getResult().exists()) throw new IllegalArgumentException("TRANSACTION_NOT_FOUND");
                    return historyJson(task.getResult());
                }));
    }

    private static JSONObject historyJson(com.google.firebase.firestore.DocumentSnapshot doc)
            throws org.json.JSONException {
        JSONObject row = new JSONObject(doc.getData()).put("id", doc.getId());
        for (String field : new String[]{"createdAt", "completedAt"}) {
            com.google.firebase.Timestamp value = doc.getTimestamp(field);
            if (value != null) row.put(field, value.toDate().toInstant().toString());
        }
        return row;
    }

    public Task<JSONObject> call(String method, String path, JSONObject body) {
        return session.bank(method, "/api/v1" + path, body);
    }
}
