package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.text.Editable;
import android.text.TextWatcher;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;

import com.example.monebank.R;
import com.example.monebank.common.MoneyFormatter;
import com.example.monebank.databinding.FragmentTransferBinding;
import com.example.monebank.model.MoneyOperation;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.TransactionRepository;
import com.example.monebank.viewmodel.TransactionViewModel;

import java.util.ArrayList;

import org.json.JSONArray;
import org.json.JSONObject;

public final class TransferFragment extends Fragment {
    private FragmentTransferBinding binding;
    private TransactionViewModel model;
    private final ArrayList<String> accountIds = new ArrayList<>();
    private String verifiedNumber;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {
        binding = FragmentTransferBinding.inflate(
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
        binding.editRecipient.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                    }

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        verifiedNumber = null;
                        binding.tvRecipient.setText("");
                    }

                    public void afterTextChanged(Editable s) {
                    }
                }
        );
        binding.btnLookup.setOnClickListener(v -> lookup());
        binding.btnReview.setOnClickListener(v -> draft());
        binding.btnContinue.setOnClickListener(v -> review());
        binding.btnPoll.setOnClickListener(v -> model.poll());
        binding.btnNew.setOnClickListener(
                v -> {
                    model.newIntent();
                    render();
                }
        );
        model.busy.observe(getViewLifecycleOwner(), value -> render());
        model.message.observe(getViewLifecycleOwner(), value -> binding.tvResult.setText(value));
        model.operation.observe(
                getViewLifecycleOwner(),
                value -> {
                    render();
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
                        loadAccounts();
                        if (model.hasIntent()) model.poll();
                    }
                }
        );
    }

    private void loadAccounts() {
        new TransactionRepository().call("GET", "/accounts", null).addOnCompleteListener(
                task -> {
                    if (binding == null || !task.isSuccessful()) return;
                    accountIds.clear();
                    ArrayList<String> labels = new ArrayList<>();
                    JSONArray rows = task.getResult().optJSONArray("accounts");
                    if (rows != null) for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.optJSONObject(i);
                        if (row != null && "CHECKING".equals(row.optString("type")) &&
                                "ACTIVE".equals(
                                        row.optString(
                                                "status"
                                        )
                                )) {
                            accountIds.add(row.optString("id"));
                            labels.add(
                                    row.optString("accountNumber") + " · " + MoneyFormatter.vnd(
                                            row.optLong(
                                                    "availableVnd"
                                            )
                                    )
                            );
                        }
                    }
                    binding.spinnerSource.setAdapter(
                            new ArrayAdapter<>(
                                    requireContext(),
                                    android.R.layout.simple_spinner_dropdown_item,
                                    labels
                            )
                    );
                    if (labels.isEmpty()) binding.tvResult.setText(R.string.transfer_no_account);
                    render();
                }
        );
    }

    private void lookup() {
        String number = binding.editRecipient.getText().toString();
        verifiedNumber = null;
        if (!number.matches("[0-9]{12}")) {
            binding.editRecipient.setError(getString(R.string.transfer_invalid));
            return;
        }
        binding.btnLookup.setEnabled(false);
        new TransactionRepository().call(
                "GET",
                "/recipients?bank=MONEBANK&accountNumber=" + number,
                null
        ).addOnCompleteListener(
                task -> {
                    if (binding == null) return;
                    render();
                    if (!number.equals(binding.editRecipient.getText().toString())) return;
                    if (task.isSuccessful()) {
                        verifiedNumber = number;
                        binding.tvRecipient.setText(
                                getString(
                                        R.string.transfer_recipient_confirmed,
                                        task.getResult().optString("displayName")
                                )
                        );
                    } else binding.tvRecipient.setText(R.string.bank_failed);
                }
        );
    }

    private void draft() {
        int selected = binding.spinnerSource.getSelectedItemPosition();
        String amount = binding.editAmount.getText().toString();
        String memo = binding.editMemo.getText().toString().trim();
        if (selected < 0 || selected >= accountIds.size() || verifiedNumber == null ||
                !verifiedNumber.equals(
                        binding.editRecipient.getText().toString()
                ) || !amount.matches("[0-9]{1,13}") || memo.length() > 140) {
            binding.tvResult.setText(R.string.transfer_invalid);
            return;
        }
        try {
            long money = Long.parseLong(amount);
            if (money <= 0 || money > 9_000_000_000_000L) {
                binding.editAmount.setError(getString(R.string.transfer_invalid));
                return;
            }
            model.draft(
                    new JSONObject().put("kind", "INTERNAL_TRANSFER").put(
                            "sourceAccountId",
                            accountIds.get(selected)
                    ).put("targetBank", "MONEBANK").put(
                            "targetAccountNumber",
                            verifiedNumber
                    ).put("amountVnd", money).put("memo", memo)
            );
        } catch (org.json.JSONException | NumberFormatException invalid) {
            binding.tvResult.setText(R.string.transfer_invalid);
        }
    }

    private void review() {
        JSONObject op = model.operation.getValue();
        if (op == null) return;
        if (new MoneyOperation(op).terminal()) {
            VerifyTransactionFragment.showResult(this, op);
            return;
        }
        VerifyTransactionFragment.showReview(
                this,
                op,
                () -> NavHostFragment
                        .findNavController(this)
                        .navigate(R.id.verifyTransactionFragment)
        );
    }

    private void render() {
        if (binding == null || model == null) return;
        boolean busy = Boolean.TRUE.equals(model.busy.getValue());
        boolean editing = !model.hasIntent() && !busy;
        binding.spinnerSource.setEnabled(editing);
        binding.editRecipient.setEnabled(editing);
        binding.editAmount.setEnabled(editing);
        binding.editMemo.setEnabled(editing);
        binding.btnLookup.setEnabled(editing);
        binding.btnReview.setEnabled(editing && !accountIds.isEmpty());
        binding.btnContinue.setVisibility(
                model.operation.getValue() != null ? View.VISIBLE : View.GONE
        );
        binding.btnContinue.setEnabled(!busy);
        binding.btnPoll.setVisibility(model.hasIntent() ? View.VISIBLE : View.GONE);
        binding.btnPoll.setEnabled(!busy);
        binding.btnNew.setVisibility(
                model.hasIntent() && !model.pending() ? View.VISIBLE : View.GONE
        );
        binding.btnNew.setEnabled(!busy);
    }

    @Override
    public void onDestroyView() {
        binding = null;
        super.onDestroyView();
    }
}
