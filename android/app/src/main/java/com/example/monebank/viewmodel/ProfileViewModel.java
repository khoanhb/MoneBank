package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.BankRepository;

import org.json.JSONObject;

public final class ProfileViewModel extends ViewModel {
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
        totpRequest("GET", "", null);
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
