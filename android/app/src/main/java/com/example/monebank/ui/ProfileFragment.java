package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentProfileBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;
import com.example.monebank.viewmodel.ProfileViewModel;

public final class ProfileFragment extends Fragment {
    private FragmentProfileBinding binding;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentProfileBinding.inflate(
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
        binding.btnLogout.setOnClickListener(
                v -> new ViewModelProvider(requireActivity()).get(
                        SessionViewModel.class
                ).signOut()
        );
        ProfileViewModel profile = new ViewModelProvider(this).get(ProfileViewModel.class);
        binding.btnRefresh.setOnClickListener(v -> profile.load());
        binding.btnSave.setOnClickListener(
                v -> {
                    String address = binding.editAddress.getText().toString().trim();
                    if (address.isEmpty() || address.length() > 250) {
                        binding.tvResult.setText(R.string.validation_contact);
                        return;
                    }
                    profile.save(address);
                }
        );
        profile.data.observe(
                getViewLifecycleOwner(),
                data -> {
                    if (data == null) {
                        binding.tvName.setText(R.string.profile_heading);
                        binding.tvUid.setText("");
                        binding.tvKyc.setText("");
                        binding.editName.setText("");
                        binding.editPhone.setText("");
                        binding.tvIdentityDetails.setText("");
                        binding.editAddress.setText("");
                        binding.tvResult.setText("");
                        return;
                    }
                    binding.tvName.setText(
                            data.optString("displayName").isEmpty() ?
                                    getString(R.string.profile_heading) : data.optString(
                                    "displayName"
                            )
                    );
                    binding.tvContent.setText(
                            "OFFICER".equals(data.optString("role")) ? R.string.role_officer :
                                    R.string.role_customer
                    );
                    binding.tvUid.setText(data.optString("uid"));
                    com.example.monebank.adapter.AccountAdapter.bindStatus(
                            binding.tvKyc,
                            data.optString("kycStatus")
                    );
                    ((com.example.monebank.MainActivity) requireActivity()).displayProfileName(
                            data.optString(
                                    "uid"
                            ),
                            data.optString("displayName").trim()
                    );
                    binding.editName.setText(data.optString("displayName"));
                    binding.editPhone.setText(data.optString("phone"));
                    binding.tvIdentityDetails.setText(
                            getString(
                                    R.string.profile_identity_details,
                                    data.optString("email", ""),
                                    data.optString("dateOfBirth", ""),
                                    data.optString("identityType").isEmpty() ?
                                            getString(R.string.no_value) : getString(
                                            R.string.identity_type_national
                                    ),
                                    data.optString("identityNumberMasked", "")
                            )
                    );
                    binding.editAddress.setText(data.optString("contactAddress"));
                    binding.tvResult.setText(R.string.profile_saved);
                }
        );
        profile.busy.observe(
                getViewLifecycleOwner(),
                busy -> {
                    binding.btnRefresh.setEnabled(!busy);
                    binding.btnSave.setEnabled(!busy);
                    if (busy) binding.tvResult.setText(R.string.bank_loading);
                }
        );
        profile.failed.observe(
                getViewLifecycleOwner(),
                failed -> {
                    if (failed) binding.tvResult.setText(R.string.profile_load_failed);
                }
        );
        profile.errorCode.observe(getViewLifecycleOwner(), code -> {
            if ("PROFILE_VERSION_CONFLICT".equals(code))
                binding.tvResult.setText(R.string.profile_self_conflict);
        });
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(
                getViewLifecycleOwner(),
                state -> {
                    boolean allowed =
                            state.phase == AuthRepository.Phase.READY && ScreenNavigator.allowed(
                                    state.profile,
                                    R.id.profileFragment
                            );
                    binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
                    if (allowed) {
                        binding.tvContent.setText(
                                "OFFICER".equals(state.profile.role) ? R.string.role_officer :
                                        R.string.role_customer
                        );
                        binding.tvUid.setText(state.profile.uid);
                        boolean customer = "CUSTOMER".equals(state.profile.role);
                        binding.contactCard.setVisibility(customer ? View.VISIBLE : View.GONE);
                        binding.identityCard.setVisibility(customer ? View.VISIBLE : View.GONE);
                        if (profile.data.getValue() == null &&
                                !Boolean.TRUE.equals(profile.failed.getValue()))
                            profile.load();
                    } else binding.tvContent.setText("");
                }
        );
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
