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
    private final androidx.activity.result.ActivityResultLauncher<android.net.Uri> camera = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.TakePicture(), success -> photos.captured(success));
    private final androidx.activity.result.ActivityResultLauncher<String> permission = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), allowed -> {
                if (allowed) captureProof();
                else photos.error.setValue("CAMERA_DENIED");
            });

    private void captureProof() {
        try {
            java.io.File file = photos.prepareCapture(requireContext().getCacheDir(), com.example.monebank.viewmodel.KycViewModel.SELFIE);
            camera.launch(androidx.core.content.FileProvider.getUriForFile(requireContext(), requireContext().getPackageName() + ".kyc", file));
        } catch (java.io.IOException | RuntimeException failure) {
            photos.discardCapture(); photos.error.setValue("CAMERA_UNAVAILABLE");
        }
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
        binding.btnSelfie.setOnClickListener(v -> {
            if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.CAMERA)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) captureProof();
            else permission.launch(android.Manifest.permission.CAMERA);
        });
        photos.previews.observe(getViewLifecycleOwner(), images -> {
            binding.selfiePreview.setImageBitmap(images[1]);
            render();
        });
        photos.reading.observe(getViewLifecycleOwner(), reading -> render());
        photos.busy.observe(getViewLifecycleOwner(), busy -> render());
        photos.error.observe(getViewLifecycleOwner(), error -> {
            if (error != null && !error.isEmpty()) binding.tvResult.setText(R.string.transfer_photo_failed);
        });
        binding.btnProof.setOnClickListener(v -> {
            JSONObject op = model.operation.getValue();
            if (op == null) return;
            String id = op.optString("id");
            photos.proof(id, data -> {
                JSONObject current = model.operation.getValue();
                if (current == null || !id.equals(current.optString("id"))) return;
                proofId = data.optString("proofId"); proofOperation = id;
                try { proofExpiry = java.time.OffsetDateTime.parse(data.optString("expiresAt")).toInstant().toEpochMilli(); }
                catch (RuntimeException invalid) { proofExpiry = 0; }
                render();
                binding.tvResult.setText(R.string.transfer_photo_ready);
            });
        });
        binding.btnConfirm.setOnClickListener(
                v -> {
                    String otp = binding.editOtp.getText().toString();
                    binding.editOtp.setText("");
                    if (!otp.matches("[0-9]{6}")) {
                        binding.editOtp.setError(getString(R.string.transfer_otp));
                        return;
                    }
                    model.confirm(otp, proofId);
                }
        );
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
                        model.poll();
                    } else {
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
        boolean ready = op != null && "AWAITING_AUTH".equals(op.optString("state"));
        boolean vnpayPending = op != null && "PENDING_VNPAY".equals(op.optString("state"));
        binding.tvVnpayProgress.setVisibility(vnpayPending ? View.VISIBLE : View.GONE);
        binding.btnVnpayCheckout.setVisibility(vnpayPending ? View.VISIBLE : View.GONE);
        binding.tvOtpHelp.setVisibility(ready ? View.VISIBLE : View.GONE);
        binding.editOtp.setVisibility(ready ? View.VISIBLE : View.GONE);
        binding.btnConfirm.setVisibility(ready ? View.VISIBLE : View.GONE);
        boolean high = ready && op.optBoolean("requiresBiometric");
        if (op == null || !op.optString("id").equals(proofOperation) || System.currentTimeMillis() >= proofExpiry) proofId = null;
        boolean photoBusy = Boolean.TRUE.equals(photos.busy.getValue()) || Boolean.TRUE.equals(photos.reading.getValue());
        binding.btnSelfie.setVisibility(high ? View.VISIBLE : View.GONE);
        binding.btnProof.setVisibility(high ? View.VISIBLE : View.GONE);
        binding.selfiePreview.setVisibility(high && photos.previews.getValue()[1] != null ? View.VISIBLE : View.GONE);
        binding.btnSelfie.setEnabled(!photoBusy);
        binding.btnProof.setEnabled(!photoBusy && photos.previews.getValue()[1] != null);
        binding.btnConfirm.setEnabled(
                ready && !Boolean.TRUE.equals(model.busy.getValue()) && !photoBusy && (!high || proofId != null)
        );
        binding.btnPoll.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()));
        JSONObject payload = op == null ? null : op.optJSONObject("payload");
        binding.tvVerifyAmount.setText(payload == null ? "" : MoneyFormatter.vnd(payload.optLong("amountVnd")));
        binding.tvSnapshot.setText(payload == null ? "" : details(op, payload));
        if (op != null) {
            String kind = payload == null ? "" : payload.optString("kind");
            binding.btnConfirm.setText(confirmLabel(kind));
            if (vnpayPending) showOperationMessage(model.message.getValue());
            if (high && proofId == null) binding.tvResult.setText(
                    MoneyOperation.problem(
                            "BIOMETRIC_PROOF_REQUIRED"
                    )
            );
        }
    }

    private void showOperationMessage(String message) {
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
        next.setText(op.optBoolean("requiresBiometric") ? R.string.review_next_proof : R.string.review_next_totp);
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

    @Override
    public void onDestroyView() {
        if (resultDialog != null) resultDialog.dismiss();
        resultDialog = null;
        binding.editOtp.setText("");
        binding = null;
        super.onDestroyView();
    }
}
