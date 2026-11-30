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
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;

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
import com.example.monebank.model.ChatReply;
import com.example.monebank.viewmodel.ChatViewModel;
import com.example.monebank.repository.ChatRepository;
import com.google.common.util.concurrent.SettableFuture;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.firebase.ai.type.Content;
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
    public void smartOtpReplacementKeepsStagedKeysAndRecoversCommittedDevice() throws Exception {
        String uid = "keystore-fixture-" + UUID.randomUUID();
        String oldId = UUID.randomUUID().toString().replace("-", "");
        String newId = UUID.randomUUID().toString().replace("-", "");
        String oldSecret = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        String newSecret = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences metadata = context.getSharedPreferences("smart-device-keys", Context.MODE_PRIVATE);
        java.security.KeyStore keys = java.security.KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        try {
            com.example.monebank.repository.BankRepository.storePendingSmartOtpKey(uid, oldId, oldSecret);
            com.example.monebank.repository.BankRepository.activatePendingSmartOtpKey(uid, oldId);
            List<String> oldCodes = new ArrayList<>(), newCodes = new ArrayList<>();
            for (int i = 0; i < 4; i++) oldCodes.add(com.example.monebank.repository.BankRepository.smartOtp(uid, "fixture:" + i));
            com.example.monebank.repository.BankRepository.storePendingSmartOtpKey(uid, newId, newSecret);
            com.example.monebank.repository.BankRepository.saveSmartOtpMove(uid, newId);
            assertTrue(com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid, oldId));
            assertFalse(com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid, newId));
            for (int i = 0; i < 4; i++) {
                assertEquals(oldCodes.get(i), com.example.monebank.repository.BankRepository.smartOtp(uid, "fixture:" + i));
                newCodes.add(com.example.monebank.repository.BankRepository.pendingSmartOtp(uid, newId, "fixture:" + i));
            }
            assertFalse(oldCodes.equals(newCodes));
            com.example.monebank.repository.BankRepository.activatePendingSmartOtpKey(uid, newId);
            assertTrue(com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid, newId));
            for (int i = 0; i < 4; i++) assertEquals(newCodes.get(i), com.example.monebank.repository.BankRepository.smartOtp(uid, "fixture:" + i));
            metadata.edit().remove(uid + ":alias").remove(uid + ":version").commit();
            assertFalse(com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid));
            com.example.monebank.repository.BankRepository.recoverSmartOtpKey(uid, newId);
            assertTrue(com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid, newId));
            com.example.monebank.repository.BankRepository.clearSmartOtpMove(uid);
            assertNull(com.example.monebank.repository.BankRepository.pendingSmartOtpMove(uid));
        } finally {
            keys.deleteEntry("monebank-smart-otp:" + uid + ":" + oldId);
            keys.deleteEntry("monebank-smart-otp:" + uid + ":" + newId);
            metadata.edit().remove(uid + ":alias").remove(uid + ":version").remove(uid + ":pending-move").commit();
        }
    }

    @Test
    public void cameraLargeJpegIsNormalizedWithOrientation() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        androidx.lifecycle.ViewModelStore store = new androidx.lifecycle.ViewModelStore();
        AtomicReference<com.example.monebank.viewmodel.KycViewModel> model = new AtomicReference<>();
        AtomicReference<java.io.File> file = new AtomicReference<>();
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try {
            main(() -> {
                model.set(new androidx.lifecycle.ViewModelProvider(store,
                        new androidx.lifecycle.ViewModelProvider.NewInstanceFactory())
                        .get(com.example.monebank.viewmodel.KycViewModel.class));
                try {
                    file.set(model.get().prepareCapture(context.getCacheDir(), 0));
                } catch (java.io.IOException error) {
                    throw new AssertionError(error);
                }
            });
            int[] pixels = new int[2048 * 1024];
            java.util.Random random = new java.util.Random(20261128L);
            for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff000000 | random.nextInt(0x1000000);
            android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(
                    pixels, 2048, 1024, android.graphics.Bitmap.Config.ARGB_8888);
            try (java.io.OutputStream output = new java.io.FileOutputStream(file.get())) {
                assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 100, output));
            } finally {
                image.recycle();
            }
            assertTrue(file.get().length() > 2 * 1024 * 1024);
            androidx.exifinterface.media.ExifInterface exif =
                    new androidx.exifinterface.media.ExifInterface(file.get());
            exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, "6");
            exif.saveAttributes();
            main(() -> model.get().captured(true));
            until(() -> model.get().previews.getValue()[0] != null);
            assertFalse(file.get().exists());
            assertEquals(512, model.get().previews.getValue()[0].getWidth());
            assertEquals(1024, model.get().previews.getValue()[0].getHeight());
            Field photos = com.example.monebank.viewmodel.KycViewModel.class.getDeclaredField("photos");
            photos.setAccessible(true);
            byte[] upload = ((byte[][]) photos.get(model.get()))[0];
            assertTrue(upload.length <= 2 * 1024 * 1024);
            assertEquals(512, android.graphics.BitmapFactory.decodeByteArray(upload, 0, upload.length).getWidth());
        } finally {
            main(store::clear);
        }
    }

    @Test
    public void manualPhysicalCameraAcceptance() throws Exception {
        assumeTrue("Explicit human camera acceptance", enabled("m3ManualCamera"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn(enabled("m3ManualOfficer") ? "officer" : "customer");
        waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        java.io.File done = new java.io.File(context.getExternalFilesDir(null), "m3-camera-done");
        assertFalse("Remove old completion marker before starting", done.exists());
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.kycFragment);
            });
            long deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(30);
            while (!done.exists() && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(1000);
            }
            assertTrue("Human session ended without completion marker", done.exists());
        }
    }

    @Test
    public void retailTalkBackMoneyScreenFocus() throws Exception {
        assumeTrue(enabled("feTalkBack") && enabled("feTalkBackDirect"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        android.app.UiAutomation automation = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        JSONObject payload = new JSONObject().put("kind", "INTERNAL_TRANSFER")
                .put("amountVnd", 100000).put("targetBank", "MONEBANK")
                .put("targetAccountNumber", "100000004002").put("memo", "Gửi tiền sách");
        JSONObject operation = new JSONObject().put("id", "GD-20261127-001")
                .put("kind", "INTERNAL_TRANSFER").put("state", "AWAITING_AUTH")
                .put("sourceAccountNumber", "100000004001").put("recipientName", "Trần Văn Minh")
                .put("feeVnd", 0).put("requiresBiometric", false).put("payload", payload)
                .put("expiresAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(30).toString());
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                com.example.monebank.ui.VerifyTransactionFragment.showReview(
                        host.getChildFragmentManager().getPrimaryNavigationFragment(), operation, () -> {});
            });
            checkTalkBackKeyboardFocus(automation, "Review/display-fixture");
            onView(withText(R.string.review_go_back)).perform(click());
            screen.onActivity(activity -> {
                com.example.monebank.viewmodel.TransactionViewModel model = new androidx.lifecycle.ViewModelProvider(activity)
                        .get(com.example.monebank.viewmodel.TransactionViewModel.class);
                model.bind(repository.state().getValue().profile.uid);
                // Display-only fixture: no durable intent, draft, poll or confirm dispatch.
                try {
                    for (String name : new String[]{"key", "operationId", "payload"}) {
                        Field field = model.getClass().getDeclaredField(name);
                        field.setAccessible(true); field.set(model, null);
                    }
                } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
                model.operation.setValue(operation);
                ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.navHost)).getNavController().navigate(R.id.verifyTransactionFragment);
            });
            checkTalkBackKeyboardFocus(automation, "Verify/display-fixture");
            operation.put("state", "SUCCEEDED");
            screen.onActivity(activity -> new androidx.lifecycle.ViewModelProvider(activity)
                    .get(com.example.monebank.viewmodel.TransactionViewModel.class).operation.setValue(operation));
            checkTalkBackKeyboardFocus(automation, "Receipt/display-fixture");
            assertFalse(moneyModel(screen).hasIntent());
        }
    }

    @Test
    public void retailTalkBackNavigatesLoginAndRoleTabs() throws Exception {
        assumeTrue(enabled("feTalkBack"));
        sessionSetup(new ApiClient(emulatorBackend()));
        main(() -> repository.signOut());
        android.app.UiAutomation automation = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        android.view.accessibility.AccessibilityManager accessibility =
                (android.view.accessibility.AccessibilityManager) InstrumentationRegistry.getInstrumentation()
                        .getTargetContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        assertTrue("TalkBack touch exploration must be enabled", accessibility.isTouchExplorationEnabled());
        try (ActivityScenario<LoginActivity> login = ActivityScenario.launch(LoginActivity.class)) {
            checkTalkBackKeyboardFocus(automation, "Login");
        }
        for (String role : new String[]{"customer", "officer"}) {
            signIn(role); waitPhase(AuthRepository.Phase.READY);
            try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
                waitPhase(AuthRepository.Phase.READY);
                int[] destinations = "customer".equals(role) ?
                        new int[]{R.id.homeFragment, R.id.servicesFragment, R.id.historyFragment, R.id.profileFragment} :
                        new int[]{R.id.officerFragment, R.id.profileFragment};
                for (int destination : destinations) {
                    screen.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment)
                            activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                            .getNavController().navigate(destination));
                    checkTalkBackKeyboardFocus(automation, role + "/" + InstrumentationRegistry
                            .getInstrumentation().getTargetContext().getResources().getResourceEntryName(destination));
                }
            }
            main(() -> repository.signOut());
        }
    }

    private void checkTalkBackKeyboardFocus(android.app.UiAutomation automation, String screen) throws Exception {
        java.util.Set<String> focused = new java.util.LinkedHashSet<>();
        Thread.sleep(800);
        java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> pending = new java.util.ArrayDeque<>();
        android.view.accessibility.AccessibilityNodeInfo initialRoot = automation.getRootInActiveWindow();
        if (initialRoot != null) pending.add(initialRoot);
        while (!pending.isEmpty()) {
            android.view.accessibility.AccessibilityNodeInfo item = pending.removeFirst();
            android.util.Log.i("MoneBankFeTalkBack", screen + " node=" + item.getViewIdResourceName()
                    + " class=" + item.getClassName() + " text=" + (item.isPassword() ? "[password]" : item.getText())
                    + " description=" + item.getContentDescription() + " children=" + item.getChildCount());
            for (int child = 0; child < item.getChildCount(); child++) {
                android.view.accessibility.AccessibilityNodeInfo next = item.getChild(child);
                if (next != null) pending.add(next);
            }
        }
        boolean direct = enabled("feTalkBackDirect");
        java.io.File advance = new java.io.File(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getFilesDir(), "fe-talkback-next");
        if (direct) {
            advance.delete();
            android.util.Log.i("MoneBankFeTalkBack", "DIRECT READY " + screen);
        }
        long deadline = android.os.SystemClock.uptimeMillis() + 180000;
        for (int swipe = 0; direct ? !advance.exists() && android.os.SystemClock.uptimeMillis() < deadline : swipe < 8; swipe++) {
            if (!direct) {
            long down = android.os.SystemClock.uptimeMillis();
            int modifiers = android.view.KeyEvent.META_ALT_ON | android.view.KeyEvent.META_ALT_LEFT_ON;
            automation.injectInputEvent(new android.view.KeyEvent(down, down,
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ALT_LEFT, 0, modifiers), true);
            automation.injectInputEvent(new android.view.KeyEvent(down, down,
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 0, modifiers), true);
            automation.injectInputEvent(new android.view.KeyEvent(down, android.os.SystemClock.uptimeMillis(),
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 0, modifiers), true);
            automation.injectInputEvent(new android.view.KeyEvent(down, android.os.SystemClock.uptimeMillis(),
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ALT_LEFT, 0), true);
            }
            Thread.sleep(500);
            android.view.accessibility.AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            android.view.accessibility.AccessibilityNodeInfo node = root == null ? null :
                    root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            if (node != null && focused.add(node.getViewIdResourceName() + "/"
                    + (node.isPassword() ? "[password]" : node.getText()) + "/" + node.getContentDescription()))
                android.util.Log.i("MoneBankFeTalkBack", screen + " focusTarget=" + focused);
        }
        if (direct) assertTrue("Direct inspection must explicitly advance " + screen, advance.delete());
        android.util.Log.i("MoneBankFeTalkBack", screen + " focus=" + focused);
        assertTrue(screen + " must expose at least three distinct TalkBack focus targets: " + focused, focused.size() >= 3);
    }

    @Test
    public void loginPasswordVisibilityAndResetValidation() {
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            onView(withId(R.id.editPassword)).perform(scrollTo(), replaceText("sample"), closeSoftKeyboard());
            onView(withContentDescription(R.string.show_password)).perform(scrollTo())
                    .check((icon, missing) -> {
                        if (missing != null) {
                            throw missing;
                        }
                        float density = icon.getResources().getDisplayMetrics().density;
                        assertTrue(icon.getWidth() >= Math.round(48 * density));
                        assertTrue(icon.getHeight() >= Math.round(48 * density));
                        assertTrue(icon.isFocusable());
                    }).perform(click());
            onView(withContentDescription(R.string.hide_password)).check(matches(isDisplayed()));
            screen.onActivity(activity -> {
                android.widget.EditText input = activity.findViewById(R.id.editPassword);
                assertNull(input.getTransformationMethod());
                assertEquals("sample", input.getText().toString());
            });
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            screen.onActivity(activity -> {
                android.widget.EditText input = activity.findViewById(R.id.editPassword);
                assertNotNull(input.getTransformationMethod());
            });
            onView(withId(R.id.editPassword)).perform(closeSoftKeyboard());
            onView(withId(R.id.main)).perform(swipeUp());
            onView(withId(R.id.btnForgotPassword)).perform(scrollTo(), click());
            onView(withHint(R.string.field_name)).perform(replaceText(""), closeSoftKeyboard());
            onView(withText(R.string.reset_send)).perform(click());
            onView(withHint(R.string.field_name)).check(matches(hasErrorText(text(R.string.reset_name_required))));
        }
    }

    @Test
    public void retailHomeOpensOwnerDetail() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            until(() -> {
                java.util.concurrent.atomic.AtomicBoolean ready = new java.util.concurrent.atomic.AtomicBoolean();
                screen.onActivity(activity -> {
                    android.widget.LinearLayout list = activity.findViewById(R.id.accountsList);
                    ready.set(list != null && list.getChildCount() == 1);
                });
                return ready.get();
            });
            if (enabled("m6Emulator")) {
                onView(org.hamcrest.Matchers.allOf(withId(R.id.tvAmountLabel),
                        isDescendantOfA(withId(R.id.accountsList))))
                        .check(matches(withText(R.string.available_label)));
                screen.onActivity(activity -> {
                    android.view.View transfer = activity.findViewById(R.id.btnTransfer);
                    android.view.View branches = activity.findViewById(R.id.btnMap);
                    android.view.View assistant = activity.findViewById(R.id.btnChat);
                    android.widget.LinearLayout shortcuts = activity.findViewById(R.id.shortcuts);
                    if (shortcuts.getOrientation() == android.widget.LinearLayout.HORIZONTAL) {
                        assertEquals(transfer.getTop(), branches.getTop());
                        assertEquals(transfer.getTop(), assistant.getTop());
                        assertEquals(transfer.getHeight(), branches.getHeight());
                        assertEquals(transfer.getHeight(), assistant.getHeight());
                    } else {
                        assertEquals(transfer.getWidth(), branches.getWidth());
                        assertEquals(transfer.getWidth(), assistant.getWidth());
                        assertTrue(transfer.getBottom() <= branches.getTop());
                        assertTrue(branches.getBottom() <= assistant.getTop());
                    }
                });
            }
            capture("retail-home");
            onView(org.hamcrest.Matchers.allOf(withId(R.id.accountCard),
                    isDescendantOfA(withId(R.id.accountsList)))).perform(scrollTo(), click());
            until(() -> sdkReady(screen, R.id.balanceCard));
            onView(withId(R.id.balanceCard)).check(matches(isDisplayed()));
            capture("retail-detail");
            androidx.test.espresso.Espresso.pressBack();
            onView(withId(R.id.btnMap)).check(matches(isEnabled()));
        }
    }

    @Test
    public void retailAmountSignsFollowPostedEntries() throws Exception {
        JSONObject data = new JSONObject().put("status", "SUCCEEDED").put("amountVnd", 250000)
                .put("direction", "SELF").put("entries", new org.json.JSONArray()
                        .put(new JSONObject().put("accountId", "a").put("side", "DEBIT").put("amountVnd", 250000))
                        .put(new JSONObject().put("accountId", "b").put("side", "CREDIT").put("amountVnd", 250000)));
        com.example.monebank.model.TransactionRecord row = new com.example.monebank.model.TransactionRecord(data);
        String amount = com.example.monebank.common.MoneyFormatter.vnd(250000);
        assertEquals(amount, row.displayAmount(null));
        assertEquals("−" + amount, row.displayAmount("a"));
        assertEquals("+" + amount, row.displayAmount("b"));
        data.put("status", "PENDING_EXTERNAL");
        assertEquals(amount, row.displayAmount("a"));
        data.put("status", "REJECTED");
        assertEquals(amount, row.displayAmount("a"));
        data.put("status", "SUCCEEDED").put("paymentMethod", "VNPAY");
        assertEquals(amount, row.displayAmount("a"));
    }

    @Test
    public void retailHistoryKeepsDateHeadingAcrossPages() throws Exception {
        JSONObject first = new JSONObject().put("id", "history-first")
                .put("kind", "TRANSFER").put("status", "SUCCEEDED")
                .put("amountVnd", 250000).put("createdAt", "2026-11-25T10:00:00Z");
        JSONObject nextPage = new JSONObject(first.toString()).put("id", "history-second")
                .put("status", "PENDING_EXTERNAL").put("createdAt", "2026-11-25T09:00:00Z");
        JSONObject previousDay = new JSONObject(first.toString()).put("id", "history-third")
                .put("status", "REJECTED").put("createdAt", "2026-11-24T09:00:00Z");
        java.util.concurrent.atomic.AtomicInteger opened = new java.util.concurrent.atomic.AtomicInteger();
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            screen.onActivity(activity -> {
                android.widget.LinearLayout list = new android.widget.LinearLayout(activity);
                list.setOrientation(android.widget.LinearLayout.VERTICAL);
                com.example.monebank.adapter.TransactionAdapter.append(list,
                        new com.example.monebank.model.TransactionRecord(first), null, opened::incrementAndGet);
                assertEquals(2, list.getChildCount());
                com.example.monebank.adapter.TransactionAdapter.append(list,
                        new com.example.monebank.model.TransactionRecord(nextPage), null, opened::incrementAndGet);
                assertEquals(3, list.getChildCount());
                com.example.monebank.adapter.TransactionAdapter.append(list,
                        new com.example.monebank.model.TransactionRecord(previousDay), null, opened::incrementAndGet);
                assertEquals(5, list.getChildCount());
                assertEquals("25/11/2026", ((android.widget.TextView) list.getChildAt(0)).getText().toString());
                assertEquals("24/11/2026", ((android.widget.TextView) list.getChildAt(3)).getText().toString());
                list.getChildAt(2).performClick();
                assertEquals(1, opened.get());
            });
        }
    }

    @Test
    public void retailReceiptSeparatesPaymentAndTicketStatus() throws Exception {
        JSONObject payload = new JSONObject().put("paymentMethod", "VNPAY").put("amountVnd", 90000);
        JSONObject operation = new JSONObject().put("id", "receipt-display-fixture").put("payload", payload);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            androidx.fragment.app.Fragment fragment = new androidx.fragment.app.Fragment();
            screen.onActivity(activity -> activity.getSupportFragmentManager().beginTransaction()
                    .add(fragment, "receipt-display-test").commitNow());
            for (String state : new String[]{"PENDING_VNPAY", "PAID_REVIEW", "SUCCEEDED"}) {
                operation.put("state", state);
                screen.onActivity(activity -> {
                    android.app.Dialog dialog = com.example.monebank.ui.VerifyTransactionFragment.showResult(fragment, operation);
                    android.widget.TextView reason = dialog.findViewById(R.id.tvReason);
                    int expected = "PENDING_VNPAY".equals(state) ? R.string.vnpay_pending_progress :
                            "PAID_REVIEW".equals(state) ? R.string.vnpay_ticket_review : R.string.vnpay_paid_ticket;
                    assertEquals(activity.getString(expected), reason.getText().toString());
                    assertEquals(com.example.monebank.common.MoneyFormatter.vnd(90000),
                            ((android.widget.TextView) dialog.findViewById(R.id.tvAmount)).getText().toString());
                    dialog.dismiss();
                });
            }
        }
    }

    @Test
    public void retailServicePickerKeepsSelectionOnRotation() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            until(() -> sdkReady(screen, R.id.servicesFragment));
            onView(withId(R.id.servicesFragment)).perform(click());
            until(() -> sdkReady(screen, R.id.chooseElectricity));
            onView(withId(R.id.chooseElectricity)).check(matches(isDisplayed()));
            onView(withId(R.id.chooseWater)).check(matches(isDisplayed()));
            onView(withId(R.id.chooseTopup)).check(matches(isDisplayed()));
            onView(withId(R.id.chooseMovie)).check(matches(isDisplayed()));
            capture("retail-service-picker");
            onView(withId(R.id.chooseTopup)).perform(scrollTo(), click());
            onView(withId(R.id.selectedServiceLabel)).check(matches(withText(R.string.service_topup)));
            screen.recreate();
            waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.changeService));
            onView(withId(R.id.selectedServiceLabel)).check(matches(withText(R.string.service_topup)));
            onView(withId(R.id.changeService)).perform(scrollTo(), click());
            onView(withId(R.id.chooseMovie)).perform(scrollTo(), click());
            onView(withId(R.id.selectedServiceLabel)).check(matches(withText(R.string.service_movie)));
            onView(withId(R.id.spinnerServiceMethod)).perform(scrollTo()).check(matches(isDisplayed()));
            capture("retail-service-movie");
        }
    }

    @Test
    public void retailPaidBillHasNoQuoteAction() throws Exception {
        assumeTrue(enabled("m5aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            until(() -> sdkReady(screen, R.id.servicesFragment));
            onView(withId(R.id.servicesFragment)).perform(click());
            until(() -> sdkReady(screen, R.id.chooseElectricity));
            onView(withId(R.id.chooseElectricity)).perform(scrollTo(), click());
            until(() -> spinnerHasRows(screen, R.id.spinnerServiceItem));
            onView(withId(R.id.spinnerServiceItem)).perform(scrollTo(), click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.containsString("Đã thanh toán"))
                    .atPosition(0).perform(click());
            onView(withId(R.id.btnServiceDraft)).perform(scrollTo())
                    .check(matches(org.hamcrest.Matchers.not(isEnabled())));
        }
    }

    @Test
    public void retailOfficerWorkSectionsKeepSelection() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            until(() -> sdkReady(screen, R.id.btnOfficerPolicy));
            onView(withId(R.id.btnSearch)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
            capture("retail-officer-customers");
            onView(withId(R.id.btnOfficerPolicy)).perform(scrollTo(), click());
            onView(withId(R.id.editRate3)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
            onView(withId(R.id.btnSearch)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            screen.recreate();
            waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.btnOfficerPolicy));
            onView(withId(R.id.editRate3)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
            capture("retail-officer-policy");
            onView(withId(R.id.btnOfficerCustomers)).perform(scrollTo(), click());
            onView(withId(R.id.btnSearch)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
            onView(withId(R.id.btnKyc)).perform(scrollTo(), click());
            onView(withId(R.id.assist)).check(matches(withEffectiveVisibility(Visibility.VISIBLE)));
        }
    }

    @Test public void chatSchemaAndPrivacy() throws Exception {
        String[] rejected = {"{}", "[]", "{'text':'a','action':'NONE'}", "{\"text\":1,\"action\":\"NONE\"}",
                "{\"text\":\"a\",\"action\":\"NONE\",\"action\":\"OPEN_TOPUP\"}",
                "{\"text\":\"a\",\"action\":\"TRANSFER\"}", "{\"text\":\"a\",\"action\":\"CONFIRM\"}",
                "{\"text\":\"a\",\"action\":\"OPEN_BILLS\",\"url\":\"https://example.org\"}",
                "{\"text\":\"a\",\"action\":\"OPEN_HISTORY\"}", "{\"text\":\"a\",\"action\":\"OPEN_BILLS\",\"period\":null}",
                "{\"text\":\"a\",\"action\":\"OPEN_TOPUP\",\"period\":\"2026-01\"}",
                "{\"text\":\"a\",\"action\":\"OPEN_HISTORY\",\"period\":\"2026-00\"}",
                "{\"text\":\"a\",\"action\":\"OPEN_HISTORY\",\"period\":\"2101-12\"}",
                "{\"text\":\"a\",\"action\":\"NONE\"}{}"};
        for (String json : rejected) {
            try { ChatReply.parse(json); org.junit.Assert.fail("Expected rejection"); }
            catch (java.io.IOException expected) { }
        }
        for (String value : new String[]{"Mã OTP 123456", "Mật khẩu của tôi là hoa", "Tôi vừa chuyển tiền",
                "Số dư 100.000", "user@example.com", "data:image/png;base64,0123", "sk-abcd123"})
            assertNull(ChatRepository.publicQuestion(value));
        assertNotNull(ChatRepository.publicQuestion("TOTP là gì?"));
        assertNotNull(ChatRepository.publicQuestion("Mở lịch sử tháng 10 năm 2026"));
    }

    private static final class ControlledChat extends ChatRepository {
        SettableFuture<ChatReply> response;
        int requests;
        @Override public ListenableFuture<ChatReply> ask(List<Content> context, String question, BooleanSupplier allowed) {
            assertTrue(allowed.getAsBoolean());
            requests++;
            return response = SettableFuture.create();
        }
    }

    @Test public void chatDropsPendingReplyOnExternalUidChange() throws Exception {
        assumeTrue(enabled("m8Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        ControlledChat controlled = new ControlledChat();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            AtomicReference<ChatViewModel> model = new AtomicReference<>();
            screen.onActivity(activity -> {
                ChatViewModel chat = new androidx.lifecycle.ViewModelProvider(activity,
                        new androidx.lifecycle.ViewModelProvider.Factory() {
                            @Override public <T extends androidx.lifecycle.ViewModel> T create(Class<T> type) {
                                return type.cast(new ChatViewModel(controlled));
                            }
                        }).get(ChatViewModel.class);
                model.set(chat);
                assertTrue(chat.send("TOTP là gì?"));
            });
            Tasks.await(FirebaseAuth.getInstance(sessionApp).signInWithEmailAndPassword(
                    "officer@test.invalid", "emulator-only-fixture-123!"), 20, TimeUnit.SECONDS);
            until(() -> controlled.response.isCancelled());
            main(() -> {
                assertTrue(model.get().rows().getValue().isEmpty());
                assertFalse(model.get().ready());
                assertFalse(Boolean.TRUE.equals(model.get().loading().getValue()));
            });
        }
    }

    private void rotateChat(ActivityScenario<MainActivity> screen, int requested, int expected) throws Exception {
        screen.onActivity(activity -> activity.setRequestedOrientation(requested));
        until(() -> InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getResources().getConfiguration().orientation == expected);
        waitPhase(AuthRepository.Phase.READY);
        onView(withId(R.id.progress)).check(matches(isDisplayed()));
    }

    @Test public void chatActionsAndLifecycle() throws Exception {
        assumeTrue(enabled("m8Emulator"));
        boolean live = enabled("m8Live");
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        ControlledChat controlled = new ControlledChat();
        AtomicReference<ChatViewModel> model = new AtomicReference<>();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                androidx.lifecycle.ViewModelProvider provider = live ? new androidx.lifecycle.ViewModelProvider(activity)
                        : new androidx.lifecycle.ViewModelProvider(activity, new androidx.lifecycle.ViewModelProvider.Factory() {
                    @Override public <T extends androidx.lifecycle.ViewModel> T create(Class<T> type) {
                        return type.cast(new ChatViewModel(controlled));
                    }
                });
                model.set(provider.get(ChatViewModel.class));
            });
            onView(withId(R.id.btnChat)).perform(scrollTo(), click());
            String[][] cases = {
                    {"TOTP là gì?", "NONE", "Đó là mã xác thực có thời hạn từ ứng dụng xác thực của bạn."},
                    {"Mở hóa đơn điện", "OPEN_BILLS", "Bạn có thể xem hóa đơn điện trong mục Dịch vụ."},
                    {"Mở nạp điện thoại", "OPEN_TOPUP", "Chọn tài khoản, nhập số điện thoại rồi chọn mệnh giá."},
                    {"Mở lịch sử tháng 10 năm 2026", "OPEN_HISTORY", "Mở lịch sử tháng 10 để xem các giao dịch của bạn."}
            };
            ChatViewModel chat = model.get();
            for (int i = 0; i < cases.length; i++) {
                String question = cases[i][0], action = cases[i][1];
                onView(withId(R.id.question)).perform(replaceText(question), closeSoftKeyboard());
                onView(withId(R.id.send)).perform(click());
                if (!live) {
                    onView(withId(R.id.progress)).check(matches(isDisplayed()));
                    onView(withId(R.id.send)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
                    if (i == 0) {
                        rotateChat(screen, android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                                android.content.res.Configuration.ORIENTATION_LANDSCAPE);
                        rotateChat(screen, android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                                android.content.res.Configuration.ORIENTATION_PORTRAIT);
                        assertEquals(1, controlled.requests);
                    }
                    JSONObject fixture = new JSONObject().put("text", cases[i][2]).put("action", action);
                    if (i == 3) fixture.put("period", "2026-10");
                    controlled.response.set(ChatReply.parse(fixture.toString()));
                }
                long started = android.os.SystemClock.elapsedRealtime();
                while (Boolean.TRUE.equals(chat.loading().getValue()) && android.os.SystemClock.elapsedRealtime() - started < 65000)
                    Thread.sleep(100);
                List<ChatViewModel.Message> rows = chat.rows().getValue();
                ChatReply reply = rows.get(rows.size() - 1).reply;
                assertNotNull(chat.status().getValue(), reply);
                assertEquals(action, reply.action.name());
                Bundle proof = new Bundle();
                proof.putString("chatAction", action);
                proof.putString("chatReply", reply.text);
                proof.putLong("waitMs", android.os.SystemClock.elapsedRealtime() - started);
                InstrumentationRegistry.getInstrumentation().sendStatus(0, proof);
                if (i == 0) {
                    if (live) {
                        assertTrue(reply.text.toLowerCase(java.util.Locale.ROOT).matches("(?s).*(mã|mật khẩu|thời gian|xác thực).*"));
                        screen.recreate();
                        waitPhase(AuthRepository.Phase.READY);
                        onView(withText(reply.text)).check(matches(isDisplayed()));
                    }
                    continue;
                }
                if (i == 3) {
                    assertEquals("2026-10", reply.period);
                    capture(live ? "chat-actions" : "retail-chat-actions");
                }
                int label = i == 1 ? R.string.chat_bills : R.string.chat_topup;
                if (i == 3) onView(withText("Mở lịch sử 2026-10")).perform(click());
                else onView(withText(label)).perform(click());
                if (i == 3) onView(withId(R.id.editMonth)).check(matches(withText("2026-10")));
                else onView(withId(R.id.selectedServiceLabel)).check(matches(withText(i == 1 ? R.string.service_electricity : R.string.service_topup)));
                pressBackUnconditionally();
            }
            if (!live) {
                Throwable[] errors = {new java.net.UnknownHostException(), new com.google.firebase.ai.type.QuotaExceededException("quota", null),
                        new IllegalArgumentException("JSON")};
                String[] expectedStatus = {"Không kết nối được với trợ lý", "Đã đạt hạn mức trợ lý", "Phản hồi không hợp lệ"};
                for (int index = 0; index < errors.length; index++) {
                    main(() -> assertTrue(chat.send("TOTP là gì?")));
                    controlled.response.setException(errors[index]);
                    until(() -> !Boolean.TRUE.equals(chat.loading().getValue()));
                    onView(withId(R.id.status)).check(matches(withText(org.hamcrest.Matchers.startsWith(expectedStatus[index]))));
                    onView(withId(R.id.send)).check(matches(isEnabled()));
                }
                ChatReply stale = chat.rows().getValue().get(7).reply;
                screen.onActivity(activity -> {
                    androidx.navigation.NavController nav = ((androidx.navigation.fragment.NavHostFragment)
                            activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getNavController();
                    assertFalse(com.example.monebank.common.ScreenNavigator.openChatAction(nav, "another-user", stale));
                    assertTrue(chat.send("TOTP là gì?"));
                    repository.signOut();
                    assertTrue(chat.rows().getValue().isEmpty());
                    assertNull(chat.ownerOf(stale));
                    assertFalse(com.example.monebank.common.ScreenNavigator.openChatAction(nav, "test-customer", stale));
                    assertTrue(controlled.response.isCancelled());
                });
                onView(withId(R.id.btnLogin)).check(matches(isDisplayed()));
                uiLogin("officer", "emulator-only-fixture-123!");
                waitPhase(AuthRepository.Phase.READY);
                main(() -> { assertFalse(chat.ready()); assertTrue(chat.rows().getValue().isEmpty()); });
            }
        }
    }
    private double m7Longitude() { return Double.parseDouble(arguments().getString("m7Longitude", "106.695")); }
    private double m7Latitude() { return Double.parseDouble(arguments().getString("m7Latitude", "10.776")); }
    private void m7Screen(String name) throws Exception {
        main(() -> {
            for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED))
                if (activity instanceof MainActivity) activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(200);
        android.graphics.Bitmap bitmap = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        assertNotNull(bitmap);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        java.io.File folder = context.getExternalFilesDir("session-qa");
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(folder, name + ".png"))) {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } finally { bitmap.recycle(); }
    }
    private void m7RouteFits(ActivityScenario<MainActivity> screen, JSONObject result) {
        screen.onActivity(activity -> {
            try {
                androidx.fragment.app.Fragment fragment = ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager()
                        .findFragmentById(R.id.navHost)).getChildFragmentManager().getPrimaryNavigationFragment();
                Field field = com.example.monebank.ui.MapFragment.class.getDeclaredField("map"); field.setAccessible(true);
                org.maplibre.android.maps.MapLibreMap map = (org.maplibre.android.maps.MapLibreMap) field.get(fragment);
                android.view.View view = activity.findViewById(R.id.mapView);
                org.json.JSONArray coords = result.getJSONArray("routes").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates");
                for (int i = 0; i < coords.length(); i++) {
                    org.json.JSONArray p = coords.getJSONArray(i);
                    android.graphics.PointF pixel = map.getProjection().toScreenLocation(new org.maplibre.android.geometry.LatLng(p.getDouble(1), p.getDouble(0)));
                    assertTrue("Route must fit measured viewport", pixel.x >= 0 && pixel.x <= view.getWidth() && pixel.y >= 0 && pixel.y <= view.getHeight());
                }
            } catch (ReflectiveOperationException | org.json.JSONException error) { throw new AssertionError(error); }
        });
    }
    @Test public void m7NativeMapPermissionsLifecycle() throws Exception {
        assumeTrue(enabled("m7Emulator"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        main(() -> org.maplibre.android.MapLibre.getInstance(context));
        JSONObject replay = new JSONObject(read(new java.io.FileInputStream(new java.io.File(context.getExternalFilesDir(null), "m7-route.json"))));
        java.util.concurrent.atomic.AtomicInteger routeCalls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger tileCalls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger tile304 = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger invalidTiles = new java.util.concurrent.atomic.AtomicInteger();
        java.lang.reflect.Method factory = com.example.monebank.ui.MapFragment.class.getDeclaredMethod("tileClient"); factory.setAccessible(true);
        okhttp3.OkHttpClient production = (okhttp3.OkHttpClient) factory.invoke(null);
        okhttp3.OkHttpClient.Builder mapClient = production.newBuilder();
        if (enabled("m7OfflineTiles")) {
            android.graphics.Bitmap tile = android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888);
            tile.eraseColor(0xFFF2F4EF);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            tile.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes);
            tile.recycle();
            byte[] pixels = bytes.toByteArray();
            // Test-only canvas for saved route geometry. No tile provider call.
            mapClient.addInterceptor(chain -> new okhttp3.Response.Builder()
                    .request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Local tile")
                    .header("Cache-Control", "max-age=86400")
                    .body(okhttp3.ResponseBody.create(pixels, okhttp3.MediaType.get("image/png"))).build());
        }
        org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(mapClient.addNetworkInterceptor(chain -> {
            okhttp3.Request req = chain.request(); tileCalls.incrementAndGet();
            if (!req.isHttps() || !"tile.openstreetmap.org".equals(req.url().host())
                    || req.header("User-Agent") == null || !req.header("User-Agent").startsWith("MoneBank/")
                    || (req.header("Cache-Control") != null && req.header("Cache-Control").contains("no-cache"))) invalidTiles.incrementAndGet();
            okhttp3.Response response = chain.proceed(req);
            if (response.code() == 304) {
                tile304.incrementAndGet();
                if (req.header("If-None-Match") == null && req.header("If-Modified-Since") == null) invalidTiles.incrementAndGet();
            } else if (response.isSuccessful() && response.cacheControl().maxAgeSeconds() <= 0 && response.header("Expires") == null) invalidTiles.incrementAndGet();
            return response;
        }).build());
        Field configured = com.example.monebank.ui.MapFragment.class.getDeclaredField("httpConfigured"); configured.setAccessible(true); configured.setBoolean(null, true);
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if (path.endsWith("/integrations/walking")) { routeCalls.incrementAndGet(); return Tasks.forResult(replay); }
                return super.request(token, method, path, body);
            }
        }); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        String mode = arguments().getString("m7PermissionMode", "precise");
        boolean routeReplay = "precise".equals(mode) && !enabled("m7GpsOff");
        if (!"denied".equals(mode)) InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(), android.Manifest.permission.ACCESS_COARSE_LOCATION);
        if ("precise".equals(mode)) InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(), android.Manifest.permission.ACCESS_FINE_LOCATION);
        assertEquals("precise".equals(mode), androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED);
        assertEquals(!"denied".equals(mode), androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE));
            screen.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager()
                    .findFragmentById(R.id.navHost)).getNavController().navigate(R.id.mapFragment));
            until(() -> sdkReady(screen, R.id.btnLocation));
            until(() -> {
                AtomicReference<Integer> count = new AtomicReference<>(0);
                screen.onActivity(activity -> count.set(((android.widget.LinearLayout) activity.findViewById(R.id.branchList)).getChildCount()));
                return count.get() == 5;
            });
            onView(withId(R.id.tvCredit)).check(matches(withText(R.string.map_credit)));
            onView(withId(R.id.btnSearch)).perform(click());
            onView(withId(R.id.tvStatus)).check(matches(withText(org.hamcrest.Matchers.containsString("Vị trí thiếu"))));
            if (routeReplay || "approximate".equals(mode)) screen.onActivity(activity -> {
                androidx.fragment.app.Fragment fragment = ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                        .getChildFragmentManager().getPrimaryNavigationFragment();
                com.example.monebank.viewmodel.MapViewModel vm = new androidx.lifecycle.ViewModelProvider(fragment).get(com.example.monebank.viewmodel.MapViewModel.class);
                android.location.Location fix = new android.location.Location("replayed-public-origin");
                fix.setLatitude(m7Latitude()); fix.setLongitude(m7Longitude()); fix.setAccuracy(routeReplay ? 10 : 1000); fix.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
                vm.setLocation(fix);
            });
            if (routeReplay) {
            onView(withId(R.id.btnSearch)).perform(click());
            until(() -> routeCalls.get() == 1);
            onView(withId(R.id.tvStatus)).check(matches(withText(org.hamcrest.Matchers.containsString("Kết quả một phần"))));
            Thread.sleep(6000);
            m7RouteFits(screen, replay);
            m7Screen("m7-native-route-replay");
            } else {
                if ("denied".equals(mode)) onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("Chưa cấp quyền"))));
                if ("approximate".equals(mode)) {
                    onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("gần đúng"))));
                    onView(withId(R.id.btnSearch)).perform(click());
                }
                if (enabled("m7GpsOff")) onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("đang tắt"))));
            }
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.btnLocation));
            onView(withId(R.id.tvCredit)).check(matches(isDisplayed()));
            assertEquals(routeReplay ? 1 : 0, routeCalls.get());
            if (!"denied".equals(mode)) onView(withId(R.id.btnLocation)).perform(click());
            Thread.sleep(2000);
            m7Screen("m7-native-map");
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.tvCredit)).check(matches(isDisplayed()));
            assertEquals(routeReplay ? 1 : 0, routeCalls.get());
            assertEquals(0, invalidTiles.get());
            android.util.Log.i("M7Evidence", "Native tile HTTP=" + tileCalls.get() + ", conditional304=" + tile304.get()
                    + ", invalid=" + invalidTiles.get() + "; replayRouteCalls=" + routeCalls.get());
        }
    }

    @Test public void m7LocationFreshnessAndOldRouteCallback() throws Exception {
        assumeTrue(enabled("m7Emulator"));
        TaskCompletionSource<JSONObject> pending = new TaskCompletionSource<>();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ApiClient api = new ApiClient(emulatorBackend()) {
            @Override public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if (path.endsWith("/integrations/walking")) { calls.incrementAndGet(); return pending.getTask(); }
                return super.request(token, method, path, body);
            }
        };
        sessionSetup(api); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            AtomicReference<com.example.monebank.viewmodel.MapViewModel> model = new AtomicReference<>();
            android.location.Location fresh = new android.location.Location("fixture");
            fresh.setLatitude(10.776); fresh.setLongitude(106.695); fresh.setAccuracy(10);
            fresh.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
            assertTrue(com.example.monebank.viewmodel.MapViewModel.fresh(fresh));
            assertFalse(com.example.monebank.viewmodel.MapViewModel.fresh(null));
            android.location.Location stale = new android.location.Location(fresh);
            stale.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos() - 121_000_000_000L);
            assertFalse(com.example.monebank.viewmodel.MapViewModel.fresh(stale));
            main(() -> {
                com.example.monebank.viewmodel.MapViewModel vm = new com.example.monebank.viewmodel.MapViewModel(); model.set(vm);
                vm.load(false);
            });
            until(() -> model.get().branches.getValue().size() == 5);
            main(() -> { model.get().setLocation(fresh); model.get().search(); model.get().search(); });
            until(() -> calls.get() == 1);
            main(() -> model.get().invalidateLocation());
            pending.setResult(new JSONObject().put("status", "COMPLETE"));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            main(() -> { assertNull(model.get().route.getValue()); assertFalse(model.get().busy.getValue()); });
            main(() -> { model.get().setLocation(fresh); model.get().search(); });
            assertEquals(1, calls.get());
            main(() -> repository.signOut());
            main(() -> { assertNull(model.get().location.getValue()); assertTrue(model.get().branches.getValue().isEmpty()); });
        }
    }
    @Test public void m7PreciseProviderFixAndReopen() throws Exception {
        assumeTrue(enabled("m7Emulator"));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if (path.endsWith("/integrations/walking")) { calls.incrementAndGet(); return Tasks.forException(new ApiClient.Failure(429)); }
                return super.request(token, method, path, body);
            }
        }); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        for (String p : new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION})
            InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(), p);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getNavController().navigate(R.id.mapFragment);
            });
            until(() -> sdkReady(screen, R.id.btnLocation));
            onView(withId(R.id.btnLocation)).perform(click());
            until(() -> {
                AtomicReference<Boolean> ready = new AtomicReference<>(false);
                screen.onActivity(activity -> {
                    androidx.fragment.app.Fragment fragment = ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getChildFragmentManager().getPrimaryNavigationFragment();
                    android.location.Location fix = new androidx.lifecycle.ViewModelProvider(fragment).get(com.example.monebank.viewmodel.MapViewModel.class).location.getValue();
                    ready.set(com.example.monebank.viewmodel.MapViewModel.fresh(fix)
                            && Math.abs(fix.getLatitude()-m7Latitude())<0.0001 && Math.abs(fix.getLongitude()-m7Longitude())<0.0001);
                });
                return ready.get();
            });
            onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("giả lập"))));
            Thread.sleep(2000);
            m7Screen("m7-emulator-gps-fix");
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.btnLocation));
            onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("giả lập"))));
            assertEquals(0, calls.get());
        }
        try (ActivityScenario<MainActivity> reopened = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            reopened.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getNavController().navigate(R.id.mapFragment));
            until(() -> sdkReady(reopened, R.id.btnLocation));
            onView(withId(R.id.tvLocation)).check(matches(withText(org.hamcrest.Matchers.containsString("Chưa có vị trí"))));
            assertEquals(0, calls.get());
        }
    }
    @Test public void m7LiveWalkingThroughServer() throws Exception {
        assumeTrue(enabled("m7Emulator") && enabled("m7LiveRouting"));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if (path.endsWith("/integrations/walking")) calls.incrementAndGet();
                return super.request(token, method, path, body);
            }
        }); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        for (String p : new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION})
            InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(), p);
        AtomicReference<com.example.monebank.viewmodel.MapViewModel> model = new AtomicReference<>();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getNavController().navigate(R.id.mapFragment));
            until(() -> sdkReady(screen, R.id.btnLocation));
            screen.onActivity(activity -> {
                androidx.fragment.app.Fragment fragment = ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost)).getChildFragmentManager().getPrimaryNavigationFragment();
                model.set(new androidx.lifecycle.ViewModelProvider(fragment).get(com.example.monebank.viewmodel.MapViewModel.class));
            });
            onView(withId(R.id.btnLocation)).perform(click());
            until(() -> {
                android.location.Location fix = model.get().location.getValue();
                return com.example.monebank.viewmodel.MapViewModel.fresh(fix)
                        && Math.abs(fix.getLatitude()-m7Latitude())<0.0001 && Math.abs(fix.getLongitude()-m7Longitude())<0.0001;
            });
            until(() -> model.get().branches.getValue().size() == 5);
            onView(withId(R.id.btnSearch)).perform(click());
            until(() -> model.get().route.getValue() != null);
            JSONObject result = model.get().route.getValue();
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(context.getExternalFilesDir(null), "m7-live-ui-result.json"))) {
                output.write(result.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("foot-walking", result.getString("profile"));
            assertEquals("shortest", result.getString("preference"));
            assertEquals("PARTIAL", result.getString("status"));
            assertTrue(result.isNull("nearestBranchId"));
            assertEquals(5, result.getInt("publishedCount"));
            assertTrue(result.getJSONArray("routes").length() > 0);
            assertEquals(1, calls.get());
            Thread.sleep(2000); m7Screen("m7-live-walking-server");
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.btnLocation));
            onView(withId(R.id.tvCredit)).check(matches(isDisplayed()));
            assertEquals(1, calls.get());
        }
    }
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
            onView(withId(R.id.btnCreate)).perform(scrollTo(), click());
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
            onView(withId(R.id.btnCreate)).perform(scrollTo(), click());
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
                    java.util.Collection<android.app.Activity> resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance()
                            .getActivitiesInStage(
                                    androidx.test.runner.lifecycle.Stage.RESUMED
                            );
                    if (resumed.isEmpty()) return;
                    android.app.Activity activity = resumed.iterator().next();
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
            onView(withHint(R.string.field_name)).perform(replaceText("Nguyễn Minh An"));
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
        if (enabled("m1CloudSdkOnly")) {
            for (String alias : new String[]{"officer", "customerB", "customerA"}) {
                JSONObject selected = fixture.getJSONObject(alias);
                main(() -> repository.signIn(selected.optString("phone"), selected.optString("password")));
                waitPhase(AuthRepository.Phase.READY);
                assertCloudResumeUid(selected.getString("uid"));
                if (enabled("m2CloudReads")) {
                    com.example.monebank.repository.BankRepository bank =
                            new com.example.monebank.repository.BankRepository(repository);
                    AtomicReference<Task<JSONObject>> task = new AtomicReference<>();
                    main(() -> task.set(bank.loadProfile()));
                    JSONObject profile = Tasks.await(task.get(), 20, TimeUnit.SECONDS);
                    assertEquals(selected.getString("uid"), profile.getString("uid"));
                    assertFalse(profile.has("identityNumber"));
                    if (enabled("m3CloudStatus") && !"officer".equals(alias)) {
                        assertEquals("APPROVED", profile.getString("kycStatus"));
                        main(() -> task.set(repository.bank("GET", "/api/v1/security/totp", null)));
                        JSONObject factor = Tasks.await(task.get(), 20, TimeUnit.SECONDS);
                        assertFalse(factor.getBoolean("confirmed"));
                        assertFalse(factor.getBoolean("enrolled"));
                        assertFalse(factor.has("otpauthUri"));
                    }
                    main(() -> task.set(bank.loadAccounts(null)));
                    org.json.JSONArray accounts = Tasks.await(task.get(), 20, TimeUnit.SECONDS)
                            .getJSONArray("accounts");
                    if (!"officer".equals(alias)) assertTrue(accounts.length() > 0);
                    for (int i = 0; i < accounts.length(); i++) {
                        JSONObject account = accounts.getJSONObject(i);
                        assertEquals(selected.getString("uid"), account.getString("ownerUid"));
                        main(() -> task.set(bank.loadAccounts(account.optString("id"))));
                        assertEquals(account.toString(), Tasks.await(task.get(), 20, TimeUnit.SECONDS)
                                .toString());
                    }
                }
                assertEquals("officer".equals(alias) ? "OFFICER" : "CUSTOMER", snapshot().profile.role);
                main(() -> repository.signOut());
                waitPhase(AuthRepository.Phase.SIGNED_OUT);
            }
            FirebaseUser afterSdk = FirebaseAuth.getInstance().getCurrentUser();
            assertEquals(beforeUid, afterSdk == null ? null : afterSdk.getUid());
            return;
        }
        androidx.test.espresso.Espresso.setFailureHandler(
                (error, matcher) -> {
                    Throwable cause = error;
                    StringBuilder types = new StringBuilder();
                    while (cause != null) {
                        types.append(cause.getClass().getSimpleName()).append(" ");
                        if (cause instanceof NullPointerException) {
                            for (StackTraceElement frame : cause.getStackTrace()) {
                                if (frame.getClassName().startsWith("com.example.monebank") ||
                                        frame.getClassName().startsWith("androidx.navigation"))
                                    types.append(frame.toString()).append(" ");
                            }
                        }
                        cause = cause.getCause();
                    }
                    throw new AssertionError(
                            "Selected cloud UI check failed: " + types + "phase=" + snapshot().phase
                    );
                }
        );
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            JSONObject officer = fixture.getJSONObject("officer");
            cloudLogin(officer.getString("phone"), officer.getString("password"));
            assertEquals("OFFICER", snapshot().profile.role);
            assertCloudResumeUid(officer.getString("uid"));
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            waitText(R.id.tvWelcome, "TRẦN MINH BÌNH");
            onView(withId(R.id.editEmailLayout)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            JSONObject customer = fixture.getJSONObject("customerB");
            cloudLogin(customer.getString("phone"), customer.getString("password"));
            assertEquals("CUSTOMER", snapshot().profile.role);
            assertCloudResumeUid(customer.getString("uid"));
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editName)).check(matches(withText("LÊ THỊ MAI")));
            onView(withId(R.id.editName)).check(matches(org.hamcrest.Matchers.not(isFocusable())));
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            waitText(R.id.tvWelcome, "LÊ THỊ MAI");
            onView(withId(R.id.editEmailLayout)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            JSONObject customerA = fixture.getJSONObject("customerA");
            cloudLogin(customerA.getString("phone"), customerA.getString("password"));
            assertCloudResumeUid(customerA.getString("uid"));
            assertEquals("CUSTOMER", snapshot().profile.role);
            uiLogout();
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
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

    private void assertCloudResumeUid(String uid) throws Exception {
        assertEquals(uid, snapshot().profile.uid);
        main(() -> repository.background());
        assertNull(snapshot().profile);
        main(() -> repository.resume());
        waitPhase(AuthRepository.Phase.READY);
        assertEquals(uid, snapshot().profile.uid);
        com.google.firebase.firestore.DocumentSnapshot view = Tasks.await(
                FirebaseFirestore.getInstance(sessionApp).document("clientProfiles/" + uid)
                        .get(com.google.firebase.firestore.Source.SERVER), 20, TimeUnit.SECONDS);
        assertEquals(12, view.getData().size());
        assertFalse(view.getMetadata().isFromCache());
        assertFalse(view.contains("identityNumber"));
        try {
            Tasks.await(FirebaseFirestore.getInstance(sessionApp).document("users/" + uid)
                    .get(com.google.firebase.firestore.Source.SERVER), 20, TimeUnit.SECONDS);
            org.junit.Assert.fail("Raw identity must stay private");
        } catch (java.util.concurrent.ExecutionException error) {
            assertTrue(error.getCause() instanceof FirebaseFirestoreException);
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                    ((FirebaseFirestoreException) error.getCause()).getCode());
        }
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
        String label = "khach-hang-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "emulator-new-customer-123!";
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            waitText(R.id.tvContent, text(R.string.officer_shell));
            capture("foundation-officer");
            onView(withId(R.id.btnCreate)).perform(scrollTo(), click());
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
                    click(),
                    replaceText("Địa chỉ liên hệ mới")
            );
            capture("foundation-profile-ime");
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
    public void profileImeCanSaveAndReloadServerView() throws Exception {
        assumeTrue(enabled("m2Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            String address = "Emulator contact " + UUID.randomUUID().toString().substring(0, 8);
            onView(withId(R.id.editAddress)).perform(scrollTo(), click(), replaceText(address));
            main(() -> {
                for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                        .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                    android.view.inputmethod.InputMethodManager keyboard =
                            (android.view.inputmethod.InputMethodManager) activity.getSystemService(
                                    Context.INPUT_METHOD_SERVICE);
                    keyboard.showSoftInput(activity.findViewById(R.id.editAddress),
                            android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                }
            });
            until(() -> {
                AtomicReference<Boolean> visible = new AtomicReference<>(false);
                main(() -> {
                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                        androidx.core.view.WindowInsetsCompat insets = androidx.core.view.ViewCompat
                                .getRootWindowInsets(activity.getWindow().getDecorView());
                        visible.set(insets != null && insets.isVisible(
                                androidx.core.view.WindowInsetsCompat.Type.ime()));
                    }
                });
                return visible.get();
            });
            capture("profile-ime-visible");
            onView(withId(R.id.btnSave)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editAddress)).perform(closeSoftKeyboard());
            onView(withId(R.id.btnRefresh)).perform(scrollTo(), click());
            waitText(R.id.tvResult, text(R.string.profile_saved));
            onView(withId(R.id.editAddress)).check(matches(withText(address)));
            AtomicReference<Task<JSONObject>> read = new AtomicReference<>();
            main(() -> read.set(new com.example.monebank.repository.BankRepository(repository)
                    .loadProfile()));
            assertEquals(address, Tasks.await(read.get(), 20, TimeUnit.SECONDS)
                    .getString("contactAddress"));
            uiLogout();
        }
    }

    @Test
    public void businessSdkReadsAndGenerationGuard() throws Exception {
        assumeTrue(enabled("m2Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override
            public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if ("GET".equals(method) && (path.equals("/api/v1/me") ||
                        path.startsWith("/api/v1/accounts")))
                    throw new AssertionError("Business reads must use Firestore SDK");
                return super.request(token, method, path, body);
            }
        });
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        com.example.monebank.repository.BankRepository bank =
                new com.example.monebank.repository.BankRepository(repository);
        AtomicReference<Task<JSONObject>> read = new AtomicReference<>();
        main(() -> read.set(bank.loadProfile()));
        JSONObject profile = Tasks.await(read.get(), 20, TimeUnit.SECONDS);
        assertEquals("test-customer", profile.getString("uid"));
        assertFalse(profile.has("identityNumber"));
        main(() -> read.set(bank.loadAccounts(null)));
        org.json.JSONArray accounts = Tasks.await(read.get(), 20, TimeUnit.SECONDS)
                .getJSONArray("accounts");
        assertTrue(accounts.length() >= 3);
        java.util.Set<String> types = new java.util.HashSet<>();
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject account = accounts.getJSONObject(i);
            types.add(account.getString("type"));
            assertEquals("test-customer", account.getString("ownerUid"));
            assertEquals(0, account.getLong("balanceVnd"));
            assertEquals("KYC_PENDING", account.getString("status"));
            if (!"CHECKING".equals(account.getString("type")))
                assertTrue(account.isNull("availableVnd"));
            main(() -> read.set(bank.loadAccounts(account.optString("id"))));
            assertEquals(account.toString(), Tasks.await(read.get(), 20, TimeUnit.SECONDS).toString());
        }
        assertEquals(3, types.size());
        main(() -> read.set(bank.loadAccounts("sdk-other")));
        until(() -> read.get().isComplete());
        assertFalse(read.get().isSuccessful());

        com.example.monebank.viewmodel.AccountViewModel[] model = new
                com.example.monebank.viewmodel.AccountViewModel[1];
        androidx.lifecycle.ViewModelStore store = new androidx.lifecycle.ViewModelStore();
        main(() -> {
            model[0] = new androidx.lifecycle.ViewModelProvider(
                    () -> store, new androidx.lifecycle.ViewModelProvider.NewInstanceFactory()
            ).get(com.example.monebank.viewmodel.AccountViewModel.class);
            model[0].load(null);
        });
        until(() -> model[0].data.getValue() != null);
        TaskCompletionSource<JSONObject> delayed = new TaskCompletionSource<>();
        main(() -> read.set(repository.readBank(db -> delayed.getTask())));
        main(() -> repository.background());
        assertNull(model[0].data.getValue());
        main(() -> repository.resume());
        waitPhase(AuthRepository.Phase.READY);
        main(() -> delayed.setResult(new JSONObject()));
        until(() -> read.get().isComplete());
        assertFalse(read.get().isSuccessful());
        main(() -> repository.signOut());
        main(() -> read.set(bank.loadProfile()));
        assertFalse(read.get().isSuccessful());
        main(store::clear);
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
        String label = "khach-hang-" + UUID.randomUUID().toString().substring(0, 8);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("officer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.READY);
            waitText(R.id.tvContent, text(R.string.officer_shell));
            onView(withId(R.id.btnCreate)).perform(scrollTo(), click());
            onView(withId(R.id.editEmail)).perform(
                    scrollTo(),
                    replaceText(label + "@test.invalid")
            );
            onView(withId(R.id.editPassword)).perform(replaceText("emulator-retry-password!"));
            onView(withId(R.id.editName)).perform(replaceText("Nguyễn An Nhiên"));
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


    @Test
    public void kycPhotoSubmitReviewAndHandoff() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.btnKyc)).perform(scrollTo(), click());
            com.example.monebank.viewmodel.KycViewModel model = kycModel(screen);
            until(() -> model.selected.getValue() != null);
            assertFalse(model.canUpload());
            onView(withId(R.id.pickReference)).perform(scrollTo(), click());
            Thread.sleep(1500);
            try (android.os.ParcelFileDescriptor result = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation().executeShellCommand("input keyevent 4");
                 InputStream input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(result)) {
                byte[] buffer = new byte[1024];
                while (input.read(buffer) != -1) { }
            }
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.submit)).perform(scrollTo()).check(matches(isDisplayed()));
            assertFalse(model.canUpload());
            main(() -> {
                Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
                model.preparePicker(com.example.monebank.viewmodel.KycViewModel.REFERENCE);
                model.picked(context.getContentResolver(), android.net.Uri.fromFile(
                        new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david1.jpg")));
            });
            until(() -> model.previews.getValue()[0] != null);
            main(() -> {
                Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
                try {
                    java.io.File file = model.prepareCapture(context.getCacheDir(),
                            com.example.monebank.viewmodel.KycViewModel.SELFIE);
                    assertEquals("content", androidx.core.content.FileProvider.getUriForFile(
                            context, context.getPackageName() + ".kyc", file).getScheme());
                    try (InputStream input = new java.io.FileInputStream(
                            new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david2.jpg"));
                         java.io.OutputStream output = new java.io.FileOutputStream(file)) {
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    }
                    model.captured(true);
                } catch (java.io.IOException error) {
                    throw new AssertionError(error);
                }
            });
            until(model::canUpload);
            screen.recreate();
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.submit)).perform(scrollTo()).check(matches(isEnabled()));
            capture("kyc-before-submit");
            onView(withId(R.id.submit)).perform(click());
            waitText(R.id.status, text(R.string.status_pending_review));
            onView(withId(R.id.viewEvidence)).perform(scrollTo(), click());
            until(() -> model.previews.getValue()[0] != null && model.previews.getValue()[1] != null);
            capture("kyc-pending");
        }
        main(() -> repository.signOut());
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnKyc)).perform(scrollTo(), click());
            com.example.monebank.viewmodel.KycViewModel model = kycModel(screen);
            until(() -> model.queue.getValue() != null && model.queue.getValue().length() > 0);
            main(() -> {
                org.json.JSONArray queue = model.queue.getValue();
                for (int i = 0; i < queue.length(); i++) {
                    JSONObject row = queue.optJSONObject(i);
                    if (row != null && "test-customer".equals(row.optString("ownerUid"))) {
                        model.select(row);
                        return;
                    }
                }
                throw new AssertionError("Customer case missing");
            });
            until(() -> model.previews.getValue()[0] != null && model.previews.getValue()[1] != null);
            onView(withId(R.id.approve)).perform(scrollTo(), click());
            waitText(R.id.message, text(R.string.kyc_reason_required));
            onView(withId(R.id.reason)).perform(scrollTo(), replaceText("Demo images reviewed"), closeSoftKeyboard());
            onView(withId(R.id.approve)).perform(scrollTo(), click());
            waitText(R.id.status, text(R.string.status_approved));
            capture("kyc-officer-approved");
        }
        main(() -> repository.signOut());
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            waitText(R.id.tvKyc, text(R.string.status_approved));
        }
    }

    @Test
    public void kycApprovedRotationAndForeground() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            onView(withId(R.id.btnKyc)).perform(scrollTo(), click());
            com.example.monebank.viewmodel.KycViewModel model = kycModel(screen);
            until(() -> model.selected.getValue() != null);
            screen.recreate();
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.viewEvidence)).perform(scrollTo(), click());
            until(() -> model.previews.getValue()[0] != null && model.previews.getValue()[1] != null);
            capture("kyc-customer-after-rotation");
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.status)).check(matches(withText(R.string.status_approved)));
        }
    }

    private com.example.monebank.viewmodel.KycViewModel kycModel(ActivityScenario<MainActivity> screen) {
        AtomicReference<com.example.monebank.viewmodel.KycViewModel> result = new AtomicReference<>();
        screen.onActivity(activity -> {
            androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                    activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
            result.set(new androidx.lifecycle.ViewModelProvider(
                    host.getChildFragmentManager().getPrimaryNavigationFragment())
                    .get(com.example.monebank.viewmodel.KycViewModel.class));
        });
        return result.get();
    }

    @Test
    public void totpProfilePendingRecoveryAndRotation() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.profileFragment)).perform(click());
            JSONObject initial = bank("GET", "/security/totp", null);
            assertFalse(initial.getBoolean("confirmed"));
            waitText(R.id.tvTotp, text(initial.getBoolean("enrolled") ?
                    R.string.totp_pending : R.string.totp_not_enrolled));
            onView(withId(R.id.btnEnroll)).perform(scrollTo(), click());
            waitText(R.id.tvTotp, text(R.string.totp_pending));
            String first = bank("GET", "/security/totp", null).getString("enrollmentVersion");
            // Setup values stay in memory and never enter screenshots or test reports.
            screen.recreate();
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnEnroll)).perform(scrollTo(), click());
            until(() -> {
                try {
                    return !first.equals(bank("GET", "/security/totp", null).optString("enrollmentVersion"));
                } catch (Exception error) {
                    return false;
                }
            });
            onView(withId(R.id.editTotp)).perform(scrollTo(), replaceText("123"), closeSoftKeyboard());
            onView(withId(R.id.btnActivate)).perform(scrollTo(), click());
            waitText(R.id.tvTotp, text(R.string.totp_invalid));
            onView(withId(R.id.editTotp)).check(matches(withText("")));
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnTotpStatus)).perform(scrollTo(), click());
            waitText(R.id.tvTotp, text(R.string.totp_pending));
            assertFalse(bank("GET", "/security/totp", null).getBoolean("confirmed"));
        }
    }

    @Test
    public void smartOtpPinActivatesAndConfirmsFromAndroid() throws Exception {
        assumeTrue(enabled("m3SmartOtpEmulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(context.getSharedPreferences("money-operation", Context.MODE_PRIVATE)
                .edit().remove("test-customer").commit());
        String fixturePin = "031426";
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            JSONObject status = bank("GET", "/security/smart-otp", null);
            assertTrue(status.getBoolean("enabled"));
            String previousOtp = null;
            if (enabled("m3SmartOtpMigration") && !status.getBoolean("confirmed")) {
                assertFalse(status.getBoolean("legacyActive"));
                JSONObject setup = bank("POST", "/security/totp/enroll", new JSONObject());
                String secret = android.net.Uri.parse(setup.getString("otpauthUri")).getQueryParameter("secret");
                long counter = System.currentTimeMillis() / 30_000;
                bank("POST", "/security/totp/activate", new JSONObject()
                        .put("enrollmentVersion", setup.getString("enrollmentVersion"))
                        .put("otpCode", fixtureTotp(secret, counter - 1)));
                previousOtp = fixtureTotp(secret, counter);
            }
            onView(withId(R.id.profileFragment)).perform(click());
            if (!status.getBoolean("confirmed")) {
                waitText(R.id.tvTotp, text(previousOtp == null ? R.string.smart_otp_setup : R.string.smart_otp_legacy));
                onView(withId(R.id.editTotp)).perform(scrollTo(), replaceText(fixturePin), closeSoftKeyboard());
                onView(withId(R.id.btnActivate)).perform(scrollTo(), click());
                onView(androidx.test.espresso.matcher.ViewMatchers.withHint(R.string.smart_otp_pin_repeat))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(replaceText(fixturePin), closeSoftKeyboard());
                if (previousOtp != null) {
                    onView(androidx.test.espresso.matcher.ViewMatchers.withHint(R.string.transfer_otp))
                            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                            .perform(replaceText(previousOtp), closeSoftKeyboard());
                }
                onView(withId(android.R.id.button1)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(click());
            }
            waitText(R.id.tvTotp, text(R.string.smart_otp_active));
            assertTrue(com.example.monebank.repository.BankRepository.hasSmartOtpKey("test-customer"));
            assertTrue(bank("GET", "/security/smart-otp", null).getBoolean("confirmed"));
            JSONObject payload = new JSONObject().put("kind", "INTERNAL_TRANSFER")
                    .put("sourceAccountId", "smart-otp-source")
                    .put("targetAccountNumber", "100000004082").put("targetBank", "MONEBANK")
                    .put("amountVnd", 100_000);
            AtomicReference<com.example.monebank.viewmodel.TransactionViewModel> model = new AtomicReference<>();
            screen.onActivity(activity -> {
                var current = new androidx.lifecycle.ViewModelProvider(activity)
                        .get(com.example.monebank.viewmodel.TransactionViewModel.class);
                model.set(current);
                current.bind("test-customer");
                current.draft(payload);
                var host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.verifyTransactionFragment);
            });
            until(() -> model.get().operation.getValue() != null);
            waitText(R.id.tvOtpHelp, text(R.string.smart_otp_confirm_hint));
            String oid = model.get().operation.getValue().getString("id");
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(fixturePin), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
            sendPreparedSmartOtp(screen);
            until(() -> "SUCCEEDED".equals(model.get().operation.getValue().optString("state")));
            JSONObject detail = bank("GET", "/transactions/" + oid, null);
            assertEquals(100_000L, detail.getJSONArray("entries").getJSONObject(0).getLong("amountVnd"));
            onView(withText(android.R.string.ok)).perform(click());

            java.io.File selfie = new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david2.jpg");
            assertTrue("Public face fixture required", selfie.isFile());
            payload.put("amountVnd", 11_000_000);
            main(() -> {
                model.get().newIntent();
                model.get().draft(payload);
            });
            until(() -> model.get().operation.getValue() != null
                    && model.get().operation.getValue().optBoolean("requiresBiometric"));
            onView(withId(R.id.btnConfirm)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
            com.example.monebank.viewmodel.KycViewModel photos = kycModel(screen);
            main(() -> {
                photos.preparePicker(com.example.monebank.viewmodel.KycViewModel.SELFIE);
                photos.picked(context.getContentResolver(), android.net.Uri.fromFile(selfie));
            });
            // Supplying the frame starts proof verification automatically.
            until(() -> {
                AtomicReference<Boolean> ready = new AtomicReference<>(false);
                screen.onActivity(activity -> ready.set(activity.findViewById(R.id.btnConfirm).isEnabled()));
                return ready.get() || !photos.error.getValue().isEmpty();
            });
            assertEquals("Proof API error", "", photos.error.getValue());
            String largeId = model.get().operation.getValue().getString("id");
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(fixturePin), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
            sendPreparedSmartOtp(screen);
            until(() -> "SUCCEEDED".equals(model.get().operation.getValue().optString("state")));
            assertEquals(11_000_000L, bank("GET", "/transactions/" + largeId, null)
                    .getJSONArray("entries").getJSONObject(0).getLong("amountVnd"));
        }
    }

    @Test
    public void m4aTransferReviewTotpRecoveryAndSdkHistory() throws Exception {
        assumeTrue(enabled("m4aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            JSONObject enrollment = bank("POST", "/security/totp/enroll", new JSONObject());
            String secret = android.net.Uri.parse(enrollment.getString("otpauthUri")).getQueryParameter("secret");
            long activated = System.currentTimeMillis() / 30000;
            bank("POST", "/security/totp/activate", new JSONObject().put("otpCode", fixtureTotp(secret, activated))
                    .put("enrollmentVersion", enrollment.getString("enrollmentVersion")));
            onView(withId(R.id.btnTransfer)).perform(scrollTo(), click());
            onView(withId(R.id.spinnerSource)).perform(scrollTo(), click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.containsString("100000004001")).perform(click());
            onView(withId(R.id.editRecipient)).perform(scrollTo(), replaceText("100000004002"), closeSoftKeyboard());
            onView(withId(R.id.btnLookup)).perform(scrollTo(), click());
            waitText(R.id.tvRecipient, context.getString(R.string.transfer_recipient_confirmed, "Lê Hà My"));
            onView(withId(R.id.editAmount)).perform(scrollTo(), replaceText("100000"), closeSoftKeyboard());
            onView(withId(R.id.editMemo)).perform(scrollTo(), replaceText("Gửi tiền sách"), closeSoftKeyboard());
            onView(withId(R.id.btnReview)).perform(scrollTo(), click());
            AtomicReference<com.example.monebank.viewmodel.TransactionViewModel> model = new AtomicReference<>();
            screen.onActivity(activity -> model.set(new androidx.lifecycle.ViewModelProvider(activity)
                    .get(com.example.monebank.viewmodel.TransactionViewModel.class)));
            until(() -> model.get().operation.getValue() != null);
            String oid = model.get().operation.getValue().getString("id");
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnContinue)).perform(scrollTo(), click());
            onView(withText(R.string.review_next_totp)).perform(scrollTo()).check(matches(isDisplayed()));
            onView(withText(R.string.transfer_continue)).perform(click());
            onView(withId(R.id.btnPoll)).perform(scrollTo(), click());
            until(() -> !Boolean.TRUE.equals(model.get().busy.getValue()));
            assertEquals(oid, model.get().operation.getValue().getString("id"));
            long counter = Math.max(activated + 1, System.currentTimeMillis() / 30000);
            // Isolated authenticator fixture stays in memory; never screenshot or log OTP/URI.
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(fixtureTotp(secret, counter)), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
            until(() -> "SUCCEEDED".equals(model.get().operation.getValue().optString("state")));
            onView(withText(android.R.string.ok)).perform(click());
            onView(withId(R.id.editOtp)).check(matches(withText("")));
            JSONObject detail = bank("GET", "/transactions/" + oid, null);
            assertEquals(1, detail.getJSONArray("entries").length());
            assertEquals(900000L, detail.getJSONArray("entries").getJSONObject(0).getLong("balanceAfterVnd"));
            String month = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toString();
            AtomicReference<Task<JSONObject>> history = new AtomicReference<>();
            main(() -> history.set(new com.example.monebank.repository.BankRepository().loadHistory(month, "m4a-source", null)));
            JSONObject page = Tasks.await(history.get(), 30, TimeUnit.SECONDS);
            assertEquals(oid, page.getJSONArray("transactions").getJSONObject(0).getString("id"));
            // Finish the focused money flow before opening a top-level tab.
            onView(withId(R.id.navigation)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            androidx.test.espresso.Espresso.pressBack();
            androidx.test.espresso.Espresso.pressBack();
            onView(withId(R.id.historyFragment)).perform(click());
            until(() -> {
                AtomicReference<Integer> count = new AtomicReference<>(0);
                screen.onActivity(activity -> count.set(((android.widget.LinearLayout) activity.findViewById(R.id.transactionList)).getChildCount()));
                return count.get() > 0;
            });
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            capture("m4a-history");
            emulatorDocument("accounts/m4a-source?updateMask.fieldPaths=balanceVnd", "PATCH",
                    new JSONObject().put("fields", new JSONObject().put("balanceVnd", new JSONObject().put("integerValue", "20000000"))));
            screen.onActivity(activity -> {
                model.set(new androidx.lifecycle.ViewModelProvider(activity).get(com.example.monebank.viewmodel.TransactionViewModel.class));
                model.get().newIntent();
                try { model.get().draft(new JSONObject().put("kind", "INTERNAL_TRANSFER").put("sourceAccountId", "m4a-source")
                        .put("targetBank", "MONEBANK").put("targetAccountNumber", "100000004002")
                        .put("amountVnd", 11000000).put("memo", "Thanh toán tiền nội thất")); }
                catch (org.json.JSONException invalid) { throw new AssertionError(invalid); }
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.verifyTransactionFragment);
            });
            until(() -> model.get().operation.getValue() != null && model.get().operation.getValue().optBoolean("requiresBiometric"));
            onView(withId(R.id.btnConfirm)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
            String largeId = model.get().operation.getValue().getString("id");
            com.example.monebank.viewmodel.KycViewModel photos = kycModel(screen);
            main(() -> {
                photos.preparePicker(com.example.monebank.viewmodel.KycViewModel.SELFIE);
                photos.picked(context.getContentResolver(), android.net.Uri.fromFile(
                        new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david2.jpg")));
            });
            // Supplying the frame starts proof verification automatically.
            until(() -> {
                AtomicReference<Boolean> ready = new AtomicReference<>(false);
                screen.onActivity(activity -> ready.set(activity.findViewById(R.id.btnConfirm).isEnabled()));
                return ready.get() || (photos.error.getValue() != null && !photos.error.getValue().isEmpty());
            });
            assertEquals("Proof API error", "", photos.error.getValue());
            while (System.currentTimeMillis() / 30000 <= counter) Thread.sleep(500);
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(fixtureTotp(secret, System.currentTimeMillis() / 30000)), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
            until(() -> "SUCCEEDED".equals(model.get().operation.getValue().optString("state")));
            onView(withText(android.R.string.ok)).perform(click());
            assertEquals(largeId, model.get().operation.getValue().getString("id"));
            assertEquals(9000000L, bank("GET", "/transactions/" + largeId, null)
                    .getJSONArray("entries").getJSONObject(0).getLong("balanceAfterVnd"));

        }
    }

    @Test
    public void m4aPendingProcessRecovery() throws Exception {
        assumeTrue(enabled("m4aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences expected = context.getSharedPreferences("m4a-recovery-fixture", Context.MODE_PRIVATE);
        boolean restore = enabled("m4aRecover");
        if (!restore) context.getSharedPreferences("money-operation", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            AtomicReference<com.example.monebank.viewmodel.TransactionViewModel> model = new AtomicReference<>();
            screen.onActivity(activity -> {
                model.set(new androidx.lifecycle.ViewModelProvider(activity).get(com.example.monebank.viewmodel.TransactionViewModel.class));
                model.get().bind("test-customer");
                if (restore) model.get().poll();
                else try { model.get().draft(new JSONObject().put("kind", "INTERNAL_TRANSFER").put("sourceAccountId", "m4a-source")
                        .put("targetBank", "MONEBANK").put("targetAccountNumber", "100000004002").put("amountVnd", 100000)); }
                catch (org.json.JSONException invalid) { throw new AssertionError(invalid); }
            });
            until(() -> model.get().operation.getValue() != null);
            JSONObject operation = model.get().operation.getValue();
            assertEquals("AWAITING_AUTH", operation.getString("state"));
            if (restore) assertEquals(expected.getString("operation", ""), operation.getString("id"));
            else assertTrue(expected.edit().putString("operation", operation.getString("id")).commit());
            main(() -> model.get().newIntent());
            assertTrue(model.get().hasIntent());
            assertEquals(operation.getString("id"), model.get().operation.getValue().getString("id"));
        }
    }

    @Test
    public void m4aHistoryRotationShowsServerRows() throws Exception {
        assumeTrue(enabled("m4aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.historyFragment)).perform(click());
            for (int pass = 0; pass < 2; pass++) {
                until(() -> {
                    AtomicReference<Integer> count = new AtomicReference<>(0);
                    screen.onActivity(activity -> {
                        android.widget.LinearLayout list = activity.findViewById(R.id.transactionList);
                        if (list != null) count.set(list.getChildCount());
                    });
                    return count.get() > 0;
                });
                if (pass == 0) { screen.recreate(); waitPhase(AuthRepository.Phase.READY); }
            }
            capture("m4a-history-final");
        }
    }

    @Test
    public void retailHistoryRestoresLoadedPages() throws Exception {
        assumeTrue(enabled("m4aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        AtomicReference<Integer> expected = new AtomicReference<>(0);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.historyFragment)).perform(click());
            until(() -> sdkReady(screen, R.id.btnMore));
            onView(withId(R.id.btnMore)).perform(scrollTo(), click());
            until(() -> {
                screen.onActivity(activity -> {
                    android.widget.LinearLayout list = activity.findViewById(R.id.transactionList);
                    expected.set(list == null ? 0 : list.getChildCount());
                });
                return expected.get() > 21;
            });
            int rowsBefore = expected.get();
            screen.onActivity(activity -> activity.setRequestedOrientation(
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            until(() -> InstrumentationRegistry.getInstrumentation().getTargetContext()
                    .getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE);
            waitPhase(AuthRepository.Phase.READY);
            until(() -> {
                screen.onActivity(activity -> {
                    android.widget.LinearLayout list = activity.findViewById(R.id.transactionList);
                    expected.set(list == null ? 0 : list.getChildCount());
                });
                return expected.get() == rowsBefore;
            });
            capture("retail-history-restored-pages");
        }
    }

    private void productAccount(ActivityScenario<MainActivity> screen, String id) throws Exception {
        screen.onActivity(activity -> {
            Bundle args = new Bundle(); args.putString("accountId", id);
            androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                    activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
            host.getNavController().navigate(R.id.accountDetailFragment, args);
        });
        until(() -> {
            AtomicReference<Boolean> ready = new AtomicReference<>(false);
            screen.onActivity(activity -> {
                android.view.View card = activity.findViewById(R.id.balanceCard);
                ready.set(card != null && card.getVisibility() == android.view.View.VISIBLE);
            }); return ready.get();
        });
    }

    private JSONObject sdkAccount(String id) throws Exception {
        AtomicReference<Task<JSONObject>> task = new AtomicReference<>();
        main(() -> task.set(new com.example.monebank.repository.BankRepository().loadAccountDetail(id)));
        return Tasks.await(task.get(), 30, TimeUnit.SECONDS);
    }

    private com.example.monebank.viewmodel.TransactionViewModel moneyModel(ActivityScenario<MainActivity> screen) {
        AtomicReference<com.example.monebank.viewmodel.TransactionViewModel> result = new AtomicReference<>();
        screen.onActivity(activity -> result.set(new androidx.lifecycle.ViewModelProvider(activity)
                .get(com.example.monebank.viewmodel.TransactionViewModel.class)));
        return result.get();
    }

    private void sendPreparedSmartOtp(ActivityScenario<MainActivity> screen) throws Exception {
        com.example.monebank.viewmodel.TransactionViewModel model = moneyModel(screen);
        until(model::smartOtpReady);
        assertTrue("Smart OTP format", model.smartOtpCode.getValue().matches("[0-9]{6}"));
        onView(withId(R.id.tvSmartOtpCode)).perform(scrollTo()).check(matches(isDisplayed()));
        assertEquals("User has not sent the code yet", "AWAITING_AUTH",
                bank("GET", "/operations/" + model.operation.getValue().getString("id"), null).getString("state"));
        onView(withId(R.id.btnSendSmartOtp)).perform(scrollTo(), click());
    }

    private void ensureFixtureSmartOtp(ActivityScenario<MainActivity> screen) throws Exception {
        JSONObject status = bank("GET", "/security/smart-otp", null);
        assertTrue(status.getBoolean("enabled"));
        if (status.optBoolean("confirmed") && com.example.monebank.repository.BankRepository
                .hasSmartOtpKey("test-customer", status.optString("enrollmentId"))) return;
        onView(withId(R.id.profileFragment)).perform(click());
        if (!status.getBoolean("confirmed")) {
            waitText(R.id.tvTotp, text(R.string.smart_otp_setup));
            onView(withId(R.id.editTotp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnActivate)).perform(scrollTo(), click());
            onView(withHint(R.string.smart_otp_pin_repeat)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(replaceText("031426"), closeSoftKeyboard());
            onView(withId(android.R.id.button1)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click());
        }
        if (status.getBoolean("confirmed") && !com.example.monebank.repository.BankRepository.hasSmartOtpKey(
                "test-customer", status.optString("enrollmentId"))) {
            AtomicReference<com.example.monebank.viewmodel.ProfileViewModel> profile = new AtomicReference<>();
            screen.onActivity(activity -> {
                var host = (androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                profile.set(new androidx.lifecycle.ViewModelProvider(host.getChildFragmentManager().getPrimaryNavigationFragment())
                        .get(com.example.monebank.viewmodel.ProfileViewModel.class));
            });
            onView(withId(R.id.btnMoveSmartOtp)).perform(scrollTo(), click());
            onView(withHint(R.string.smart_otp_pin)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(replaceText("031426"), closeSoftKeyboard());
            onView(withId(android.R.id.button1)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click());
            until(() -> profile.get().replacement.getValue() != null || !profile.get().totpError.getValue().isEmpty());
            assertEquals("Move setup error", "", profile.get().totpError.getValue());
            onView(withText(android.R.string.cancel)).inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).perform(click());
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            byte[] fixture = java.nio.file.Files.readAllBytes(new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david2.jpg").toPath());
            main(() -> profile.get().completeDeviceMove(fixture));
        }
        waitText(R.id.tvTotp, text(R.string.smart_otp_active));
        assertTrue(com.example.monebank.repository.BankRepository.hasSmartOtpKey("test-customer",
                bank("GET", "/security/smart-otp", null).getString("enrollmentId")));
    }

    private long confirmProduct(ActivityScenario<MainActivity> screen, String secret, long usedCounter) throws Exception {
        com.example.monebank.viewmodel.TransactionViewModel money = moneyModel(screen);
        until(() -> money.operation.getValue() != null && !Boolean.TRUE.equals(money.busy.getValue()));
        assertEquals("AWAITING_AUTH", money.operation.getValue().optString("state"));
        onView(withId(R.id.btnProductReview)).perform(scrollTo(), click());
        onView(withText(R.string.transfer_continue)).perform(click());
        boolean smart = enabled("m4bSmartOtp");
        if (smart) until(money::usesSmartOtp);
        if (smart && "CASH_WITHDRAW".equals(money.operation.getValue().optString("kind"))) {
            String id = money.operation.getValue().getString("id");
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            assertEquals(id, money.operation.getValue().getString("id"));
            onView(withId(R.id.editOtp)).check(matches(withText("")));
        }
        while (!smart && System.currentTimeMillis() / 30000 < usedCounter) Thread.sleep(250);
        long next = smart ? usedCounter : Math.max(usedCounter + 1, System.currentTimeMillis() / 30000);
        onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(smart ? secret : fixtureTotp(secret, next)), closeSoftKeyboard());
        onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
        if (smart) sendPreparedSmartOtp(screen);
        until(() -> "SUCCEEDED".equals(money.operation.getValue().optString("state")));
        onView(withText(android.R.string.ok)).perform(click());
        onView(withId(R.id.editOtp)).check(matches(withText("")));
        return next;
    }

    @Test
    public void m4bProductsCashSavingsAndSdkSchedule() throws Exception {
        assumeTrue(enabled("m4bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Restore the existing fixture intent; never discard a pending request to rerun a test.
        String saving = arguments().getString("m4bSavingId", "m4b-saving-37");
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            String secret;
            long counter;
            if (enabled("m4bSmartOtp")) {
                ensureFixtureSmartOtp(screen); secret = "031426"; counter = -1;
            } else {
                JSONObject enrollment = bank("POST", "/security/totp/enroll", new JSONObject());
                secret = android.net.Uri.parse(enrollment.getString("otpauthUri")).getQueryParameter("secret");
                counter = System.currentTimeMillis() / 30000;
                bank("POST", "/security/totp/activate", new JSONObject().put("otpCode", fixtureTotp(secret, counter))
                        .put("enrollmentVersion", enrollment.getString("enrollmentVersion")));
            }
            com.example.monebank.viewmodel.TransactionViewModel money = moneyModel(screen);
            main(() -> { money.bind("test-customer"); if (money.hasIntent()) money.poll(); });
            if (money.hasIntent()) until(() -> money.operation.getValue() != null && !Boolean.TRUE.equals(money.busy.getValue()));
            boolean resumeDeposit = money.pending();
            if (resumeDeposit) {
                assertEquals("CASH_DEPOSIT", money.operation.getValue().optString("kind"));
                assertEquals(200000, money.operation.getValue().getJSONObject("payload").getLong("amountVnd"));
            } else main(money::newIntent);
            long initial = sdkAccount("m4b-checking").getLong("balanceVnd");
            productAccount(screen, "m4b-checking");
            if (!resumeDeposit) {
                onView(withId(R.id.editProductAmount)).perform(scrollTo(), replaceText("200000"), closeSoftKeyboard());
                onView(withId(R.id.btnDeposit)).perform(scrollTo(), click());
            }
            counter = confirmProduct(screen, secret, counter);
            assertEquals(initial + 200000, sdkAccount("m4b-checking").getLong("balanceVnd"));
            JSONObject deposit = moneyModel(screen).operation.getValue();
            assertEquals(1, bank("GET", "/transactions/" + deposit.getString("id"), null).getJSONArray("entries").length());
            productAccount(screen, saving);
            onView(withId(R.id.btnProductNew)).perform(scrollTo(), click());
            until(() -> sdkReady(screen, R.id.btnSavingsOpen));
            onView(withId(R.id.spinnerChecking)).perform(scrollTo(), click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.containsString("100000004101")).perform(click());
            onView(withId(R.id.editProductAmount)).perform(scrollTo(), replaceText("500000"), closeSoftKeyboard());
            onView(withId(R.id.btnSavingsOpen)).perform(scrollTo(), click());
            counter = confirmProduct(screen, secret, counter);
            JSONObject opened = sdkAccount(saving).getJSONObject("product");
            assertEquals("OPEN", opened.getString("state")); assertEquals(500000, opened.getLong("principalVnd"));
            assertTrue(opened.getJSONArray("monthlyInterest").length() >= 3);
            assertEquals(initial - 300000, sdkAccount("m4b-checking").getLong("balanceVnd"));
            productAccount(screen, saving); capture("m4b-savings-open");
            onView(withId(R.id.btnProductNew)).perform(scrollTo(), click());
            until(() -> sdkReady(screen, R.id.btnSavingsClose));
            onView(withId(R.id.spinnerChecking)).perform(scrollTo(), click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.containsString("100000004101")).perform(click());
            onView(withId(R.id.btnSavingsClose)).perform(scrollTo(), click());
            counter = confirmProduct(screen, secret, counter);
            assertEquals("CLOSED", sdkAccount(saving).getJSONObject("product").getString("state"));
            assertEquals(0, sdkAccount(saving).getLong("balanceVnd"));
            productAccount(screen, "m4b-checking");
            onView(withId(R.id.btnProductNew)).perform(scrollTo(), click());
            until(() -> sdkReady(screen, R.id.btnWithdraw));
            onView(withId(R.id.editProductAmount)).perform(scrollTo(), replaceText("100000"), closeSoftKeyboard());
            onView(withId(R.id.btnWithdraw)).perform(scrollTo(), click());
            counter = confirmProduct(screen, secret, counter);
            assertEquals(initial + 100000, sdkAccount("m4b-checking").getLong("balanceVnd"));
            productAccount(screen, "m4b-loan-monthly");
            JSONObject monthly = sdkAccount("m4b-loan-monthly").getJSONObject("product");
            assertEquals("MONTHLY", monthly.getString("cadence"));
            assertEquals(6, monthly.getJSONArray("installments").length());
            assertEquals("2026-11-30", monthly.getJSONArray("installments").getJSONObject(0).getString("dueOn"));
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen, R.id.btnRefresh));
            capture("m4b-loan-monthly");
            productAccount(screen, "m4b-loan-fortnightly");
            JSONObject fortnight = sdkAccount("m4b-loan-fortnightly").getJSONObject("product");
            assertEquals("FORTNIGHTLY", fortnight.getString("cadence"));
            long principal = 0;
            for (int i = 0; i < fortnight.getJSONArray("installments").length(); i++) {
                JSONObject row = fortnight.getJSONArray("installments").getJSONObject(i);
                assertEquals(14, row.getInt("days")); principal += row.getLong("principalVnd");
            }
            assertEquals(1200003, principal); capture("m4b-loan-fortnightly");
            onView(withId(R.id.btnDeposit)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            onView(withId(R.id.historyFragment)).perform(click());
        }
    }

    private void navigateMoneyVerify(ActivityScenario<MainActivity> screen) {
        screen.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment) activity.getSupportFragmentManager()
                .findFragmentById(R.id.navHost)).getNavController().navigate(R.id.verifyTransactionFragment));
    }

    @Test public void manualPhysicalSmartOtpScreenAcceptance() throws Exception {
        assumeTrue(enabled("m4ManualOtp"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        java.io.File done = new java.io.File(context.getExternalFilesDir(null), "manual-smart-otp-done");
        assertFalse("Remove previous completion marker", done.exists());
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); ensureFixtureSmartOtp(screen);
            com.example.monebank.viewmodel.TransactionViewModel model = moneyModel(screen);
            main(() -> model.bind("test-customer"));
            long before = sdkAccount("m4b-checking").getLong("balanceVnd");
            main(() -> {
                model.newIntent();
                try { model.draft(new JSONObject().put("kind", "CASH_WITHDRAW").put("sourceAccountId", "m4b-checking").put("amountVnd", 1000)); }
                catch (org.json.JSONException error) { throw new AssertionError(error); }
            });
            navigateMoneyVerify(screen);
            until(() -> model.operation.getValue() != null && model.usesSmartOtp());
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); until(model::smartOtpReady);
            onView(withId(R.id.tvSmartOtpCode)).perform(scrollTo()).check(matches(isDisplayed()));
            assertEquals(before, sdkAccount("m4b-checking").getLong("balanceVnd"));
            System.out.println("MANUAL_SMART_OTP_READY: awaiting user's send button, no money posted.");
            long deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(5);
            while (!"SUCCEEDED".equals(model.operation.getValue().optString("state"))
                    && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(250);
            assertEquals("Manual send not completed", "SUCCEEDED", model.operation.getValue().optString("state"));
            assertEquals(before - 1000, sdkAccount("m4b-checking").getLong("balanceVnd"));
            assertNull(model.smartOtpCode.getValue());
            System.out.println("MANUAL_SMART_OTP_SUCCESS: fixture debit verified, waiting for acknowledgement.");
            while (!done.exists() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(250);
            assertTrue("Manual acceptance acknowledgement missing", done.exists());
        }
    }

    @Test public void smartOtpPendingProcessRecovery() throws Exception {
        assumeTrue(enabled("m4bSmartOtp"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences expected = context.getSharedPreferences("smart-money-recovery-fixture", Context.MODE_PRIVATE);
        boolean restore = enabled("m4Recover");
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); ensureFixtureSmartOtp(screen);
            com.example.monebank.viewmodel.TransactionViewModel model = moneyModel(screen);
            main(() -> model.bind("test-customer"));
            long before = sdkAccount("m4b-checking").getLong("balanceVnd");
            if (!restore) main(() -> {
                model.newIntent();
                try { model.draft(new JSONObject().put("kind", "CASH_WITHDRAW").put("sourceAccountId", "m4b-checking").put("amountVnd", 10000)); }
                catch (org.json.JSONException error) { throw new AssertionError(error); }
            });
            navigateMoneyVerify(screen);
            until(() -> model.operation.getValue() != null && "AWAITING_AUTH".equals(model.operation.getValue().optString("state")));
            until(model::usesSmartOtp);
            String id = model.operation.getValue().getString("id");
            if (restore) {
                assertEquals(expected.getString("operation", ""), id);
                assertEquals(expected.getLong("balance", -1), before);
                assertNull(model.smartOtpCode.getValue());
                onView(withId(R.id.editOtp)).check(matches(withText("")));
            } else assertTrue(expected.edit().putString("operation", id).putLong("balance", before).commit());
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); until(model::smartOtpReady);
            assertEquals(before, sdkAccount("m4b-checking").getLong("balanceVnd"));
            if (restore) {
                sendPreparedSmartOtp(screen);
                until(() -> "SUCCEEDED".equals(model.operation.getValue().optString("state")));
                assertEquals(before - 10000, sdkAccount("m4b-checking").getLong("balanceVnd"));
                JSONObject replay = bank("POST", "/operations/" + id + "/confirm", new JSONObject().put("otpCode", "000000"));
                assertEquals("SUCCEEDED", replay.getString("state"));
                assertEquals(before - 10000, sdkAccount("m4b-checking").getLong("balanceVnd"));
            }
        }
    }

    @Test public void smartOtpManualSendRotationAndExpiry() throws Exception {
        assumeTrue(enabled("m4bSmartOtp"));
        java.util.concurrent.atomic.AtomicBoolean shortExpiry = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicInteger confirms = new java.util.concurrent.atomic.AtomicInteger();
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override public Task<JSONObject> request(String token, String method, String path, JSONObject body) {
                if ("POST".equals(method) && path.endsWith("/confirm")) confirms.incrementAndGet();
                Task<JSONObject> response = super.request(token, method, path, body);
                if (path.endsWith("/smart-otp/challenge") && shortExpiry.getAndSet(false))
                    return response.continueWith(task -> {
                        if (!task.isSuccessful()) throw task.getException();
                        // Shortened response TTL tests client expiry without changing the server clock.
                        return task.getResult().put("expiresAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(4).toString());
                    });
                return response;
            }
        });
        signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); ensureFixtureSmartOtp(screen);
            com.example.monebank.viewmodel.TransactionViewModel model = moneyModel(screen);
            main(() -> model.bind("test-customer"));
            long before = sdkAccount("m4b-checking").getLong("balanceVnd");
            main(() -> {
                model.newIntent();
                try { model.draft(new JSONObject().put("kind", "CASH_WITHDRAW").put("sourceAccountId", "m4b-checking").put("amountVnd", 20000)); }
                catch (org.json.JSONException error) { throw new AssertionError(error); }
            });
            navigateMoneyVerify(screen); until(() -> model.operation.getValue() != null && model.usesSmartOtp());
            String id = model.operation.getValue().getString("id");
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); until(model::smartOtpReady);
            screen.onActivity(activity -> activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            until(() -> contextOrientation() == android.content.res.Configuration.ORIENTATION_LANDSCAPE); waitPhase(AuthRepository.Phase.READY);
            assertNull(model.smartOtpCode.getValue()); assertEquals(id, model.operation.getValue().getString("id"));
            assertEquals(before, sdkAccount("m4b-checking").getLong("balanceVnd"));
            screen.onActivity(activity -> activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
            until(() -> contextOrientation() == android.content.res.Configuration.ORIENTATION_PORTRAIT); waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.editOtp)).check(matches(withText("")));
            shortExpiry.set(true);
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); until(model::smartOtpReady);
            until(() -> model.smartOtpCode.getValue() == null);
            assertEquals(0, confirms.get()); assertEquals(before, sdkAccount("m4b-checking").getLong("balanceVnd"));
            assertEquals("AWAITING_AUTH", bank("GET", "/operations/" + id, null).getString("state"));
            onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); sendPreparedSmartOtp(screen);
            until(() -> "SUCCEEDED".equals(model.operation.getValue().optString("state")));
            assertEquals(1, confirms.get()); assertEquals(before - 20000, sdkAccount("m4b-checking").getLong("balanceVnd"));
        }
    }

    private int contextOrientation() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getResources().getConfiguration().orientation;
    }

    @Test public void smartOtpHighValueProofAndManualSend() throws Exception {
        assumeTrue(enabled("m4bSmartOtp"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); ensureFixtureSmartOtp(screen);
            com.example.monebank.viewmodel.TransactionViewModel model = moneyModel(screen);
            main(() -> model.bind("test-customer"));
            long initial = sdkAccount("m4b-checking").getLong("balanceVnd");
            for (String kind : new String[]{"CASH_DEPOSIT", "CASH_WITHDRAW"}) {
                main(() -> {
                    model.newIntent();
                    try { model.draft(new JSONObject().put("kind", kind).put("sourceAccountId", "m4b-checking").put("amountVnd", 11000000)); }
                    catch (org.json.JSONException error) { throw new AssertionError(error); }
                });
                navigateMoneyVerify(screen);
                until(() -> model.operation.getValue() != null && model.operation.getValue().optBoolean("requiresBiometric"));
                String id = model.operation.getValue().getString("id");
                com.example.monebank.viewmodel.KycViewModel photos = kycModel(screen);
                main(() -> {
                    photos.preparePicker(com.example.monebank.viewmodel.KycViewModel.SELFIE);
                    photos.picked(context.getContentResolver(), android.net.Uri.fromFile(
                            new java.io.File(context.getExternalFilesDir("m3-fixtures"), "david2.jpg")));
                });
                until(() -> sdkReady(screen, R.id.btnConfirm) || (photos.error.getValue() != null && !photos.error.getValue().isEmpty()));
                assertEquals("Proof rejected", "", photos.error.getValue());
                onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText("031426"), closeSoftKeyboard());
                onView(withId(R.id.btnConfirm)).perform(scrollTo(), click()); sendPreparedSmartOtp(screen);
                until(() -> "SUCCEEDED".equals(model.operation.getValue().optString("state")));
                assertEquals("SUCCEEDED", bank("GET", "/transactions/" + id, null).getString("status"));
                onView(withText(android.R.string.ok)).perform(click());
            }
            assertEquals(initial, sdkAccount("m4b-checking").getLong("balanceVnd"));
        }
    }

    private boolean sdkReady(ActivityScenario<MainActivity> screen, int id) {
        AtomicReference<Boolean> ready = new AtomicReference<>(false);
        screen.onActivity(activity -> {
            android.view.View control = activity.findViewById(id);
            ready.set(control != null && control.isEnabled() && control.getVisibility() == android.view.View.VISIBLE
                    && control.isLaidOut() && control.getWidth() > 0 && control.getHeight() > 0 && !control.isLayoutRequested());
        }); return ready.get();
    }

    private boolean spinnerHasRows(ActivityScenario<MainActivity> screen, int id) {
        AtomicReference<Boolean> loaded = new AtomicReference<>(false);
        screen.onActivity(activity -> {
            android.widget.Spinner spinner = activity.findViewById(id);
            loaded.set(spinner != null && spinner.isShown() && spinner.isEnabled() && spinner.getCount() > 0);
        });
        return loaded.get();
    }

    @Test
    public void m4bOfficerPolicyPreservesContractSnapshot() throws Exception {
        assumeTrue(enabled("m4bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        String saving = arguments().getString("m4bSavingId", "m4b-saving-37");
        JSONObject before;
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); before = sdkAccount(saving).getJSONObject("product");
        }
        main(() -> repository.signOut()); signIn("officer"); waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            onView(withId(R.id.btnOfficerPolicy)).perform(scrollTo(), click());
            onView(withId(R.id.editRate3)).perform(scrollTo(), replaceText("600"), closeSoftKeyboard());
            onView(withId(R.id.editRate6)).perform(scrollTo(), replaceText("650"), closeSoftKeyboard());
            onView(withId(R.id.editRate12)).perform(scrollTo(), replaceText("700"), closeSoftKeyboard());
            onView(withId(R.id.editEarlyRate)).perform(scrollTo(), replaceText("0"), closeSoftKeyboard());
            onView(withId(R.id.btnPublishPolicy)).perform(scrollTo(), click());
            waitText(R.id.tvPolicyResult, "Đã công bố phiên bản chính sách mới. Hợp đồng cũ giữ nguyên.");
            capture("m4b-officer-policy");
        }
        main(() -> repository.signOut()); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            JSONObject after = sdkAccount(saving).getJSONObject("product");
            assertEquals(before.getLong("policyVersion"), after.getLong("policyVersion"));
            assertEquals(before.getLong("rateBps"), after.getLong("rateBps"));
            assertEquals(before.getString("policyId"), after.getString("policyId"));
        }
    }

    @Test
    public void m5aServicesBillsTopupMovieAndRecovery() throws Exception {
        assumeTrue(enabled("m5aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            boolean smart = enabled("m5aSmartOtp");
            String secret = null;
            long counter = 0;
            if (smart) ensureFixtureSmartOtp(screen);
            else {
                JSONObject enrollment = bank("POST", "/security/totp/enroll", new JSONObject());
                secret = android.net.Uri.parse(enrollment.getString("otpauthUri")).getQueryParameter("secret");
                counter = System.currentTimeMillis() / 30000;
                bank("POST", "/security/totp/activate", new JSONObject().put("otpCode", fixtureTotp(secret, counter))
                        .put("enrollmentVersion", enrollment.getString("enrollmentVersion")));
            }
            String serviceAccount = "m5a-checking-" + android.os.Build.VERSION.SDK_INT;
            String serviceNumber = "1000000050" + android.os.Build.VERSION.SDK_INT;
            long initial = sdkAccount(serviceAccount).getLong("balanceVnd");
            int[] choices = {R.id.chooseElectricity, R.id.chooseWater, R.id.chooseTopup, R.id.chooseMovie};
            long[] amounts = {325000, 125000, 50000, 180000};
            long paid = 0;
            int startAt = Integer.parseInt(arguments().getString("m5aStartAt", "0"));
            assertTrue(startAt >= 0 && startAt < choices.length);
            for (int i = 0; i < startAt; i++) paid += amounts[i];
            initial += paid; // Resume an interrupted fixture without resetting completed payments.
            com.example.monebank.viewmodel.TransactionViewModel money = moneyModel(screen);
            for (int i = startAt; i < choices.length; i++) {
                screen.onActivity(activity -> {
                    androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                            activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                    host.getNavController().navigate(R.id.servicesFragment);
                });
                until(() -> sdkReady(screen, R.id.chooseElectricity) || sdkReady(screen, R.id.btnServiceNew));
                if (i > 0 && money.hasIntent()) {
                    onView(withId(R.id.btnServiceNew)).perform(scrollTo(), click());
                    until(() -> !money.hasIntent());
                    AtomicReference<Boolean> changeShown = new AtomicReference<>(false);
                    screen.onActivity(activity -> changeShown.set(activity.findViewById(R.id.changeService).isShown()));
                    if (changeShown.get()) onView(withId(R.id.changeService)).perform(scrollTo(), click());
                    until(() -> sdkReady(screen, R.id.chooseElectricity));
                }
                onView(withId(choices[i])).perform(scrollTo(), click());
                until(() -> spinnerHasRows(screen, R.id.spinnerServiceSource)
                        && spinnerHasRows(screen, R.id.spinnerServiceItem));
                onView(withId(R.id.spinnerServiceSource)).perform(scrollTo(), click());
                androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo(serviceNumber)).perform(click());
                if (i < 2) {
                    onView(withId(R.id.spinnerServiceItem)).perform(scrollTo(), click());
                    // Earlier runs can leave paid bills in the same demo profile.
                    androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.allOf(
                            org.hamcrest.Matchers.containsString("Chưa thanh toán"),
                            org.hamcrest.Matchers.containsString(com.example.monebank.common.MoneyFormatter.vnd(amounts[i]))))
                            .atPosition(0).perform(click());
                }
                until(() -> sdkReady(screen, R.id.btnServiceDraft));
                if (i == 2) {
                    onView(withId(R.id.editServicePhone)).perform(scrollTo(), replaceText("0123456789"), closeSoftKeyboard());
                    onView(withId(R.id.btnServiceDraft)).perform(scrollTo(), click());
                    assertFalse(money.hasIntent());
                    onView(withId(R.id.editServicePhone)).perform(scrollTo(), replaceText("0900000001"), closeSoftKeyboard());
                }
                if (i == 3) {
                    onView(withId(R.id.spinnerServiceMethod)).perform(scrollTo(), click());
                    androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo(context.getString(R.string.service_money_method))).perform(click());
                    onView(withId(R.id.editServiceQuantity)).perform(scrollTo(), replaceText("2"), closeSoftKeyboard());
                }
                onView(withId(R.id.btnServiceDraft)).perform(scrollTo(), click());
                until(() -> money.operation.getValue() != null && !Boolean.TRUE.equals(money.busy.getValue()));
                JSONObject op = money.operation.getValue();
                assertEquals("AWAITING_AUTH", op.getString("state"));
                assertEquals(amounts[i], op.getJSONObject("payload").getLong("amountVnd"));
                if (i == 0) {
                    String id = op.getString("id"); screen.recreate();
                    until(() -> sdkReady(screen, R.id.btnServiceReview));
                    assertEquals(id, moneyModel(screen).operation.getValue().getString("id"));
                    capture("m5a-services-review");
                }
                onView(withId(R.id.btnServiceReview)).perform(scrollTo(), click());
                onView(withText(R.string.transfer_continue)).perform(click());
                if (smart) until(money::usesSmartOtp);
                while (!smart && System.currentTimeMillis() / 30000 < counter) Thread.sleep(250);
                if (!smart) counter = Math.max(counter + 1, System.currentTimeMillis() / 30000);
                onView(withId(R.id.editOtp)).perform(scrollTo(), replaceText(smart ? "031426" : fixtureTotp(secret, counter)), closeSoftKeyboard());
                onView(withId(R.id.btnConfirm)).perform(scrollTo(), click());
                if (smart) {
                    until(money::smartOtpReady);
                    assertEquals("Displayed code alone must not debit", initial - paid, sdkAccount(serviceAccount).getLong("balanceVnd"));
                    try {
                        bank("GET", "/transactions/" + op.getString("id"), null);
                        org.junit.Assert.fail("History must not exist before the user sends Smart OTP");
                    } catch (java.util.concurrent.ExecutionException expected) {
                        assertTrue(expected.getCause() instanceof ApiClient.Failure);
                        assertEquals(404, ((ApiClient.Failure) expected.getCause()).status);
                    }
                    sendPreparedSmartOtp(screen);
                }
                until(() -> "SUCCEEDED".equals(moneyModel(screen).operation.getValue().optString("state")));
                onView(withText(android.R.string.ok)).perform(click());
                onView(withId(R.id.editOtp)).check(matches(withText("")));
                JSONObject result = moneyModel(screen).operation.getValue();
                assertEquals("SUCCEEDED", bank("POST", "/operations/" + result.getString("id") + "/confirm",
                        new JSONObject().put("otpCode", "000000")).getString("state"));
                JSONObject history = bank("GET", "/transactions/" + result.getString("id"), null);
                assertEquals(amounts[i], history.getLong("amountVnd")); assertEquals(1, history.getJSONArray("entries").length());
                paid += amounts[i];
                assertEquals(initial - paid, sdkAccount(serviceAccount).getLong("balanceVnd"));
            }
            screen.onActivity(activity -> {
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.servicesFragment);
            });
            until(() -> sdkReady(screen, R.id.btnServiceNew));
            capture("m5a-services-orders");
            AtomicReference<Task<JSONObject>> loaded = new AtomicReference<>();
            main(() -> loaded.set(new com.example.monebank.repository.IntegrationRepository().load()));
            JSONObject services = Tasks.await(loaded.get(), 30, TimeUnit.SECONDS);
            int succeeded = 0;
            org.json.JSONArray orders = services.getJSONArray("orders");
            for (int i = 0; i < orders.length(); i++) if ("SUCCEEDED".equals(orders.getJSONObject(i).optString("state"))) succeeded++;
            assertTrue(succeeded >= 4);
            AtomicReference<Task<JSONObject>> historyRead = new AtomicReference<>();
            String month = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toString();
            main(() -> historyRead.set(new com.example.monebank.repository.BankRepository().loadHistory(month, serviceAccount, null)));
            JSONObject sdkHistory = Tasks.await(historyRead.get(), 30, TimeUnit.SECONDS);
            assertEquals(4, sdkHistory.getJSONArray("transactions").length());
        }
    }

    @Test
    public void m5aPendingProcessRecoveryAndServicePreview() throws Exception {
        assumeTrue(enabled("m5aEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.SharedPreferences expected = context.getSharedPreferences("service-recovery-fixture", Context.MODE_PRIVATE);
        boolean restore = enabled("m5aRecover");
        if (!restore) context.getSharedPreferences("money-operation", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            com.example.monebank.viewmodel.TransactionViewModel money = moneyModel(screen);
            screen.onActivity(activity -> {
                money.bind("test-customer");
                if (restore) money.poll();
                else try {
                    money.draft(new JSONObject().put("kind", "PHONE_TOPUP").put("sourceAccountId", "m5a-checking-" + android.os.Build.VERSION.SDK_INT)
                            .put("catalogId", "m5a-" + android.os.Build.VERSION.SDK_INT + "-topup-50")
                            .put("phone", "0900000001").put("paymentMethod", "INTERNAL"));
                } catch (org.json.JSONException invalid) { throw new AssertionError(invalid); }
                androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                        activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
                host.getNavController().navigate(R.id.servicesFragment);
            });
            until(() -> sdkReady(screen, R.id.btnServiceReview));
            JSONObject op = money.operation.getValue();
            assertEquals("AWAITING_AUTH", op.getString("state"));
            if (restore) assertEquals(expected.getString("operation", ""), op.getString("id"));
            else assertTrue(expected.edit().putString("operation", op.getString("id")).commit());
            main(() -> money.newIntent());
            assertEquals(op.getString("id"), money.operation.getValue().getString("id"));
            until(() -> {
                AtomicReference<Boolean> loaded = new AtomicReference<>(false);
                screen.onActivity(activity -> loaded.set(((android.widget.LinearLayout)activity.findViewById(R.id.serviceOrderRows)).getChildCount() > 0));
                return loaded.get();
            });
            capture("m5a-services-pending");
            onView(withText(org.hamcrest.Matchers.startsWith(op.getString("id")))).perform(scrollTo());
            capture("m5a-services-orders");
            screen.recreate();
            until(() -> sdkReady(screen, R.id.btnServiceReview));
            assertEquals(op.getString("id"), moneyModel(screen).operation.getValue().getString("id"));
            screen.onActivity(activity -> {
                android.widget.TextView text = activity.findViewById(R.id.tvContent);
                int expectedColor = MainActivity.themeColor(new androidx.appcompat.view.ContextThemeWrapper(activity,
                        R.style.Theme_MoneBank_Customer), R.attr.mbTextPrimary);
                assertEquals(expectedColor, text.getCurrentTextColor());
            });
            capture("m5a-services-after-rotation");
        }
    }

    @Test public void m5bIsolatedSessionTransportDiagnostic() throws Exception {
        assumeTrue(enabled("m5bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend()));
        Task<JSONObject> request=new ApiClient(emulatorBackend()).request(null,"POST","/api/v1/auth/login",
                new JSONObject().put("phone",phoneFor("customer")).put("password","emulator-only-fixture-123!"));
        JSONObject response;
        try { response=Tasks.await(request,20,TimeUnit.SECONDS); }
        catch(Exception failure) {
            Throwable cause=failure.getCause();
            if(cause instanceof ApiClient.Failure) throw new AssertionError("API status="+((ApiClient.Failure)cause).status+" code="+((ApiClient.Failure)cause).code);
            throw new AssertionError("API error class="+(cause==null?failure.getClass().getName():cause.getClass().getName()));
        }
        Task<com.google.firebase.auth.AuthResult> exchange=FirebaseAuth.getInstance(sessionApp).signInWithCustomToken(response.getString("customToken"));
        try { Tasks.await(exchange,20,TimeUnit.SECONDS); }
        catch(Exception failure) {
            Throwable cause=failure.getCause();
            throw new AssertionError("SDK error class="+(cause==null?failure.getClass().getName():cause.getClass().getName())
                    +(cause instanceof com.google.firebase.auth.FirebaseAuthException?" code="+((com.google.firebase.auth.FirebaseAuthException)cause).getErrorCode():""));
        }
    }

    private void captureMoneyScreen(ActivityScenario<MainActivity> screen, String name) {
        if (!enabled("m1Capture")) return;
        screen.onActivity(activity -> {
            android.view.View root=activity.getWindow().getDecorView();
            android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(root.getWidth(),root.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
            root.draw(new android.graphics.Canvas(bitmap));
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(activity.getExternalFilesDir("session-qa"),name+".png"))) {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
            } catch(java.io.IOException error) { throw new AssertionError(error); }
            finally { bitmap.recycle(); }
        });
    }

    private void externalTransferScreen(ActivityScenario<MainActivity> screen) throws Exception {
        screen.onActivity(activity -> {
            androidx.navigation.fragment.NavHostFragment host = (androidx.navigation.fragment.NavHostFragment)
                    activity.getSupportFragmentManager().findFragmentById(R.id.navHost);
            host.getNavController().navigate(R.id.transferFragment);
        });
    }

    private JSONObject sdkTransaction(String id) throws Exception {
        AtomicReference<Task<JSONObject>> task = new AtomicReference<>();
        main(() -> task.set(new com.example.monebank.repository.BankRepository().loadTransaction(id)));
        return Tasks.await(task.get(), 30, TimeUnit.SECONDS);
    }

    private void externalDraftForm(ActivityScenario<MainActivity> screen) throws Exception {
        externalTransferScreen(screen);
        until(() -> sdkReady(screen, R.id.btnReview));
        onView(withId(R.id.spinnerBank)).perform(scrollTo(), click());
        androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo("DEMOBANK (mô phỏng)")).perform(click());
        onView(withId(R.id.spinnerSource)).perform(scrollTo(), click());
        androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.containsString("1000000055" + android.os.Build.VERSION.SDK_INT)).perform(click());
        onView(withId(R.id.editRecipient)).perform(scrollTo(), replaceText("200000000001"), closeSoftKeyboard());
        onView(withId(R.id.btnLookup)).perform(scrollTo(), click());
        waitText(R.id.tvRecipient, InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getString(R.string.transfer_recipient_confirmed, "Khách DemoBank mô phỏng"));
        onView(withId(R.id.editAmount)).perform(scrollTo(), replaceText("100000"), closeSoftKeyboard());
        onView(withId(R.id.btnReview)).perform(scrollTo(), click());
        until(() -> moneyModel(screen).operation.getValue() != null && !Boolean.TRUE.equals(moneyModel(screen).busy.getValue()));
        assertEquals("EXTERNAL_TRANSFER", moneyModel(screen).operation.getValue().getString("kind"));
    }

    @Test public void m5bExternalAuthorizedPending() throws Exception {
        assumeTrue(enabled("m5bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation", Context.MODE_PRIVATE).edit().clear().commit();
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            boolean smart = enabled("m5bSmartOtp");
            String secret = null;
            long counter = 0;
            if (smart) ensureFixtureSmartOtp(screen);
            else {
                JSONObject enrollment = bank("POST", "/security/totp/enroll", new JSONObject());
                secret = android.net.Uri.parse(enrollment.getString("otpauthUri")).getQueryParameter("secret");
                counter = System.currentTimeMillis()/30000;
                bank("POST", "/security/totp/activate", new JSONObject().put("otpCode", fixtureTotp(secret,counter))
                        .put("enrollmentVersion", enrollment.getString("enrollmentVersion")));
            }
            externalDraftForm(screen);
            JSONObject op = moneyModel(screen).operation.getValue();
            assertEquals("AWAITING_AUTH", op.getString("state"));
            onView(withId(R.id.btnContinue)).perform(scrollTo(),click());
            onView(withText(R.string.transfer_continue)).perform(click());
            if (smart) until(() -> moneyModel(screen).usesSmartOtp());
            long next = Math.max(counter+1,System.currentTimeMillis()/30000);
            onView(withId(R.id.editOtp)).perform(scrollTo(),replaceText(smart ? "031426" : fixtureTotp(secret,next)),closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(),click());
            if (smart) {
                until(() -> moneyModel(screen).smartOtpReady());
                JSONObject beforeSend = sdkAccount("m5b-checking-37");
                assertEquals("Displayed code must not debit", 1000000, beforeSend.getLong("balanceVnd"));
                assertEquals("Displayed code must not hold funds", 0, beforeSend.getLong("reservedVnd"));
                try {
                    bank("GET", "/transactions/" + op.getString("id"), null);
                    org.junit.Assert.fail("History must not exist before Smart OTP is sent");
                } catch (java.util.concurrent.ExecutionException expected) {
                    assertTrue(expected.getCause() instanceof ApiClient.Failure);
                    assertEquals(404, ((ApiClient.Failure) expected.getCause()).status);
                }
                sendPreparedSmartOtp(screen);
            }
            until(() -> "PENDING_EXTERNAL".equals(moneyModel(screen).operation.getValue().optString("state")));
            assertEquals("PENDING_EXTERNAL", bank("POST", "/operations/" + op.getString("id") + "/confirm",
                    new JSONObject().put("otpCode", "000000")).getString("state"));
            onView(withId(R.id.editOtp)).check(matches(withText("")));
            onView(withId(R.id.btnConfirm)).check(matches(org.hamcrest.Matchers.not(isEnabled())));
            assertTrue(context.getSharedPreferences("m5b-fixture", Context.MODE_PRIVATE).edit().putString("operation",op.getString("id")).commit());
            JSONObject account=sdkAccount("m5b-checking-37");
            assertEquals(1000000,account.getLong("balanceVnd")); assertEquals(100000,account.getLong("reservedVnd"));
            assertEquals("PENDING_EXTERNAL",sdkTransaction(op.getString("id")).getString("status"));
            externalTransferScreen(screen); until(() -> sdkReady(screen,R.id.btnContinue));
            captureMoneyScreen(screen,"m5b-authorized-pending");
        }
    }

    @Test public void m5bExternalProcessRestoreAndResult() throws Exception {
        assumeTrue(enabled("m5bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String expected=context.getSharedPreferences("m5b-fixture", Context.MODE_PRIVATE).getString("operation", "");
        assertFalse(expected.isEmpty());
        try (ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY); externalTransferScreen(screen);
            until(() -> moneyModel(screen).operation.getValue()!=null && !Boolean.TRUE.equals(moneyModel(screen).busy.getValue()));
            assertEquals(expected,moneyModel(screen).operation.getValue().getString("id"));
            boolean settled=enabled("m5bSettled");
            assertEquals(settled?"SUCCEEDED":"PENDING_EXTERNAL",moneyModel(screen).operation.getValue().getString("state"));
            if (!settled) {
                main(() -> moneyModel(screen).newIntent());
                assertEquals(expected,moneyModel(screen).operation.getValue().getString("id"));
                onView(withId(R.id.btnNew)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            }
            screen.recreate(); waitPhase(AuthRepository.Phase.READY);
            until(() -> sdkReady(screen,R.id.btnContinue));
            screen.onActivity(activity -> assertEquals(MainActivity.themeColor(new androidx.appcompat.view.ContextThemeWrapper(activity,
                    R.style.Theme_MoneBank_Customer),R.attr.mbTextPrimary),((android.widget.TextView)activity.findViewById(R.id.tvTransferIntent)).getCurrentTextColor()));
            captureMoneyScreen(screen,settled?"m5b-settled":"m5b-reopened-pending");
            JSONObject account=sdkAccount("m5b-checking-37");
            assertEquals(settled?900000:1000000,account.getLong("balanceVnd"));
            assertEquals(settled?0:100000,account.getLong("reservedVnd"));
            JSONObject history=sdkTransaction(expected);
            assertEquals(settled?"SUCCEEDED":"PENDING_EXTERNAL",history.getString("status"));
            assertEquals(settled?1:0,history.getJSONArray("entries").length());
            if (settled) {
                assertEquals("SUCCEEDED", bank("POST", "/operations/" + expected + "/confirm",
                        new JSONObject().put("otpCode", "000000")).getString("state"));
                assertEquals(900000, sdkAccount("m5b-checking-37").getLong("balanceVnd"));
                assertEquals(0, sdkAccount("m5b-checking-37").getLong("reservedVnd"));
            }
            onView(withId(R.id.btnContinue)).perform(scrollTo(),click());
            onView(withText(android.R.string.ok)).perform(click());
        }
    }

    @Test public void m5bApi33DraftRecreationAndExistingHistory() throws Exception {
        assumeTrue(enabled("m5bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation",Context.MODE_PRIVATE).edit().clear().commit();
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);externalDraftForm(screen);
            JSONObject op=moneyModel(screen).operation.getValue();
            assertEquals("AWAITING_AUTH",op.getString("state"));
            assertEquals(0,sdkAccount("m5b-checking-33").getLong("reservedVnd"));
            screen.recreate();waitPhase(AuthRepository.Phase.READY);until(() -> sdkReady(screen,R.id.btnContinue));
            assertEquals(op.getString("id"),moneyModel(screen).operation.getValue().getString("id"));
            String completed=arguments().getString("m5bHistoryId");assertNotNull(completed);
            JSONObject history=sdkTransaction(completed);
            assertEquals("SUCCEEDED",history.getString("status"));assertEquals(1,history.getJSONArray("entries").length());
            assertEquals(900000,sdkAccount("m5b-checking-37").getLong("balanceVnd"));
            captureMoneyScreen(screen,"m5b-api33-draft");
            onView(withId(R.id.btnContinue)).perform(scrollTo(),click());
            onView(withText(R.string.transfer_continue)).check(matches(isDisplayed()));
            onView(withText(R.string.review_go_back)).perform(click());
        }
    }

    @Test public void m5bSwitchBankInvalidatesLookupAndInternalDraft() throws Exception {
        assumeTrue(enabled("m5bEmulator"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation",Context.MODE_PRIVATE).edit().clear().commit();
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);externalTransferScreen(screen);
            until(() -> sdkReady(screen,R.id.btnReview));
            onView(withId(R.id.spinnerBank)).perform(scrollTo(),click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo("DEMOBANK (mô phỏng)")).perform(click());
            onView(withId(R.id.editRecipient)).perform(scrollTo(),replaceText("200000000001"),closeSoftKeyboard());
            onView(withId(R.id.btnLookup)).perform(scrollTo(),click());
            waitText(R.id.tvRecipient,context.getString(R.string.transfer_recipient_confirmed,"Khách DemoBank mô phỏng"));
            onView(withId(R.id.spinnerBank)).perform(scrollTo(),click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo("MONEBANK")).perform(click());
            onView(withId(R.id.tvRecipient)).check(matches(withText("")));
            onView(withId(R.id.editAmount)).perform(scrollTo(),replaceText("100000"),closeSoftKeyboard());
            onView(withId(R.id.btnReview)).perform(scrollTo(),click());
            assertFalse(moneyModel(screen).hasIntent());
            onView(withId(R.id.editRecipient)).perform(scrollTo(),replaceText("100000005599"),closeSoftKeyboard());
            onView(withId(R.id.btnLookup)).perform(scrollTo(),click());
            waitText(R.id.tvRecipient,context.getString(R.string.transfer_recipient_confirmed,"Trần Văn Minh"));
            onView(withId(R.id.btnReview)).perform(scrollTo(),click());
            until(() -> moneyModel(screen).operation.getValue()!=null);
            assertEquals("INTERNAL_TRANSFER",moneyModel(screen).operation.getValue().getString("kind"));
            assertEquals("AWAITING_AUTH",moneyModel(screen).operation.getValue().getString("state"));
            assertEquals(0,sdkAccount("m5b-checking-33").getLong("reservedVnd"));
        }
    }

    @Test public void m6MovieAuthorizePendingBrowserBack() throws Exception {
        assumeTrue(enabled("m6Emulator"));
        sessionSetup(new ApiClient(emulatorBackend())); signIn("customer"); waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation",Context.MODE_PRIVATE).edit().clear().commit();
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            boolean smart=enabled("m6SmartOtp");
            String secret=null;
            long counter=0;
            if(smart) ensureFixtureSmartOtp(screen);
            else {
                JSONObject enrollment=bank("POST","/security/totp/enroll",new JSONObject());
                secret=android.net.Uri.parse(enrollment.getString("otpauthUri")).getQueryParameter("secret");
                counter=System.currentTimeMillis()/30000;
                bank("POST","/security/totp/activate",new JSONObject().put("otpCode",fixtureTotp(secret,counter))
                        .put("enrollmentVersion",enrollment.getString("enrollmentVersion")));
            }
            screen.onActivity(activity -> ((androidx.navigation.fragment.NavHostFragment)activity.getSupportFragmentManager()
                    .findFragmentById(R.id.navHost)).getNavController().navigate(R.id.servicesFragment));
            until(() -> sdkReady(screen,R.id.chooseMovie));
            onView(withId(R.id.chooseMovie)).perform(scrollTo(),click());
            until(() -> sdkReady(screen,R.id.btnServiceDraft));
            onView(withId(R.id.spinnerServiceSource)).perform(scrollTo(),click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo("100000006037")).perform(click());
            onView(withId(R.id.spinnerServiceMethod)).perform(scrollTo(),click());
            androidx.test.espresso.Espresso.onData(org.hamcrest.Matchers.equalTo(text(R.string.service_vnpay_method))).perform(click());
            onView(withId(R.id.editServiceQuantity)).perform(scrollTo(),replaceText("1"),closeSoftKeyboard());
            onView(withId(R.id.btnServiceDraft)).perform(scrollTo(),click());
            until(() -> moneyModel(screen).operation.getValue()!=null && !Boolean.TRUE.equals(moneyModel(screen).busy.getValue()));
            JSONObject op=moneyModel(screen).operation.getValue();
            assertEquals("AWAITING_AUTH",op.getString("state"));
            assertEquals("VNPAY",op.getJSONObject("payload").getString("paymentMethod"));
            onView(withId(R.id.btnServiceReview)).perform(scrollTo(),click());
            onView(withText(R.string.transfer_continue)).perform(click());
            if(smart) until(() -> moneyModel(screen).usesSmartOtp());
            long next=Math.max(counter+1,System.currentTimeMillis()/30000);
            onView(withId(R.id.editOtp)).perform(scrollTo(),replaceText(smart?"031426":fixtureTotp(secret,next)),closeSoftKeyboard());
            onView(withId(R.id.btnConfirm)).perform(scrollTo(),click());
            if(smart) {
                until(() -> moneyModel(screen).smartOtpReady());
                assertEquals("AWAITING_AUTH",bank("GET","/operations/"+op.getString("id"),null).getString("state"));
                JSONObject beforeSend=sdkAccount("m6-checking-37");
                assertEquals(0,beforeSend.getLong("balanceVnd"));
                assertEquals(0,beforeSend.getLong("reservedVnd"));
                try {
                    bank("GET","/transactions/"+op.getString("id"),null);
                    org.junit.Assert.fail("Displaying Smart OTP must not authorize VNPay or create history");
                } catch(java.util.concurrent.ExecutionException expected) {
                    assertTrue(expected.getCause() instanceof ApiClient.Failure);
                    assertEquals(404,((ApiClient.Failure)expected.getCause()).status);
                }
                sendPreparedSmartOtp(screen);
            }
            until(() -> "PENDING_VNPAY".equals(moneyModel(screen).operation.getValue().optString("state")));
            if(smart) {
                assertEquals("PENDING_VNPAY",bank("POST","/operations/"+op.getString("id")+"/confirm",
                        new JSONObject().put("otpCode","000000")).getString("state"));
                assertEquals(0,sdkAccount("m6-checking-37").getLong("reservedVnd"));
            }
            onView(withId(R.id.editOtp)).check(matches(withEffectiveVisibility(Visibility.GONE)));
            onView(withId(R.id.tvVnpayProgress)).check(matches(withText(R.string.vnpay_pending_progress)));
            assertEquals(0,sdkAccount("m6-checking-37").getLong("balanceVnd"));
            assertEquals(0,sdkTransaction(op.getString("id")).getJSONArray("entries").length());
            assertTrue(context.getSharedPreferences("m6-fixture",Context.MODE_PRIVATE).edit().putString("operation",op.getString("id")).commit());
            captureMoneyScreen(screen,"m6-api37-pending");
            if(enabled("m6Browser")) {
                onView(withId(R.id.btnVnpayCheckout)).perform(scrollTo(),click());
                until(() -> {
                    android.view.accessibility.AccessibilityNodeInfo root=InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
                    return root!=null && root.getPackageName()!=null && root.getPackageName().toString().contains("chrome")
                            && !root.findAccessibilityNodeInfosByText("sandbox.vnpayment.vn").isEmpty();
                });
                m6ReturnToMainFromBrowser();
                waitPhase(AuthRepository.Phase.READY);
                until(() -> sdkReady(screen,R.id.btnVnpayCheckout));
                assertEquals("PENDING_VNPAY",bank("GET","/operations/"+op.getString("id"),null).getString("state"));
                captureMoneyScreen(screen,"m6-api37-browser-back-pending");
            }
        }
    }

    @Test public void m6RestorePendingOrVerifiedResult() throws Exception {
        assumeTrue(enabled("m6Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String expected=context.getSharedPreferences("m6-fixture",Context.MODE_PRIVATE).getString("operation","");
        assertFalse(expected.isEmpty());
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                moneyModel(screen).bind("test-customer");moneyModel(screen).poll();
                ((androidx.navigation.fragment.NavHostFragment)activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                        .getNavController().navigate(R.id.servicesFragment);
            });
            until(() -> moneyModel(screen).operation.getValue()!=null && !Boolean.TRUE.equals(moneyModel(screen).busy.getValue()));
            JSONObject op=moneyModel(screen).operation.getValue();assertEquals(expected,op.getString("id"));
            assertEquals(enabled("m6Settled")?"SUCCEEDED":"PENDING_VNPAY",op.getString("state"));
            if(enabled("m6Reconcile")) {
                assumeTrue(enabled("m6LiveSandbox") && !enabled("m6Settled"));
                String expectedError=arguments().getString("m6ReconcileExpected","");
                try {
                    assertEquals("PENDING_VNPAY",bank("POST","/orders/"+expected+"/reconcile",new JSONObject()).getString("state"));
                    assertEquals("Expected a specific reconciliation guard", "",expectedError);
                } catch(java.util.concurrent.ExecutionException error) {
                    assertTrue(error.getCause() instanceof ApiClient.Failure);
                    ApiClient.Failure failure=(ApiClient.Failure)error.getCause();
                    assertEquals(expectedError,failure.code);
                    assertEquals("VNPAY_QUERY_WAIT".equals(expectedError)?409:503,failure.status);
                }
                assertEquals("PENDING_VNPAY",bank("GET","/operations/"+expected,null).getString("state"));
            }
            assertEquals(0,sdkAccount("m6-checking-37").getLong("balanceVnd"));
            assertEquals(0,sdkTransaction(expected).getJSONArray("entries").length());
            until(() -> sdkReady(screen,R.id.btnServiceReview));
            captureMoneyScreen(screen,enabled("m6Settled")?"m6-api37-adapter-result":"m6-api37-reopened-pending");
            if(enabled("m6Settled")) {
                com.google.firebase.firestore.DocumentSnapshot history=Tasks.await(
                        FirebaseFirestore.getInstance(sessionApp)
                                .document("clientProfiles/test-customer/history/"+expected)
                                .get(com.google.firebase.firestore.Source.SERVER),30,TimeUnit.SECONDS);
                assertEquals("SUCCEEDED",history.getString("status"));
                onView(withId(R.id.btnServiceReview)).perform(scrollTo(),click());
                onView(withId(R.id.tvState)).check(matches(withText(com.example.monebank.model.MoneyOperation.stateLabel("SUCCEEDED"))));
                capture("m6-api37-verified-paid-result");
                onView(withText(android.R.string.ok)).perform(click());
            }
        }
    }

    @Test public void m6ForgedDeepLinkOnlyReadsPendingOrder() throws Exception {
        assumeTrue(enabled("m6Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String expected=context.getSharedPreferences("m6-fixture",Context.MODE_PRIVATE).getString("operation","");
        assertFalse(expected.isEmpty());
        android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("monebank://vnpay/return?vnp_ResponseCode=00&vnp_TransactionStatus=00&state=PAID"))
                .setPackage(context.getPackageName()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        assertNotNull(context.getPackageManager().resolveActivity(intent,0));
        main(() -> context.startActivity(intent));
        until(() -> {
            AtomicReference<Boolean> restored=new AtomicReference<>(false);
            main(() -> {
                for(android.app.Activity activity:androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                    if(!(activity instanceof MainActivity)) continue;
                    androidx.navigation.fragment.NavHostFragment host=(androidx.navigation.fragment.NavHostFragment)
                            ((MainActivity)activity).getSupportFragmentManager().findFragmentById(R.id.navHost);
                    JSONObject op=new androidx.lifecycle.ViewModelProvider((MainActivity)activity)
                            .get(com.example.monebank.viewmodel.TransactionViewModel.class).operation.getValue();
                    restored.set(host!=null && host.getNavController().getCurrentDestination()!=null
                            && host.getNavController().getCurrentDestination().getId()==R.id.servicesFragment
                            && op!=null && expected.equals(op.optString("id")) && "PENDING_VNPAY".equals(op.optString("state")));
                }
            });
            return restored.get();
        });
        assertEquals("PENDING_VNPAY",bank("GET","/operations/"+expected,null).getString("state"));
        assertEquals("PENDING_VNPAY",sdkTransaction(expected).getString("status"));
        assertEquals(0,sdkAccount("m6-checking-37").getLong("balanceVnd"));
        capture("m6-api37-forged-return-pending");
        onView(withId(R.id.btnServiceReview)).check(matches(withText(R.string.service_order_status)))
                .perform(scrollTo(), click());
        onView(withId(R.id.tvReason)).check(matches(withText(R.string.vnpay_pending_progress)));
        onView(withText(android.R.string.ok)).perform(click());
    }

    private void m6ReturnToMainFromBrowser() throws Exception {
    for(int back=0;back<4;back++) {
        InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand("input keyevent 4").close();
        AtomicReference<Boolean> resumed=new AtomicReference<>(false);
        for(int tick=0;tick<15 && !resumed.get();tick++) {
            Thread.sleep(200);
            main(() -> {
                for(android.app.Activity activity:androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                    if(activity instanceof MainActivity)resumed.set(true);
                }
            });
        }
        if(resumed.get())break;
    }
    }

    @Test public void m6ExistingPendingCheckoutBack() throws Exception {
        assumeTrue(enabled("m6LiveSandbox"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String expected=context.getSharedPreferences("m6-fixture",Context.MODE_PRIVATE).getString("operation","");
        assertFalse(expected.isEmpty());
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                moneyModel(screen).bind("test-customer");moneyModel(screen).poll();
                ((androidx.navigation.fragment.NavHostFragment)activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                        .getNavController().navigate(R.id.servicesFragment);
            });
            until(() -> sdkReady(screen,R.id.btnServiceCheckout));
            assertEquals(expected,moneyModel(screen).operation.getValue().optString("id"));
            onView(withId(R.id.btnServiceCheckout)).perform(scrollTo(),click());
            until(() -> {
                android.view.accessibility.AccessibilityNodeInfo root=InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
                return root!=null && root.getPackageName()!=null && root.getPackageName().toString().contains("chrome")
                        && !root.findAccessibilityNodeInfosByText("sandbox.vnpayment.vn").isEmpty();
            });
            m6ReturnToMainFromBrowser();
            waitPhase(AuthRepository.Phase.READY);until(() -> sdkReady(screen,R.id.btnServiceCheckout));
            assertEquals("PENDING_VNPAY",moneyModel(screen).operation.getValue().optString("state"));
            assertEquals("PENDING_VNPAY",bank("GET","/operations/"+expected,null).getString("state"));
            assertEquals(0,sdkAccount("m6-checking-37").getLong("balanceVnd"));
            captureMoneyScreen(screen,"m6-api37-live-browser-back-pending");
        }
    }

    private void m6BrowserSnapshot() throws Exception {
        android.view.accessibility.AccessibilityNodeInfo root=InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
        org.json.JSONArray rows=new org.json.JSONArray();
        java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> queue=new java.util.ArrayDeque<>();
        if(root!=null)queue.add(root);
        while(!queue.isEmpty() && rows.length()<500) {
            android.view.accessibility.AccessibilityNodeInfo node=queue.remove();
            android.graphics.Rect rect=new android.graphics.Rect();node.getBoundsInScreen(rect);
            String cls=String.valueOf(node.getClassName()),text=String.valueOf(node.getText());
            if(cls.contains("EditText"))text=String.valueOf(node.getHintText());
            if(text.startsWith("http") && text.contains("?"))text=text.substring(0,text.indexOf('?'));
            String id=node.getViewIdResourceName();
            if(id!=null && id.endsWith("/url_bar") && text.contains("?"))text=text.substring(0,text.indexOf('?'));
            rows.put(new JSONObject().put("text",text).put("id",id==null?"":id).put("class",cls)
                    .put("clickable",node.isClickable()).put("editable",node.isEditable())
                    .put("description",cls.contains("EditText")?"":String.valueOf(node.getContentDescription()))
                    .put("bounds",new org.json.JSONArray(new int[]{rect.left,rect.top,rect.right,rect.bottom})));
            for(int i=0;i<node.getChildCount();i++){android.view.accessibility.AccessibilityNodeInfo child=node.getChild(i);if(child!=null)queue.add(child);}
        }
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(context.getExternalFilesDir("session-qa"),"m6-browser-ui.json"))) {
            out.write(rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @Test public void m6LiveSandboxCheckoutAndReturnSameOrder() throws Exception {
        assumeTrue(enabled("m6LiveSandbox"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String expected=context.getSharedPreferences("m6-fixture",Context.MODE_PRIVATE).getString("operation","");
        assertFalse(expected.isEmpty());
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            screen.onActivity(activity -> {
                moneyModel(screen).bind("test-customer");moneyModel(screen).poll();
                ((androidx.navigation.fragment.NavHostFragment)activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                        .getNavController().navigate(R.id.servicesFragment);
            });
            boolean verifiedReturnOnly=enabled("m6VerifiedReturnOnly");
            until(() -> sdkReady(screen,verifiedReturnOnly?R.id.btnServiceReview:R.id.btnServiceCheckout));
            assertEquals(expected,moneyModel(screen).operation.getValue().optString("id"));
            assertEquals(verifiedReturnOnly?"SUCCEEDED":"PENDING_VNPAY",moneyModel(screen).operation.getValue().optString("state"));
            if(verifiedReturnOnly) {
                android.net.Uri uri=android.net.Uri.parse(arguments().getString("m6VerifiedReturnUrl",""));
                assertEquals("https",uri.getScheme());
                assertNotNull(uri.getHost());assertTrue(uri.getHost().endsWith(".trycloudflare.com"));
                assertEquals("/api/v1/vnpay/return",uri.getPath());
                assertNull(uri.getQuery());
                screen.onActivity(activity -> activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,uri)));
                until(() -> {
                    android.view.accessibility.AccessibilityNodeInfo root=InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
                    return root!=null && root.getPackageName()!=null && root.getPackageName().toString().contains("chrome");
                });
            } else onView(withId(R.id.btnServiceCheckout)).perform(scrollTo(),click());
            long deadline=android.os.SystemClock.elapsedRealtime()+900000;
            JSONObject result=null;
            do {
                m6BrowserSnapshot();
                // Main is paused during checkout; its guarded bank helper requires
                // READY. Observe the owner's existing read-only history projection.
                com.google.firebase.firestore.DocumentSnapshot history=Tasks.await(
                        FirebaseFirestore.getInstance(sessionApp)
                                .document("clientProfiles/test-customer/history/"+expected)
                                .get(com.google.firebase.firestore.Source.SERVER),30,TimeUnit.SECONDS);
                assertTrue(history.exists());
                result=new JSONObject(history.getData());
                if(!"PENDING_VNPAY".equals(result.optString("status")))break;
                Thread.sleep(1000);
            }while(android.os.SystemClock.elapsedRealtime()<deadline);
            assertNotNull(result);assertEquals("SUCCEEDED",result.optString("status"));
            long returnDeadline=android.os.SystemClock.elapsedRealtime()+300000;
            AtomicReference<Boolean> returned=new AtomicReference<>(false);
            do {
                m6BrowserSnapshot();
                main(() -> {
                    for(android.app.Activity activity:androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                        if(!(activity instanceof MainActivity) || repository.state().getValue().phase!=AuthRepository.Phase.READY)continue;
                        JSONObject current=new androidx.lifecycle.ViewModelProvider((MainActivity)activity)
                                .get(com.example.monebank.viewmodel.TransactionViewModel.class).operation.getValue();
                        if(current!=null && expected.equals(current.optString("id")) && "SUCCEEDED".equals(current.optString("state")))returned.set(true);
                    }
                });
                if(!returned.get())Thread.sleep(200);
            }while(!returned.get() && android.os.SystemClock.elapsedRealtime()<returnDeadline);
            assertTrue("Verified payment must return through guarded app session",returned.get());
            assertEquals(0,sdkAccount("m6-checking-37").getLong("balanceVnd"));
            assertEquals(0,sdkAccount("m6-checking-37").getLong("reservedVnd"));
            assertEquals("SUCCEEDED",sdkTransaction(expected).getString("status"));
            assertEquals(0,sdkTransaction(expected).getJSONArray("entries").length());
            onView(withId(R.id.btnServiceReview)).perform(scrollTo(),click());
            onView(withId(R.id.tvState)).check(matches(withText(com.example.monebank.model.MoneyOperation.stateLabel("SUCCEEDED"))));
            capture(verifiedReturnOnly?"m6-api37-verified-https-return-result":"m6-api37-live-sandbox-result");
            onView(withText(android.R.string.ok)).perform(click());
        }
    }

    @Test public void m6Api33DraftMethodAndRecreation() throws Exception {
        assumeTrue(enabled("m6Emulator"));
        sessionSetup(new ApiClient(emulatorBackend()));signIn("customer");waitPhase(AuthRepository.Phase.READY);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("money-operation",Context.MODE_PRIVATE).edit().clear().commit();
        try(ActivityScenario<MainActivity> screen=ActivityScenario.launch(MainActivity.class)) {
            waitPhase(AuthRepository.Phase.READY);
            JSONObject body=new JSONObject().put("kind","MOVIE_PURCHASE").put("sourceAccountId","m6-checking-33")
                    .put("catalogId","m6-33-movie-demo").put("quantity",1).put("paymentMethod","VNPAY");
            screen.onActivity(activity -> {
                moneyModel(screen).bind("test-customer");moneyModel(screen).draft(body);
                ((androidx.navigation.fragment.NavHostFragment)activity.getSupportFragmentManager().findFragmentById(R.id.navHost))
                        .getNavController().navigate(R.id.servicesFragment);
            });
            until(() -> sdkReady(screen,R.id.btnServiceReview));
            String id=moneyModel(screen).operation.getValue().getString("id");screen.recreate();
            until(() -> sdkReady(screen,R.id.btnServiceReview));
            assertEquals(id,moneyModel(screen).operation.getValue().getString("id"));
            assertEquals("AWAITING_AUTH",moneyModel(screen).operation.getValue().getString("state"));
            assertEquals(0,sdkAccount("m6-checking-33").getLong("balanceVnd"));
            captureMoneyScreen(screen,"m6-api33-draft-recreated");
        }
    }

    private static String fixtureTotp(String secret, long counter) throws Exception {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        int buffer = 0, bits = 0;
        for (char letter : secret.toCharArray()) {
            int value = alphabet.indexOf(letter); if (value < 0) continue;
            buffer = (buffer << 5) | value; bits += 5;
            if (bits >= 8) { bits -= 8; bytes.write((buffer >> bits) & 255); }
        }
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA1");
        mac.init(new javax.crypto.spec.SecretKeySpec(bytes.toByteArray(), "HmacSHA1"));
        byte[] hash = mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(counter).array());
        int offset = hash[19] & 15;
        int code = ((hash[offset] & 127) << 24) | ((hash[offset + 1] & 255) << 16)
                | ((hash[offset + 2] & 255) << 8) | (hash[offset + 3] & 255);
        return String.format(java.util.Locale.US, "%06d", code % 1000000);
    }

    private FirebaseApp sessionApp;
    private AuthRepository repository;
    private AuthRepository previousRepository;

    private void sessionSetup(ApiClient api) throws Exception {
        assumeTrue("Explicit isolated session tests", enabled("m1Emulator"));
        Tasks.await(new ApiClient(emulatorBackend()).request(null, "GET", "/health", null),
                15, TimeUnit.SECONDS);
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
        auth.useEmulator(arguments().getString("m1EmulatorHost", "10.0.2.2"), 9099);
        FirebaseFirestore.getInstance(sessionApp).useEmulator(arguments().getString("m1EmulatorHost", "10.0.2.2"), 8080);
        // Injection is confined to the instrumentation APK, with no runtime auth bypass.
        Field singleton = AuthRepository.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previousRepository = (AuthRepository) singleton.get(null);
        main(() -> repository = new AuthRepository(auth, api) {
            @Override
            public Task<UserProfile> loadSessionProfile(FirebaseUser user) {
                return api instanceof GateApi ? ((GateApi) api).load(user) : super.loadSessionProfile(user);
            }
        });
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
            onView(withText(R.string.phone_required)).check(matches(isDisplayed()));
            onView(withId(R.id.editEmail)).perform(replaceText("bad-email"));
            onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
            onView(withText(R.string.phone_invalid)).check(matches(isDisplayed()));
            onView(withId(R.id.editEmail)).perform(replaceText(phoneFor("customer")));
            onView(withId(R.id.btnLogin)).perform(scrollTo(), click());
            onView(withText(R.string.password_required)).check(matches(isDisplayed()));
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
            onView(withId(R.id.tvContent)).check(matches(withText(R.string.service_simulation)));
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
        // Firebase identity can persist, but every reopen must refresh and read the session view again.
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
            waitText(R.id.tvWelcome, "Nguyễn Minh An");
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
    public void sessionSdkOutageRetryAndDeniedUi() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        FirebaseFirestore db = FirebaseFirestore.getInstance(sessionApp);
        Tasks.await(db.disableNetwork(), 10, TimeUnit.SECONDS);
        try (ActivityScenario<LoginActivity> screen = ActivityScenario.launch(LoginActivity.class)) {
            uiLogin("customer", "emulator-only-fixture-123!");
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            onView(withText(R.string.connection_failed)).check(matches(isDisplayed()));
            assertNull(snapshot().profile);
            assertNull(FirebaseAuth.getInstance(sessionApp).getCurrentUser());
            Tasks.await(db.enableNetwork(), 10, TimeUnit.SECONDS);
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
    public void sessionServerWrittenViewEnforcesSdkRules() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        FirebaseFirestore db = FirebaseFirestore.getInstance(sessionApp);
        com.google.firebase.firestore.DocumentSnapshot view = Tasks.await(
                db.document("clientProfiles/test-customer").get(com.google.firebase.firestore.Source.SERVER),
                15, TimeUnit.SECONDS);
        assertEquals(12, view.getData().size());
        assertFalse(view.contains("identityNumber"));
        assertFalse(view.getMetadata().isFromCache());
        for (Task<?> denied : new Task<?>[]{
                db.document("clientProfiles/test-officer").get(com.google.firebase.firestore.Source.SERVER),
                db.document("users/test-customer").get(com.google.firebase.firestore.Source.SERVER),
                db.document("clientProfiles/test-customer").update("role", "OFFICER")
        }) {
            try {
                Tasks.await(denied, 15, TimeUnit.SECONDS);
                org.junit.Assert.fail("Rules must deny this client request");
            } catch (java.util.concurrent.ExecutionException error) {
                assertTrue(error.getCause() instanceof FirebaseFirestoreException);
                assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED,
                        ((FirebaseFirestoreException) error.getCause()).getCode());
            }
        }
    }

    @Test
    public void sessionServerReadRejectsCachedLockedMissingAndChangedRole() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()) {
            @Override
            public Task<UserProfile> me(String token) {
                throw new AssertionError("Session READY must not call /me");
            }
        });
        signIn("customer");
        waitPhase(AuthRepository.Phase.READY);
        FirebaseFirestore db = FirebaseFirestore.getInstance(sessionApp);
        String base = "http://" + arguments().getString("m1EmulatorHost", "10.0.2.2") + ":8080/v1/projects/demo-monebank-test/databases/(default)/documents/";
        HttpURLConnection get = request(base + "clientProfiles/test-customer", "GET", "owner");
        JSONObject original;
        try {
            assertEquals(200, get.getResponseCode());
            original = new JSONObject(read(get.getInputStream()));
        } finally {
            get.disconnect();
        }
        try {
            Tasks.await(db.disableNetwork(), 10, TimeUnit.SECONDS);
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.RETRY);
            assertNull(snapshot().profile);
            Tasks.await(db.enableNetwork(), 10, TimeUnit.SECONDS);
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.READY);
            emulatorDocument("users/test-customer?updateMask.fieldPaths=status", "PATCH",
                    new JSONObject("{\"fields\":{\"status\":{\"stringValue\":\"LOCKED\"}}}"));
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.DENIED);
            assertNull(snapshot().profile);
            emulatorDocument("users/test-customer?updateMask.fieldPaths=status", "PATCH",
                    new JSONObject("{\"fields\":{\"status\":{\"stringValue\":\"ACTIVE\"}}}"));
            emulatorDocument("clientProfiles/test-customer", "DELETE", null);
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.DENIED);
            emulatorDocument("clientProfiles/test-customer", "PATCH", original);
            emulatorDocument("users/test-customer?updateMask.fieldPaths=role", "PATCH",
                    new JSONObject("{\"fields\":{\"role\":{\"stringValue\":\"OFFICER\"}}}"));
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.DENIED); // stale CUSTOMER view cannot grant a role.
            emulatorDocument("clientProfiles/test-customer?updateMask.fieldPaths=role", "PATCH",
                    new JSONObject("{\"fields\":{\"role\":{\"stringValue\":\"OFFICER\"}}}"));
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.READY);
            assertEquals("OFFICER", snapshot().profile.role);
            assertEquals("test-customer", snapshot().profile.uid);
        } finally {
            Tasks.await(db.enableNetwork(), 10, TimeUnit.SECONDS);
            emulatorDocument("users/test-customer?updateMask.fieldPaths=status&updateMask.fieldPaths=role", "PATCH",
                    new JSONObject("{\"fields\":{\"status\":{\"stringValue\":\"ACTIVE\"},\"role\":{\"stringValue\":\"CUSTOMER\"}}}"));
            emulatorDocument("clientProfiles/test-customer", "PATCH", original);
        }
    }

    @Test
    public void sessionBackgroundInvalidatesPendingGeneration() throws Exception {
        GateApi gate = new GateApi();
        sessionSetup(gate);
        signIn("customer");
        gate.awaitCount(1);
        main(() -> repository.background());
        assertNull(snapshot().profile);
        main(() -> gate.succeed(0, "test-customer", "CUSTOMER"));
        assertEquals(AuthRepository.Phase.RETRY, snapshot().phase);
        main(() -> repository.resume());
        gate.awaitCount(2);
        main(() -> gate.succeed(1, "test-customer", "CUSTOMER"));
        waitPhase(AuthRepository.Phase.READY);
        main(() -> repository.background());
        assertNull(snapshot().profile);
        main(() -> repository.resume());
        gate.awaitCount(3);
        main(() -> gate.succeed(2, "test-customer", "CUSTOMER"));
        waitPhase(AuthRepository.Phase.READY);
    }

    @Test
    public void sessionForegroundRefreshRejectsDisabledIdentity() throws Exception {
        sessionSetup(new ApiClient(emulatorBackend()));
        signIn("officer");
        waitPhase(AuthRepository.Phase.READY);
        FirebaseUser user = FirebaseAuth.getInstance(sessionApp).getCurrentUser();
        long authTime = Tasks.await(user.getIdToken(false), 10, TimeUnit.SECONDS).getAuthTimestamp();
        Thread.sleep(1100);
        main(() -> repository.background());
        main(() -> repository.resume());
        waitPhase(AuthRepository.Phase.READY);
        assertEquals(authTime, Tasks.await(user.getIdToken(false), 10, TimeUnit.SECONDS).getAuthTimestamp());
        try {
            emulatorAuthDisabled("test-officer", true);
            main(() -> repository.background());
            main(() -> repository.resume());
            waitPhase(AuthRepository.Phase.SIGNED_OUT);
            assertNull(snapshot().profile);
            assertNull(FirebaseAuth.getInstance(sessionApp).getCurrentUser());
        } finally {
            emulatorAuthDisabled("test-officer", false);
        }
    }

    private void emulatorAuthDisabled(String uid, boolean disabled) throws Exception {
        assertEquals("demo-monebank-test", sessionApp.getOptions().getProjectId());
        HttpURLConnection call = request(
                "http://" + arguments().getString("m1EmulatorHost", "10.0.2.2") + ":9099/identitytoolkit.googleapis.com/v1/projects/demo-monebank-test/accounts:update",
                "POST", "owner"
        );
        try {
            call.setDoOutput(true);
            call.setRequestProperty("Content-Type", "application/json");
            try (java.io.OutputStream output = call.getOutputStream()) {
                output.write(new JSONObject().put("localId", uid).put("disableUser", disabled)
                        .toString().getBytes(StandardCharsets.UTF_8));
            }
            assertEquals(200, call.getResponseCode());
        } finally {
            call.disconnect();
        }
    }

    private void emulatorDocument(String path, String method, JSONObject body) throws Exception {
        assertEquals("demo-monebank-test", sessionApp.getOptions().getProjectId());
        HttpURLConnection call = request(
                "http://" + arguments().getString("m1EmulatorHost", "10.0.2.2") + ":8080/v1/projects/demo-monebank-test/databases/(default)/documents/" + path,
                method, "owner"
        );
        try {
            if (body != null) {
                call.setDoOutput(true);
                call.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream output = call.getOutputStream()) {
                    output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            assertEquals(200, call.getResponseCode());
        } finally {
            call.disconnect();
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

    private void uiLogin(String label, String password) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        AtomicReference<String> focusState = new AtomicReference<>("no resumed activity");
        try {
            until(() -> {
                AtomicReference<Boolean> focused = new AtomicReference<>(false);
                main(() -> {
                    for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
                        focusState.set(activity.getClass().getSimpleName() + ":window=" +
                                activity.hasWindowFocus() + ":decor=" +
                                activity.getWindow().getDecorView().hasWindowFocus() + ":finishing=" +
                                activity.isFinishing());
                        if (activity instanceof LoginActivity &&
                                activity.getWindow().getDecorView().hasWindowFocus()) focused.set(true);
                    }
                });
                return focused.get();
            });
        } catch (AssertionError error) {
            capture("login-focus-timeout");
            throw new AssertionError("Login focus unavailable: " + focusState.get(), error);
        }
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
        // Let lifecycle navigation and SDK verification on MainActivity settle before assertions.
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
                    java.util.Collection<android.app.Activity> active = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
                            .getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED);
                    if (active.isEmpty()) return; // Preserve the original failure when no Activity is resumed.
                    android.app.Activity activity = active.iterator().next();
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

        synchronized Task<UserProfile> load(FirebaseUser user) {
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
            FirebaseFirestoreException.Code code = status == 401 ?
                    FirebaseFirestoreException.Code.UNAUTHENTICATED : status == 403 ?
                    FirebaseFirestoreException.Code.PERMISSION_DENIED : FirebaseFirestoreException.Code.UNAVAILABLE;
            requests.get(index).setException(new FirebaseFirestoreException("Injected SDK failure", code));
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
            auth.useEmulator(arguments().getString("m1EmulatorHost", "10.0.2.2"), 9099);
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
