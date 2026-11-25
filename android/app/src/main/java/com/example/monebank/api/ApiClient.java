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

/**
 * All HTTP work stays off the UI thread. Never logs tokens or response bodies.
 */
public class ApiClient {
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private final String baseUrl;

    public ApiClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public static final class Failure extends Exception {
        public final int status;
        public final String code;

        public Failure(int status) {
            this(status, "");
        }

        public Failure(int status, String code) {
            super("API request failed (" + status + ")");
            this.status = status;
            this.code = code;
        }
    }

    public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
        return requestWithKey(token, method, path, body, null);
    }

    public Task<JSONObject> requestWithKey(
            String token,
            String method,
            String path,
            JSONObject body,
            String key
    ) {
        return Tasks.call(
                IO,
                () -> {
                    HttpURLConnection connection = (HttpURLConnection) new URL(
                            baseUrl + path
                    ).openConnection();
                    try {
                        connection.setConnectTimeout(8000);
                        connection.setReadTimeout(15000);
                        connection.setInstanceFollowRedirects(false);
                        connection.setUseCaches(false);
                        connection.setRequestMethod(method);
                        if (token != null) connection.setRequestProperty(
                                "Authorization",
                                "Bearer " + token
                        );
                        if (key != null) connection.setRequestProperty("Idempotency-Key", key);
                        if (body != null) {
                            connection.setDoOutput(true);
                            connection.setRequestProperty(
                                    "Content-Type",
                                    "application/json; charset=utf-8"
                            );
                            try (java.io.OutputStream output = connection.getOutputStream()) {
                                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        int status = connection.getResponseCode();
                        InputStream stream = status < 400 ? connection.getInputStream() :
                                connection.getErrorStream();
                        JSONObject result = new JSONObject();
                        if (stream != null)
                            try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                                byte[] buffer = new byte[2048];
                                int count;
                                while ((count = input.read(buffer)) != -1) {
                                    output.write(buffer, 0, count);
                                    int maxBytes = path.startsWith("/api/v1/kyc/cases/") ? 2_797_228 : 262_144;
                                    if (output.size() > maxBytes) throw new Failure(502);
                                }
                                result = new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
                            }
                        if (status >= 400) throw new Failure(status, result.optString("code"));
                        return result;
                    } finally {
                        connection.disconnect();
                    }
                }
        );
    }

    public Task<UserProfile> me(String token) {
        return Tasks.call(
                IO,
                () -> {
                    HttpURLConnection connection = (HttpURLConnection) new URL(
                            baseUrl + "/me"
                    ).openConnection();
                    try {
                        connection.setConnectTimeout(8000);
                        connection.setReadTimeout(8000);
                        connection.setInstanceFollowRedirects(false);
                        connection.setUseCaches(false);
                        connection.setRequestProperty("Authorization", "Bearer " + token);
                        if (connection.getResponseCode() != 200)
                            throw new Failure(connection.getResponseCode());
                        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                            byte[] buffer = new byte[1024];
                            int count;
                            while ((count = input.read(buffer)) != -1) {
                                output.write(buffer, 0, count);
                                if (output.size() > 16384) throw new Failure(502);
                            }
                            try {
                                return UserProfile.parse(
                                        new JSONObject(
                                                output.toString(
                                                        StandardCharsets.UTF_8.name()
                                                )
                                        )
                                );
                            } catch (org.json.JSONException | IllegalArgumentException malformed) {
                                throw new Failure(403);
                            }
                        }
                    } finally {
                        connection.disconnect();
                    }
                }
        );
    }
}
