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
    @Test
    public void cloudCustomersProvisioningSdkAndOwnership() throws Exception {
        assumeTrue("Dedicated cloud fixture opt-in", enabled("m2Cloud"));
        assertFalse(enabled("m1Emulator") || enabled("m2Emulator") || enabled("m0Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String fileName = arguments().getString("m2CloudFixture", "");
        assertTrue(fileName.matches("m2-cloud-[0-9a-f]{16}\\.json"));
        java.io.File fixtureFile = new java.io.File(
                context.getExternalFilesDir("cloud-qa"),
                fileName
        );
        JSONObject fixture = new JSONObject(read(new java.io.FileInputStream(fixtureFile)));
        assertEquals(
                FirebaseApp.getInstance().getOptions().getProjectId(),
                fixture.getString("project")
        );
        assertFalse(fixture.getString("project").startsWith("demo-"));
        FirebaseUser defaultBefore = FirebaseAuth.getInstance().getCurrentUser();
        String defaultUid = defaultBefore == null ? null : defaultBefore.getUid();
        sessionApp = FirebaseApp.initializeApp(
                context,
                FirebaseApp.getInstance().getOptions(),
                "cloud-m2-" + UUID.randomUUID()
        );
        FirebaseAuth isolatedAuth = FirebaseAuth.getInstance(sessionApp);
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousRepository = (AuthRepository) singleton.get(null);
        main(() -> repository = new AuthRepository(isolatedAuth, new ApiClient(cloudBackend())));
        singleton.set(null, repository);
        // Never include generated cloud passwords in Espresso action descriptions
        // or exception hierarchy dumps. The normal handler is restored below.
        androidx.test.espresso.Espresso.setFailureHandler(
                (error, matcher) -> {
                    throw new AssertionError(
                            "Cloud UI check failed: " + error.getClass().getSimpleName()
                    );
                }
        );
        String runId = fixture.getString("runId");
        String customerPassword = fixture.getString("customerPassword");
        String emailA = "qa-m2-a-" + runId + "@test.invalid";
        String emailB = "qa-m2-b-" + runId + "@test.invalid";
        JSONObject result = new JSONObject().put("project", fixture.getString("project")).put(
                "runId",
                runId
        );
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            cloudLogin(fixture.getString("officerPhone"), fixture.getString("officerPassword"));
            waitText(R.id.tvContent, text(R.string.officer_shell));
            assertEquals(fixture.getString("officerUid"), snapshot().profile.uid);
            onView(withId(R.id.btnCreate)).perform(click());
            cloudCustomerFields(emailA, customerPassword, "Cloud QA customer A", "0900000011");
            onView(withId(R.id.btnNext)).perform(scrollTo(), click());
            capture("foundation-account-step");
            onView(withId(R.id.btnReview)).perform(scrollTo(), click());
            onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
            waitText(R.id.tvResult, "Đã hoàn tất");
            JSONObject createdA = new JSONObject(officerResult().toString());
            result.put("customerA", createdA).put("emailA", emailA);
            saveCloudResult(context, runId, result);
            capture("m2-cloud-provisioning");
            assertEquals(fixture.getString("officerUid"), isolatedAuth.getCurrentUser().getUid());
            for (int type : new int[]{R.string.type_saving, R.string.type_mortgage}) {
                onView(withId(R.id.officerFragment)).perform(click());
                onView(withId(R.id.editQuery)).perform(replaceText(emailA), closeSoftKeyboard());
                onView(withId(R.id.btnSearch)).perform(click());
                waitText(R.id.tvResult, text(R.string.officer_shell));
                onView(
                        org.hamcrest.Matchers.allOf(
                                withText(
                                        org.hamcrest.Matchers.containsString(
                                                emailA
                                        )
                                ),
                                isDescendantOfA(withId(R.id.customerList))
                        )
                ).perform(scrollTo(), click());
                if (type == R.string.type_saving) {
                    onView(withId(R.id.editAddress)).perform(
                            scrollTo(),
                            replaceText("Cloud QA updated address")
                    );
                    onView(withId(R.id.editReason)).perform(
                            scrollTo(),
                            replaceText("Cloud QA requested contact correction"),
                            closeSoftKeyboard()
                    );
                    onView(withId(R.id.btnSave)).perform(scrollTo(), click());
                    waitText(R.id.tvResult, text(R.string.contact_saved));
                }
                onView(withId(R.id.btnNext)).perform(scrollTo(), click());
                onView(withId(R.id.spinnerType)).perform(click());
                onView(withText(type)).perform(click());
                onView(withId(R.id.btnReview)).perform(scrollTo(), click());
                onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
                waitText(R.id.tvResult, "Đã hoàn tất");
                assertEquals(
                        fixture.getString("officerUid"),
                        isolatedAuth.getCurrentUser().getUid()
                );
            }
            onView(withId(R.id.officerFragment)).perform(click());
            onView(withId(R.id.btnCreate)).perform(click());
            cloudCustomerFields(emailB, customerPassword, "Cloud QA customer B", "0900000012");
            onView(withId(R.id.btnNext)).perform(scrollTo(), click());
            onView(withId(R.id.btnReview)).perform(scrollTo(), click());
            onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
            waitText(R.id.tvResult, "Đã hoàn tất");
            JSONObject createdB = new JSONObject(officerResult().toString());
            result.put("customerB", createdB).put("emailB", emailB).put("officerSessionKept", true);
            saveCloudResult(context, runId, result);
            assertEquals(fixture.getString("officerUid"), isolatedAuth.getCurrentUser().getUid());
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            cloudLogin("0900000011", customerPassword);
            JSONObject accounts = bank("GET", "/accounts", null);
            assertEquals(3, accounts.getJSONArray("accounts").length());
            java.util.Set<String> types = new java.util.HashSet<>();
            for (int i = 0; i < accounts.getJSONArray("accounts").length(); i++) {
                JSONObject account = accounts.getJSONArray("accounts").getJSONObject(i);
                assertEquals(createdA.getString("desiredUid"), account.getString("ownerUid"));
                assertEquals(0, account.getLong("balanceVnd"));
                assertEquals("KYC_PENDING", account.getString("status"));
                types.add(account.getString("type"));
            }
            assertEquals(3, types.size());
            waitText(R.id.tvContent, text(R.string.home_shell));
            capture("m2-cloud-accounts");
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editAddress)).perform(
                    scrollTo(),
                    replaceText("Cloud QA new contact address")
            );
            onView(withId(R.id.btnSave)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            assertEquals(
                    "Cloud QA new contact address",
                    bank("GET", "/me", null).getString("contactAddress")
            );
            String tokenA = Tasks.await(
                    isolatedAuth.getCurrentUser().getIdToken(false),
                    30,
                    TimeUnit.SECONDS
            ).getToken();
            HttpURLConnection other = request(
                    cloudBackend() + "/api/v1/accounts/" + createdB.getString("accountId"),
                    "GET",
                    tokenA
            );
            try {
                assertEquals(404, other.getResponseCode());
            } finally {
                other.disconnect();
            }
            checkBackend(createdA.getString("desiredUid"), "CUSTOMER", tokenA);
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            pressBackUnconditionally();
        } finally {
            androidx.test.espresso.Espresso.setFailureHandler(
                    new androidx.test.espresso.base.DefaultFailureHandler(
                            context
                    )
            );
        }
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            cloudLogin("0900000012", customerPassword);
            assertEquals(1, bank("GET", "/accounts", null).getJSONArray("accounts").length());
            assertEquals(
                    result.getJSONObject("customerB").getString("desiredUid"),
                    snapshot().profile.uid
            );
        }
        FirebaseUser defaultAfter = FirebaseAuth.getInstance().getCurrentUser();
        assertEquals(defaultUid, defaultAfter == null ? null : defaultAfter.getUid());
        result.put("status", "PASS").put("sdkPasswordLoginBothRoles", true).put(
                "defaultFirebaseSessionUnchanged",
                true
        ).put("customerAAccounts", 3).put("customerBAccounts", 1).put(
                "ownershipOtherAccountHttp",
                404
        );
        saveCloudResult(context, runId, result);
    }

    private void cloudLogin(String email, String password) throws Exception {
        waitPhase(AuthRepository.Phase.SIGNED_OUT);
        main(
                () -> {
                    android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            )
                            .iterator()
                            .next();
                    android.view.View other = activity.findViewById(R.id.btnOtherAccount);
                    if (other != null && other.getVisibility() == android.view.View.VISIBLE)
                        other.performClick();
                    ((android.widget.EditText) activity.findViewById(R.id.editEmail)).setText(email);
                    ((android.widget.EditText) activity.findViewById(R.id.editPassword)).setText(
                            password
                    );
                    activity.findViewById(R.id.btnLogin).performClick();
                }
        );
        waitPhase(AuthRepository.Phase.READY);
    }

    private static String emulatorBackend() {
        return InstrumentationRegistry.getArguments().getString(
                "m1Backend",
                "http://10.0.2.2:8000"
        );
    }

    @Test
    public void resetFormReachesEmulatorBackend() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.btnForgotPassword)).perform(scrollTo(), click());
            onView(withHint(R.string.field_name)).perform(replaceText("Người dùng thử customer"));
            onView(withHint(R.string.login_phone_label)).perform(replaceText(phoneFor("customer")));
            onView(withHint(R.string.field_identity_number)).perform(
                    replaceText("000000000001"),
                    closeSoftKeyboard()
            );
            onView(withText(R.string.reset_send)).perform(click());
            until(
                    () -> {
                        AtomicReference<Boolean> done = new AtomicReference<>(false);
                        main(
                                () -> {
                                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                            .getInstance()
                                            .getActivitiesInStage(
                                                    androidx.test.runner.lifecycle.Stage.RESUMED
                                            )) {
                                        android.view.View root = activity
                                                .getWindow()
                                                .getDecorView();
                                        // Dialog is a separate window; find its text using Espresso below after the task settles.
                                        if (root != null) done.set(true);
                                    }
                                }
                        );
                        return done.get();
                    }
            );
            // Wait for the asynchronous reset request without requiring a fixed network delay.
            long deadline = android.os.SystemClock.elapsedRealtime() + 20000;
            boolean delivered = false;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                try {
                    onView(withText(R.string.reset_sent)).check(matches(isDisplayed()));
                    delivered = true;
                    break;
                } catch (androidx.test.espresso.NoMatchingViewException | AssertionError pending) {
                    Thread.sleep(100);
                }
            }
            assertTrue(
                    "Reset request must complete through the isolated emulator backend",
                    delivered
            );
            assertEquals(AuthRepository.Phase.SIGNED_OUT, snapshot().phase);
        }
    }

    @Test
    public void selectedCloudPhoneLoginAndAutomaticRemember() throws Exception {
        assumeTrue("Selected report fixtures only", enabled("m1CloudSelected"));
        assertFalse(enabled("m1Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String fileName = arguments().getString("m1CloudFixture", "");
        assertTrue(fileName.matches("report-login-[0-9a-f]{16}\\.json"));
        JSONObject fixture = new JSONObject(
                read(
                        new java.io.FileInputStream(
                                new java.io.File(
                                        context.getExternalFilesDir("cloud-qa"),
                                        fileName
                                )
                        )
                )
        );
        assertEquals(
                FirebaseApp.getInstance().getOptions().getProjectId(),
                fixture.getString("project")
        );
        FirebaseUser before = FirebaseAuth.getInstance().getCurrentUser();
        String beforeUid = before == null ? null : before.getUid();
        sessionApp = FirebaseApp.initializeApp(
                context,
                FirebaseApp.getInstance().getOptions(),
                "report-cloud-" + UUID.randomUUID()
        );
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousRepository = (AuthRepository) singleton.get(null);
        main(
                () -> repository = new AuthRepository(
                        FirebaseAuth.getInstance(sessionApp),
                        new ApiClient(cloudBackend())
                )
        );
        singleton.set(null, repository);
        androidx.test.espresso.Espresso.setFailureHandler(
                (error, matcher) -> {
                    throw new AssertionError(
                            "Selected cloud UI check failed: " + error.getClass().getSimpleName()
                    );
                }
        );
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            JSONObject officer = fixture.getJSONObject("officer");
            cloudLogin(officer.getString("phone"), officer.getString("password"));
            assertEquals("OFFICER", snapshot().profile.role);
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            waitText(R.id.tvWelcome, "TRẦN MINH BÌNH");
            onView(withId(R.id.editEmailLayout)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            JSONObject customer = fixture.getJSONObject("customerB");
            cloudLogin(customer.getString("phone"), customer.getString("password"));
            assertEquals("CUSTOMER", snapshot().profile.role);
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editName)).check(matches(withText("LÊ THỊ MAI")));
            onView(withId(R.id.editName)).check(matches(org.hamcrest.Matchers.not(isFocusable())));
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            waitText(R.id.tvWelcome, "LÊ THỊ MAI");
            onView(withId(R.id.editEmailLayout)).check(matches(withEffectiveVisibility(Visibility.GONE)));
        } finally {
            androidx.test.espresso.Espresso.setFailureHandler(
                    new androidx.test.espresso.base.DefaultFailureHandler(
                            context
                    )
            );
        }
        FirebaseUser after = FirebaseAuth.getInstance().getCurrentUser();
        assertEquals(beforeUid, after == null ? null : after.getUid());
    }

    private String cloudBackend() {
        return arguments().getString("m2CloudBackend", emulatorBackend());
    }

    private void cloudCustomerFields(String email, String password, String name, String phone) {
        main(
                () -> {
                    android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            )
                            .iterator()
                            .next();
                    ((android.widget.EditText) activity.findViewById(R.id.editEmail)).setText(email);
                    ((android.widget.EditText) activity.findViewById(R.id.editPassword)).setText(
                            password
                    );
                    ((android.widget.EditText) activity.findViewById(R.id.editName)).setText(name);
                    ((android.widget.EditText) activity.findViewById(R.id.editPhone)).setText(phone);
                    ((android.widget.EditText) activity.findViewById(R.id.editBirthDate)).setText(
                            "2000-01-15"
                    );
                    ((android.widget.EditText) activity.findViewById(R.id.editIdentityNumber)).setText(
                            "000000000002"
                    );
                    ((android.widget.EditText) activity.findViewById(R.id.editAddress)).setText(
                            "Cloud QA synthetic address"
                    );
                }
        );
    }

    private void saveCloudResult(
            Context context,
            String runId,
            JSONObject result
    ) throws Exception {
        java.io.File output = new java.io.File(
                context.getExternalFilesDir("cloud-qa"),
                "result-" + runId + ".json"
        );
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(output)) {
            stream.write(result.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    public void customersOfficerCreatesCustomerAndThreeAccountsUi() throws Exception {
        assumeTrue(enabled("m2Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        String label = "m2-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "emulator-new-customer-123!";
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            waitText(R.id.tvContent, text(R.string.officer_shell));
            capture("foundation-officer");
            onView(withId(R.id.btnCreate)).perform(click());
            capture("foundation-contact");
            onView(withId(R.id.editEmail)).perform(
                    scrollTo(),
                    replaceText(label + "@test.invalid")
            );
            onView(withId(R.id.editPassword)).perform(replaceText(password));
            onView(withId(R.id.editName)).perform(replaceText("Khách hàng demo"));
            onView(withId(R.id.editPhone)).perform(scrollTo(), replaceText(phoneFor(label)));
            onView(withId(R.id.editBirthDate)).perform(scrollTo(), replaceText("2000-01-15"));
            onView(withId(R.id.editIdentityNumber)).perform(
                    scrollTo(),
                    replaceText("000000000002")
            );
            onView(withId(R.id.editAddress)).perform(
                    scrollTo(),
                    replaceText("Địa chỉ demo"),
                    closeSoftKeyboard()
            );
            onView(withId(R.id.btnNext)).perform(scrollTo(), click());
            onView(withId(R.id.btnReview)).perform(scrollTo(), click());
            onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
            waitText(R.id.tvResult, "Đã hoàn tất");
            capture("m2-customer-provisioning");
            assertEquals(
                    "test-officer",
                    FirebaseAuth.getInstance(sessionApp).getCurrentUser().getUid()
            );
            JSONObject request = officerResult();
            String uid = request.getString("desiredUid");
            assertEquals(
                    "DONE",
                    bank(
                            "GET",
                            "/officer/provisioning/" + request.getString("requestId"),
                            null
                    ).getString("state")
            );
            for (int type : new int[]{R.string.type_saving, R.string.type_mortgage}) {
                onView(withId(R.id.officerFragment)).perform(click());
                onView(withId(R.id.editQuery)).perform(
                        replaceText(label + "@test.invalid"),
                        closeSoftKeyboard()
                );
                onView(withId(R.id.btnSearch)).perform(click());
                waitText(R.id.tvResult, text(R.string.officer_shell));
                capture("foundation-search-results");
                onView(
                        org.hamcrest.Matchers.allOf(
                                withText(
                                        org.hamcrest.Matchers.containsString(
                                                label + "@test.invalid"
                                        )
                                ),
                                isDescendantOfA(withId(R.id.customerList))
                        )
                ).perform(scrollTo(), click());
                if (type == R.string.type_saving) {
                    onView(withId(R.id.editAddress)).perform(
                            scrollTo(),
                            replaceText("Địa chỉ đã cập nhật")
                    );
                    onView(withId(R.id.btnNext)).perform(scrollTo(), click());
                    waitText(R.id.tvResult, text(R.string.save_before_account));
                    onView(withId(R.id.editReason)).perform(
                            scrollTo(),
                            replaceText("Theo yêu cầu của khách hàng"),
                            closeSoftKeyboard()
                    );
                    onView(withId(R.id.btnSave)).perform(scrollTo(), click());
                    waitText(R.id.tvResult, text(R.string.contact_saved));
                }
                onView(withId(R.id.btnNext)).perform(scrollTo(), click());
                onView(withId(R.id.spinnerType)).perform(click());
                onView(withText(type)).perform(click());
                onView(withId(R.id.btnReview)).perform(scrollTo(), click());
                onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
                waitText(R.id.tvResult, "Đã hoàn tất");
                assertEquals(
                        "test-officer",
                        FirebaseAuth.getInstance(sessionApp).getCurrentUser().getUid()
                );
            }
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            uiLogin(label, password);
            waitPhase(AuthRepository.Phase.READY);
            assertEquals(uid, snapshot().profile.uid);
            JSONObject accounts = bank("GET", "/accounts", null);
            assertEquals(3, accounts.getJSONArray("accounts").length());
            waitText(R.id.tvContent, text(R.string.home_shell));
            capture("m2-account-types");
            for (int i = 0; i < accounts.getJSONArray("accounts").length(); i++) {
                JSONObject account = accounts.getJSONArray("accounts").getJSONObject(i);
                assertEquals(uid, account.getString("ownerUid"));
                assertEquals(0, account.getLong("balanceVnd"));
                assertEquals("KYC_PENDING", account.getString("status"));
            }
            String number = accounts.getJSONArray("accounts").getJSONObject(0).getString(
                    "accountNumber"
            );
            onView(withText(org.hamcrest.Matchers.containsString(number))).perform(
                    scrollTo(),
                    click()
            );
            waitText(R.id.tvNumber, number);
            capture("m2-account-detail");
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editAddress)).perform(
                    scrollTo(),
                    replaceText("Địa chỉ liên hệ mới")
            );
            onView(withId(R.id.btnSave)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            assertEquals(
                    "Địa chỉ liên hệ mới",
                    bank("GET", "/me", null).getString("contactAddress")
            );
            onView(withId(R.id.btnRefresh)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editAddress)).check(matches(withText("Địa chỉ liên hệ mới")));
            capture("foundation-profile");
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            pressBackUnconditionally();
        }
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin(label, password);
            waitPhase(AuthRepository.Phase.READY);
            assertEquals(3, bank("GET", "/accounts", null).getJSONArray("accounts").length());
        }
    }

    @Test
    public void customersStaleBusinessResponseAnd401Guard() throws Exception {
        assumeTrue(enabled("m2Emulator"));
        TaskCompletionSource<JSONObject> delayed = new TaskCompletionSource<>();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        sessionSetup(
                new ApiClient(emulatorBackend()) {
                    @Override
                    public Task<JSONObject> request(
                            String token,
                            String method,
                            String path,
                            JSONObject body
                    ) {
                        if (calls.getAndIncrement() == 0) return delayed.getTask();
                        return Tasks.forException(new ApiClient.Failure(401));
                    }
                }
        );
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        AtomicReference<Task<JSONObject>> old = new AtomicReference<>();
        main(() -> old.set(repository.bank("GET", "/api/v1/me", null)));
        until(() -> calls.get() == 1);
        main(() -> repository.signOut());
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        main(() -> delayed.setResult(new JSONObject()));
        until(() -> old.get().isComplete());
        assertFalse(old.get().isSuccessful());
        assertEquals("test-customer", snapshot().profile.uid);
        AtomicReference<Task<JSONObject>> denied = new AtomicReference<>();
        main(() -> denied.set(repository.bank("GET", "/api/v1/me", null)));
        until(() -> denied.get().isComplete());
        assertFalse(denied.get().isSuccessful());
        waitPhase(AuthRepository.Phase.SIGNED_OUT);
        assertEquals(3, calls.get()); // initial request + one refresh retry, no infinite loop
    }

    @Test
    public void customersLostResponseRecreateAndResumeSameRequest() throws Exception {
        assumeTrue(enabled("m2Emulator"));
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(
                true
        );
        sessionSetup(
                new ApiClient(emulatorBackend()) {
                    @Override
                    public Task<JSONObject> request(
                            String token,
                            String method,
                            String path,
                            JSONObject body
                    ) {
                        Task<JSONObject> real = super.request(token, method, path, body);
                        if ("POST".equals(method) && path.equals("/api/v1/officer/customers") &&
                                first.getAndSet(
                                        false
                                )) {
                            return real.continueWithTask(
                                    result -> result.isSuccessful() ? Tasks.forException(
                                            new ApiClient.Failure(503)
                                    ) : real
                            );
                        }
                        return real;
                    }
                }
        );
        String label = "m2-retry-" + UUID.randomUUID().toString().substring(0, 8);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            waitText(R.id.tvContent, text(R.string.officer_shell));
            onView(withId(R.id.btnCreate)).perform(click());
            onView(withId(R.id.editEmail)).perform(
                    scrollTo(),
                    replaceText(label + "@test.invalid")
            );
            onView(withId(R.id.editPassword)).perform(replaceText("emulator-retry-password!"));
            onView(withId(R.id.editName)).perform(replaceText("Khách hàng thử retry"));
            onView(withId(R.id.editPhone)).perform(scrollTo(), replaceText(phoneFor(label)));
            onView(withId(R.id.editBirthDate)).perform(scrollTo(), replaceText("2000-01-15"));
            onView(withId(R.id.editIdentityNumber)).perform(
                    scrollTo(),
                    replaceText("000000000002")
            );
            onView(withId(R.id.editAddress)).perform(
                    scrollTo(),
                    replaceText("Địa chỉ demo"),
                    closeSoftKeyboard()
            );
            onView(withId(R.id.btnNext)).perform(scrollTo(), click());
            onView(withId(R.id.btnReview)).perform(scrollTo(), click());
            onView(withText(R.string.action_confirm)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.bank_failed));
            if (enabled("m2PersistKeep")) {
                assertTrue(enabled("m1Persistence") && enabled("m1PersistKeep"));
                return; // The next instrumentation process resumes this durable request.
            }
            AtomicReference<String> requestId = new AtomicReference<>();
            AtomicReference<MainActivity> previous = new AtomicReference<>();
            main(
                    () -> {
                        MainActivity activity = (MainActivity) androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                .getInstance()
                                .getActivitiesInStage(
                                        androidx.test.runner.lifecycle.Stage.RESUMED
                                )
                                .iterator()
                                .next();
                        requestId.set(
                                new androidx.lifecycle.ViewModelProvider(activity)
                                        .get(com.example.monebank.viewmodel.OfficerViewModel.class)
                                        .requestId()
                        );
                        previous.set(activity);
                        activity.recreate();
                    }
            );
            until(
                    () -> {
                        AtomicReference<Boolean> recreated = new AtomicReference<>(false);
                        main(
                                () -> {
                                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                            .getInstance()
                                            .getActivitiesInStage(
                                                    androidx.test.runner.lifecycle.Stage.RESUMED
                                            ))
                                        if (activity instanceof MainActivity &&
                                                activity != previous.get())
                                            recreated.set(true);
                                }
                        );
                        return recreated.get();
                    }
            );
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.officerFragment)).perform(click());
            waitText(R.id.tvContent, text(R.string.officer_shell));
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnCreate)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
            onView(withId(R.id.btnContinue)).perform(scrollTo(), click());
            waitText(R.id.tvResult, "Đã hoàn tất");
            assertEquals(requestId.get(), officerResult().getString("requestId"));
            assertEquals("test-officer", snapshot().profile.uid);
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            uiLogin(label, "emulator-retry-password!");
            waitPhase(AuthRepository.Phase.READY);
            assertEquals(1, bank("GET", "/accounts", null).getJSONArray("accounts").length());
        }
    }

    private JSONObject bank(String method, String path, JSONObject body) throws Exception {
        AtomicReference<Task<JSONObject>> request = new AtomicReference<>();
        // Login's READY is followed by Main's independent /me check. Read only
        // after the visible Main is resumed and READY, in the same main-loop turn.
        until(
                () -> {
                    main(
                            () -> {
                                for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                        .getInstance()
                                        .getActivitiesInStage(
                                                androidx.test.runner.lifecycle.Stage.RESUMED
                                        )) {
                                    android.view.View shell = activity.findViewById(R.id.shell);
                                    if (activity instanceof MainActivity && shell != null &&
                                            shell.getVisibility() == android.view.View.VISIBLE &&
                                            repository.state().getValue().phase ==
                                                    AuthRepository.Phase.READY)
                                        request.set(
                                                repository.bank(
                                                        method,
                                                        "/api/v1" + path,
                                                        body
                                                )
                                        );
                                }
                            }
                    );
                    return request.get() != null;
                }
        );
        return Tasks.await(request.get(), 30, TimeUnit.SECONDS);
    }

    @Test
    public void customersRestoreUnknownRequestAfterProcessReopen() throws Exception {
        assumeTrue(enabled("m2Persistence") && !enabled("m2PersistKeep"));
        sessionSetup(new ApiClient(emulatorBackend()));
        assertEquals(
                "test-officer",
                FirebaseAuth.getInstance(sessionApp).getCurrentUser().getUid()
        );
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnCreate)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
            onView(withId(R.id.btnContinue)).perform(scrollTo(), click());
            waitText(R.id.tvResult, "Đã hoàn tất");
            JSONObject result = officerResult();
            assertEquals("DONE", result.getString("state"));
            JSONObject restored = bank(
                    "GET",
                    "/officer/provisioning/" + result.getString("requestId"),
                    null
            );
            assertEquals(result.getString("desiredUid"), restored.getString("desiredUid"));
            AtomicReference<String> email = new AtomicReference<>();
            main(
                    () -> {
                        MainActivity activity = (MainActivity) androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                .getInstance()
                                .getActivitiesInStage(
                                        androidx.test.runner.lifecycle.Stage.RESUMED
                                )
                                .iterator()
                                .next();
                        email.set(
                                new androidx.lifecycle.ViewModelProvider(activity)
                                        .get(com.example.monebank.viewmodel.OfficerViewModel.class)
                                        .storedPayload()
                                        .optString(
                                                "phone"
                                        )
                        );
                    }
            );
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            main(() -> repository.signIn(email.get(), "emulator-retry-password!"));
            waitPhase(AuthRepository.Phase.READY);
            assertEquals(1, bank("GET", "/accounts", null).getJSONArray("accounts").length());
        }
    }

    private JSONObject officerResult() {
        AtomicReference<JSONObject> result = new AtomicReference<>();
        main(
                () -> {
                    android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            )
                            .iterator()
                            .next();
                    result.set(
                            new androidx.lifecycle.ViewModelProvider((MainActivity) activity).get(
                                    com.example.monebank.viewmodel.OfficerViewModel.class
                            ).result.getValue()
                    );
                }
        );
        return result.get();
    }

    private void waitText(int id, String expected) throws Exception {
        AtomicReference<String> actual = new AtomicReference<>("NO_VIEW");
        try {
            until(
                    () -> {
                        AtomicReference<Boolean> found = new AtomicReference<>(false);
                        main(
                                () -> {
                                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                            .getInstance()
                                            .getActivitiesInStage(
                                                    androidx.test.runner.lifecycle.Stage.RESUMED
                                            )) {
                                        android.widget.TextView view = activity.findViewById(id);
                                        if (view != null) actual.set(view.getText().toString());
                                        if (view != null && view.getText().toString().contains(
                                                expected
                                        )) found.set(
                                                true
                                        );
                                    }
                                }
                        );
                        return found.get();
                    }
            );
        } catch (AssertionError error) {
            capture("unexpected-business-state");
            throw new AssertionError(
                    "Expected text " + expected + ", actual " + actual.get(),
                    error
            );
        }
    }

    private FirebaseApp sessionApp;
    private AuthRepository repository;
    private AuthRepository previousRepository;

    private void sessionSetup(ApiClient api) throws Exception {
        assumeTrue("Explicit isolated session tests", enabled("m1Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean persistence = enabled("m1Persistence");
        if (!persistence) context.getSharedPreferences(
                "remembered-login",
                Context.MODE_PRIVATE
        ).edit().clear().commit();
        sessionApp = FirebaseApp.initializeApp(
                context,
                new FirebaseOptions.Builder()
                        .setProjectId("demo-monebank-test")
                        .setApplicationId(
                                "1:123:android:session"
                        )
                        .setApiKey(
                                persistence ? "emulator-persistence-key" :
                                        "emulator-session-" + UUID.randomUUID()
                        )
                        .build(),
                persistence ? "session-persistence" : "session-" + UUID.randomUUID()
        );
        FirebaseAuth auth = FirebaseAuth.getInstance(sessionApp);
        auth.useEmulator("10.0.2.2", 9099);
        // Injection is confined to the instrumentation APK, with no runtime auth bypass.
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousRepository = (AuthRepository) singleton.get(null);
        main(() -> repository = new AuthRepository(auth, api));
        singleton.set(null, repository);
    }

    @After
    public void cleanupSession() throws Exception {
        if (sessionApp == null) return;
        main(
                () -> {
                    // Replaced repositories belong to isolated FirebaseApps. Finish their
                    // Activities before the next fixture installs another repository.
                    java.util.Set<android.app.Activity> activities = new java.util.HashSet<>();
                    for (androidx.test.runner.lifecycle.Stage stage : new androidx.test.runner.lifecycle.Stage[]{
                            androidx.test.runner.lifecycle.Stage.RESUMED,
                            androidx.test.runner.lifecycle.Stage.STARTED,
                            androidx.test.runner.lifecycle.Stage.PAUSED,
                            androidx.test.runner.lifecycle.Stage.STOPPED,
                            androidx.test.runner.lifecycle.Stage.CREATED
                    })
                        activities.addAll(
                                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                        .getInstance()
                                        .getActivitiesInStage(
                                                stage
                                        )
                        );
                    for (android.app.Activity activity : activities) activity.finish();
                    if (repository != null && !enabled("m1PersistKeep")) repository.signOut();
                }
        );
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        singleton.set(null, previousRepository);
        sessionApp.delete();
    }

    @Test
    public void sessionUiValidationBothRolesLogoutBackReopenAndGuard() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
            onView(withId(R.id.editEmail)).check(matches(hasErrorText(text(R.string.phone_required))));
            onView(withId(R.id.editEmail)).perform(replaceText("bad-email"));
            onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
            onView(withId(R.id.editEmail)).check(matches(hasErrorText(text(R.string.phone_invalid))));
            onView(withId(R.id.editEmail)).perform(replaceText(phoneFor("customer")));
            onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
            onView(withId(R.id.editPassword)).check(matches(hasErrorText(text(R.string.password_required))));
            capture("login");
            uiLogin("customer", "wrong-password");
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            onView(withId(R.id.tvSessionMessage)).check(matches(withText(R.string.login_failed)));
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.navigation)).check(matches(isDisplayed()));
            assertWindowPalette(false);
            capture("customer-shell");
            onView(withId(R.id.homeFragment)).check(matches(isDisplayed()));
            onView(withId(R.id.servicesFragment)).perform(click());
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.services_shell)));
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.tvUid)).check(matches(withSubstring("test-customer")));
            assertWindowPalette(true);
            main(
                    () -> {
                        android.app.Activity current = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                                .getInstance()
                                .getActivitiesInStage(
                                        androidx.test.runner.lifecycle.Stage.RESUMED
                                )
                                .iterator()
                                .next();
                        androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment) ((MainActivity) current)
                                .getSupportFragmentManager()
                                .findFragmentById(
                                        R.id.navHost
                                );
                        host.getNavController().navigate(R.id.officerFragment);
                    }
            );
            onView(withId(R.id.btnRefresh)).check(matches(isDisplayed()));
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            pressBackUnconditionally();
        }
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.btnLogin)).check(matches(isDisplayed()));
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.officer_shell)));
            assertWindowPalette(false);
            capture("officer-shell");
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.tvUid)).check(matches(withSubstring("test-officer")));
            assertWindowPalette(false);
        }
        // Firebase identity can persist, but every reopen must call /me again.
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.navigation)).check(matches(isDisplayed()));
            uiLogout();
        }
        try (ActivityScenario<MainActivity> direct = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.btnLogin)).check(matches(isDisplayed()));
            assertNull(snapshot().profile);
        }
    }

    private static void assertWindowPalette(boolean light) {
        main(() -> {
            android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                    .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .iterator().next();
            assertTrue(activity instanceof MainActivity);
            Context palette = new androidx.appcompat.view.ContextThemeWrapper(activity,
                    light ? R.style.Theme_MoneBank_Customer : R.style.Theme_MoneBank);
            android.graphics.drawable.Drawable background = activity.getWindow().getDecorView().getBackground();
            assertTrue(background instanceof android.graphics.drawable.ColorDrawable);
            assertEquals(MainActivity.themeColor(palette, R.attr.mbBackground),
                    ((android.graphics.drawable.ColorDrawable) background).getColor());
        });
    }

    @Test
    public void recoveryIntentSurvivesFailedCleanup() throws Exception {
        sessionSetup(new GateApi());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences stored = context.getSharedPreferences(
                "cleanup-failure-test", Context.MODE_PRIVATE);
        String uid = "cleanup-fixture";
        String raw = new JSONObject().put("key", "retained-intent")
                .put("payload", new JSONObject()).put("operationId", "finished-operation").toString();
        assertTrue(stored.edit().clear().putString(uid, raw).commit());
        java.util.concurrent.atomic.AtomicBoolean failCommit = new java.util.concurrent.atomic.AtomicBoolean(true);
        android.content.SharedPreferences proxy = (android.content.SharedPreferences) java.lang.reflect.Proxy
                .newProxyInstance(android.content.SharedPreferences.class.getClassLoader(),
                        new Class<?>[]{android.content.SharedPreferences.class}, (target, method, args) -> {
                            if (!method.getName().equals("edit")) return method.invoke(stored, args);
                            android.content.SharedPreferences.Editor editor = stored.edit();
                            return java.lang.reflect.Proxy.newProxyInstance(
                                    android.content.SharedPreferences.Editor.class.getClassLoader(),
                                    new Class<?>[]{android.content.SharedPreferences.Editor.class},
                                    (editProxy, editMethod, editArgs) -> {
                                        if (editMethod.getName().equals("commit") && failCommit.get()) return false;
                                        Object result = editMethod.invoke(editor, editArgs);
                                        return result == editor ? editProxy : result;
                                    });
                        });
        android.app.Application app = new android.app.Application() {
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                return proxy;
            }
        };
        JSONObject completed = new JSONObject().put("state", "SUCCEEDED");
        try {
            main(() -> {
                com.example.monebank.viewmodel.TransactionViewModel model =
                        new com.example.monebank.viewmodel.TransactionViewModel(app);
                model.bind(uid);
                model.operation.setValue(completed);
                model.newIntent();
                assertTrue(model.hasIntent());
                assertEquals(raw, stored.getString(uid, null));
                assertFalse(model.message.getValue().isEmpty());
                failCommit.set(false);
                model.newIntent();
                assertFalse(model.hasIntent());
                assertFalse(stored.contains(uid));
            });
        } finally {
            assertTrue(stored.edit().clear().commit());
        }
    }

    @Test
    public void sessionMissingLockedProfilesAndPasswordSpaces() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        for (String label : new String[]{
                "missing-profile",
                "missing-role",
                "invalid-role",
                "locked"
        }) {
            signIn(label);
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            assertNull(snapshot().profile);
            main(() -> repository.signOut());
        }
        main(() -> repository.signIn(phoneFor("space-password"), "  emulator-space-password!  "));
        waitPhase(AuthRepository.Phase.READY);
        assertEquals("test-space-password", snapshot().profile.uid);
        main(() -> repository.signOut());
        main(() -> repository.signIn(phoneFor("space-password"), "emulator-space-password!"));
        waitPhase(AuthRepository.Phase.SIGNED_OUT);
        assertEquals(AuthRepository.Problem.LOGIN, snapshot().problem);
    }

    @Test
    public void rememberedPhoneAndReadOnlyIdentity() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editName)).check(matches(org.hamcrest.Matchers.not(isFocusable())));
            onView(withId(R.id.editPhone)).check(matches(org.hamcrest.Matchers.not(isFocusable())));
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            waitText(R.id.tvWelcome, "Người dùng thử customer");
            onView(withId(R.id.editEmailLayout)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            onView(withId(R.id.btnOtherAccount)).perform(scrollTo(), click());
            onView(withId(R.id.editEmail)).check(matches(withText("")));
            onView(withId(R.id.editEmailLayout)).check(matches(isDisplayed()));
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            assertFalse(
                    context.getSharedPreferences(
                            "remembered-login",
                            Context.MODE_PRIVATE
                    ).contains("phone")
            );
        }
    }

    @Test
    public void sessionPersistFirebaseIdentityForProcessReopen() throws Exception {
        assumeTrue(enabled("m1Persistence") && enabled("m1PersistKeep"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        assertEquals("test-officer", snapshot().profile.uid);
    }

    @Test
    public void sessionRestoreRequiresServerAfterProcessReopen() throws Exception {
        assumeTrue(enabled("m1Persistence") && !enabled("m1PersistKeep"));
        sessionSetup(new ApiClient(emulatorBackend()));
        assertNotNull(
                "Identity restored by Firebase SDK in a new instrumentation process",
                FirebaseAuth.getInstance(sessionApp).getCurrentUser()
        );
        assertNull(snapshot().profile);
        try (ActivityScenario<LoginActivity> reopen = ActivityScenario.launch(LoginActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.officer_shell)));
            uiLogout();
        }
    }

    @Test
    public void sessionActualHttpOutageRetryAndDeniedUi() throws Exception {
        AtomicReference<Boolean> unavailable = new AtomicReference<>(true);
        ApiClient real = new ApiClient(emulatorBackend());
        ApiClient unreachable = new ApiClient("http://10.0.2.2:1");
        sessionSetup(
                new ApiClient(emulatorBackend()) {
                    @Override
                    public Task<UserProfile> me(String token) {
                        return unavailable.get() ? unreachable.me(token) : real.me(token);
                    }
                }
        );
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            onView(withText(R.string.connection_failed)).check(matches(isDisplayed()));
            assertNull(snapshot().profile);
            assertNull(FirebaseAuth.getInstance(sessionApp).getCurrentUser());
            unavailable.set(false);
            onView(withId(R.id.btnLogin)).check(matches(isEnabled()));
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnRefresh)).check(matches(isDisplayed()));
            uiLogout();
            uiLogin("missing-profile", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            onView(withId(R.id.tvSessionMessage)).check(matches(withText(R.string.login_failed)));
            onView(withId(R.id.btnLogin)).check(matches(isEnabled()));
        }
    }

    @Test
    public void sessionOldResponseSameUidOfflineRetryAndExpired() throws Exception {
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

    @Test
    public void sessionRotationAndDelayedPreviousUserCannotEnterShell() throws Exception {
        GateApi gate = new GateApi();
        sessionSetup(gate);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            gate.awaitCount(1);
            screen.recreate();
            assertEquals(1, gate.count());
            onView(withId(R.id.progressSession)).check(matches(isDisplayed()));
            uiLogout();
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
            uiLogout();
        }
        try (ActivityScenario<LoginActivity> denied = ActivityScenario.launch(LoginActivity.class)) {
            signIn("customer");
            gate.awaitCount(4);
            main(() -> gate.succeed(3, "test-officer", "OFFICER"));
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            assertNull(snapshot().profile);
            assertNull(FirebaseAuth.getInstance(sessionApp).getCurrentUser());
            onView(withId(R.id.btnLogin)).check(matches(isEnabled()));
            denied.onActivity(activity -> {
                assertNull(activity.findViewById(R.id.btnRetry));
                assertNull(activity.findViewById(R.id.btnLogout));
            });
        }
    }

    private String phoneFor(String label) {
        String[] fixtures = {
                "customer",
                "officer",
                "locked",
                "invalid-role",
                "missing-role",
                "missing-profile",
                "disabled",
                "space-password"
        };
        for (int i = 0; i < fixtures.length; i++)
            if (fixtures[i].equals(label)) return "090" + String.format(
                    java.util.Locale.US,
                    "%07d",
                    i + 1
            );
        return "09" + String.format(
                java.util.Locale.US,
                "%08d",
                Math.floorMod(label.hashCode(), 100000000)
        );
    }

    private void signIn(String label) {
        main(() -> repository.signIn(phoneFor(label), "emulator-only-fixture-123!"));
    }

    private void uiLogin(String label, String password) {
        main(
                () -> {
                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            )) {
                        android.view.View other = activity.findViewById(R.id.btnOtherAccount);
                        if (other != null && other.getVisibility() == android.view.View.VISIBLE)
                            other.performClick();
                    }
                }
        );
        onView(withId(R.id.editEmail)).perform(scrollTo(), replaceText(phoneFor(label)));
        onView(withId(R.id.editPassword)).perform(
                scrollTo(),
                replaceText(password),
                closeSoftKeyboard()
        );
        onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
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
        try {
            until(() -> snapshot().phase == phase);
        } catch (AssertionError error) {
            capture("unexpected-session-phase");
            throw new AssertionError(
                    "Expected " + phase + ", actual " + snapshot().phase + "/" + snapshot().problem,
                    error
            );
        }
        // Let lifecycle navigation and /me on MainActivity settle before assertions.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        until(() -> snapshot().phase == phase);
    }

    private static void until(BooleanSupplier condition) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 20000;
        do {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        } while (android.os.SystemClock.elapsedRealtime() < deadline);
        assertTrue("Expected state before timeout", condition.getAsBoolean());
    }

    private String text(int resource) {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getString(resource);
    }

    private void uiLogout() throws Exception {
        if (snapshot().phase == AuthRepository.Phase.READY) {
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            onView(withId(R.id.btnLogout)).perform(scrollTo());
            onView(withId(R.id.btnLogout)).perform(click());
        } else {
            // Session-race tests cancel the repository operation internally; login has no logout control.
            main(() -> repository.signOut());
        }
    }

    private void capture(String name) {
        if (!enabled("m1Capture")) return;
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        try {
            Thread.sleep(300);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        main(
                () -> {
                    android.app.Activity activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            )
                            .iterator()
                            .next();
                    android.view.View root = activity.getWindow().getDecorView();
                    android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                            root.getWidth(),
                            root.getHeight(),
                            android.graphics.Bitmap.Config.ARGB_8888
                    );
                    root.draw(new android.graphics.Canvas(bitmap));
                    java.io.File file = new java.io.File(
                            activity.getExternalFilesDir("session-qa"),
                            name + ".png"
                    );
                    try (java.io.FileOutputStream output = new java.io.FileOutputStream(file)) {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
                    } catch (java.io.IOException error) {
                        throw new AssertionError(error);
                    } finally {
                        bitmap.recycle();
                    }
                }
        );
    }

    private static final class GateApi extends ApiClient {
        private final List<TaskCompletionSource<UserProfile>> requests = new ArrayList<>();

        GateApi() {
            super(emulatorBackend());
        }

        @Override
        public synchronized Task<UserProfile> me(String token) {
            TaskCompletionSource<UserProfile> pending = new TaskCompletionSource<>();
            requests.add(pending);
            return pending.getTask();
        }

        synchronized int count() {
            return requests.size();
        }

        void awaitCount(int value) throws Exception {
            until(() -> count() >= value);
        }

        synchronized void succeed(int index, String uid, String role) {
            requests.get(index).setResult(new UserProfile(uid, role, "ACTIVE"));
        }

        synchronized void fail(int index, int status) {
            requests.get(index).setException(new ApiClient.Failure(status));
        }
    }

    @Test
    public void emulatorSdkTokenBackendAndClientDenial() throws Exception {
        assumeTrue("Explicit emulator opt-in required", enabled("m0Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        FirebaseOptions options = new FirebaseOptions.Builder()
                .setProjectId("demo-monebank-test")
                .setApplicationId(
                        "1:123:android:fixture"
                )
                .setApiKey("emulator-only-key")
                .build();
        // Isolate emulator Auth from the default app's cloud session.
        FirebaseApp isolated = FirebaseApp.initializeApp(context, options, "auth-test");
        FirebaseAuth auth = FirebaseAuth.getInstance(isolated);
        try {
            auth.useEmulator("10.0.2.2", 9099);
            Tasks.await(
                    auth.signInWithEmailAndPassword(
                            "customer@test.invalid",
                            "emulator-only-fixture-123!"
                    ),
                    30,
                    TimeUnit.SECONDS
            );
            FirebaseUser user = auth.getCurrentUser();
            assertNotNull(user);
            assertEquals("test-customer", user.getUid());
            String token = Tasks.await(user.getIdToken(true), 30, TimeUnit.SECONDS).getToken();
            checkBackend(user.getUid(), "CUSTOMER", token);
            String documents = "http://10.0.2.2:8080/v1/projects/demo-monebank-test" +
                    "/databases/(default)/documents";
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
        assertNotNull(
                "Provide the dedicated demo UID, never a password/token, as m0CloudUid",
                expectedUid
        );
        assertEquals(expectedUid, user.getUid());
        String token = Tasks.await(user.getIdToken(true), 30, TimeUnit.SECONDS).getToken();
        checkBackend(user.getUid(), "CUSTOMER", token);
        String documents = "https://firestore.googleapis.com/v1/projects/" + project +
                "/databases/(default)/documents";
        checkClientDenied(documents, user.getUid(), token);
    }

    private void checkBackend(String uid, String role, String token) throws Exception {
        String base = enabled("m2Cloud") ? cloudBackend() : emulatorBackend();
        HttpURLConnection me = request(base + "/me", "GET", token);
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
        HttpURLConnection officer = request(base + "/officer/check", "GET", token);
        try {
            assertEquals(403, officer.getResponseCode());
        } finally {
            officer.disconnect();
        }
        HttpURLConnection missing = request(base + "/me", "GET", null);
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
        HttpURLConnection write = request(
                documents + "/_access_probes?documentId=android-" + UUID.randomUUID(),
                "POST",
                token
        );
        try {
            write.setDoOutput(true);
            write.setRequestProperty("Content-Type", "application/json");
            try (java.io.OutputStream output = write.getOutputStream()) {
                output.write(
                        "{\"fields\":{\"label\":{\"stringValue\":\"client-denial-probe\"}}}".getBytes(
                                StandardCharsets.UTF_8
                        )
                );
            }
            assertEquals(
                    "If unexpectedly allowed, inspect _access_probes test documents",
                    403,
                    write.getResponseCode()
            );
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
