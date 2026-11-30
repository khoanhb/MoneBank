package com.example.monebank.model;

import org.json.JSONObject;

public final class KycCase {
    public final String id;
    public final String status;
    public final String name;
    public final String reason;
    public final String match;
    public final int version;
    public final boolean livenessRequired;

    public KycCase(JSONObject data) {
        id = data.optString("caseId");
        status = data.optString("status");
        name = data.optString("displayName");
        reason = data.optString("reason");
        match = data.optString("match");
        version = data.optInt("version", -1);
        livenessRequired = data.optBoolean("livenessRequired");
    }

    public boolean canSubmit() {
        return version >= 0 && ("NOT_SUBMITTED".equals(status) || "REJECTED".equals(status));
    }
}
