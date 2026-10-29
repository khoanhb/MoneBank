package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentOfficerBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;
import com.example.monebank.viewmodel.OfficerViewModel;

import androidx.navigation.fragment.NavHostFragment;

import android.widget.Button;

import org.json.JSONArray;
import org.json.JSONObject;

public final class OfficerFragment extends Fragment {
    private FragmentOfficerBinding binding;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentOfficerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle savedState) {
        OfficerViewModel officer = new ViewModelProvider(requireActivity()).get(OfficerViewModel.class);
        binding.btnSearch.setOnClickListener(
                v -> officer.find(
                        binding.editQuery
                                .getText()
                                .toString()
                                .trim()
                )
        );
        binding.btnCreate.setOnClickListener(
                v -> {
                    if (!officer.pending()) officer.newIntent(null);
                    openEditor();
                }
        );
        binding.btnContinue.setOnClickListener(v -> openEditor());
        binding.btnContinue.setVisibility(officer.submitted() ? View.VISIBLE : View.GONE);
        officer.search.observe(
                getViewLifecycleOwner(),
                data -> {
                    binding.customerList.removeAllViews();
                    if (data == null) return;
                    JSONArray rows = data.optJSONArray("customers");
                    binding.tvResult.setText(
                            rows == null || rows.length() == 0 ? R.string.customers_empty :
                                    R.string.officer_shell
                    );
                    if (rows != null) for (int i = 0; i < rows.length(); i++) {
                        JSONObject customer = rows.optJSONObject(i);
                        com.example.monebank.databinding.ItemAccountBinding row = com.example.monebank.databinding.ItemAccountBinding.inflate(
                                getLayoutInflater(),
                                binding.customerList,
                                false
                        );
                        row.accountIcon.setImageResource(R.drawable.ic_profile);
                        row.tvType.setText(customer.optString("displayName"));
                        row.tvNumber.setText(customer.optString("email"));
                        row.tvOpen.setText(R.string.open_customer_hint);
                        row.tvAmountLabel.setVisibility(View.GONE);
                        row.tvAmount.setVisibility(View.GONE);
                        row.tvStatus.setVisibility(View.GONE);
                        row.tvNumberLabel.setVisibility(View.GONE);
                        row.getRoot().setOnClickListener(
                                v -> {
                                    if (!officer.pending()) officer.newIntent(customer);
                                    openEditor();
                                }
                        );
                        binding.customerList.addView(row.getRoot());
                    }
                }
        );
        officer.busy.observe(
                getViewLifecycleOwner(),
                busy -> {
                    binding.btnSearch.setEnabled(!busy);
                    binding.btnCreate.setEnabled(!busy);
                    binding.btnContinue.setEnabled(!busy);
                    if (busy) binding.tvResult.setText(R.string.bank_loading);
                }
        );
        officer.failed.observe(
                getViewLifecycleOwner(),
                failed -> {
                    if (failed) binding.tvResult.setText(R.string.customer_search_failed);
                }
        );
        officer.result.observe(
                getViewLifecycleOwner(),
                result -> {
                    binding.btnContinue.setVisibility(
                            officer.submitted() ? View.VISIBLE : View.GONE
                    );
                    binding.btnCreate.setEnabled(!officer.pending());
                }
        );
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(
                getViewLifecycleOwner(),
                state -> {
                    boolean allowed =
                            state.phase == AuthRepository.Phase.READY && ScreenNavigator.allowed(
                                    state.profile,
                                    R.id.officerFragment
                            );
                    binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
                    if (allowed) {
                        officer.bind(state.profile.uid);
                        binding.btnContinue.setVisibility(
                                officer.submitted() ? View.VISIBLE : View.GONE
                        );
                        binding.btnCreate.setEnabled(
                                !officer.pending() && !Boolean.TRUE.equals(
                                        officer.busy.getValue()
                                )
                        );
                        binding.tvContent.setText(R.string.officer_shell);
                    } else binding.tvContent.setText("");
                }
        );
    }

    private void openEditor() {
        NavHostFragment.findNavController(this).navigate(R.id.customerEditorFragment);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
