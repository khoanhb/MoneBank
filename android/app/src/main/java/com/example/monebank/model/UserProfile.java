package com.example.monebank.model;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Identity returned by /me, never inferred from Firebase claims or Intent extras.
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
}
