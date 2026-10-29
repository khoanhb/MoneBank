package com.example.monebank;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import android.os.Bundle;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.TaskCompletionSource;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.java.GenerativeModelFutures;
import com.google.firebase.ai.type.Content;
import com.google.firebase.ai.type.GenerativeBackend;
import com.google.firebase.ai.type.GenerateContentResponse;
import com.google.firebase.ai.type.GenerationConfig;
import com.google.firebase.ai.type.RequestOptions;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.FirebaseFirestoreSettings;
import com.google.firebase.firestore.MemoryCacheSettings;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.Source;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Uses named Firebase apps so tests never change the banking session. */
@RunWith(AndroidJUnit4.class)
public class FirestoreRulesTest {
    private static FirebaseApp app;
    private static FirebaseAuth auth;
    private static FirebaseFirestore db;

    private static Bundle arguments() {
        return InstrumentationRegistry.getArguments();
    }

    @BeforeClass
    public static void configureIsolatedEmulators() {
        assumeTrue("Explicit emulator opt-in required", "true".equals(
                arguments().getString("sdkRulesEmulator")
        ));
        FirebaseOptions options = new FirebaseOptions.Builder()
                .setProjectId("demo-monebank-test")
                .setApplicationId("1:123456789:android:emulator")
                .setApiKey("emulator-only-key")
                .build();
        app = FirebaseApp.initializeApp(
                InstrumentationRegistry.getInstrumentation().getTargetContext(),
                options,
                "rules-" + UUID.randomUUID()
        );
        auth = FirebaseAuth.getInstance(app);
        auth.useEmulator("10.0.2.2", 9099);
        db = FirebaseFirestore.getInstance(app);
        db.setFirestoreSettings(new FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build());
        db.useEmulator("10.0.2.2", 8080);
    }

    @Before
    public void signOutBetweenCases() throws Exception {
        await(db.enableNetwork());
        auth.signOut();
    }

    @AfterClass
    public static void closeIsolatedApp() throws Exception {
        if (db != null) await(db.terminate());
        if (app != null) app.delete();
    }

    @Test
    public void ownerReadsWhitelistedProfileFromServer() throws Exception {
        login("owner");
        DocumentSnapshot profile = await(db.document("clientProfiles/sdk-owner").get(Source.SERVER));
        assertEquals("sdk-owner", profile.getString("uid"));
        assertEquals("CUSTOMER", profile.getString("role"));
        assertFalse(profile.getMetadata().isFromCache());
        assertFalse(profile.contains("identityNumber"));
        assertFalse(profile.contains("encryptedTotpSecret"));
        assertEquals(12, profile.getData().size());
    }

    @Test
    public void ownerReadsAccountsWithOwnerQuery() throws Exception {
        login("owner");
        assertEquals(1, await(db.collection("accounts")
                .whereEqualTo("ownerUid", "sdk-owner").get(Source.SERVER)).size());
        assertEquals("KYC_PENDING", await(db.document("accounts/sdk-owner")
                .get(Source.SERVER)).getString("status"));
        denied(db.document("accounts/sdk-other").get(Source.SERVER));
        denied(db.collection("accounts").get(Source.SERVER));
        denied(db.collection("accounts").whereEqualTo("ownerUid", "sdk-other")
                .get(Source.SERVER));
        denied(db.document("accounts/sdk-system").get(Source.SERVER));
    }

    @Test
    public void profilesCannotBeListedOrReadAcrossUid() throws Exception {
        login("owner");
        denied(db.document("clientProfiles/sdk-other").get(Source.SERVER));
        denied(db.collection("clientProfiles").get(Source.SERVER));
        denied(db.document("users/sdk-owner").get(Source.SERVER));
    }

    @Test
    public void authoritativeStatusAndRoleDenyInvalidSessions() throws Exception {
        for (String label : new String[]{"locked", "invalid-role", "missing-role", "missing"}) {
            login(label);
            denied(db.document("clientProfiles/sdk-" + label).get(Source.SERVER));
            denied(db.collection("accounts").whereEqualTo("ownerUid", "sdk-" + label)
                    .get(Source.SERVER));
            denied(db.collection("clientProfiles/sdk-" + label + "/history").get(Source.SERVER));
        }
    }

    @Test
    public void officerReadsOwnProfileButCannotReadCustomerData() throws Exception {
        login("officer");
        assertEquals("OFFICER", await(db.document("clientProfiles/sdk-officer")
                .get(Source.SERVER)).getString("role"));
        denied(db.document("clientProfiles/sdk-owner").get(Source.SERVER));
        denied(db.document("accounts/sdk-owner").get(Source.SERVER));
        denied(db.collection("users").get(Source.SERVER));
    }

    @Test
    public void unsafeOrStaleProfileViewsFailClosed() throws Exception {
        for (String label : new String[]{"unsafe", "stale-role", "stale-status", "wrong-uid"}) {
            login(label);
            denied(db.document("clientProfiles/sdk-" + label).get(Source.SERVER));
        }
    }

    @Test
    public void unauthenticatedReadsAreDenied() throws Exception {
        denied(db.document("clientProfiles/sdk-owner").get(Source.SERVER));
        denied(db.collection("accounts").whereEqualTo("ownerUid", "sdk-owner")
                .get(Source.SERVER));
        denied(db.document("clientProfiles/sdk-owner/history/sdk-transfer").get(Source.SERVER));
    }

    @Test
    public void mobileCannotChangeIdentityMoneyOrHistory() throws Exception {
        login("owner");
        denied(db.document("users/sdk-owner").update("role", "OFFICER"));
        denied(db.document("clientProfiles/sdk-owner").update("contactAddress", "Changed"));
        denied(db.document("accounts/sdk-owner").update("balanceVnd", 9000000));
        denied(db.document("accounts/sdk-created").set(Collections.singletonMap("ownerUid", "sdk-owner")));
        denied(db.document("accounts/sdk-owner").delete());
        denied(db.document("clientProfiles/sdk-owner/history/sdk-transfer")
                .update("amountVnd", 1));
        denied(db.document("clientProfiles/sdk-owner/history/sdk-created")
                .set(Collections.singletonMap("amountVnd", 1)));
        denied(db.document("clientProfiles/sdk-owner/history/sdk-transfer").delete());
    }

    @Test
    public void privateCollectionsRemainDenied() throws Exception {
        login("owner");
        for (String path : new String[]{
                "loginPhones/sdk-owner", "securityFactors/sdk-owner", "accountNumbers/sdk-owner",
                "provisioningRequests/sdk-owner", "auditEvents/sdk-owner", "outbox/sdk-owner",
                "operations/sdk-owner", "kycCases/sdk-owner", "biometricProofs/sdk-owner",
                "transactions/sdk-transfer", "transactions/sdk-transfer/entries/sdk-owner",
                "policies/sdk-owner", "bills/sdk-owner", "orders/sdk-owner", "branches/sdk-owner"
        }) {
            denied(db.document(path).get(Source.SERVER));
        }
    }

    @Test
    public void historyIsScopedToUidWithAccountMonthAndStableCursor() throws Exception {
        login("owner");
        Query query = db.collection("clientProfiles/sdk-owner/history")
                .whereArrayContains("accountIds", "sdk-owner")
                .whereGreaterThanOrEqualTo("createdAt", new com.google.firebase.Timestamp(1790787600, 0))
                .whereLessThan("createdAt", new com.google.firebase.Timestamp(1793466000, 0))
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .orderBy(FieldPath.documentId(), Query.Direction.DESCENDING);
        com.google.firebase.firestore.QuerySnapshot first = await(query.limit(1).get(Source.SERVER));
        assertEquals(1, first.size());
        DocumentSnapshot record = first.getDocuments().get(0);
        assertEquals("sdk-transfer", record.getId());
        assertFalse(record.contains("entries"));
        assertFalse(record.contains("balanceAfterVnd"));
        assertFalse(record.contains("participantUids"));
        assertEquals(1, await(query.startAfter(record).limit(1).get(Source.SERVER)).size());
        denied(db.collection("clientProfiles/sdk-other/history").get(Source.SERVER));
        denied(db.collectionGroup("history").get(Source.SERVER));
    }

    @Test
    public void cachedProfileDoesNotAuthorizeOfflineOrNextUid() throws Exception {
        login("owner");
        TaskCompletionSource<DocumentSnapshot> ready = new TaskCompletionSource<>();
        ListenerRegistration listener = db.document("clientProfiles/sdk-owner")
                .addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                    if (error != null) ready.trySetException(error);
                    else if (snapshot != null && !snapshot.getMetadata().isFromCache()) {
                        ready.trySetResult(snapshot);
                    }
                });
        await(ready.getTask());
        assertTrue(db.getFirestoreSettings().getCacheSettings() instanceof MemoryCacheSettings);
        try {
            await(db.disableNetwork());
            assertTrue(await(db.document("clientProfiles/sdk-owner").get(Source.CACHE)).exists());
            try {
                await(db.document("clientProfiles/sdk-owner").get(Source.SERVER));
                fail("Offline data must not satisfy a server read");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof FirebaseFirestoreException);
            }
        } finally {
            await(db.enableNetwork());
            listener.remove();
        }
        login("other");
        denied(db.document("clientProfiles/sdk-owner").get(Source.SERVER));
        assertTrue(await(db.document("clientProfiles/sdk-other").get(Source.SERVER)).exists());
        // Memory cache is not a session boundary. Remove listeners and discard views on UID change.
    }

    private void login(String label) throws Exception {
        auth.signOut();
        await(auth.signInWithEmailAndPassword(
                "sdk-" + label + "@test.invalid",
                "emulator-only-fixture-123!"
        ));
        assertEquals("sdk-" + label, auth.getCurrentUser().getUid());
    }

    private static <T> T await(Task<T> task) throws Exception {
        return Tasks.await(task, 20, TimeUnit.SECONDS);
    }

    private static void denied(Task<?> task) throws Exception {
        try {
            await(task);
            fail("Expected PERMISSION_DENIED");
        } catch (ExecutionException expected) {
            assertTrue(expected.getCause() instanceof FirebaseFirestoreException);
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    ((FirebaseFirestoreException) expected.getCause()).getCode());
        }
    }

    @RunWith(AndroidJUnit4.class)
    public static class AiLogicTest {
        @Test
        public void registeredDebugTokenIsValid() throws Exception {
            assumeTrue("Run after the debug token has been registered in the existing app",
                    "true".equals(arguments().getString("sdkAppCheckRegistered")));
            FirebaseApp aiApp = createAiApp();
            try {
                FirebaseAppCheck check = FirebaseAppCheck.getInstance(aiApp);
                check.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
                assertFalse(await(check.getAppCheckToken(true)).getToken().isEmpty());
                Bundle result = new Bundle();
                result.putString("appCheckSetupStatus", "VALID");
                InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
            } finally {
                aiApp.delete();
            }
        }

        @Test
        public void prepareLocalDebugToken() throws Exception {
            assumeTrue("Explicit local debug token preparation",
                    "true".equals(arguments().getString("sdkAiDebugPrepare")));
            FirebaseApp aiApp = createAiApp();
            try {
                FirebaseAppCheck check = FirebaseAppCheck.getInstance(aiApp);
                check.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
                try {
                    await(check.getAppCheckToken(true));
                } catch (ExecutionException notRegisteredYet) {
                    // The debug provider writes its token only to the local device log.
                    // Registration is a separate Console action; this is not an AI acceptance test.
                    assertNotNull(notRegisteredYet.getCause());
                    Bundle result = new Bundle();
                    result.putString("appCheckSetupStatus",
                            notRegisteredYet.getCause().getClass().getSimpleName());
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
                }
            } finally {
                aiApp.delete();
            }
        }

        @Test
        public void javaTextGenerationWithAppCheckOnConfirmedSparkProject() throws Exception {
            assumeTrue("Requires confirmed Spark configuration and registered local debug token",
                    "true".equals(arguments().getString("sdkAiSparkConfirmed")));
            String modelName = arguments().getString("sdkAiModel", "");
            assertTrue("Supply a verified free-tier text model", modelName.matches("gemini-[a-z0-9.-]+"));
            assertFalse("Do not mix cloud AI and emulator fixtures",
                    "true".equals(arguments().getString("sdkRulesEmulator")));
            FirebaseApp aiApp = createAiApp();
            try {
                assertFalse(aiApp.getOptions().getProjectId().startsWith("demo-"));
                FirebaseAppCheck check = FirebaseAppCheck.getInstance(aiApp);
                check.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
                assertNotNull(await(check.getAppCheckToken(true)));
                GenerativeModelFutures model = GenerativeModelFutures.from(
                        FirebaseAI.getInstance(aiApp, GenerativeBackend.googleAI())
                                .generativeModel(
                                        modelName,
                                        new GenerationConfig.Builder().setMaxOutputTokens(128).build(),
                                        null,
                                        null,
                                        null,
                                        null,
                                        new RequestOptions(30000L)
                                )
                );
                Content prompt = new Content.Builder().addText(
                        "Trả lời bằng tiếng Việt trong một câu: TOTP là gì? "
                                + "Không yêu cầu mật khẩu, mã OTP hoặc thông tin cá nhân."
                ).build();
                long started = android.os.SystemClock.elapsedRealtime();
                ListenableFuture<GenerateContentResponse> pending = model.generateContent(prompt);
                GenerateContentResponse response;
                try {
                    response = pending.get(40, TimeUnit.SECONDS);
                } finally {
                    if (!pending.isDone()) pending.cancel(true);
                }
                assertNotNull(response.getText());
                assertFalse(response.getText().trim().isEmpty());
                Bundle result = new Bundle();
                result.putString("model", modelName);
                result.putString("text", response.getText());
                result.putLong("latencyMs", android.os.SystemClock.elapsedRealtime() - started);
                InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
            } finally {
                aiApp.delete();
            }
        }

        private static FirebaseApp createAiApp() {
            return FirebaseApp.initializeApp(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    FirebaseApp.getInstance().getOptions(),
                    "ai-check"
            );
        }
    }
}
