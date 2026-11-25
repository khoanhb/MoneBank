package com.example.monebank.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.BankRepository;

import org.json.JSONObject;

public final class AccountViewModel extends ViewModel {
    private final com.example.monebank.repository.AuthRepository session =
            com.example.monebank.repository.AuthRepository.getInstance();
    private long request;
    private String requestedId;
    public final MutableLiveData<JSONObject> data = new MutableLiveData<>();
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> failed = new MutableLiveData<>(false);

    private final androidx.lifecycle.Observer<com.example.monebank.repository.AuthRepository.State>
            sessionObserver = state -> {
                request++;
                data.setValue(null);
                busy.setValue(false);
                failed.setValue(false);
            };

    public AccountViewModel() {
        session.state().observeForever(sessionObserver);
    }

    @Override
    protected void onCleared() {
        request++;
        session.state().removeObserver(sessionObserver);
    }

    public void load(String id) {
        if (Boolean.TRUE.equals(busy.getValue()) && java.util.Objects.equals(id, requestedId))
            return;
        requestedId = id;
        long ticket = ++request;
        long generation = session.bankGeneration();
        busy.setValue(true);
        failed.setValue(false);
        data.setValue(null);
        new BankRepository().loadAccountDetail(id).addOnCompleteListener(
                task -> {
                    if (ticket != request || !session.bankCurrent(generation)) return;
                    busy.setValue(false);
                    failed.setValue(!task.isSuccessful());
                    if (task.isSuccessful()) data.setValue(task.getResult());
                }
        );
    }
}
