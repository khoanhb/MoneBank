package com.example.monebank.api;

import com.example.monebank.model.UserProfile;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** All HTTP work stays off the UI thread. Never logs tokens or response bodies. */
public class ApiClient {
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private final String baseUrl;

    public ApiClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public static final class Failure extends Exception {
        public final int status;
        public Failure(int status) {
            super("API request failed (" + status + ")");
            this.status = status;
        }
    }

    public Task<UserProfile> me(String token) {
        return Tasks.call(IO, () -> {
            HttpURLConnection connection = (HttpURLConnection) new URL(baseUrl + "/me").openConnection();
            try {
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                if (connection.getResponseCode() != 200) throw new Failure(connection.getResponseCode());
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        output.write(buffer, 0, count);
                        if (output.size() > 16384) throw new Failure(502);
                    }
                    try {
                        return UserProfile.parse(new JSONObject(output.toString(StandardCharsets.UTF_8.name())));
                    } catch (org.json.JSONException | IllegalArgumentException malformed) {
                        throw new Failure(403);
                    }
                }
            } finally {
                connection.disconnect();
            }
        });
    }
}
