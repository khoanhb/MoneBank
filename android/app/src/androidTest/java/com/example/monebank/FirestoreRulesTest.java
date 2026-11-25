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
        String host = arguments().getString("sdkEmulatorHost", "10.0.2.2");
        auth.useEmulator(host, 9099);
        db = FirebaseFirestore.getInstance(app);
        db.setFirestoreSettings(new FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build());
        db.useEmulator(host, 8080);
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
    public void m4bContractsSchedulesPoliciesOwnerAndNoClientWrites() throws Exception {
        login("m4b");
        assertEquals("OPEN", await(db.document("savingsContracts/m4b-sdk-saving").get(Source.SERVER)).getString("state"));
        assertEquals(6, await(db.collection("loanContracts/m4b-sdk-loan/installments").orderBy("sequence").get(Source.SERVER)).size());
        assertTrue(await(db.collection("policies").whereEqualTo("kind", "SAVING").get(Source.SERVER)).size() > 0);
        denied(db.document("accounts/demo-cash-vault").get(Source.SERVER));
        denied(db.document("savingsContracts/m4b-saving-37").get(Source.SERVER));
        denied(db.collection("savingsContracts").get(Source.SERVER));
        denied(db.collection("loanContracts").get(Source.SERVER));
        denied(db.document("savingsContracts/m4b-sdk-saving").update("balanceVnd", 9));
        denied(db.document("loanContracts/m4b-sdk-loan/installments/001").update("status", "PAID"));
        denied(db.document("policies/client-policy").set(Collections.singletonMap("kind", "SAVING")));
        login("other");
        denied(db.document("savingsContracts/m4b-sdk-saving").get(Source.SERVER));
        denied(db.document("loanContracts/m4b-sdk-loan").get(Source.SERVER));
        denied(db.collection("loanContracts/m4b-sdk-loan/installments").get(Source.SERVER));
        login("officer");
        denied(db.document("savingsContracts/m4b-sdk-saving").get(Source.SERVER));
        denied(db.document("policies/client-policy").set(Collections.singletonMap("kind", "SAVING")));
    }

    @Test
    public void servicesOwnerCatalogAndServerOnlyPayment() throws Exception {
        login("owner");
        assertEquals(1, await(db.collection("bills").whereEqualTo("ownerUid", "sdk-owner").get(Source.SERVER)).size());
        assertEquals("UNPAID", await(db.document("bills/sdk-service").get(Source.SERVER)).getString("state"));
        assertEquals(1, await(db.collection("orders").whereEqualTo("ownerUid", "sdk-owner").get(Source.SERVER)).size());
        assertTrue(await(db.collection("catalog").whereEqualTo("simulation", true).get(Source.SERVER)).size() > 0);
        denied(db.collection("bills").get(Source.SERVER));
        denied(db.collection("orders").get(Source.SERVER));
        denied(db.document("bills/sdk-service").update("state", "PAID"));
        denied(db.document("orders/sdk-service").update("paymentMethod", "VNPAY"));
        denied(db.document("catalog/sdk-service").update("unitPriceVnd", 1));
        denied(db.document("catalog/sdk-service").update("sold", 1));
        denied(db.document("catalog/sdk-private").get(Source.SERVER));
        for (String label : new String[]{"other", "officer", "locked"}) {
            login(label);
            denied(db.document("bills/sdk-service").get(Source.SERVER));
            denied(db.document("orders/sdk-service").get(Source.SERVER));
        }
        auth.signOut();
        denied(db.document("catalog/sdk-service").get(Source.SERVER));
        denied(db.document("orders/sdk-service").get(Source.SERVER));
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

    /** Opt-in renderer spike: no Firebase fixture, location permission or route key. */
    @RunWith(AndroidJUnit4.class)
    public static class MapLibreTest {
        @Test
        public void vietnamRasterRendersAndReusesCache() throws Exception {
            assumeTrue("Explicit live tile opt-in required",
                    "true".equals(arguments().getString("mapLibreLive")));
            android.content.Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(
                    () -> org.maplibre.android.MapLibre.getInstance(context));
            java.util.concurrent.atomic.AtomicInteger network = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger cachedHeaders = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger invalidRequests = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.ConcurrentHashMap<String, Integer> tileDownloads = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.atomic.AtomicInteger notModified = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger imageBodies = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> cachePolicy = new java.util.concurrent.atomic.AtomicReference<>();
            okhttp3.OkHttpClient http = new okhttp3.OkHttpClient.Builder()
                    .callTimeout(25, TimeUnit.SECONDS)
                    .addInterceptor(chain -> {
                        okhttp3.Request request = chain.request();
                        if (!request.url().host().equals("tile.openstreetmap.org")) {
                            throw new java.io.IOException("Unexpected map resource host");
                        }
                        // Keep the SDK's conditional validators and native resource cache.
                        return chain.proceed(request.newBuilder().header("User-Agent",
                                "MoneBank/1.0 (com.example.monebank; coursework-map-spike)").build());
                    })
                    .addNetworkInterceptor(chain -> {
                        okhttp3.Request request = chain.request();
                        network.incrementAndGet();
                        tileDownloads.merge(request.url().toString(), 1, Integer::sum);
                        String cache = request.header("Cache-Control");
                        if (!request.isHttps() || !request.header("User-Agent").startsWith("MoneBank/")
                                || (cache != null && cache.contains("no-cache"))) {
                            invalidRequests.incrementAndGet();
                        }
                        okhttp3.Response response = chain.proceed(request);
                        if (response.code() == 304) {
                            notModified.incrementAndGet();
                            if (request.header("If-None-Match") == null
                                    && request.header("If-Modified-Since") == null) {
                                invalidRequests.incrementAndGet();
                            }
                        } else if (response.isSuccessful()) {
                            imageBodies.incrementAndGet();
                        }
                        cachePolicy.set("Cache-Control=" + response.header("Cache-Control")
                                + ", Age=" + response.header("Age") + ", Expires=" + response.header("Expires"));
                        if (response.isSuccessful() && response.cacheControl().maxAgeSeconds() > 0) {
                            cachedHeaders.incrementAndGet();
                        }
                        return response;
                    }).build();
            org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(http);
            org.maplibre.android.maps.MapView[] view = new org.maplibre.android.maps.MapView[1];
            java.util.concurrent.atomic.AtomicInteger firstNetwork = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger secondNetwork = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger pss = new java.util.concurrent.atomic.AtomicInteger();
            String route = arguments().getString("mapRouteGeoJson");
            org.json.JSONArray branches = new org.json.JSONArray(
                    arguments().getString("mapBranches", "[]"));
            org.json.JSONArray points = new org.json.JSONArray();
            points.put(new org.json.JSONObject().put("type", "Feature")
                    .put("properties", new org.json.JSONObject())
                    .put("geometry", new org.json.JSONObject().put("type", "Point")
                            .put("coordinates", new org.json.JSONArray().put(106.695).put(10.776))));
            for (int index = 0; index < branches.length(); index++) {
                org.json.JSONObject branch = branches.getJSONObject(index);
                points.put(new org.json.JSONObject().put("type", "Feature")
                        .put("properties", new org.json.JSONObject().put("name", branch.getString("name")))
                        .put("geometry", new org.json.JSONObject().put("type", "Point")
                                .put("coordinates", branch.getJSONArray("coordinates"))));
            }
            String pointJson = new org.json.JSONObject().put("type", "FeatureCollection")
                    .put("features", points).toString();
            String style = "{\"version\":8,\"sources\":{\"osm\":{\"type\":\"raster\","
                    + "\"tiles\":[\"https://tile.openstreetmap.org/{z}/{x}/{y}.png\"],\"tileSize\":256,"
                    + "\"attribution\":\"© OpenStreetMap contributors\"}},"
                    + "\"layers\":[{\"id\":\"osm\",\"type\":\"raster\",\"source\":\"osm\"}]}";
            try (androidx.test.core.app.ActivityScenario<LoginActivity> scenario =
                         androidx.test.core.app.ActivityScenario.launch(LoginActivity.class)) {
                for (int pass = 0; pass < 2; pass++) {
                    java.util.concurrent.CountDownLatch loaded = new java.util.concurrent.CountDownLatch(1);
                    java.util.concurrent.CountDownLatch image = new java.util.concurrent.CountDownLatch(1);
                    java.util.concurrent.atomic.AtomicBoolean styled = new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.atomic.AtomicReference<Throwable> error = new java.util.concurrent.atomic.AtomicReference<>();
                    int before = network.get();
                    int currentPass = pass;
                    scenario.onActivity(activity -> {
                        org.maplibre.android.MapLibre.getInstance(activity);
                        org.maplibre.android.maps.MapView mapView = new org.maplibre.android.maps.MapView(activity);
                        view[0] = mapView;
                        android.widget.FrameLayout root = new android.widget.FrameLayout(activity);
                        root.addView(mapView, new android.widget.FrameLayout.LayoutParams(-1, -1));
                        android.widget.TextView credit = new android.widget.TextView(activity);
                        credit.setText("© OpenStreetMap contributors | Routing: openrouteservice.org by HeiGIT");
                        credit.setTextColor(android.graphics.Color.BLACK);
                        credit.setBackgroundColor(android.graphics.Color.WHITE);
                        android.widget.FrameLayout.LayoutParams creditLayout =
                                new android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM);
                        creditLayout.bottomMargin = 36;
                        root.addView(credit, creditLayout);
                        activity.setContentView(root);
                        mapView.onCreate(null);
                        mapView.addOnDidFailLoadingMapListener(message -> {
                            error.set(new AssertionError(message));
                            loaded.countDown();
                        });
                        mapView.addOnDidFinishRenderingMapListener(fully -> {
                            if (fully && styled.get()) loaded.countDown();
                        });
                        mapView.getMapAsync(map -> {
                            map.setPrefetchZoomDelta(0);
                            map.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(
                                    new org.maplibre.android.geometry.LatLng(10.776, 106.695), 15));
                            map.setStyle(new org.maplibre.android.maps.Style.Builder().fromJson(style), ready -> {
                                if (route != null && !route.isEmpty()) {
                                    ready.addSource(new org.maplibre.android.style.sources.GeoJsonSource("route", route));
                                    ready.addLayer(new org.maplibre.android.style.layers.LineLayer("walking", "route")
                                            .withProperties(org.maplibre.android.style.layers.PropertyFactory.lineColor("#2468D6"),
                                                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(5f)));
                                }
                                ready.addSource(new org.maplibre.android.style.sources.GeoJsonSource("points", pointJson));
                                ready.addLayer(new org.maplibre.android.style.layers.CircleLayer("markers", "points")
                                        .withProperties(org.maplibre.android.style.layers.PropertyFactory.circleColor("#CF233A"),
                                                org.maplibre.android.style.layers.PropertyFactory.circleRadius(7f),
                                                org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor("#FFFFFF"),
                                                org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth(2f)));
                                styled.set(true);
                                mapView.postDelayed(() -> map.snapshot(bitmap -> {
                                    try (java.io.FileOutputStream output = new java.io.FileOutputStream(
                                            new java.io.File(context.getCacheDir(), "maplibre-spike-" + currentPass + ".png"))) {
                                        assertNotNull(bitmap);
                                        assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
                                    } catch (Throwable failure) {
                                        error.set(failure);
                                    } finally {
                                        image.countDown();
                                    }
                                }), 6000);
                            });
                        });
                        mapView.onStart();
                        mapView.onResume();
                    });
                    assertTrue("Native render timeout", loaded.await(40, TimeUnit.SECONDS));
                    assertTrue("Snapshot timeout", image.await(15, TimeUnit.SECONDS));
                    if (error.get() != null) throw new AssertionError("Map spike failed", error.get());
                    android.os.Debug.MemoryInfo memory = new android.os.Debug.MemoryInfo();
                    android.os.Debug.getMemoryInfo(memory);
                    pss.set(Math.max(pss.get(), memory.getTotalPss()));
                    if (pass == 0) {
                        android.graphics.Bitmap screen = InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation().takeScreenshot();
                        assertNotNull("Visible attribution evidence", screen);
                        try (java.io.FileOutputStream output = new java.io.FileOutputStream(
                                new java.io.File(context.getCacheDir(), "maplibre-spike-screen.png"))) {
                            assertTrue(screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
                        } finally {
                            screen.recycle();
                        }
                    }
                    int used = network.get() - before;
                    if (pass == 0) firstNetwork.set(used); else secondNetwork.set(used);
                    scenario.onActivity(activity -> {
                        view[0].onPause();
                        view[0].onStop();
                        view[0].onDestroy();
                        view[0] = null;
                    });
                }
                Bundle result = new Bundle();
                result.putInt("firstTileRequests", firstNetwork.get());
                result.putInt("reopenTileRequests", secondNetwork.get());
                result.putInt("cacheableTileResponses", cachedHeaders.get());
                result.putInt("notModifiedResponses", notModified.get());
                result.putInt("imageBodyDownloads", imageBodies.get());
                result.putString("sampleServerCachePolicy", cachePolicy.get());
                result.putInt("maxOfTwoPssSamplesKiB", pss.get());
                result.putInt("uniqueDownloadedTileUrls", tileDownloads.size());
                result.putString("tileDownloadCounts", new org.json.JSONObject(tileDownloads).toString());
                result.putString("sdk", "13.7.1-opengl");
                result.putBoolean("routeFixtureDrawn", route != null && !route.isEmpty());
                InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
                boolean warm = "true".equals(arguments().getString("mapWarmCache"));
                if (warm) {
                    // Expired tiles may revalidate. A rendered tile after 304 has reused its
                    // native cached body, including when this is a new instrumentation process.
                    assertTrue("Cached tile bodies must be reused after revalidation", notModified.get() > 0);
                } else {
                    assertTrue("Live tiles required on first run", firstNetwork.get() > 0);
                    assertTrue("Server must provide cache lifetime", cachedHeaders.get() > 0);
                }
                assertEquals("Tile request policy", 0, invalidRequests.get());
                assertTrue("Reopen must reuse at least some cached image bodies", notModified.get() > 0
                        || secondNetwork.get() == 0);
            } finally {
                if (view[0] != null) {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                        view[0].onPause();
                        view[0].onStop();
                        view[0].onDestroy();
                    });
                }
                org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(null);
                http.dispatcher().executorService().shutdown();
                http.connectionPool().evictAll();
            }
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
