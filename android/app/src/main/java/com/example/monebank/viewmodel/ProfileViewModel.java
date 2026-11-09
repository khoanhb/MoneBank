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
    private long request;
    private final androidx.lifecycle.Observer<com.example.monebank.repository.AuthRepository.State>
            sessionObserver = state -> {
                request++;
                data.setValue(null);
                busy.setValue(false);
                failed.setValue(false);
                errorCode.setValue("");
            };

    public ProfileViewModel() {
        session.state().observeForever(sessionObserver);
    }

    @Override
    protected void onCleared() {
        request++;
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
