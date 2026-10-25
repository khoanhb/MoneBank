package com.example.monebank;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.After;
import androidx.test.core.app.ActivityScenario;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBackUnconditionally;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import com.example.monebank.api.ApiClient;
import com.example.monebank.model.UserProfile;
import com.example.monebank.repository.AuthRepository;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.TaskCompletionSource;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

@RunWith(AndroidJUnit4.class)
public class BankingFlowTest {
    private FirebaseApp sessionApp;
    private AuthRepository repository;
    private AuthRepository previousRepository;

    private void sessionSetup(ApiClient api) throws Exception {
        assumeTrue("Explicit isolated session tests", enabled("m1Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean persistence = enabled("m1Persistence");
        sessionApp = FirebaseApp.initializeApp(context, new FirebaseOptions.Builder()
                .setProjectId("demo-monebank-test").setApplicationId("1:123:android:session")
                .setApiKey(persistence ? "emulator-persistence-key" : "emulator-session-" + UUID.randomUUID())
                .build(), persistence ? "session-persistence" : "session-" + UUID.randomUUID());
        FirebaseAuth auth = FirebaseAuth.getInstance(sessionApp);
        auth.useEmulator("10.0.2.2", 9099);
        // Injection is confined to the instrumentation APK, with no runtime auth bypass.
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousRepository = (AuthRepository) singleton.get(null);
        main(() -> repository = new AuthRepository(auth, api));
        singleton.set(null, repository);
    }

    @After public void cleanupSession() throws Exception {
        if (sessionApp == null) return;
        if (repository != null && !enabled("m1PersistKeep")) main(() -> repository.signOut());
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        singleton.set(null, previousRepository);
        sessionApp.delete();
    }

    @Test public void sessionUiValidationBothRolesLogoutBackReopenAndGuard() throws Exception {
        sessionSetup(new ApiClient("http://10.0.2.2:8000"));
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.btnLogin)).perform(click());
            onView(withId(R.id.editEmail)).check(matches(hasErrorText(text(R.string.email_required))));
            onView(withId(R.id.editEmail)).perform(replaceText("bad-email"));
            onView(withId(R.id.btnLogin)).perform(click());
            onView(withId(R.id.editEmail)).check(matches(hasErrorText(text(R.string.email_invalid))));
            onView(withId(R.id.editEmail)).perform(replaceText("customer@test.invalid"));
            onView(withId(R.id.btnLogin)).perform(click());
            onView(withId(R.id.editPassword)).check(matches(hasErrorText(text(R.string.password_required))));
            capture("login");
            uiLogin("customer", "wrong-password");
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            onView(withId(R.id.tvSessionMessage)).check(matches(withText(R.string.login_failed)));
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.navigation)).check(matches(isDisplayed()));
            capture("customer-shell");
            onView(withId(R.id.homeFragment)).check(matches(isDisplayed()));
            onView(withId(R.id.servicesFragment)).perform(click());
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.services_shell)));
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.tvContent)).check(matches(withSubstring("test-customer")));
            main(() -> {
                android.app.Activity current = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                        .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).iterator().next();
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        ((MainActivity) current).getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.officerFragment);
            });
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.home_shell)));
            onView(withId(R.id.btnLogout)).perform(click());
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            pressBackUnconditionally();
        }
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.btnLogin)).check(matches(isDisplayed()));
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.officer_shell)));
            capture("officer-shell");
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.tvContent)).check(matches(withSubstring("test-officer")));
        }
        // Firebase identity can persist, but every reopen must call /me again.
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.navigation)).check(matches(isDisplayed()));
            onView(withId(R.id.btnLogout)).perform(click());
        }
        try (ActivityScenario<MainActivity> direct = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.btnLogin)).check(matches(isDisplayed()));
            assertNull(snapshot().profile);
        }
    }

    @Test public void sessionMissingLockedProfilesAndPasswordSpaces() throws Exception {
        sessionSetup(new ApiClient("http://10.0.2.2:8000"));
        for (String label : new String[]{"missing-profile", "missing-role", "invalid-role", "locked"}) {
            signIn(label);
            waitPhase(AuthRepository.Phase.DENIED);
            assertNull(snapshot().profile);
            main(() -> repository.signOut());
        }
        main(() -> repository.signIn("space-password@test.invalid", "  emulator-space-password!  "));
        waitPhase(AuthRepository.Phase.READY);
        assertEquals("test-space-password", snapshot().profile.uid);
        main(() -> repository.signOut());
        main(() -> repository.signIn("space-password@test.invalid", "emulator-space-password!"));
        waitPhase(AuthRepository.Phase.SIGNED_OUT);
        assertEquals(AuthRepository.Problem.LOGIN, snapshot().problem);
    }

    @Test public void sessionPersistFirebaseIdentityForProcessReopen() throws Exception {
        assumeTrue(enabled("m1Persistence") && enabled("m1PersistKeep"));
        sessionSetup(new ApiClient("http://10.0.2.2:8000"));
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        assertEquals("test-officer", snapshot().profile.uid);
    }

    @Test public void sessionRestoreRequiresServerAfterProcessReopen() throws Exception {
        assumeTrue(enabled("m1Persistence") && !enabled("m1PersistKeep"));
        sessionSetup(new ApiClient("http://10.0.2.2:8000"));
        assertNotNull("Identity restored by Firebase SDK in a new instrumentation process",
                FirebaseAuth.getInstance(sessionApp).getCurrentUser());
        assertNull(snapshot().profile);
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.officer_shell)));
            onView(withId(R.id.btnLogout)).perform(click());
        }
    }

    @Test public void sessionActualHttpOutageRetryAndDeniedUi() throws Exception {
        AtomicReference<Boolean> unavailable = new AtomicReference<>(true);
        ApiClient real = new ApiClient("http://10.0.2.2:8000");
        ApiClient unreachable = new ApiClient("http://10.0.2.2:1");
        sessionSetup(new ApiClient("http://10.0.2.2:8000") {
            @Override public Task<UserProfile> me(String token) {
                return unavailable.get() ? unreachable.me(token) : real.me(token);
            }
        });
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.RETRY);
            onView(withId(R.id.tvSessionMessage)).check(matches(withText(R.string.backend_unavailable)));
            assertNull(snapshot().profile);
            unavailable.set(false);
            onView(withId(R.id.btnRetry)).perform(click());
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.home_shell)));
            onView(withId(R.id.btnLogout)).perform(click());
            uiLogin("missing-profile", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.DENIED);
            onView(withId(R.id.tvSessionMessage)).check(matches(withText(R.string.profile_denied)));
            onView(withId(R.id.btnLogout)).perform(click());
            onView(withId(R.id.btnLogin)).check(matches(isEnabled()));
        }
    }

    @Test public void sessionOldResponseSameUidOfflineRetryAndExpired() throws Exception {
        GateApi gate = new GateApi();
        sessionSetup(gate);
        signIn("customer");
        gate.awaitCount(1);
        main(() -> repository.signOut());
        signIn("customer");
        gate.awaitCount(2);
        main(() -> gate.fail(0, 401));
        assertEquals(AuthRepository.Phase.CHECKING, snapshot().phase);
        main(() -> gate.fail(1, 503));
        waitPhase(AuthRepository.Phase.RETRY);
        assertNull(snapshot().profile);
        main(() -> repository.resume());
        gate.awaitCount(3);
        main(() -> gate.succeed(2, "test-customer", "CUSTOMER"));
        waitPhase(AuthRepository.Phase.READY);
        main(() -> repository.resume());
        assertEquals(AuthRepository.Phase.CHECKING, snapshot().phase);
        assertNull(snapshot().profile);
        gate.awaitCount(4);
        main(() -> gate.fail(3, 401));
        waitPhase(AuthRepository.Phase.SIGNED_OUT);
        assertNull(FirebaseAuth.getInstance(sessionApp).getCurrentUser());
        assertEquals(AuthRepository.Problem.EXPIRED, snapshot().problem);
    }

    @Test public void sessionRotationAndDelayedPreviousUserCannotEnterShell() throws Exception {
        GateApi gate = new GateApi();
        sessionSetup(gate);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            gate.awaitCount(1);
            screen.recreate();
            assertEquals(1, gate.count());
            onView(withId(R.id.progressSession)).check(matches(isDisplayed()));
            onView(withId(R.id.btnLogout)).perform(click());
            uiLogin("officer", "emulator-only-fixture-123!");
            gate.awaitCount(2);
            main(() -> gate.succeed(0, "test-customer", "CUSTOMER"));
            assertEquals(AuthRepository.Phase.CHECKING, snapshot().phase);
            assertNull(snapshot().profile);
            main(() -> gate.succeed(1, "test-officer", "OFFICER"));
            gate.awaitCount(3); // MainActivity independently revalidates on entry.
            main(() -> gate.succeed(2, "test-officer", "OFFICER"));
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.officer_shell)));
            onView(withId(R.id.btnLogout)).perform(click());
        }
        signIn("customer");
        gate.awaitCount(4);
        main(() -> gate.succeed(3, "test-officer", "OFFICER"));
        waitPhase(AuthRepository.Phase.DENIED); // Valid role with a different UID is still denied.
        assertNull(snapshot().profile);
    }

    private void signIn(String label) {
        main(() -> repository.signIn(label + "@test.invalid", "emulator-only-fixture-123!"));
    }

    private void uiLogin(String label, String password) {
        onView(withId(R.id.editEmail)).perform(replaceText(label + "@test.invalid"));
        onView(withId(R.id.editPassword)).perform(replaceText(password), closeSoftKeyboard());
        onView(withId(R.id.btnLogin)).perform(click());
    }

    private static void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private AuthRepository.State snapshot() {
        AtomicReference<AuthRepository.State> result = new AtomicReference<>();
        main(() -> result.set(repository.state().getValue()));
        return result.get();
    }

    private void waitPhase(AuthRepository.Phase phase) throws Exception {
        until(() -> snapshot().phase == phase);
        // Let lifecycle navigation and /me on MainActivity settle before assertions.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        until(() -> snapshot().phase == phase);
    }

    private static void until(BooleanSupplier condition) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 20000;
        while (!condition.getAsBoolean() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50);
        assertTrue("Expected state before timeout", condition.getAsBoolean());
    }

    private String text(int resource) {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getString(resource);
    }

    private void capture(String name) {
        if (!enabled("m1Capture")) return;
        main(() -> {
            android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                    .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).iterator().next();
            android.view.View root = activity.getWindow().getDecorView();
            android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(root.getWidth(), root.getHeight(),
                    android.graphics.Bitmap.Config.ARGB_8888);
            root.draw(new android.graphics.Canvas(bitmap));
            java.io.File file = new java.io.File(activity.getExternalFilesDir("session-qa"), name + ".png");
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(file)) {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
            } catch (java.io.IOException error) { throw new AssertionError(error); }
            finally { bitmap.recycle(); }
        });
    }

    private static final class GateApi extends ApiClient {
        private final List<TaskCompletionSource<UserProfile>> requests = new ArrayList<>();
        GateApi() { super("http://10.0.2.2:8000"); }
        @Override public synchronized Task<UserProfile> me(String token) {
            TaskCompletionSource<UserProfile> pending = new TaskCompletionSource<>();
            requests.add(pending);
            return pending.getTask();
        }
        synchronized int count() { return requests.size(); }
        void awaitCount(int value) throws Exception { until(() -> count() >= value); }
        synchronized void succeed(int index, String uid, String role) {
            requests.get(index).setResult(new UserProfile(uid, role, "ACTIVE"));
        }
        synchronized void fail(int index, int status) { requests.get(index).setException(new ApiClient.Failure(status)); }
    }

    @Test
    public void emulatorSdkTokenBackendAndClientDenial() throws Exception {
        assumeTrue("Explicit emulator opt-in required", enabled("m0Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        FirebaseOptions options = new FirebaseOptions.Builder()
                .setProjectId("demo-monebank-test")
                .setApplicationId("1:123:android:fixture")
                .setApiKey("emulator-only-key").build();
        // Isolate emulator Auth from the default app's cloud session.
        FirebaseApp isolated = FirebaseApp.initializeApp(context, options, "auth-test");
        FirebaseAuth auth = FirebaseAuth.getInstance(isolated);
        try {
            auth.useEmulator("10.0.2.2", 9099);
            Tasks.await(auth.signInWithEmailAndPassword(
                    "customer@test.invalid", "emulator-only-fixture-123!"), 30, TimeUnit.SECONDS);
            FirebaseUser user = auth.getCurrentUser();
            assertNotNull(user);
            assertEquals("test-customer", user.getUid());
            String token = Tasks.await(user.getIdToken(true), 30, TimeUnit.SECONDS).getToken();
            checkBackend(user.getUid(), "CUSTOMER", token);
            String documents = "http://10.0.2.2:8080/v1/projects/demo-monebank-test"
                    + "/databases/(default)/documents";
            checkClientDenied(documents, user.getUid(), token);
        } finally {
            auth.signOut();
            isolated.delete();
        }
    }

    @Test
    public void cloudSdkTokenBackendAndClientDenial() throws Exception {
        assumeTrue("Explicit cloud opt-in required", enabled("m0Cloud"));
        FirebaseApp app = FirebaseApp.getInstance();
        String project = app.getOptions().getProjectId();
        assertNotNull(project);
        assertTrue("Cloud project must not be an emulator project", !project.startsWith("demo-"));
        FirebaseUser user = FirebaseAuth.getInstance(app).getCurrentUser();
        assertNotNull("Sign in a dedicated demo user locally in the app before this test", user);
        String expectedUid = arguments().getString("m0CloudUid");
        assertNotNull("Provide the dedicated demo UID, never a password/token, as m0CloudUid", expectedUid);
        assertEquals(expectedUid, user.getUid());
        String token = Tasks.await(user.getIdToken(true), 30, TimeUnit.SECONDS).getToken();
        checkBackend(user.getUid(), "CUSTOMER", token);
        String documents = "https://firestore.googleapis.com/v1/projects/" + project
                + "/databases/(default)/documents";
        checkClientDenied(documents, user.getUid(), token);
    }

    private void checkBackend(String uid, String role, String token) throws Exception {
        HttpURLConnection me = request("http://10.0.2.2:8000/me", "GET", token);
        try {
            assertEquals(200, me.getResponseCode());
            JSONObject profile = new JSONObject(read(me.getInputStream()));
            assertEquals(uid, profile.getString("uid"));
            assertEquals(role, profile.getString("role"));
            assertEquals("ACTIVE", profile.getString("status"));
            assertEquals("no-store", me.getHeaderField("Cache-Control"));
        } finally {
            me.disconnect();
        }
        HttpURLConnection officer = request("http://10.0.2.2:8000/officer/check", "GET", token);
        try {
            assertEquals(403, officer.getResponseCode());
        } finally {
            officer.disconnect();
        }
        HttpURLConnection missing = request("http://10.0.2.2:8000/me", "GET", null);
        try {
            assertEquals(401, missing.getResponseCode());
        } finally {
            missing.disconnect();
        }
    }

    private void checkClientDenied(String documents, String uid, String token) throws Exception {
        HttpURLConnection read = request(documents + "/users/" + uid, "GET", token);
        try {
            assertEquals(403, read.getResponseCode());
        } finally {
            read.disconnect();
        }
        // Use an inert test document: a failed deny-rule test must not alter a user/role.
        HttpURLConnection write = request(documents + "/_access_probes?documentId=android-"
                + UUID.randomUUID(), "POST", token);
        try {
            write.setDoOutput(true);
            write.setRequestProperty("Content-Type", "application/json");
            try (java.io.OutputStream output = write.getOutputStream()) {
                output.write("{\"fields\":{\"label\":{\"stringValue\":\"client-denial-probe\"}}}"
                        .getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("If unexpectedly allowed, inspect _access_probes test documents", 403,
                    write.getResponseCode());
        } finally {
            write.disconnect();
        }
    }

    private HttpURLConnection request(String url, String method, String token) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private String read(InputStream input) throws Exception {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            int count;
            while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private Bundle arguments() {
        return InstrumentationRegistry.getArguments();
    }

    private boolean enabled(String name) {
        return "true".equals(arguments().getString(name));
    }
}
