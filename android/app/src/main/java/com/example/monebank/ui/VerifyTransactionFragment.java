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
        binding.btnConfirm.setOnClickListener(
                v -> {
                    String otp = binding.editOtp.getText().toString();
                    binding.editOtp.setText("");
                    if (!otp.matches("[0-9]{6}")) {
                        binding.editOtp.setError(getString(R.string.transfer_otp));
                        return;
                    }
                    model.confirm(otp);
                }
        );
        binding.btnPoll.setOnClickListener(v -> model.poll());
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
                    } else binding.editOtp.setText("");
                }
        );
    }

    private void render() {
        if (binding == null) return;
        JSONObject op = model.operation.getValue();
        boolean ready = op != null && "AWAITING_AUTH".equals(op.optString("state"));
        binding.btnConfirm.setEnabled(
                ready && !Boolean.TRUE.equals(model.busy.getValue()) && !op.optBoolean(
                        "requiresBiometric"
                )
        );
        binding.btnPoll.setEnabled(!Boolean.TRUE.equals(model.busy.getValue()));
        if (op != null) {
            binding.tvSnapshot.setText(summary(op));
            if (op.optBoolean("requiresBiometric")) binding.tvResult.setText(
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
        ) + "\nMoneBank · Phí mô phỏng 0 ₫\n" + p.optString("memo") + "\n" + localTime(
                op.optString("expiresAt")
        );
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
