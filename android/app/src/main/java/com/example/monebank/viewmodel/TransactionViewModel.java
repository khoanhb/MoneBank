package com.example.monebank.viewmodel;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;

import com.example.monebank.api.ApiClient;
import com.example.monebank.model.MoneyOperation;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.BankRepository;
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
    public final MutableLiveData<Boolean> smartOtpMode = new MutableLiveData<>(false);
    private String smartEnrollmentId;
    public final MutableLiveData<String> smartOtpCode = new MutableLiveData<>();
    private SmartApproval smartApproval;
    private boolean preparingSmartOtp;
    private long smartPreparation;

    private static final class SmartApproval {
        String uid, operationId, challengeId, proofId, code;
        char[] pin;
        long generation, expiresAt;
    }

    public void clearSmartOtp() {
        smartPreparation++;
        if (preparingSmartOtp) { preparingSmartOtp = false; busy.setValue(false); }
        if (smartApproval != null && smartApproval.pin != null)
            java.util.Arrays.fill(smartApproval.pin, '\0');
        smartApproval = null;
        smartOtpCode.setValue(null);
    }

    public boolean smartOtpReady() {
        return smartApproval != null && smartApproval.operationId.equals(operationId)
                && smartApproval.uid.equals(owner)
                && AuthRepository.getInstance().bankCurrent(smartApproval.generation)
                && smartApproval.expiresAt > System.currentTimeMillis();
    }

    public int smartOtpSecondsRemaining() {
        return smartApproval == null ? 0 : (int) Math.max(0,
                (smartApproval.expiresAt - System.currentTimeMillis() + 999) / 1000);
    }

    public void sendSmartOtp() {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        if (!smartOtpReady()) {
            clearSmartOtp(); message.setValue(MoneyOperation.problem("SMART_OTP_CHALLENGE_EXPIRED")); return;
        }
        SmartApproval approval = smartApproval;
        try {
            JSONObject body = new JSONObject().put("otpCode", approval.code)
                    .put("smartPin", new String(approval.pin)).put("challengeId", approval.challengeId)
                    .put("proofId", approval.proofId == null ? JSONObject.NULL : approval.proofId);
            java.util.Arrays.fill(approval.pin, '\0'); smartApproval = null;
            dispatch(repository.call("POST", "/operations/" + approval.operationId + "/confirm", body), true);
        } catch (org.json.JSONException invalid) { clearSmartOtp(); }
    }
    private final SharedPreferences recovery;
    private final TransactionRepository repository = new TransactionRepository();
    private String owner, key, operationId;
    private JSONObject payload;

    private final androidx.lifecycle.Observer<AuthRepository.State> sessionObserver = state -> {
        if (state.phase != AuthRepository.Phase.READY) { clearSmartOtp(); busy.setValue(false); }
        if (state.profile == null && state.phase == AuthRepository.Phase.SIGNED_OUT) {
            owner = null; key = null; operationId = null; payload = null;
            smartOtpMode.setValue(false);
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
        clearSmartOtp();
        owner = uid;
        smartEnrollmentId = null;
        smartOtpMode.setValue(false);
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

    public boolean usesSmartOtp() {
        return Boolean.TRUE.equals(smartOtpMode.getValue());
    }

    public void refreshSmartOtp() {
        String uid = owner;
        AuthRepository auth = AuthRepository.getInstance();
        long generation = auth.bankGeneration();
        if (uid == null || !auth.bankCurrent(generation)) return;
        repository.call("GET", "/security/smart-otp", null).addOnCompleteListener(result -> {
            if (uid.equals(owner) && auth.bankCurrent(generation) && result.isSuccessful()) {
                JSONObject status = result.getResult();
                smartEnrollmentId = status.optString("enrollmentId");
                try { BankRepository.recoverSmartOtpKey(uid, smartEnrollmentId); }
                catch (Exception ignored) { smartEnrollmentId = null; }
                smartOtpMode.setValue(status.optBoolean("enabled") && status.optBoolean("confirmed"));
            }
        });
    }

    public void confirm(String otp, String proofId) {
        if (operationId == null || Boolean.TRUE.equals(busy.getValue())) return;
        if (usesSmartOtp()) {
            if (!BankRepository.hasSmartOtpKey(owner, smartEnrollmentId)) {
                message.setValue(MoneyOperation.problem("SMART_OTP_NOT_ACTIVE"));
                return;
            }
            clearSmartOtp();
            String uid = owner, oid = operationId;
            AuthRepository auth = AuthRepository.getInstance();
            long generation = auth.bankGeneration(), preparation = smartPreparation;
            preparingSmartOtp = true; busy.setValue(true); message.setValue("Đang tạo Smart OTP…");
            repository.call("POST", "/operations/" + oid + "/smart-otp/challenge", null)
                    .addOnCompleteListener(result -> {
                        if (preparation != smartPreparation || !uid.equals(owner) || !auth.bankCurrent(generation)) return;
                        preparingSmartOtp = false; busy.setValue(false);
                        if (!result.isSuccessful()) {
                            Exception error = result.getException();
                            message.setValue(MoneyOperation.problem(error instanceof ApiClient.Failure
                                    ? ((ApiClient.Failure) error).code : "")); return;
                        }
                        try {
                            JSONObject challenge = result.getResult();
                            SmartApproval approval = new SmartApproval();
                            approval.uid = uid; approval.operationId = oid; approval.generation = generation;
                            approval.challengeId = challenge.getString("challengeId"); approval.proofId = proofId;
                            approval.expiresAt = java.time.OffsetDateTime.parse(challenge.getString("expiresAt"))
                                    .toInstant().toEpochMilli();
                            approval.code = BankRepository.smartOtp(uid, challenge.getString("message"));
                            approval.pin = otp.toCharArray(); smartApproval = approval;
                            message.setValue(""); smartOtpCode.setValue(approval.code);
                        } catch (Exception invalid) {
                            clearSmartOtp(); message.setValue(MoneyOperation.problem("SMART_OTP_CHALLENGE_EXPIRED"));
                        }
                    });
            return;
        }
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
        clearSmartOtp();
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
                    if (smartOtpCode.getValue() != null) clearSmartOtp();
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
