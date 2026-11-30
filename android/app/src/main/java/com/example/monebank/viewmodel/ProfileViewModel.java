package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.BankRepository;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONObject;

public final class ProfileViewModel extends ViewModel {
    public final MutableLiveData<JSONObject> replacement = new MutableLiveData<>();
    public final MutableLiveData<Boolean> moveCaptureRequested = new MutableLiveData<>(false);
    private String moveRequestId;
    public final MutableLiveData<JSONObject> data = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);

    public final MutableLiveData<String> errorCode = new MutableLiveData<>("");
    private final com.example.monebank.repository.AuthRepository session =
            com.example.monebank.repository.AuthRepository.getInstance();
    public final MutableLiveData<JSONObject> totp = new MutableLiveData<>();
    public final MutableLiveData<JSONObject> enrollment = new MutableLiveData<>();
    public final MutableLiveData<Boolean> totpBusy = new MutableLiveData<>(false);
    public final MutableLiveData<String> totpError = new MutableLiveData<>("");
    private String totpOwner;
    private long request;
    private final androidx.lifecycle.Observer<com.example.monebank.repository.AuthRepository.State>
            sessionObserver = state -> {
                request++;
                data.setValue(null);
                busy.setValue(false);
                failed.setValue(false);
                errorCode.setValue("");
                totpBusy.setValue(false);
                if (state.phase == com.example.monebank.repository.AuthRepository.Phase.CHECKING ||
                        (state.phase == com.example.monebank.repository.AuthRepository.Phase.RETRY &&
                                state.problem == com.example.monebank.repository.AuthRepository.Problem.NONE))
                    return;
                String identity = state.profile == null ? null : state.profile.uid + ":" + state.profile.role;
                if (!java.util.Objects.equals(identity, totpOwner)) {
                    replacement.setValue(null);
                    moveCaptureRequested.setValue(false);
                    moveRequestId = null;
                    enrollment.setValue(null);
                    totp.setValue(null);
                    totpError.setValue("");
                }
                totpOwner = identity;
            };

    public ProfileViewModel() {
        session.state().observeForever(sessionObserver);
    }

    @Override
    protected void onCleared() {
        request++;
        enrollment.setValue(null);
        session.state().removeObserver(sessionObserver);
    }

    public void load() {
        request("GET", null);
    }

    public void save(String address) {
        if (data.getValue() == null) return;
        try {
            request(
                    "PATCH",
                    new JSONObject().put("version", data.getValue().getInt("version")).put(
                            "contactAddress",
                            address
                    )
            );
        } catch (org.json.JSONException error) {
            failed.setValue(true);
        }
    }

    public void loadTotp() {
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation) || Boolean.TRUE.equals(totpBusy.getValue())) return;
        totpBusy.setValue(true);
        new BankRepository().call("GET", "/security/smart-otp", null).addOnCompleteListener(task -> {
            if (!session.bankCurrent(generation)) return;
            totpBusy.setValue(false);
            if (task.isSuccessful() && task.getResult().optBoolean("enabled")) {
                String uid = session.state().getValue().profile.uid;
                try {
                    String id = task.getResult().optString("enrollmentId");
                    if (task.getResult().optBoolean("confirmed")) BankRepository.recoverSmartOtpKey(uid, id);
                    if (BankRepository.hasSmartOtpKey(uid, id)) {
                        BankRepository.clearSmartOtpMove(uid);
                        replacement.setValue(null);
                    } else {
                        String pending = BankRepository.pendingSmartOtpMove(uid);
                        if (pending != null) replacement.setValue(new JSONObject().put("enrollmentId", pending));
                    }
                } catch (Exception error) { totpError.setValue("SMART_OTP_SETUP_FAILED"); return; }
                enrollment.setValue(null);
                totpError.setValue("");
                totp.setValue(task.getResult());
            } else {
                totpRequest("GET", "", null);
            }
        });
    }

    public void enrollSmartOtp(String pin, String legacyOtp) {
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation) || Boolean.TRUE.equals(totpBusy.getValue())) return;
        String uid = session.state().getValue().profile.uid;
        BankRepository bank = new BankRepository();
        totpBusy.setValue(true);
        totpError.setValue("");
        try {
            JSONObject body = new JSONObject().put("pin", pin);
            if (legacyOtp != null) body.put("legacyOtp", legacyOtp);
            bank.call("POST", "/security/smart-otp/enroll", body)
                    .onSuccessTask(setup -> {
                        if (!session.bankCurrent(generation)) {
                            return com.google.android.gms.tasks.Tasks.forCanceled();
                        }
                        String id = setup.getString("enrollmentId");
                        BankRepository.storePendingSmartOtpKey(uid, id, setup.getString("deviceSecret"));
                        return bank.call("POST", "/security/smart-otp/activate", new JSONObject()
                                .put("enrollmentId", id)
                                .put("otpCode", BankRepository.pendingSmartOtp(uid, id, "activate:" + id)))
                                .onSuccessTask(result -> {
                                    if (!session.bankCurrent(generation)) return Tasks.forCanceled();
                                    BankRepository.activatePendingSmartOtpKey(uid, id);
                                    return Tasks.forResult(result);
                                });
                    }).addOnCompleteListener(task -> {
                        if (!session.bankCurrent(generation)) return;
                        totpBusy.setValue(false);
                        if (task.isSuccessful()) loadTotp();
                        else {
                            Exception error = task.getException();
                            totpError.setValue(error instanceof com.example.monebank.api.ApiClient.Failure
                                    ? ((com.example.monebank.api.ApiClient.Failure) error).code
                                    : "SMART_OTP_SETUP_FAILED");
                        }
                    });
        } catch (org.json.JSONException error) {
            totpBusy.setValue(false);
            totpError.setValue("SMART_OTP_SETUP_FAILED");
        }
    }

    public void beginDeviceMove(String pin) {
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation) || Boolean.TRUE.equals(totpBusy.getValue())) return;
        String uid = session.state().getValue().profile.uid;
        if (moveRequestId == null) moveRequestId = java.util.UUID.randomUUID().toString();
        totpBusy.setValue(true); totpError.setValue("");
        try {
            new BankRepository().call("POST", "/security/smart-otp/replace", new JSONObject()
                    .put("pin", pin).put("requestId", moveRequestId)).addOnCompleteListener(task -> {
                if (!session.bankCurrent(generation)) return;
                totpBusy.setValue(false);
                try {
                    if (!task.isSuccessful()) { moveFailed(task.getException()); return; }
                    JSONObject setup = task.getResult(); String id = setup.getString("enrollmentId");
                    if (setup.optBoolean("confirmed")) {
                        BankRepository.activatePendingSmartOtpKey(uid, id);
                        BankRepository.clearSmartOtpMove(uid); replacement.setValue(null); loadTotp(); return;
                    }
                    BankRepository.storePendingSmartOtpKey(uid, id, setup.getString("deviceSecret"));
                    BankRepository.saveSmartOtpMove(uid, id);
                    replacement.setValue(new JSONObject().put("enrollmentId", id));
                    moveCaptureRequested.setValue(true);
                } catch (Exception error) { moveFailed(error); }
            });
        } catch (org.json.JSONException error) { totpBusy.setValue(false); moveFailed(error); }
    }

    public void completeDeviceMove(byte[] selfie) {
        long generation = session.bankGeneration();
        JSONObject setup = replacement.getValue();
        if (setup == null || !session.bankCurrent(generation) || Boolean.TRUE.equals(totpBusy.getValue())) return;
        String uid = session.state().getValue().profile.uid, id = setup.optString("enrollmentId");
        totpBusy.setValue(true); totpError.setValue("");
        try {
            new BankRepository().call("POST", "/security/smart-otp/replace/" + id + "/verify", new JSONObject()
                    .put("otpCode", BankRepository.pendingSmartOtp(uid, id, "replace:" + id))
                    .put("selfie", android.util.Base64.encodeToString(selfie, android.util.Base64.NO_WRAP)))
                    .addOnCompleteListener(task -> {
                        if (!session.bankCurrent(generation)) return;
                        totpBusy.setValue(false);
                        try {
                            if (!task.isSuccessful()) { moveFailed(task.getException()); return; }
                            BankRepository.activatePendingSmartOtpKey(uid, id);
                            BankRepository.clearSmartOtpMove(uid); replacement.setValue(null);
                            moveRequestId = null; loadTotp();
                        } catch (Exception error) { moveFailed(error); }
                    });
        } catch (Exception error) { totpBusy.setValue(false); moveFailed(error); }
    }

    private void moveFailed(Exception error) {
        String code = error instanceof com.example.monebank.api.ApiClient.Failure
                ? ((com.example.monebank.api.ApiClient.Failure) error).code : "SMART_OTP_SETUP_FAILED";
        if ("SMART_OTP_ENROLLMENT_INVALID".equals(code)) {
            if (session.state().getValue().profile != null)
                BankRepository.clearSmartOtpMove(session.state().getValue().profile.uid);
            replacement.setValue(null); moveRequestId = null;
        }
        totpError.setValue(code);
    }

    public void enrollTotp() {
        JSONObject status = totp.getValue();
        if (status == null || status.optBoolean("confirmed")) return;
        JSONObject body = new JSONObject();
        try {
            if (status.optBoolean("enrolled"))
                body.put("replaceVersion", status.getString("enrollmentVersion"));
            enrollment.setValue(null);
            totpRequest("POST", "/enroll", body);
        } catch (org.json.JSONException error) {
            totpError.setValue("INVALID_REQUEST");
        }
    }

    public void activateTotp(String otp) {
        JSONObject status = totp.getValue();
        if (status == null || !status.optBoolean("enrolled") || status.optBoolean("confirmed")) return;
        try {
            totpRequest("POST", "/activate", new JSONObject().put("otpCode", otp)
                    .put("enrollmentVersion", status.getString("enrollmentVersion")));
        } catch (org.json.JSONException error) {
            totpError.setValue("INVALID_REQUEST");
        }
    }

    private void totpRequest(String method, String suffix, JSONObject body) {
        if (Boolean.TRUE.equals(totpBusy.getValue())) return;
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation)) return;
        totpBusy.setValue(true);
        totpError.setValue("");
        new BankRepository().call(method, "/security/totp" + suffix, body).addOnCompleteListener(task -> {
            if (!session.bankCurrent(generation)) return;
            totpBusy.setValue(false);
            if (!task.isSuccessful()) {
                Exception error = task.getException();
                if (!suffix.isEmpty() && !(error instanceof com.example.monebank.api.ApiClient.Failure)) {
                    enrollment.setValue(null);
                    totp.setValue(null);
                }
                totpError.setValue(error instanceof com.example.monebank.api.ApiClient.Failure
                        ? ((com.example.monebank.api.ApiClient.Failure) error).code : "NETWORK");
                return;
            }
            JSONObject result = task.getResult();
            if ("/enroll".equals(suffix)) {
                enrollment.setValue(result);
                try {
                    result = new JSONObject().put("enrolled", true).put("confirmed", false)
                            .put("enrollmentVersion", result.getString("enrollmentVersion"));
                } catch (org.json.JSONException error) {
                    enrollment.setValue(null);
                    totpError.setValue("INVALID_REQUEST");
                    return;
                }
            }
            JSONObject setup = enrollment.getValue();
            if (setup != null && (result.optBoolean("confirmed") ||
                    !setup.optString("enrollmentVersion").equals(result.optString("enrollmentVersion"))))
                enrollment.setValue(null);
            totp.setValue(result);
        });
    }

    private void request(String method, JSONObject body) {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        long ticket = ++request;
        long generation = session.bankGeneration();
        busy.setValue(true);
        failed.setValue(false);
        errorCode.setValue("");
        BankRepository bank = new BankRepository();
        com.google.android.gms.tasks.Task<JSONObject> operation = "GET".equals(method) ?
                bank.loadProfile() : bank.call(method, "/me", body).continueWithTask(write -> {
                    if (!write.isSuccessful()) return com.google.android.gms.tasks.Tasks
                            .forException(write.getException());
                    return bank.loadProfile();
                });
        operation.addOnCompleteListener(
                task -> {
                    if (ticket != request || !session.bankCurrent(generation)) return;
                    busy.setValue(false);
                    failed.setValue(!task.isSuccessful());
                    if (task.isSuccessful()) data.setValue(task.getResult());
                    else if (task.getException() instanceof com.example.monebank.api.ApiClient.Failure)
                        errorCode.setValue(((com.example.monebank.api.ApiClient.Failure)
                                task.getException()).code);
                }
        );
    }
}
