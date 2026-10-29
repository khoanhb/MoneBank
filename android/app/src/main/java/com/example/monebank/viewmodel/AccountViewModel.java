package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.BankRepository;

import org.json.JSONObject;

public final class AccountViewModel extends ViewModel {
    private boolean reloadQueued;
    public final MutableLiveData<JSONObject> data = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);

    public void load(String id) {
        if (Boolean.TRUE.equals(busy.getValue())) {
            reloadQueued = true;
            return;
        }
        busy.setValue(true);
        failed.setValue(false);
        data.setValue(null);
        new BankRepository().call(
                "GET",
                id == null ? "/accounts" : "/accounts/" + id,
                null
        ).addOnCompleteListener(
                task -> {
                    if (reloadQueued) {
                        reloadQueued = false;
                        busy.setValue(false);
                        load(id);
                        return;
                    }
                    busy.setValue(false);
                    failed.setValue(!task.isSuccessful());
                    if (task.isSuccessful()) data.setValue(task.getResult());
                }
        );
    }
}
