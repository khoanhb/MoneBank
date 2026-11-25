package com.example.monebank.model;

import org.json.JSONObject;
import org.json.JSONArray;

public final class Branch {
    public final String id, name, source, address;
    public final double longitude, latitude;
    public final boolean entranceVerified;
    public Branch(JSONObject row) throws Exception {
        id = row.getString("id"); name = row.getString("name"); source = row.optString("source");
        address = row.optString("address");
        JSONArray p = row.getJSONArray("coordinates");
        longitude = p.getDouble(0); latitude = p.getDouble(1);
        entranceVerified = row.optBoolean("entranceVerified", false);
        if (p.length() != 2 || !Double.isFinite(longitude) || !Double.isFinite(latitude)
                || Math.abs(longitude) > 180 || Math.abs(latitude) > 90 || id.isEmpty() || name.isEmpty())
            throw new IllegalArgumentException("Invalid branch");
    }
}
