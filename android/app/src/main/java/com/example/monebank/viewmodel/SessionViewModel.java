package com.example.monebank.viewmodel;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModel;

import com.example.monebank.repository.AuthRepository;

/**
 * No Activity, View, password or token retained in screen state.
 */
public final class SessionViewModel extends ViewModel {
    private final AuthRepository auth = AuthRepository.getInstance();

    public LiveData<AuthRepository.State> state() {
        return auth.state();
    }

    public void signIn(String phone, String password) {
        auth.signIn(phone, password);
    }

    public com.google.android.gms.tasks.Task<org.json.JSONObject> resetPassword(org.json.JSONObject payload) {
        return auth.resetPassword(payload);
    }

    public void resume() {
        auth.resume();
    }

    public void signOut() {
        auth.signOut();
    }

    public void background() {
        auth.background();
    }
}
