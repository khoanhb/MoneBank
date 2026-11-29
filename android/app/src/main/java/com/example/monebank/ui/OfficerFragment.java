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

    private boolean showingPolicy;

    @Override
    public void onSaveInstanceState(Bundle state) {
        state.putBoolean("showingPolicy", showingPolicy);
        super.onSaveInstanceState(state);
    }

    private void showWorkSection(boolean policy) {
        showingPolicy = policy;
        binding.officerCustomers.setVisibility(policy ? View.GONE : View.VISIBLE);
        binding.officerPolicy.setVisibility(policy ? View.VISIBLE : View.GONE);
        binding.btnOfficerCustomers.setSelected(!policy);
        binding.btnOfficerPolicy.setSelected(policy);
        int selected = com.example.monebank.MainActivity.themeColor(requireContext(), R.attr.mbSurfaceSoft);
        int rest = com.example.monebank.MainActivity.themeColor(requireContext(), R.attr.mbSurface);
        binding.btnOfficerCustomers.setBackgroundTintList(android.content.res.ColorStateList.valueOf(policy ? rest : selected));
        binding.btnOfficerPolicy.setBackgroundTintList(android.content.res.ColorStateList.valueOf(policy ? selected : rest));
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentOfficerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle savedState) {
        OfficerViewModel officer = new ViewModelProvider(requireActivity()).get(OfficerViewModel.class);
        if (getResources().getConfiguration().fontScale > 1.3f ||
                getResources().getConfiguration().screenWidthDp < 340) {
            binding.officerSections.setOrientation(android.widget.LinearLayout.VERTICAL);
            for (int index = 0; index < binding.officerSections.getChildCount(); index++) {
                binding.officerSections.getChildAt(index).setLayoutParams(
                        new android.widget.LinearLayout.LayoutParams(-1, -2));
            }
        }
        binding.btnOfficerCustomers.setOnClickListener(v -> showWorkSection(false));
        binding.btnOfficerPolicy.setOnClickListener(v -> showWorkSection(true));
        showWorkSection(savedState != null && savedState.getBoolean("showingPolicy"));
        binding.editEffectiveOn.setText(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toString());
        bindRatePreview(binding.rate3Layout);
        bindRatePreview(binding.rate6Layout);
        bindRatePreview(binding.rate12Layout);
        bindRatePreview(binding.earlyRateLayout);
        binding.btnReloadPolicies.setOnClickListener(v -> officer.loadPolicies());
        binding.btnPublishPolicy.setOnClickListener(v -> {
            try {
                JSONObject body = new JSONObject().put("effectiveOn", binding.editEffectiveOn.getText().toString())
                        .put("rate3Bps", rate(binding.editRate3)).put("rate6Bps", rate(binding.editRate6))
                        .put("rate12Bps", rate(binding.editRate12)).put("earlyRateBps", rate(binding.editEarlyRate));
                officer.publishPolicy(body);
            } catch (org.json.JSONException | IllegalArgumentException invalid) {
                binding.tvPolicyResult.setText(R.string.policy_invalid);
            }
        });
        officer.policies.observe(getViewLifecycleOwner(), data -> {
            if (data != null) binding.tvPolicy.setText(com.example.monebank.model.BankAccount.policyDescription(data));
        });
        officer.policyMessage.observe(getViewLifecycleOwner(), message -> binding.tvPolicyResult.setText(message));
        officer.policyBusy.observe(getViewLifecycleOwner(), busy -> binding.btnPublishPolicy.setEnabled(!busy));
        binding.btnKyc.setOnClickListener(v -> androidx.navigation.fragment.NavHostFragment
                .findNavController(this).navigate(R.id.kycFragment));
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
                        officer.loadPolicies();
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

    private void bindRatePreview(com.google.android.material.textfield.TextInputLayout layout) {
        android.widget.EditText input = layout.getEditText();
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable text) {
                try {
                    int bps = rate(input);
                    String percent = String.format(java.util.Locale.forLanguageTag("vi-VN"), "%.2f", bps / 100.0);
                    layout.setHelperText(getString(R.string.officer_rate_preview, percent, bps));
                } catch (IllegalArgumentException invalid) {
                    layout.setHelperText(null);
                }
            }
        });
    }

    private int rate(android.widget.EditText field) {
        String raw = field.getText().toString();
        if (!raw.matches("[0-9]{1,5}")) throw new IllegalArgumentException();
        int value = Integer.parseInt(raw);
        if (value > 10000) throw new IllegalArgumentException();
        return value;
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
