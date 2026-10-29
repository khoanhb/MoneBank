package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.BankRepository;

import org.json.JSONObject;

public final class ProfileViewModel extends ViewModel {
    public final MutableLiveData<JSONObject> data = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);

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
        busy.setValue(true);
        failed.setValue(false);
        new BankRepository().call(method, "/me", body).addOnCompleteListener(
                task -> {
                    busy.setValue(false);
                    failed.setValue(!task.isSuccessful());
                    if (task.isSuccessful()) data.setValue(task.getResult());
                }
        );
    }
}
