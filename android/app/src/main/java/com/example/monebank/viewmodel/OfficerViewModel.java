package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.AndroidViewModel;

import android.app.Application;
import android.content.SharedPreferences;

import com.example.monebank.repository.BankRepository;

import java.util.UUID;

import org.json.JSONObject;

import com.example.monebank.api.ApiClient;

public final class OfficerViewModel extends AndroidViewModel {
    public final MutableLiveData<JSONObject> search = new MutableLiveData<>();
    public final MutableLiveData<JSONObject> result = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);
    public final MutableLiveData<String> errorCode = new MutableLiveData<>("");
    private long request;
    private final SavedStateHandle saved;
    private final SharedPreferences recovery;
    public JSONObject selected;

    public OfficerViewModel(Application app, SavedStateHandle saved) {
        super(app);
        this.saved = saved;
        recovery = app.getSharedPreferences(
                "customer-provisioning",
                android.content.Context.MODE_PRIVATE
        );
        try {
            if (saved.contains("selected"))
                selected = new JSONObject((String) saved.get("selected"));
        } catch (org.json.JSONException ignored) {
            selected = null;
        }
    }

    public void bind(String uid) {
        if (!uid.equals(saved.get("owner"))) {
            request++;
            busy.setValue(false);
            saved.set("owner", uid);
            saved.remove("requestId");
            saved.remove("payload");
            saved.remove("target");
            saved.remove("selected");
            selected = null;
            search.setValue(null);
            result.setValue(null);
            String pending = recovery.getString(uid, null);
            if (pending != null) try {
                JSONObject restored = new JSONObject(pending);
                saved.set("requestId", restored.getString("requestId"));
                saved.set("payload", restored.getJSONObject("payload").toString());
                if (restored.has("target")) saved.set("target", restored.getString("target"));
                if (restored.has("selected")) {
                    selected = restored.getJSONObject("selected");
                    saved.set("selected", selected.toString());
                }
            } catch (org.json.JSONException invalid) {
                recovery.edit().remove(uid).apply();
            }
        }
    }

    public String requestId() {
        if (!saved.contains("requestId")) saved.set("requestId", UUID.randomUUID().toString());
        return saved.get("requestId");
    }

    public void newIntent(JSONObject customer) {
        if (Boolean.TRUE.equals(busy.getValue()) || pending()) return;
        saved.remove("requestId");
        saved.remove("payload");
        result.setValue(null);
        saved.remove("target");
        saved.remove("selected");
        selected = customer;
        failed.setValue(false);
        if (customer != null) saved.set("selected", customer.toString());
    }

    public boolean pending() {
        JSONObject value = result.getValue();
        return submitted() && (value == null ||
                !("DONE".equals(value.optString("state")) || "EMAIL_CONFLICT".equals(
                        value.optString("state")
                )));
    }

    public boolean submitted() {
        return saved.contains("payload");
    }

    public JSONObject storedPayload() {
        try {
            return submitted() ? new JSONObject((String) saved.get("payload")) : null;
        } catch (org.json.JSONException error) {
            return null;
        }
    }

    public void find(String query) {
        call("GET", "/officer/customers?query=" + android.net.Uri.encode(query), null, search);
    }

    public void submit(JSONObject body, String uid) {
        try {
            body.put("requestId", requestId());
            JSONObject safe = new JSONObject(body.toString());
            safe.remove("password");
            saved.set("payload", safe.toString());
            saved.set("target", uid);
            JSONObject durable = new JSONObject().put("requestId", requestId()).put(
                    "payload",
                    safe
            );
            if (uid != null) durable.put("target", uid);
            if (selected != null) durable.put("selected", selected);
            recovery.edit().putString((String) saved.get("owner"), durable.toString()).apply();
            call(
                    "POST",
                    uid == null ? "/officer/customers" : "/officer/customers/" + uid + "/accounts",
                    body,
                    result
            );
        } catch (org.json.JSONException error) {
            failed.setValue(true);
        }
    }

    public void edit(JSONObject body) {
        if (selected == null) return;
        call("PATCH", "/officer/customers/" + selected.optString("uid"), body, result);
    }

    public String target() {
        return saved.get("target");
    }

    public void checkStatus() {
        call("GET", "/officer/provisioning/" + requestId(), null, result);
    }

    private void call(
            String method,
            String path,
            JSONObject body,
            MutableLiveData<JSONObject> destination
    ) {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        com.example.monebank.repository.AuthRepository session =
                com.example.monebank.repository.AuthRepository.getInstance();
        long generation = session.bankGeneration();
        long ticket = ++request;
        String owner = saved.get("owner");
        busy.setValue(true);
        failed.setValue(false);
        errorCode.setValue("");
        new BankRepository().call(method, path, body).addOnCompleteListener(
                task -> {
                    if (ticket != request) return;
                    if (!java.util.Objects.equals(owner, saved.get("owner")) ||
                            !session.bankCurrent(generation)) {
                        busy.setValue(false);
                        return;
                    }
                    busy.setValue(false);
                    if (task.isSuccessful()) {
                        if ("PATCH".equals(method)) {
                            selected = task.getResult();
                            saved.set("selected", selected.toString());
                        }
                        destination.setValue(task.getResult());
                        if ("DONE".equals(task.getResult().optString("state")) ||
                                "EMAIL_CONFLICT".equals(
                                        task.getResult().optString("state")
                                ))
                            recovery.edit().remove((String) saved.get("owner")).apply();
                    } else {
                        Exception error = task.getException();
                        if (error instanceof ApiClient.Failure) {
                            ApiClient.Failure api = (ApiClient.Failure) error;
                            errorCode.setValue(api.code);
                            if (api.status == 422 && "POST".equals(method)) {
                                saved.remove("payload");
                                recovery.edit().remove((String) saved.get("owner")).apply();
                            }
                            if ("EMAIL_ALREADY_EXISTS".equals(api.code)) {
                                recovery.edit().remove((String) saved.get("owner")).apply();
                                try {
                                    result.setValue(
                                            new JSONObject().put("state", "EMAIL_CONFLICT").put(
                                                    "requestId",
                                                    requestId()
                                            )
                                    );
                                } catch (org.json.JSONException ignored) {
                                }
                            }
                        }
                        failed.setValue(true);
                    }
                }
        );
    }
}
