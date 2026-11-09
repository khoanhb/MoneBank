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

    @Override
    public void onViewCreated(View view, Bundle saved) {
        AccountViewModel model = new ViewModelProvider(this).get(AccountViewModel.class);
        String id = requireArguments().getString("accountId");
        binding.btnRefresh.setOnClickListener(v -> model.load(id));
        model.data.observe(
                getViewLifecycleOwner(),
                data -> {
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
                    binding.tvType.setText(AccountAdapter.typeLabel(type));
                    binding.tvNumber.setText(data.optString("accountNumber"));
                    AccountAdapter.bindStatus(binding.tvStatus, data.optString("status"));
                    binding.tvAmountLabel.setText(AccountAdapter.amountLabel(type));
                    binding.tvAmount.setText(AccountAdapter.amount(requireContext(), data));
                    binding.balanceCard.setVisibility(View.VISIBLE);
                    binding.infoCard.setVisibility(View.VISIBLE);
                    binding.productCard.setVisibility(
                            "CHECKING".equals(type) ? View.GONE : View.VISIBLE
                    );
                    binding.tvProduct.setText(
                            data.optJSONObject("product") == null ? R.string.product_unavailable :
                                    "SAVING".equals(type) ? R.string.saving_unfunded :
                                            R.string.loan_undisbursed
                    );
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
            if (allowed) model.load(id);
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
