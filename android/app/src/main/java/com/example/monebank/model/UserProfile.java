package com.example.monebank.model;

import org.json.JSONException;
import org.json.JSONObject;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.Arrays;
import java.util.HashSet;

/**
 * Identity from a server profile, never inferred from claims or Intent extras.
 */
public final class UserProfile {
    public final String uid;
    public final String role;
    public final String status;
    public String displayName = "";
    public String phone = "";

    public UserProfile(String uid, String role, String status) {
        if (uid == null || uid.isEmpty() || !"ACTIVE".equals(status) ||
                !("CUSTOMER".equals(role) || "OFFICER".equals(
                        role
                ))) {
            throw new IllegalArgumentException("Invalid server profile");
        }
        this.uid = uid;
        this.role = role;
        this.status = status;
    }

    public static UserProfile parse(JSONObject json) throws JSONException {
        UserProfile profile = new UserProfile(
                json.getString("uid"),
                json.getString("role"),
                json.getString("status")
        );
        profile.displayName = json.optString("displayName");
        profile.phone = json.optString("phone");
        return profile;
    }

    public static UserProfile fromServer(DocumentSnapshot snapshot) {
        java.util.Set<String> fields = new HashSet<>(Arrays.asList(
                "uid", "role", "status", "displayName", "phone", "email", "dateOfBirth",
                "identityType", "identityNumberMasked", "contactAddress", "version", "kycStatus"
        ));
        if (!snapshot.exists() || snapshot.getMetadata().isFromCache() ||
                snapshot.getMetadata().hasPendingWrites() || snapshot.getData() == null ||
                !fields.equals(snapshot.getData().keySet())) {
            throw new IllegalArgumentException("Invalid session view");
        }
        for (String field : fields) {
            Object value = snapshot.get(field);
            if ("version".equals(field)) {
                if (!(value instanceof Long) || (Long) value < 0)
                    throw new IllegalArgumentException("Invalid profile version");
            } else if (!(value instanceof String)) {
                throw new IllegalArgumentException("Invalid profile field");
            }
        }
        UserProfile profile = new UserProfile(
                snapshot.getString("uid"), snapshot.getString("role"), snapshot.getString("status")
        );
        if (!snapshot.getId().equals(profile.uid))
            throw new IllegalArgumentException("Invalid profile identity");
        profile.displayName = snapshot.getString("displayName");
        profile.phone = snapshot.getString("phone");
        return profile;
    }
}
