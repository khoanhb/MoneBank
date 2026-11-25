package com.example.monebank.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.example.monebank.BuildConfig;
import com.example.monebank.api.ApiClient;
import com.example.monebank.model.UserProfile;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.FirebaseFirestoreSettings;
import com.google.firebase.firestore.MemoryCacheSettings;
import com.google.firebase.firestore.Source;

/**
 * Process-wide session. All mutations and Task callbacks run on the main thread.
 */
public class AuthRepository {
    public enum Phase {SIGNED_OUT, SIGNING_IN, CHECKING, READY, RETRY, DENIED}

    public enum Problem {NONE, LOGIN, EXPIRED, PROFILE, NETWORK}

    public static final class State {
        public final Phase phase;
        public final Problem problem;
        public final UserProfile profile;

        State(Phase phase, Problem problem, UserProfile profile) {
            this.phase = phase;
            this.problem = problem;
            this.profile = profile;
        }

        public boolean busy() {
            return phase == Phase.SIGNING_IN || phase == Phase.CHECKING;
        }
    }

    private static AuthRepository instance;

    public static synchronized AuthRepository getInstance() {
        if (instance == null) instance = new AuthRepository(
                FirebaseAuth.getInstance(),
                new ApiClient(BuildConfig.API_BASE_URL)
        );
        return instance;
    }

    private final FirebaseAuth auth;
    private final ApiClient api;
    private final FirebaseFirestore db;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MutableLiveData<State> state = new MutableLiveData<>(
            new State(
                    Phase.SIGNED_OUT,
                    Problem.NONE,
                    null
            )
    );
    private long generation;
    private String expectedUid;
    private Task<Void> signInQueue = Tasks.forResult(null);
    private Runnable expiry;

    public AuthRepository(FirebaseAuth auth, ApiClient api) {
        this.auth = auth;
        this.api = api;
        db = FirebaseFirestore.getInstance(auth.getApp());
        db.setFirestoreSettings(new FirebaseFirestoreSettings.Builder(db.getFirestoreSettings())
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build());
        auth.addAuthStateListener(
                source -> {
                    FirebaseUser user = source.getCurrentUser();
                    if (expectedUid != null &&
                            (user == null || !expectedUid.equals(user.getUid()))) {
                        clearOperations();
                        invalidate();
                        publish(Phase.SIGNED_OUT, Problem.EXPIRED, null);
                    }
                }
        );
    }

    public LiveData<State> state() {
        return state;
    }

    public long bankGeneration() {
        return generation;
    }

    public String signedInUid() {
        FirebaseUser user = auth.getCurrentUser();
        return user == null ? null : user.getUid();
    }

    public boolean bankCurrent(long ticket) {
        State value = state.getValue();
        return value.phase == Phase.READY && value.profile != null &&
                current(ticket, value.profile.uid);
    }

    public <T> Task<T> readBank(java.util.function.Function<FirebaseFirestore, Task<T>> read) {
        long ticket = generation;
        if (!bankCurrent(ticket)) return Tasks.forException(new ApiClient.Failure(401));
        return read.apply(db).continueWithTask(result -> {
            if (!bankCurrent(ticket)) return Tasks.forException(new ApiClient.Failure(401));
            return result.isSuccessful() ? Tasks.forResult(result.getResult()) :
                    Tasks.forException(result.getException());
        });
    }

    public Task<org.json.JSONObject> bank(String method, String path, org.json.JSONObject body) {
        return bank(method, path, body, null);
    }

    public Task<org.json.JSONObject> bank(
            String method,
            String path,
            org.json.JSONObject body,
            String key
    ) {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null || state.getValue().phase != Phase.READY)
            return Tasks.forException(new ApiClient.Failure(401));
        long ticket = generation;
        String uid = user.getUid();
        return bankAttempt(user, ticket, uid, method, path, body, key, false);
    }

    private Task<org.json.JSONObject> bankAttempt(
            FirebaseUser user,
            long ticket,
            String uid,
            String method,
            String path,
            org.json.JSONObject body,
            String key,
            boolean refreshed
    ) {
        return user.getIdToken(refreshed).continueWithTask(
                token -> {
                    if (!current(ticket, uid))
                        return Tasks.forException(new ApiClient.Failure(401));
                    if (!token.isSuccessful()) {
                        if (invalidCredential(token.getException()))
                            expired();
                        return Tasks.forException(token.getException());
                    }
                    Task<org.json.JSONObject> call = key == null ? api.request(
                            token.getResult().getToken(),
                            method,
                            path,
                            body
                    ) : api.requestWithKey(token.getResult().getToken(), method, path, body, key);
                    return call.continueWithTask(
                            result -> {
                                if (!current(ticket, uid))
                                    return Tasks.forException(new ApiClient.Failure(401));
                                Exception error = result.getException();
                                if (error instanceof ApiClient.Failure &&
                                        ((ApiClient.Failure) error).status == 401) {
                                    if (!refreshed) return bankAttempt(
                                            user,
                                            ticket,
                                            uid,
                                            method,
                                            path,
                                            body,
                                            key,
                                            true
                                    );
                                    expired();
                                }
                                if (error instanceof ApiClient.Failure &&
                                        ((ApiClient.Failure) error).status == 403 &&
                                        ("PROFILE_NOT_ACTIVE".equals(
                                                ((ApiClient.Failure) error).code
                                        ) ||
                                                "ROLE_NOT_GRANTED".equals(((ApiClient.Failure) error).code))) {
                                    deny();
                                }
                                return result.isSuccessful() ? Tasks.forResult(result.getResult()) :
                                        Tasks.forException(
                                                error
                                        );
                            }
                    );
                }
        );
    }

    public void signIn(String phone, String password) {
        if (state.getValue().busy()) return;
        long ticket = invalidate();
        publish(Phase.SIGNING_IN, Problem.NONE, null);
        // Serialize Firebase mutations: a cancelled sign-in must finish/sign out before
        // another sign-in starts, even if the next attempt uses the same UID.
        signInQueue = signInQueue.continueWithTask(
                previous -> {
                    if (ticket != generation) return Tasks.forResult(null);
                    org.json.JSONObject body = new org.json.JSONObject();
                    try {
                        body.put("phone", phone.trim()).put("password", password);
                    } catch (org.json.JSONException invalid) {
                        return Tasks.forException(invalid);
                    }
                    return api.request(
                            null,
                            "POST",
                            "/api/v1/auth/login",
                            body
                    ).continueWithTask(
                            response -> {
                                if (ticket != generation)
                                    return Tasks.<com.google.firebase.auth.AuthResult>forException(
                                            new ApiClient.Failure(
                                                    401
                                            )
                                    );
                                if (!response.isSuccessful())
                                    return Tasks.<com.google.firebase.auth.AuthResult>forException(
                                            response.getException()
                                    );
                                return auth.signInWithCustomToken(
                                        response.getResult().optString(
                                                "customToken"
                                        )
                                );
                            }
                    ).continueWith(
                            result -> {
                                if (ticket != generation) {
                                    if (result.isSuccessful()) auth.signOut();
                                    return null;
                                }
                                if (!result.isSuccessful()) {
                                    auth.signOut();
                                    Exception error = result.getException();
                                    int status = error instanceof ApiClient.Failure ?
                                            ((ApiClient.Failure) error).status : 0;
                                    publish(
                                            Phase.SIGNED_OUT,
                                            status == 0 || status >= 500 ? Problem.NETWORK :
                                                    Problem.LOGIN,
                                            null
                                    );
                                } else {
                                    verify(ticket);
                                }
                                return null;
                            }
                    );
                }
        );
    }

    public Task<org.json.JSONObject> resetPassword(org.json.JSONObject payload) {
        return api.request(null, "POST", "/api/v1/auth/password-reset", payload);
    }

    public void resume() {
        if (state.getValue().busy()) return;
        if (auth.getCurrentUser() == null) {
            if (state.getValue().phase != Phase.SIGNED_OUT) signOut();
            return;
        }
        verify(invalidate());
    }

    public void signOut() {
        clearOperations();
        invalidate();
        auth.signOut();
        publish(Phase.SIGNED_OUT, Problem.NONE, null);
    }

    public void background() {
        Phase phase = state.getValue().phase;
        if (phase == Phase.SIGNED_OUT) return;
        if (phase == Phase.SIGNING_IN) {
            signOut();
            return;
        }
        invalidate();
        // No request started before background may restore permission on return.
        publish(Phase.RETRY, Problem.NONE, null);
    }

    private long invalidate() {
        generation++;
        expectedUid = null;
        if (expiry != null) main.removeCallbacks(expiry);
        expiry = null;
        return generation;
    }

    private boolean current(long ticket, String uid) {
        FirebaseUser user = auth.getCurrentUser();
        return ticket == generation && user != null && uid.equals(user.getUid());
    }

    private void verify(long ticket) {
        FirebaseUser user = auth.getCurrentUser();
        if (user == null) {
            signOut();
            return;
        }
        String uid = user.getUid();
        expectedUid = uid;
        publish(Phase.CHECKING, Problem.NONE, null);
        // Refresh checks the refresh credential. It does not renew auth_time/recent-login.
        user.getIdToken(true).addOnCompleteListener(
                tokenTask -> {
                    if (!current(ticket, uid)) return;
                    if (!tokenTask.isSuccessful() || tokenTask.getResult().getToken() == null) {
                        if (invalidCredential(tokenTask.getException()))
                            expired();
                        else publish(Phase.RETRY, Problem.NETWORK, null);
                        return;
                    }
                    long expiresAt = tokenTask.getResult().getExpirationTimestamp() * 1000;
                    if (expiresAt <= System.currentTimeMillis()) {
                        expired();
                        return;
                    }
                    loadSessionProfile(user).addOnCompleteListener(
                            profileTask -> {
                                if (!current(ticket, uid)) return;
                                if (!profileTask.isSuccessful()) {
                                    Exception error = profileTask.getException();
                                    FirebaseFirestoreException.Code code =
                                            error instanceof FirebaseFirestoreException ?
                                                    ((FirebaseFirestoreException) error).getCode() : null;
                                    if (code == FirebaseFirestoreException.Code.UNAUTHENTICATED ||
                                            invalidCredential(error)) expired();
                                    else if (code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                                            error instanceof IllegalArgumentException) deny();
                                    else publish(Phase.RETRY, Problem.NETWORK, null);
                                    return;
                                }
                                UserProfile profile = profileTask.getResult();
                                if (profile == null || !uid.equals(profile.uid)) {
                                    deny();
                                    return;
                                }
                                if (expiresAt <= System.currentTimeMillis()) {
                                    expired();
                                    return;
                                }
                                expiry = () -> {
                                    if (current(ticket, uid)) verify(invalidate());
                                };
                                main.postDelayed(expiry, expiresAt - System.currentTimeMillis());
                                publish(Phase.READY, Problem.NONE, profile);
                            }
                    );
                }
        );
    }

    public Task<UserProfile> loadSessionProfile(FirebaseUser user) {
        return db.collection("clientProfiles").document(user.getUid()).get(Source.SERVER)
                .continueWith(task -> {
                    if (!task.isSuccessful()) throw task.getException();
                    return UserProfile.fromServer(task.getResult());
                });
    }

    private static boolean invalidCredential(Exception error) {
        if (error instanceof FirebaseAuthInvalidUserException) return true;
        if (!(error instanceof FirebaseAuthException)) return false;
        String code = ((FirebaseAuthException) error).getErrorCode();
        return "ERROR_USER_TOKEN_EXPIRED".equals(code) || "ERROR_INVALID_USER_TOKEN".equals(code);
    }

    private void deny() {
        invalidate();
        publish(Phase.DENIED, Problem.PROFILE, null);
    }

    private void expired() {
        clearOperations();
        invalidate();
        auth.signOut();
        publish(Phase.SIGNED_OUT, Problem.EXPIRED, null);
    }

    private void publish(Phase phase, Problem problem, UserProfile profile) {
        state.setValue(new State(phase, problem, profile));
    }

    private void clearOperations() {
        // Finish clearing recovery before publishing a signed-out session.
        boolean cleared = auth.getApp().getApplicationContext().getSharedPreferences(
                "money-operation",
                android.content.Context.MODE_PRIVATE
        ).edit().clear().commit();
        if (!cleared) android.util.Log.w("AuthRepository", "Recovery cleanup was not persisted");
    }
}
