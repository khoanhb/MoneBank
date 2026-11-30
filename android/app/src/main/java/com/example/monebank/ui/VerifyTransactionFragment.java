package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.example.monebank.R;
import com.example.monebank.common.MoneyFormatter;
import com.example.monebank.databinding.FragmentVerifyTransactionBinding;
import com.example.monebank.databinding.DialogOperationResultBinding;
import com.example.monebank.model.MoneyOperation;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.TransactionViewModel;

import org.json.JSONObject;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Shared review/verify/result for the operation contract, independent of transfer form.
 */
public final class VerifyTransactionFragment extends Fragment {
    private FragmentVerifyTransactionBinding binding;
    private TransactionViewModel model;
    private android.app.Dialog resultDialog;
    private com.example.monebank.viewmodel.KycViewModel photos;
    private String proofId, proofOperation;
    private long proofExpiry;
    private FaceScan scan;
    private String scanAttemptedFor;
    private final android.os.Handler otpClock = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable otpTick = new Runnable() {
        @Override public void run() {
            if (binding == null || model.smartOtpCode.getValue() == null) return;
            if (!model.smartOtpReady() && !Boolean.TRUE.equals(model.busy.getValue())) {
                model.clearSmartOtp();
                binding.tvResult.setText(R.string.smart_otp_display_expired);
                return;
            }
            render(); otpClock.postDelayed(this, 1000);
        }
    };
    private final androidx.activity.result.ActivityResultLauncher<String> permission = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), allowed -> {
                if (allowed) captureProof();
                else { photos.error.setValue("CAMERA_DENIED"); render(); }
            });

    private boolean awaitingAuth(JSONObject op) {
        if (op == null || !"AWAITING_AUTH".equals(op.optString("state"))) return false;
        try { return OffsetDateTime.parse(op.getString("expiresAt")).toInstant().toEpochMilli() > System.currentTimeMillis(); }
        catch (Exception invalid) { return false; }
    }

    private void startScan() {
        if (!awaitingAuth(model.operation.getValue())) { render(); return; }
        photos.error.setValue("");
        if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) captureProof();
        else permission.launch(android.Manifest.permission.CAMERA);
    }

    private void captureProof() {
        if (binding == null || scan != null) return;
        JSONObject op = model.operation.getValue();
        if (!awaitingAuth(op)) return;
        String id = op.optString("id");
        scan = new FaceScan(this, id,
                () -> binding != null && isResumed() && awaitingAuth(model.operation.getValue())
                        && id.equals(model.operation.getValue().optString("id")),
                photo -> photos.transactionSelfie(photo),
                message -> { if (binding != null) binding.tvResult.setText(message); },
                () -> scan = null);
        scan.open();
    }

    private void submitProof() {
        JSONObject op = model.operation.getValue();
        if (!awaitingAuth(op)) { render(); return; }
        String id = op.optString("id");
        photos.proof(id, data -> {
            JSONObject current = model.operation.getValue();
            if (binding == null || current == null || !id.equals(current.optString("id"))) return;
            proofId = data.optString("proofId"); proofOperation = id;
            try { proofExpiry = OffsetDateTime.parse(data.optString("expiresAt")).toInstant().toEpochMilli(); }
            catch (RuntimeException invalid) { proofExpiry = 0; }
            render();
        });
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {
        binding = FragmentVerifyTransactionBinding.inflate(
                com.example.monebank.MainActivity.screenInflater(
                        this,
                        inflater
                ),
                container,
                false
        );
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle state) {
        model = new ViewModelProvider(requireActivity()).get(TransactionViewModel.class);
        photos = new ViewModelProvider(this).get(com.example.monebank.viewmodel.KycViewModel.class);
        binding.btnSelfie.setOnClickListener(v -> startScan());
        photos.previews.observe(getViewLifecycleOwner(), images -> {
            render();
            JSONObject current = model.operation.getValue();
            if (images[1] != null && current != null && current.optBoolean("requiresBiometric")
                    && "AWAITING_AUTH".equals(current.optString("state"))
                    && !Boolean.TRUE.equals(photos.busy.getValue())) {
                if (scan != null) scan.dialog.dismiss();
                submitProof();
            }
        });
        photos.reading.observe(getViewLifecycleOwner(), reading -> render());
        photos.busy.observe(getViewLifecycleOwner(), busy -> render());
        photos.error.observe(getViewLifecycleOwner(), error -> render());
        binding.btnConfirm.setOnClickListener(
                v -> {
                    render();
                    if (!binding.btnConfirm.isEnabled()) return;
                    String otp = binding.editOtp.getText().toString();
                    binding.editOtp.setText("");
                    if (!otp.matches("[0-9]{6}")) {
                        binding.editOtp.setError(getString(model.usesSmartOtp()
                                ? R.string.smart_otp_pin : R.string.transfer_otp));
                        return;
                    }
                    model.confirm(otp, proofId);
                }
        );
        binding.editOtp.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        binding.btnSendSmartOtp.setOnClickListener(v -> { render(); model.sendSmartOtp(); });
        binding.btnSmartOtpBack.setOnClickListener(v -> model.clearSmartOtp());
        model.smartOtpCode.observe(getViewLifecycleOwner(), code -> {
            binding.tvSmartOtpCode.setText(code == null ? "" : code);
            otpClock.removeCallbacks(otpTick);
            if (code != null) otpClock.postDelayed(otpTick, 1000);
            render();
        });
        binding.btnPoll.setOnClickListener(v -> model.poll());
        com.example.monebank.viewmodel.ServiceViewModel services = new ViewModelProvider(this).get(com.example.monebank.viewmodel.ServiceViewModel.class);
        binding.btnVnpayCheckout.setOnClickListener(v -> {
            JSONObject op = model.operation.getValue();
            if (op != null) services.checkout(op.optString("id"), url -> {
                if (!isAdded() || binding == null) return;
                try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))); }
                catch (android.content.ActivityNotFoundException unavailable) { binding.tvResult.setText("Chưa có trình duyệt. Giữ đơn và tra lại."); }
            });
        });
        services.message.observe(getViewLifecycleOwner(), value -> { if (!value.isEmpty()) binding.tvResult.setText(value); });
        model.busy.observe(getViewLifecycleOwner(), busy -> render());
        model.smartOtpMode.observe(getViewLifecycleOwner(), mode -> render());
        model.message.observe(
                getViewLifecycleOwner(),
                message -> showOperationMessage(message)
        );
        model.operation.observe(
                getViewLifecycleOwner(),
                op -> {
                    render();
                    if (op != null && new MoneyOperation(op).terminal() && resultDialog == null)
                        resultDialog = showResult(this, op);
                }
        );
        AuthRepository.getInstance().state().observe(
                getViewLifecycleOwner(),
                session -> {
                    boolean ready = session.phase == AuthRepository.Phase.READY &&
                            session.profile != null && "CUSTOMER".equals(
                            session.profile.role
                    );
                    binding.getRoot().setVisibility(ready ? View.VISIBLE : View.GONE);
                    if (ready) {
                        model.bind(session.profile.uid);
                        model.refreshSmartOtp();
                        model.poll();
                    } else {
                        if (scan != null) scan.dialog.dismiss();
                        binding.editOtp.setText("");
                        proofId = null; proofOperation = null; proofExpiry = 0;
                        if (resultDialog != null) resultDialog.dismiss();
                        resultDialog = null;
                    }
                }
        );
    }

    private void render() {
        if (binding == null) return;
        JSONObject op = model.operation.getValue();
        boolean ready = awaitingAuth(op);
        boolean vnpayPending = op != null && "PENDING_VNPAY".equals(op.optString("state"));
        binding.tvVnpayProgress.setVisibility(vnpayPending ? View.VISIBLE : View.GONE);
        binding.btnVnpayCheckout.setVisibility(vnpayPending ? View.VISIBLE : View.GONE);

        boolean smartOtp = model.usesSmartOtp();
        binding.editOtp.setHint(smartOtp ? R.string.smart_otp_pin : R.string.transfer_otp);
        binding.tvOtpHelp.setText(smartOtp ? R.string.smart_otp_confirm_hint : R.string.transfer_otp_help);

        boolean high = ready && op.optBoolean("requiresBiometric");
        if (op == null || !op.optString("id").equals(proofOperation) || System.currentTimeMillis() >= proofExpiry) proofId = null;
        boolean photoBusy = Boolean.TRUE.equals(photos.busy.getValue()) || Boolean.TRUE.equals(photos.reading.getValue());
        boolean faceStep = high && proofId == null;
        if ((!ready || faceStep) && model.smartOtpCode.getValue() != null) model.clearSmartOtp();
        boolean otpStep = ready && smartOtp && !faceStep && model.smartOtpCode.getValue() != null;
        boolean pinStep = ready && !faceStep && !otpStep;
        binding.smartOtpPanel.setVisibility(otpStep ? View.VISIBLE : View.GONE);
        binding.btnSendSmartOtp.setVisibility(otpStep ? View.VISIBLE : View.GONE);
        binding.btnSendSmartOtp.setEnabled(model.smartOtpReady() && !Boolean.TRUE.equals(model.busy.getValue()));
        binding.btnSmartOtpBack.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()));
        binding.tvSmartOtpExpiry.setText(Boolean.TRUE.equals(model.busy.getValue()) ? getString(R.string.smart_otp_sending)
                : getString(R.string.smart_otp_display_expiry, model.smartOtpSecondsRemaining()));
        if (scan != null && (!faceStep || !scan.operationId.equals(op.optString("id")))) scan.dialog.dismiss();
        binding.tvStep.setText(faceStep ? R.string.verify_step_face : R.string.verify_step_pin);
        if (otpStep) binding.tvStep.setText(R.string.smart_otp_display_heading);
        binding.tvStep.setVisibility(ready ? View.VISIBLE : View.GONE);
        binding.tvOtpHelp.setVisibility(pinStep ? View.VISIBLE : View.GONE);
        binding.editOtp.setVisibility(pinStep ? View.VISIBLE : View.GONE);
        binding.editOtp.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()));
        binding.btnConfirm.setVisibility(pinStep ? View.VISIBLE : View.GONE);
        if (!pinStep) binding.editOtp.setText("");
        binding.btnSelfie.setVisibility(faceStep ? View.VISIBLE : View.GONE);
        if (faceStep && !op.optString("id").equals(scanAttemptedFor)) {
            String id = op.optString("id");
            binding.getRoot().post(() -> {
                JSONObject current = model.operation.getValue();
                if (binding != null && isResumed() && current != null
                        && id.equals(current.optString("id")) && awaitingAuth(current)
                        && !id.equals(scanAttemptedFor)) {
                    scanAttemptedFor = id;
                    startScan();
                }
            });
        }
        binding.btnSelfie.setEnabled(!photoBusy);

        binding.btnConfirm.setEnabled(
                ready && !Boolean.TRUE.equals(model.busy.getValue()) && !photoBusy && (!high || proofId != null)
        );
        binding.btnPoll.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()) && !otpStep);
        JSONObject payload = op == null ? null : op.optJSONObject("payload");
        binding.tvVerifyAmount.setText(payload == null ? "" : MoneyFormatter.vnd(payload.optLong("amountVnd")));
        binding.tvSnapshot.setText(payload == null ? "" : details(op, payload));
        if (op != null) {
            String kind = payload == null ? "" : payload.optString("kind");
            binding.btnConfirm.setText(smartOtp ? R.string.smart_otp_generate : confirmLabel(kind));
            if (vnpayPending) showOperationMessage(model.message.getValue());
            if (high && proofId == null && (photos.error.getValue() == null || photos.error.getValue().isEmpty())) binding.tvResult.setText(
                    MoneyOperation.problem(
                            "BIOMETRIC_PROOF_REQUIRED"
                    )
            );
        }
        if (!ready || (photos.error.getValue() != null && !photos.error.getValue().isEmpty()))
            showOperationMessage(model.message.getValue());
    }

    private void showOperationMessage(String message) {
        if (binding == null) return;
        JSONObject op = model.operation.getValue();
        if (op != null && "AWAITING_AUTH".equals(op.optString("state")) && !awaitingAuth(op)) {
            binding.tvResult.setText(R.string.verify_operation_expired);
            return;
        }
        String error = photos == null ? null : photos.error.getValue();
        if (error != null && !error.isEmpty()) {
            switch (error) {
                case "KYC_OPERATION_NOT_ELIGIBLE":
                    binding.tvResult.setText(R.string.verify_operation_expired); break;
                case "NETWORK":
                case "DEPENDENCY_UNAVAILABLE_RETRY_SAME_REQUEST":
                    binding.tvResult.setText(R.string.verify_proof_network); break;
                case "KYC_APPROVAL_REQUIRED":
                    binding.tvResult.setText(R.string.verify_kyc_required); break;
                case "KYC_FACE_MISMATCH":
                    binding.tvResult.setText(R.string.verify_face_mismatch); break;
                default: binding.tvResult.setText(KycFragment.errorMessage(error));
            }
            return;
        }
        boolean shownInProgress = binding.tvVnpayProgress.getVisibility() == View.VISIBLE
                && MoneyOperation.stateLabel("PENDING_VNPAY").equals(message);
        binding.tvResult.setText(shownInProgress ? "" : message);
    }

    private static int confirmLabel(String kind) {
        switch (kind) {
            case "CASH_DEPOSIT": return R.string.verify_cash_deposit;
            case "CASH_WITHDRAW": return R.string.verify_cash_withdraw;
            case "SAVINGS_OPEN": return R.string.verify_savings_open;
            case "SAVINGS_CLOSE": return R.string.verify_savings_close;
            case "BILL_PAYMENT": return R.string.verify_bill_payment;
            case "PHONE_TOPUP": return R.string.verify_phone_topup;
            case "MOVIE_PURCHASE": return R.string.verify_movie_purchase;
            case "INTERNAL_TRANSFER":
            case "EXTERNAL_TRANSFER": return R.string.transfer_confirm;
            default: return R.string.verify_confirm;
        }
    }

    public static String localTime(String raw) {
        try {
            return OffsetDateTime
                    .parse(raw)
                    .atZoneSameInstant(ZoneId.of("Asia/Ho_Chi_Minh"))
                    .format(
                            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
                    );
        } catch (RuntimeException ignored) {
            return raw;
        }
    }

    public static String summary(JSONObject op) {
        JSONObject p = op.optJSONObject("payload");
        if (p == null) return "";
        return MoneyFormatter.vnd(p.optLong("amountVnd")) + "\n" + details(op, p)
                + ("AWAITING_AUTH".equals(op.optString("state")) ? "" : "\n" + MoneyOperation.stateLabel(op.optString("state")));
    }

    private static String details(JSONObject op, JSONObject p) {
        return op.optString(
                "sourceAccountNumber"
        ) + " → " + p.optString("targetAccountNumber") + "\n" + op.optString(
                "recipientName"
        ) + "\n" + com.example.monebank.model.BankAccount.quoteDescription(op) + "\n"
                + ("DEMOBANK".equals(p.optString("targetBank")) ? "DemoBank mô phỏng" : "MoneBank")
                + " · Phí mô phỏng 0 ₫"
                + (p.optString("memo").isEmpty() ? "" : "\n" + p.optString("memo"))
                + ("AWAITING_AUTH".equals(op.optString("state")) ? "\n" + localTime(op.optString("expiresAt")) : "");
    }

    private static void row(
            Fragment fragment,
            LinearLayout parent,
            String label,
            String value,
            boolean large
    ) {
        if (value.trim().isEmpty()) return;
        TextView heading = new TextView(parent.getContext());
        heading.setText(label);
        heading.setTextAppearance(R.style.Text_MoneBank_Label);
        parent.addView(heading);
        TextView text = new TextView(parent.getContext());
        text.setText(value);
        text.setTextAppearance(large ? R.style.Text_MoneBank_Amount : R.style.Text_MoneBank_Body);
        text.setPadding(0, 0, 0, fragment.getResources().getDimensionPixelSize(R.dimen.space_16));
        parent.addView(text);
    }

    public static void showReview(Fragment fragment, JSONObject op, Runnable confirm) {
        View view = LayoutInflater
                .from(com.example.monebank.MainActivity.screenContext(fragment))
                .inflate(
                        R.layout.dialog_review_operation,
                        null
                );
        LinearLayout rows = (LinearLayout) ((ScrollView) view).getChildAt(0);
        // The shared template also renders customer reviews; each instance binds only its own fields.
        rows.removeAllViews();
        JSONObject p = op.optJSONObject("payload");
        if (p == null) return;
        row(
                fragment,
                rows,
                fragment.getString(R.string.transfer_amount),
                MoneyFormatter.vnd(p.optLong("amountVnd")),
                true
        );
        row(
                fragment,
                rows,
                fragment.getString(R.string.transfer_source),
                op.optString("sourceAccountNumber"),
                false
        );
        String bank = p.optString("targetBank");
        String target = p.optString("targetAccountNumber");
        if (!target.trim().isEmpty()) {
            String bankLabel = fragment.getString("DEMOBANK".equals(bank) ?
                    R.string.review_demobank : R.string.app_name);
            if (!bank.trim().isEmpty()) target = bankLabel + " · " + target;
            String recipient = op.optString("recipientName");
            row(fragment, rows, fragment.getString(R.string.transfer_recipient),
                    recipient.trim().isEmpty() ? target : recipient + "\n" + target, false);
        }
        row(fragment, rows, fragment.getString(R.string.product_heading),
                com.example.monebank.model.BankAccount.quoteDescription(op), false);
        row(fragment, rows, fragment.getString(R.string.review_simulated_fee),
                MoneyFormatter.vnd(op.optLong("feeVnd")), false);
        if ("DEMOBANK".equals(bank)) {
            row(fragment, rows, fragment.getString(R.string.review_demobank),
                    fragment.getString(R.string.review_demobank_hold), false);
        }
        row(fragment, rows, fragment.getString(R.string.review_note), p.optString("memo"), false);
        row(
                fragment,
                rows,
                fragment.getString(R.string.transfer_deadline, ""),
                localTime(op.optString("expiresAt")),
                false
        );
        row(
                fragment,
                rows,
                fragment.getString(R.string.transfer_support, ""),
                op.optString("id"),
                false
        );
        TextView next = new TextView(rows.getContext());
        next.setTextAppearance(R.style.Text_MoneBank_Body);
        int padding = fragment.getResources().getDimensionPixelSize(R.dimen.space_12);
        next.setPadding(padding, padding, padding, padding);
        next.setBackgroundColor(com.example.monebank.MainActivity.themeColor(rows.getContext(), R.attr.mbSurfaceSoft));
        next.setText(op.optBoolean("requiresBiometric") ? R.string.review_next_auto_face : R.string.review_next_pin);
        rows.addView(next);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(rows.getContext())
                .setTitle(R.string.transfer_review)
                .setView(view)
                .setNegativeButton(R.string.review_go_back, null)
                .setPositiveButton(R.string.transfer_continue, (finished, which) -> confirm.run())
                .show();
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            int width = Math.min(view.getResources().getDisplayMetrics().widthPixels,
                    view.getResources().getDimensionPixelSize(R.dimen.page_max_width));
            window.setLayout(width, fragment.getResources().getConfiguration().screenWidthDp < 600 ?
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT : android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    public static android.app.Dialog showResult(Fragment fragment, JSONObject op) {
        DialogOperationResultBinding result = DialogOperationResultBinding.inflate(
                LayoutInflater.from(
                        com.example.monebank.MainActivity.screenContext(fragment)
                )
        );
        String state = op.optString("state");
        result.tvState.setText(MoneyOperation.stateLabel(state));
        boolean completed = "SUCCEEDED".equals(state);
        boolean rejected = "REJECTED".equals(state) || "PAYMENT_FAILED".equals(state);
        android.content.Context context = result.getRoot().getContext();
        result.statusIcon.setText(completed ? "✓" : rejected ? "!" : "…");
        result.statusIcon.setTextColor(com.example.monebank.MainActivity.themeColor(context,
                completed ? R.attr.mbSuccess : rejected ? R.attr.mbError : R.attr.mbPending));
        android.graphics.drawable.GradientDrawable statusSurface = new android.graphics.drawable.GradientDrawable();
        statusSurface.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        statusSurface.setColor(com.example.monebank.MainActivity.themeColor(context,
                completed ? R.attr.mbSuccessSurface : rejected ? R.attr.mbErrorSurface : R.attr.mbPendingSurface));
        result.statusIcon.setBackground(statusSurface);
        JSONObject p = op.optJSONObject("payload");
        result.tvAmount.setText(p == null ? "" : MoneyFormatter.vnd(p.optLong("amountVnd")));
        result.tvReference.setText(
                fragment.getString(
                        R.string.history_reference,
                        op.optString("transactionId", op.optString("id"))
                )
        );
        boolean vnpay = p != null && "VNPAY".equals(p.optString("paymentMethod"));
        result.tvReason.setText(
                "PENDING_VNPAY".equals(state) ? fragment.getString(R.string.vnpay_pending_progress) :
                "PAID_REVIEW".equals(state) ? fragment.getString(R.string.vnpay_ticket_review) :
                completed && vnpay ? fragment.getString(R.string.vnpay_paid_ticket) :
                "PENDING_EXTERNAL".equals(op.optString("state")) ? "Chưa chốt kết quả. Tiền đang được giữ; tra lại cùng yêu cầu. Không tự hoàn khi timeout." :
                "SUCCEEDED".equals(op.optString("state")) ?
                        fragment.getString(R.string.transfer_demo) : MoneyOperation.problem(
                        op.optString("reason")
                )
        );
        return new MaterialAlertDialogBuilder(
                com.example.monebank.MainActivity.screenContext(
                        fragment
                )
        ).setView(result.getRoot()).setPositiveButton(
                android.R.string.ok,
                null
        ).show();
    }

    @Override public void onResume() {
        super.onResume();
        if (model != null) render();
    }

    @Override public void onStop() {
        otpClock.removeCallbacks(otpTick);
        if (model != null) model.clearSmartOtp();
        if (scan != null) scan.dialog.dismiss();
        if (binding != null) { binding.editOtp.setText(""); binding.tvSmartOtpCode.setText(""); }
        super.onStop();
    }

    /** Camera detection selects a frame; identity matching remains exclusively server-side. */
    static final class FaceScan {
        int hintText = R.string.verify_scan_hint;
        final String operationId;
        final Fragment host;
        final java.util.function.BooleanSupplier allowed;
        final java.util.function.Consumer<byte[]> captured;
        final java.util.function.Consumer<Integer> problem;
        final Runnable dismissed;
        final android.app.Dialog dialog;
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        final com.google.mlkit.vision.face.FaceDetector detector = com.google.mlkit.vision.face.FaceDetection.getClient(
                new com.google.mlkit.vision.face.FaceDetectorOptions.Builder().enableTracking().build());
        final androidx.camera.view.PreviewView surface;
        final TextView hint;
        androidx.camera.lifecycle.ProcessCameraProvider provider;
        androidx.camera.core.Preview preview;
        androidx.camera.core.ImageAnalysis analysis;
        volatile boolean closed;
        long stable = -1;
        Integer tracking;
        final Runnable timeout;
        FaceScan(Fragment host, String id, java.util.function.BooleanSupplier allowed,
                 java.util.function.Consumer<byte[]> captured, java.util.function.Consumer<Integer> problem,
                 Runnable dismissed) {
            this.host = host; operationId = id; this.allowed = allowed;
            this.captured = captured; this.problem = problem; this.dismissed = dismissed;
            dialog = new android.app.Dialog(com.example.monebank.MainActivity.screenContext(host));
            surface = new androidx.camera.view.PreviewView(dialog.getContext());
            hint = new TextView(dialog.getContext());
            timeout = () -> { if (!closed) { dialog.dismiss(); problem.accept(R.string.verify_scan_timeout); } };
        }
        void open() {
            LinearLayout content = new LinearLayout(dialog.getContext()); content.setOrientation(LinearLayout.VERTICAL);
            int pad = host.getResources().getDimensionPixelSize(R.dimen.space_16); content.setPadding(pad,pad,pad,pad);
            hint.setTextAppearance(R.style.Text_MoneBank_Body); hint.setText(hintText);
            hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); content.addView(hint);
            android.widget.FrameLayout frame = new android.widget.FrameLayout(dialog.getContext());
            surface.setImplementationMode(androidx.camera.view.PreviewView.ImplementationMode.COMPATIBLE);
            frame.addView(surface,new android.widget.FrameLayout.LayoutParams(-1,-1));
            frame.addView(new KycFragment.LivenessGuide(dialog.getContext()),new android.widget.FrameLayout.LayoutParams(-1,-1));
            content.addView(frame,new LinearLayout.LayoutParams(-1,Math.round(Math.min(340,host.getResources().getConfiguration().screenHeightDp/2)*host.getResources().getDisplayMetrics().density)));
            com.google.android.material.button.MaterialButton cancel = new com.google.android.material.button.MaterialButton(dialog.getContext());
            cancel.setText(android.R.string.cancel); cancel.setOnClickListener(v -> dialog.dismiss()); content.addView(cancel);
            dialog.setContentView(content); dialog.setOnDismissListener(v -> release()); dialog.show();
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            dialog.getWindow().setLayout(-1,-2); main.postDelayed(timeout,60000);
            var future = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(host.requireContext());
            future.addListener(() -> {
                if (closed || host.getView() == null) return;
                try { provider = future.get(); surface.post(this::bind); }
                catch (Exception error) { fail(); }
            }, androidx.core.content.ContextCompat.getMainExecutor(host.requireContext()));
        }
        void bind() {
            if (closed || host.getView() == null) return;
            if (surface.getViewPort() == null) { surface.postDelayed(this::bind,100); return; }
            try {
                int rotation = surface.getDisplay().getRotation();
                preview = new androidx.camera.core.Preview.Builder().setTargetRotation(rotation).build();
                preview.setSurfaceProvider(surface.getSurfaceProvider());
                analysis = new androidx.camera.core.ImageAnalysis.Builder().setTargetRotation(rotation)
                    .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(androidx.camera.core.ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build();
                analysis.setAnalyzer(worker,this::analyze);
                provider.bindToLifecycle(host.getViewLifecycleOwner(),androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA,
                    new androidx.camera.core.UseCaseGroup.Builder().setViewPort(surface.getViewPort()).addUseCase(preview).addUseCase(analysis).build());
            } catch (RuntimeException error) { fail(); }
        }
        void analyze(androidx.camera.core.ImageProxy image) {
            android.graphics.Bitmap frame = null;
            try {
                if (closed) return;
                android.graphics.Bitmap pixels = image.toBitmap();
                try {
                    android.graphics.Rect crop = image.getCropRect(); android.graphics.Matrix transform = new android.graphics.Matrix();
                    transform.setRotate(image.getImageInfo().getRotationDegrees());
                    float scale = Math.min(1f,720f/Math.max(crop.width(),crop.height())); transform.postScale(scale,scale);
                    frame = android.graphics.Bitmap.createBitmap(pixels,crop.left,crop.top,crop.width(),crop.height(),transform,true);
                } finally { if (pixels != frame) pixels.recycle(); }
                var faces = com.google.android.gms.tasks.Tasks.await(detector.process(com.google.mlkit.vision.common.InputImage.fromBitmap(frame,0)),2,java.util.concurrent.TimeUnit.SECONDS);
                if (faces.size()!=1) { stable=-1; return; }
                var face=faces.get(0); var box=face.getBoundingBox();
                float ratio=(float)box.width()/frame.getWidth();
                if (!KycFragment.LivenessGuide.containsFaceCenter(frame.getWidth(),frame.getHeight(),box.exactCenterX(),box.exactCenterY())
                    || ratio<.20f || ratio>.90f || box.left<0 || box.top<0 || box.right>frame.getWidth() || box.bottom>frame.getHeight()
                    || Math.abs(face.getHeadEulerAngleY())>12 || Math.abs(face.getHeadEulerAngleX())>12) { stable=-1; return; }
                if (!java.util.Objects.equals(tracking,face.getTrackingId())) { tracking=face.getTrackingId(); stable=-1; }
                long now=android.os.SystemClock.elapsedRealtime(); if(stable<0) stable=now;
                if(now-stable<800) return;
                java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream(); frame.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,bytes);
                byte[] photo=bytes.toByteArray(); stable=Long.MAX_VALUE;
                main.post(() -> {
                    if (closed) return;
                    if (!allowed.getAsBoolean()) { dialog.dismiss(); return; }
                    dialog.dismiss(); captured.accept(photo);
                });
            } catch(Exception error) { stable=-1; }
            finally { if(frame!=null) frame.recycle(); image.close(); }
        }
        void fail() { dialog.dismiss(); problem.accept(R.string.kyc_camera_unavailable); }
        void release() {
            if(closed)return; closed=true; main.removeCallbacksAndMessages(null);
            if(provider!=null && preview!=null && analysis!=null) provider.unbind(preview,analysis);
            if (analysis != null) analysis.clearAnalyzer();
            worker.execute(detector::close); worker.shutdown(); dismissed.run();
        }
    }

    @Override
    public void onDestroyView() {
        otpClock.removeCallbacks(otpTick);
        model.clearSmartOtp();
        binding.tvSmartOtpCode.setText("");
        if (scan != null) scan.dialog.dismiss();
        if (resultDialog != null) resultDialog.dismiss();
        resultDialog = null;
        binding.editOtp.setText("");
        binding = null;
        super.onDestroyView();
    }
}
