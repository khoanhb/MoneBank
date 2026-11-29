package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.adapter.AccountAdapter;
import com.example.monebank.databinding.FragmentAccountDetailBinding;
import com.example.monebank.viewmodel.AccountViewModel;

public final class AccountDetailFragment extends Fragment {
    private FragmentAccountDetailBinding binding;
    private com.example.monebank.viewmodel.TransactionViewModel money;
    private org.json.JSONObject current;
    private String accountId;
    private final java.util.ArrayList<String> checkingIds = new java.util.ArrayList<>();

    private void draft(String kind) {
        if (current == null) return;
        try {
            int index = binding.spinnerChecking.getSelectedItemPosition();
            boolean saving = kind.startsWith("SAVINGS_");
            if (saving && (index < 0 || index >= checkingIds.size())) throw new IllegalArgumentException();
            org.json.JSONObject body = new org.json.JSONObject().put("kind", kind).put("sourceAccountId",
                    "SAVINGS_OPEN".equals(kind) ? checkingIds.get(index) : accountId);
            if (saving) body.put("targetAccountId", "SAVINGS_OPEN".equals(kind) ? accountId : checkingIds.get(index));
            if (!"SAVINGS_CLOSE".equals(kind)) {
                String amount = binding.editProductAmount.getText().toString();
                if (!amount.matches("[0-9]{1,13}")) throw new IllegalArgumentException();
                long value = Long.parseLong(amount);
                if (value <= 0 || value > 9000000000000L) throw new IllegalArgumentException();
                body.put("amountVnd", value);
            }
            if ("SAVINGS_OPEN".equals(kind)) body.put("termMonths", new int[]{3, 6, 12}[binding.spinnerTerm.getSelectedItemPosition()]);
            money.draft(body);
        } catch (org.json.JSONException | IllegalArgumentException invalid) {
            binding.tvOperation.setText(R.string.transfer_invalid);
        }
    }

    private void review() {
        org.json.JSONObject operation = money.operation.getValue();
        if (operation == null) return;
        if (new com.example.monebank.model.MoneyOperation(operation).terminal()) {
            VerifyTransactionFragment.showResult(this, operation); return;
        }
        VerifyTransactionFragment.showReview(this, operation, () -> androidx.navigation.fragment.NavHostFragment
                .findNavController(this).navigate(R.id.verifyTransactionFragment));
    }

    private void renderActions() {
        if (binding == null || money == null) return;
        String type = current == null ? "" : current.optString("type");
        org.json.JSONObject contract = current == null ? null : current.optJSONObject("product");
        boolean checking = "CHECKING".equals(type);
        boolean saving = "SAVING".equals(type);
        boolean open = contract != null && "OPEN".equals(contract.optString("state"));
        boolean eligible = current != null && "ACTIVE".equals(current.optString("status"));
        binding.productActions.setVisibility(eligible && (checking || (saving && (!current.optBoolean("hasContract") || open))) ? View.VISIBLE : View.GONE);
        binding.tvPolicy.setVisibility(saving ? View.VISIBLE : View.GONE);
        binding.btnDeposit.setVisibility(checking ? View.VISIBLE : View.GONE);
        binding.btnWithdraw.setVisibility(checking ? View.VISIBLE : View.GONE);
        binding.btnSavingsOpen.setVisibility(saving && !current.optBoolean("hasContract") ? View.VISIBLE : View.GONE);
        binding.btnSavingsClose.setVisibility(saving && open ? View.VISIBLE : View.GONE);
        binding.spinnerChecking.setVisibility(saving ? View.VISIBLE : View.GONE);
        binding.checkingLabel.setVisibility(saving ? View.VISIBLE : View.GONE);
        binding.spinnerTerm.setVisibility(saving && !open ? View.VISIBLE : View.GONE);
        binding.editProductAmount.setVisibility(checking || (saving && !open) ? View.VISIBLE : View.GONE);
        boolean editing = !money.hasIntent() && !Boolean.TRUE.equals(money.busy.getValue());
        binding.btnDeposit.setEnabled(editing); binding.btnWithdraw.setEnabled(editing);
        binding.btnSavingsOpen.setEnabled(editing && !checkingIds.isEmpty());
        binding.btnSavingsClose.setEnabled(editing && !checkingIds.isEmpty());
        binding.btnProductReview.setVisibility(money.operation.getValue() == null ? View.GONE : View.VISIBLE);
        binding.btnProductPoll.setVisibility(money.hasIntent() ? View.VISIBLE : View.GONE);
        binding.btnProductNew.setVisibility(money.hasIntent() && !money.pending() ? View.VISIBLE : View.GONE);
    }


    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle saved) {
        binding = FragmentAccountDetailBinding.inflate(
                com.example.monebank.MainActivity.screenInflater(
                        this,
                        inflater
                ),
                container,
                false
        );
        return binding.getRoot();
    }

    private void bindSchedule(org.json.JSONObject product) {
        binding.scheduleRows.removeAllViews();
        binding.nextPayment.setVisibility(View.GONE);
        if (product == null) return;
        org.json.JSONArray months = product.optJSONArray("monthlyInterest");
        if (months != null && months.length() > 0)
            scheduleRow("Lãi dự kiến theo tháng", "Không nhập gốc. Làm tròn từng dòng có thể lệch tổng cả kỳ.");
        for (int i = 0; months != null && i < months.length(); i++) {
            org.json.JSONObject row = months.optJSONObject(i);
            if (row != null) scheduleRow(row.optString("month") + " · " + row.optInt("days") + " ngày",
                    scheduleAmount(row, "projectedInterestVnd"));
        }
        org.json.JSONArray posted = product.optJSONArray("interestPostings");
        for (int i = 0; posted != null && i < posted.length(); i++) {
            org.json.JSONObject row = posted.optJSONObject(i);
            if (row != null) scheduleRow("Đã hạch toán · " + row.optString("month"), scheduleAmount(row, "postedInterestVnd"));
        }
        org.json.JSONArray installments = product.optJSONArray("installments");
        for (int i = 0; installments != null && i < installments.length(); i++) {
            org.json.JSONObject row = installments.optJSONObject(i);
            if (row == null) continue;
            String date = row.optString("dueOn");
            String total = scheduleAmount(row, "totalVnd");
            if (binding.nextPayment.getVisibility() == View.GONE && !"PAID".equals(row.optString("status"))) {
                binding.nextPayment.setText("Kỳ chưa trả gần nhất · " + date + "\n" + total);
                binding.nextPayment.setVisibility(View.VISIBLE);
            }
            scheduleRow("Kỳ " + row.optInt("sequence") + " · " + date,
                    "Gốc " + scheduleAmount(row, "principalVnd") + " · Lãi " + scheduleAmount(row, "interestVnd") +
                            "\nTổng kỳ này " + total);
        }
    }

    private String scheduleAmount(org.json.JSONObject row, String key) {
        return row.isNull(key) ? getString(R.string.no_value) :
                com.example.monebank.common.MoneyFormatter.vnd(row.optLong(key));
    }

    private void scheduleRow(String title, String value) {
        android.widget.TextView label = new android.widget.TextView(binding.scheduleRows.getContext());
        label.setTextAppearance(R.style.Text_MoneBank_Section);
        label.setPadding(0, getResources().getDimensionPixelSize(R.dimen.space_12), 0, 0);
        label.setText(title);
        binding.scheduleRows.addView(label);
        android.widget.TextView detail = new android.widget.TextView(binding.scheduleRows.getContext());
        detail.setTextAppearance(R.style.Text_MoneBank_Body);
        detail.setText(value);
        binding.scheduleRows.addView(detail);
    }

    @Override
    public void onViewCreated(View view, Bundle saved) {
        AccountViewModel model = new ViewModelProvider(this).get(AccountViewModel.class);
        String id = requireArguments().getString("accountId");
        accountId = id;
        money = new ViewModelProvider(requireActivity()).get(com.example.monebank.viewmodel.TransactionViewModel.class);
        binding.spinnerTerm.setAdapter(new android.widget.ArrayAdapter<>(binding.getRoot().getContext(), android.R.layout.simple_spinner_dropdown_item,
                new String[]{"3 tháng", "6 tháng", "12 tháng"}));
        binding.btnDeposit.setOnClickListener(v -> draft("CASH_DEPOSIT"));
        binding.btnWithdraw.setOnClickListener(v -> draft("CASH_WITHDRAW"));
        binding.btnSavingsOpen.setOnClickListener(v -> draft("SAVINGS_OPEN"));
        binding.btnSavingsClose.setOnClickListener(v -> draft("SAVINGS_CLOSE"));
        binding.btnProductReview.setOnClickListener(v -> review());
        binding.btnProductPoll.setOnClickListener(v -> money.poll());
        binding.btnProductNew.setOnClickListener(v -> { money.newIntent(); model.load(id); renderActions(); });
        money.busy.observe(getViewLifecycleOwner(), value -> renderActions());
        money.operation.observe(getViewLifecycleOwner(), value -> renderActions());
        money.message.observe(getViewLifecycleOwner(), value -> binding.tvOperation.setText(value));
        binding.btnRefresh.setOnClickListener(v -> model.load(id));
        model.data.observe(
                getViewLifecycleOwner(),
                data -> {
                    current = data;
                    renderActions();
                    if (data == null) return;
                    String type = data.optString("type");
                    binding.tvContent.setText("");
                    binding.tvContent.setVisibility(View.GONE);
                    binding.tvContent.setTextColor(
                            com.example.monebank.MainActivity.themeColor(
                                    binding.getRoot().getContext(),
                                    R.attr.mbTextSecondary
                            )
                    );
                    binding.tvTitle.setText(AccountAdapter.typeLabel(type));
                    binding.balanceCard.setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(
                            requireContext(), AccountAdapter.surfaceColor(type)));
                    binding.tvType.setText(AccountAdapter.typeLabel(type));
                    binding.tvNumber.setText(data.optString("accountNumber"));
                    AccountAdapter.bindStatus(binding.tvStatus, data.optString("status"));
                    binding.tvAmountLabel.setText(AccountAdapter.amountLabel(data));
                    binding.tvAmount.setText(AccountAdapter.amount(requireContext(), data));
                    binding.balanceCard.setVisibility(View.VISIBLE);
                    binding.infoCard.setVisibility(View.VISIBLE);
                    binding.productCard.setVisibility(
                            "CHECKING".equals(type) ? View.GONE : View.VISIBLE
                    );
                    binding.tvProduct.setText(com.example.monebank.model.BankAccount.productDescription(data));
                    bindSchedule(data.optJSONObject("product"));

                }
        );
        model.busy.observe(
                getViewLifecycleOwner(),
                busy -> {
                    binding.btnRefresh.setEnabled(!busy);
                    if (busy) {
                        binding.tvContent.setVisibility(View.VISIBLE);
                        binding.tvContent.setText(R.string.bank_loading);
                        binding.balanceCard.setVisibility(View.GONE);
                        binding.infoCard.setVisibility(View.GONE);
                        binding.productCard.setVisibility(View.GONE);
                    }
                }
        );
        model.failed.observe(
                getViewLifecycleOwner(),
                failed -> {
                    if (failed) {
                        binding.tvContent.setVisibility(View.VISIBLE);
                        binding.tvContent.setText(R.string.account_load_failed);
                        binding.tvContent.setTextColor(
                                com.example.monebank.MainActivity.themeColor(
                                        binding.getRoot().getContext(),
                                        R.attr.mbError
                                )
                        );
                    }
                }
        );
        new ViewModelProvider(requireActivity()).get(
                com.example.monebank.viewmodel.SessionViewModel.class
        ).state().observe(getViewLifecycleOwner(), state -> {
            boolean allowed = state.phase ==
                    com.example.monebank.repository.AuthRepository.Phase.READY;
            binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
            if (allowed) {
                money.bind(state.profile.uid);
                model.load(id);
                if (money.pending()) money.poll();
                new com.example.monebank.repository.BankRepository().loadAccounts(null).addOnSuccessListener(data -> {
                    if (binding == null) return;
                    checkingIds.clear();
                    java.util.ArrayList<String> labels = new java.util.ArrayList<>();
                    org.json.JSONArray accounts = data.optJSONArray("accounts");
                    if (accounts != null) for (int i = 0; i < accounts.length(); i++) {
                        org.json.JSONObject item = accounts.optJSONObject(i);
                        if ("CHECKING".equals(item.optString("type")) && "ACTIVE".equals(item.optString("status"))) {
                            checkingIds.add(item.optString("id")); labels.add(item.optString("accountNumber"));
                        }
                    }
                    binding.spinnerChecking.setAdapter(new android.widget.ArrayAdapter<>(binding.getRoot().getContext(), android.R.layout.simple_spinner_dropdown_item, labels));
                    renderActions();
                });
                new com.example.monebank.repository.BankRepository().loadPolicies().addOnSuccessListener(data -> {
                    if (binding != null) binding.tvPolicy.setText(com.example.monebank.model.BankAccount.policyDescription(data));
                });
            }
            else {
                binding.tvNumber.setText("");
                binding.tvAmount.setText("");
                binding.balanceCard.setVisibility(View.GONE);
                binding.infoCard.setVisibility(View.GONE);
                binding.productCard.setVisibility(View.GONE);
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
