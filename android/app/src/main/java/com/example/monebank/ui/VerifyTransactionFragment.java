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
            binding.selfiePreview.setVisibility(images[1] == null ? View.GONE : View.VISIBLE);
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
                message -> binding.tvResult.setText(message)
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
        binding.btnVnpayCheckout.setVisibility(op != null && "PENDING_VNPAY".equals(op.optString("state")) ? View.VISIBLE : View.GONE);
        boolean high = ready && op.optBoolean("requiresBiometric");
        if (op == null || !op.optString("id").equals(proofOperation) || System.currentTimeMillis() >= proofExpiry) proofId = null;
        boolean photoBusy = Boolean.TRUE.equals(photos.busy.getValue()) || Boolean.TRUE.equals(photos.reading.getValue());
        binding.btnSelfie.setVisibility(high ? View.VISIBLE : View.GONE);
        binding.btnProof.setVisibility(high ? View.VISIBLE : View.GONE);
        binding.btnSelfie.setEnabled(!photoBusy);
        binding.btnProof.setEnabled(!photoBusy && photos.previews.getValue()[1] != null);
        binding.btnConfirm.setEnabled(
                ready && !Boolean.TRUE.equals(model.busy.getValue()) && !photoBusy && (!high || proofId != null)
        );
        binding.btnPoll.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()));
        if (op != null) {
            binding.tvSnapshot.setText(summary(op));
            if (high && proofId == null) binding.tvResult.setText(
                    MoneyOperation.problem(
                            "BIOMETRIC_PROOF_REQUIRED"
                    )
            );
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
        return MoneyFormatter.vnd(p.optLong("amountVnd")) + "\n" + op.optString(
                "sourceAccountNumber"
        ) + " → " + p.optString("targetAccountNumber") + "\n" + op.optString(
                "recipientName"
        ) + "\n" + com.example.monebank.model.BankAccount.quoteDescription(op) + "\n"
                + ("DEMOBANK".equals(p.optString("targetBank")) ? "DemoBank mô phỏng" : "MoneBank")
                + " · Phí mô phỏng 0 ₫\n" + p.optString("memo") + "\n"
                + ("AWAITING_AUTH".equals(op.optString("state")) ? localTime(op.optString("expiresAt")) : MoneyOperation.stateLabel(op.optString("state")));
    }

    private static void row(
            Fragment fragment,
            LinearLayout parent,
            String label,
            String value,
            boolean large
    ) {
        TextView heading = new TextView(fragment.requireContext());
        heading.setText(label);
        heading.setTextAppearance(R.style.Text_MoneBank_Label);
        parent.addView(heading);
        TextView text = new TextView(fragment.requireContext());
        text.setText(value);
        text.setTextAppearance(large ? R.style.Text_MoneBank_Title : R.style.Text_MoneBank_Body);
        text.setPadding(0, 8, 0, 24);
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
        row(
                fragment,
                rows,
                fragment.getString(R.string.transfer_recipient),
                p.optString("targetAccountNumber") + "\n" + op.optString("recipientName"),
                false
        );
        row(fragment, rows, fragment.getString(R.string.product_heading), com.example.monebank.model.BankAccount.quoteDescription(op), false);
        if ("DEMOBANK".equals(p.optString("targetBank")))
            row(fragment, rows, "Ngân hàng nhận", "DemoBank mô phỏng · Sau xác thực tiền được giữ đến khi có kết quả đã xác minh. Timeout giữ pending để đối soát.", false);
        row(fragment, rows, fragment.getString(R.string.transfer_demo), p.optString("memo"), false);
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
        new MaterialAlertDialogBuilder(com.example.monebank.MainActivity.screenContext(fragment))
                .setTitle(
                        R.string.transfer_review
                )
                .setView(view)
                .setNegativeButton(
                        android.R.string.cancel,
                        null
                )
                .setPositiveButton(R.string.transfer_continue, (dialog, which) -> confirm.run())
                .show();
    }

    public static android.app.Dialog showResult(Fragment fragment, JSONObject op) {
        DialogOperationResultBinding result = DialogOperationResultBinding.inflate(
                LayoutInflater.from(
                        com.example.monebank.MainActivity.screenContext(fragment)
                )
        );
        result.tvState.setText(MoneyOperation.stateLabel(op.optString("state")));
        JSONObject p = op.optJSONObject("payload");
        result.tvAmount.setText(p == null ? "" : MoneyFormatter.vnd(p.optLong("amountVnd")));
        result.tvReference.setText(
                fragment.getString(
                        R.string.history_reference,
                        op.optString("transactionId", op.optString("id"))
                )
        );
        result.tvReason.setText(
                "PAID_REVIEW".equals(op.optString("state")) ? "Đã thanh toán; cấp vé cần xử lý. Giữ mã đơn, liên hệ hỗ trợ. Chưa hoàn tiền." :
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
