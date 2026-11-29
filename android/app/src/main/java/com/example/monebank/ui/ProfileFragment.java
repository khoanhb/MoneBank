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
        binding.btnKyc.setOnClickListener(v -> androidx.navigation.fragment.NavHostFragment
                .findNavController(this).navigate(R.id.kycFragment));
        binding.btnTotpStatus.setOnClickListener(v -> profile.loadTotp());
        binding.btnEnroll.setOnClickListener(v -> profile.enrollTotp());
        binding.btnActivate.setOnClickListener(v -> {
            String code = binding.editTotp.getText().toString();
            binding.editTotp.setText("");
            if (code.matches("[0-9]{6}")) profile.activateTotp(code);
            else binding.tvTotp.setText(R.string.totp_invalid);
        });
        binding.btnAuthenticator.setOnClickListener(v -> {
            org.json.JSONObject setup = profile.enrollment.getValue();
            if (setup == null) return;
            android.net.Uri uri = android.net.Uri.parse(setup.optString("otpauthUri"));
            if (!"otpauth".equals(uri.getScheme()) || !"totp".equals(uri.getHost())) return;
            try {
                startActivity(android.content.Intent.createChooser(
                        new android.content.Intent(android.content.Intent.ACTION_VIEW, uri),
                        getString(R.string.totp_open_authenticator)));
            } catch (android.content.ActivityNotFoundException error) {
                binding.tvTotp.setText(R.string.totp_manual);
            }
        });
        profile.totp.observe(getViewLifecycleOwner(), data -> renderTotp(profile));
        profile.enrollment.observe(getViewLifecycleOwner(), data -> renderTotp(profile));
        profile.totpBusy.observe(getViewLifecycleOwner(), busy -> renderTotp(profile));
        profile.totpError.observe(getViewLifecycleOwner(), code -> renderTotp(profile));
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
                    String phone = data.optString("phone");
                    binding.editPhone.setText(phone.length() >= 4 ?
                            getString(R.string.profile_masked_phone, phone.substring(phone.length() - 4)) : "");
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
                        binding.totpSection.setVisibility(customer ? View.VISIBLE : View.GONE);
                        binding.kycSummary.setVisibility(customer ? View.VISIBLE : View.GONE);
                        if (customer) profile.loadTotp();
                        binding.contactCard.setVisibility(customer ? View.VISIBLE : View.GONE);
                        binding.identityCard.setVisibility(customer ? View.VISIBLE : View.GONE);
                        if (!Boolean.TRUE.equals(profile.failed.getValue()))
                            profile.load();
                    } else binding.tvContent.setText("");
                }
        );
    }

    private void renderTotp(ProfileViewModel profile) {
        org.json.JSONObject status = profile.totp.getValue();
        org.json.JSONObject setup = profile.enrollment.getValue();
        boolean busy = Boolean.TRUE.equals(profile.totpBusy.getValue());
        boolean enrolled = status != null && status.optBoolean("enrolled");
        boolean confirmed = status != null && status.optBoolean("confirmed");
        String error = profile.totpError.getValue();
        int message = R.string.totp_unknown;
        if (status != null) message = confirmed ? R.string.totp_confirmed
                : enrolled ? R.string.totp_pending : R.string.totp_not_enrolled;
        if (busy) message = R.string.bank_loading;
        else if (error != null && !error.isEmpty()) {
            switch (error) {
                case "RECENT_LOGIN_REQUIRED": message = R.string.totp_recent_login; break;
                case "TOTP_LOCKED":
                case "RATE_LIMITED": message = R.string.totp_locked; break;
                case "OTP_INVALID_OR_REPLAYED": message = R.string.totp_invalid; break;
                case "TOTP_VERSION_CONFLICT":
                case "TOTP_ALREADY_ENROLLED_SUPPORT_REQUIRED":
                case "TOTP_ALREADY_ACTIVE": message = R.string.totp_conflict; break;
                default: message = R.string.totp_unknown;
            }
        }
        binding.tvTotp.setText(message);
        binding.btnTotpStatus.setEnabled(!busy);
        binding.btnEnroll.setVisibility(status != null && !confirmed ? View.VISIBLE : View.GONE);
        binding.btnEnroll.setEnabled(!busy);
        binding.btnEnroll.setText(enrolled ? R.string.totp_reenroll : R.string.totp_enroll);
        binding.editTotp.setVisibility(enrolled && !confirmed ? View.VISIBLE : View.GONE);
        binding.btnActivate.setVisibility(enrolled && !confirmed ? View.VISIBLE : View.GONE);
        binding.btnActivate.setEnabled(!busy);
        String key = setup == null ? null : android.net.Uri.parse(setup.optString("otpauthUri"))
                .getQueryParameter("secret");
        binding.totpSetup.setText(key == null ? "" : getString(R.string.totp_setup_key, key));
        binding.totpSetup.setVisibility(key != null ? View.VISIBLE : View.GONE);
        binding.btnAuthenticator.setVisibility(key != null ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
