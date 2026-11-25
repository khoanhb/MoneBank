package com.example.monebank.viewmodel;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;

import com.example.monebank.api.ApiClient;
import com.example.monebank.model.MoneyOperation;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.TransactionRepository;
import com.google.android.gms.tasks.Task;

import org.json.JSONObject;

import java.util.UUID;

/**
 * Durable intent before dispatch; OTP and enrollment URI never enter durable state.
 */
public final class TransactionViewModel extends AndroidViewModel {
    public final MutableLiveData<JSONObject> operation = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<String> message = new MutableLiveData<>("");
    private final SharedPreferences recovery;
    private final TransactionRepository repository = new TransactionRepository();
    private String owner, key, operationId;
    private JSONObject payload;

    private final androidx.lifecycle.Observer<AuthRepository.State> sessionObserver = state -> {
        if (state.phase != AuthRepository.Phase.READY) busy.setValue(false);
        if (state.profile == null && state.phase == AuthRepository.Phase.SIGNED_OUT) {
            owner = null; key = null; operationId = null; payload = null;
            operation.setValue(null); message.setValue("");
        }
    };

    public TransactionViewModel(Application app) {
        super(app);
        recovery = app.getSharedPreferences("money-operation", Context.MODE_PRIVATE);
        AuthRepository.getInstance().state().observeForever(sessionObserver);
    }

    public void bind(String uid) {
        if (uid.equals(owner)) return;
        owner = uid;
        key = null;
        operationId = null;
        payload = null;
        operation.setValue(null);
        busy.setValue(false);
        message.setValue("");
        String raw = recovery.getString(uid, null);
        if (raw != null) try {
            JSONObject stored = new JSONObject(raw);
            key = stored.getString("key");
            payload = stored.getJSONObject("payload");
            operationId = stored.optString("operationId", null);
            if (stored.has("localRejected")) operation.setValue(stored.getJSONObject("localRejected"));
        } catch (org.json.JSONException ignored) {
            if (!recovery.edit().remove(uid).commit()) {
                message.setValue("Không xóa được dữ liệu khôi phục lỗi. Vui lòng thử lại.");
            }
        }
    }

    public boolean pending() {
        return key != null && (operation.getValue() == null ||
                !new MoneyOperation(operation.getValue()).terminal());
    }

    public boolean hasIntent() {
        return key != null;
    }

    public void newIntent() {
        if (Boolean.TRUE.equals(busy.getValue()) || pending()) return;
        // Do not release the old intent until its durable recovery is cleared.
        if (!recovery.edit().remove(owner).commit()) {
            message.setValue("Không xóa được yêu cầu trước. Vui lòng thử lại.");
            return;
        }
        key = null;
        operationId = null;
        payload = null;
        operation.setValue(null);
        message.setValue("");
    }

    private boolean persist() {
        try {
            JSONObject stored = new JSONObject().put("key", key).put("payload", payload);
            if (operationId != null) stored.put("operationId", operationId);
            else if (operation.getValue() != null && new MoneyOperation(operation.getValue()).terminal())
                stored.put("localRejected", operation.getValue());
            return recovery.edit().putString(owner, stored.toString()).commit();
        } catch (org.json.JSONException ignored) {
            return false;
        }
    }

    public void draft(JSONObject body) {
        if (Boolean.TRUE.equals(busy.getValue()) || key != null) return;
        key = UUID.randomUUID().toString();
        payload = body;
        if (!persist()) {
            key = null;
            payload = null;
            message.setValue("Không lưu được yêu cầu. Chưa gửi giao dịch.");
            return;
        }
        dispatch(repository.draft(key, payload), true);
    }

    public void poll() {
        if (key == null || Boolean.TRUE.equals(busy.getValue()) ||
                (operationId == null && operation.getValue() != null && new MoneyOperation(operation.getValue()).terminal())) return;
        dispatch(
                operationId == null ? repository.draft(key, payload) : repository.call(
                        "GET",
                        "/operations/" + operationId,
                        null
                ),
                true
        );
    }

    public void confirm(String otp) { confirm(otp, null); }

    public void confirm(String otp, String proofId) {
        if (operationId == null || Boolean.TRUE.equals(busy.getValue())) return;
        try {
            dispatch(
                    repository.call(
                            "POST",
                            "/operations/" + operationId + "/confirm",
                            new JSONObject().put("otpCode", otp).put("proofId", proofId == null ? JSONObject.NULL : proofId)
                    ),
                    true
            );
        } catch (org.json.JSONException ignored) {
        }
    }

    @Override protected void onCleared() {
        AuthRepository.getInstance().state().removeObserver(sessionObserver);
    }

    private void dispatch(Task<JSONObject> task, boolean money) {
        String ticket = owner;
        long generation = AuthRepository.getInstance().bankGeneration();
        busy.setValue(true);
        message.setValue("Đang xử lý…");
        task.addOnCompleteListener(
                result -> {
                    AuthRepository.State session = AuthRepository.getInstance().state().getValue();
                    if (!AuthRepository.getInstance().bankCurrent(generation) || !ticket.equals(owner) || session.profile == null ||
                            !ticket.equals(session.profile.uid))
                        return;
                    busy.setValue(false);
                    if (result.isSuccessful()) {
                        JSONObject data = result.getResult();
                        operationId = data.optString("id");
                        persist();
                        operation.setValue(data);
                        message.setValue(MoneyOperation.stateLabel(data.optString("state")));
                    } else {
                        Exception error = result.getException();
                        String code = error instanceof ApiClient.Failure ?
                                ((ApiClient.Failure) error).code : "";
                        if (operationId == null && error instanceof ApiClient.Failure) {
                            int status = ((ApiClient.Failure) error).status;
                            if (status == 400 || status == 403 || status == 404 || status == 422 ||
                                    (status == 409 && !"IDEMPOTENCY_CONFLICT".equals(code))) try {
                                operation.setValue(new JSONObject().put("state", "REJECTED").put("reason", code).put("payload", payload));
                                persist();
                            } catch (org.json.JSONException ignored) { }
                        }
                        message.setValue(MoneyOperation.problem(code));
                        // A failed confirm may have committed an attempt or a terminal state.
                        // Explicit poll remains available; no automatic new intent.
                    }
                }
        );
    }
}
