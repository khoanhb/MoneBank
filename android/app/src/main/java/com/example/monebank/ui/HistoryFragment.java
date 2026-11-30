package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentHistoryBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;

public final class HistoryFragment extends Fragment {
    private FragmentHistoryBinding binding;
    private final com.example.monebank.repository.BankRepository bank = new com.example.monebank.repository.BankRepository();
    private final java.util.ArrayList<String> accounts = new java.util.ArrayList<>();
    private String cursor;
    private String month;
    private String account;
    private int request;
    private boolean loading;
    private android.app.Dialog detailDialog;
    private String restoredAccount;
    private int loadedPages;
    private int pagesToRestore;

    @Override public void onSaveInstanceState(Bundle state) {
        if (binding != null) {
            state.putString("historyMonth", binding.editMonth.getText().toString());
            int index = binding.spinnerAccount.getSelectedItemPosition();
            state.putString("historyAccount", index >= 0 && index < accounts.size() ? accounts.get(index) : null);
            state.putInt("historyPages", Math.max(loadedPages, pagesToRestore));
        }
        super.onSaveInstanceState(state);
    }

    private void load(boolean more) {
        if (loading) return;
        if (!more) {
            month = binding.editMonth.getText().toString().trim();
            if (!month.matches("[0-9]{4}-(0[1-9]|1[0-2])") || Integer.parseInt(month.substring(0, 4)) < 2000 || Integer.parseInt(month.substring(0, 4)) > 2100) {
                binding.tvContent.setText(R.string.history_month); return;
            }
            int index = binding.spinnerAccount.getSelectedItemPosition();
            account = index > 0 && index < accounts.size() ? accounts.get(index) : null;
            cursor = null;
            loadedPages = 0;
            binding.transactionList.removeAllViews();
        }
        loading = true;
        binding.btnLoad.setEnabled(false);
        binding.btnMore.setEnabled(false);
        int ticket = ++request;
        bank.loadHistory(month, account, cursor).addOnCompleteListener(task -> {
            if (binding == null || ticket != request) return;
            loading = false;
            binding.btnLoad.setEnabled(true);
            if (!task.isSuccessful()) {
                binding.tvContent.setText(R.string.bank_failed);
                binding.btnMore.setEnabled(cursor != null);
                return;
            }
            org.json.JSONObject data = task.getResult();
            cursor = data.isNull("nextCursor") ? null : data.optString("nextCursor", null);
            org.json.JSONArray rows = data.optJSONArray("transactions");
            if (rows != null) for (int i = 0; i < rows.length(); i++) {
                org.json.JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                com.example.monebank.adapter.TransactionAdapter.append(binding.transactionList,
                        new com.example.monebank.model.TransactionRecord(row), account,
                        () -> bank.loadTransaction(row.optString("id")).addOnSuccessListener(detail -> {
                    if (binding == null || ticket != request) return;
                    detailDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(binding.getRoot().getContext())
                            .setTitle(R.string.history_detail_title)
                            .setMessage(new com.example.monebank.model.TransactionRecord(detail).detail())
                            .setPositiveButton(android.R.string.ok, null).show();
                }).addOnFailureListener(error -> {
                    if (binding != null && ticket == request) binding.tvContent.setText(R.string.bank_failed);
                }));
            }
            binding.tvContent.setText(binding.transactionList.getChildCount() == 0 ? "Chưa có giao dịch trong tháng này." : "");
            binding.btnMore.setEnabled(cursor != null);
            loadedPages++;
            if (cursor != null && loadedPages < pagesToRestore) {
                load(true);
            } else {
                pagesToRestore = 0;
            }
        });
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentHistoryBinding.inflate(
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
    public void onViewCreated(View view, Bundle savedState) {
        String initial = getArguments() == null ? null : getArguments().getString("historyMonth");
        if (!com.example.monebank.model.ChatReply.validPeriod(initial))
            initial = java.time.YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toString();
        binding.editMonth.setText(savedState == null ? initial : savedState.getString("historyMonth", initial));
        restoredAccount = savedState == null ? null : savedState.getString("historyAccount");
        pagesToRestore = savedState == null ? 0 : savedState.getInt("historyPages", 0);
        binding.btnLoad.setOnClickListener(v -> { pagesToRestore = 0; load(false); });
        binding.btnMore.setEnabled(false);
        binding.btnMore.setOnClickListener(v -> { if (cursor != null) load(true); });
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(
                getViewLifecycleOwner(),
                state -> {
                    boolean allowed =
                            state.phase == AuthRepository.Phase.READY && ScreenNavigator.allowed(
                                    state.profile,
                                    R.id.historyFragment
                            );
                    binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
                    if (allowed) {
                        bank.loadAccounts(null).addOnSuccessListener(data -> {
                            if (binding == null) return;
                            accounts.clear(); accounts.add(null);
                            java.util.ArrayList<String> labels = new java.util.ArrayList<>(); labels.add("Tất cả tài khoản");
                            org.json.JSONArray rows = data.optJSONArray("accounts");
                            if (rows != null) for (int i = 0; i < rows.length(); i++) {
                                org.json.JSONObject row = rows.optJSONObject(i);
                                accounts.add(row.optString("id")); labels.add(row.optString("accountNumber"));
                            }
                            binding.spinnerAccount.setAdapter(new android.widget.ArrayAdapter<>(binding.getRoot().getContext(), android.R.layout.simple_spinner_dropdown_item, labels));
                            if (restoredAccount != null && accounts.contains(restoredAccount))
                                binding.spinnerAccount.setSelection(accounts.indexOf(restoredAccount));
                            restoredAccount = null;
                            load(false);
                        });
                    } else {
                        request++; loading = false;
                        if (detailDialog != null) detailDialog.dismiss();
                        detailDialog = null;
                        binding.transactionList.removeAllViews(); binding.tvContent.setText("");
                    }
                }
        );
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        request++;
        if (detailDialog != null) detailDialog.dismiss();
        detailDialog = null;
        binding = null;
    }
}
