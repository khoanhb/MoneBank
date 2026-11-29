package com.example.monebank.model;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;

public final class ChatReply {
    public enum Action { NONE, OPEN_BILLS, OPEN_TOPUP, OPEN_HISTORY }

    public final String text;
    public final Action action;
    public final String period;

    private ChatReply(String text, Action action, String period) {
        this.text = text;
        this.action = action;
        this.period = period;
    }

    public static boolean validPeriod(String period) {
        return period != null && period.matches("(?:20[0-9]{2}|2100)-(?:0[1-9]|1[0-2])");
    }

    public static ChatReply parse(String json) throws IOException {
        if (json == null || json.length() > 4096) throw new IOException();
        String text = null, period = null;
        Action action = null;
        Set<String> seen = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!seen.add(key) || reader.peek() != JsonToken.STRING) throw new IOException();
                String value = reader.nextString();
                switch (key) {
                    case "text": text = value.trim(); break;
                    case "action": action = Action.valueOf(value); break;
                    case "period": period = value; break;
                    default: throw new IOException();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || text == null || text.isEmpty()
                    || text.length() > 1600 || action == null) throw new IOException();
            if (action == Action.OPEN_HISTORY ? !validPeriod(period) : period != null) throw new IOException();
            return new ChatReply(text, action, period);
        } catch (IllegalArgumentException | IllegalStateException malformed) {
            throw new IOException();
        }
    }
}
