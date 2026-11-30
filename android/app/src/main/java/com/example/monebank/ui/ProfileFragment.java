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
    private ProfileViewModel profile;
    private VerifyTransactionFragment.FaceScan moveScan;
    private android.app.Dialog movePinDialog;
    private final androidx.activity.result.ActivityResultLauncher<String> cameraPermission = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), allowed -> {
                if (profile == null) return;
                if (allowed) openMoveScan(); else profile.totpError.setValue("CAMERA_DENIED");
            });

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
        profile = new ViewModelProvider(this).get(ProfileViewModel.class);
        binding.btnMoveSmartOtp.setOnClickListener(v -> {
            if (profile.replacement.getValue() != null) startMoveScan();
            else showMovePin();
        });
        profile.replacement.observe(getViewLifecycleOwner(), data -> renderTotp(profile));
        profile.moveCaptureRequested.observe(getViewLifecycleOwner(), requested -> {
            if (Boolean.TRUE.equals(requested)) {
                profile.moveCaptureRequested.setValue(false); startMoveScan();
            }
        });
        binding.editTotp.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        binding.btnKyc.setOnClickListener(v -> androidx.navigation.fragment.NavHostFragment
                .findNavController(this).navigate(R.id.kycFragment));
        binding.btnTotpStatus.setOnClickListener(v -> profile.loadTotp());
        binding.btnEnroll.setOnClickListener(v -> profile.enrollTotp());
        binding.btnActivate.setOnClickListener(v -> {
            String code = binding.editTotp.getText().toString();
            binding.editTotp.setText("");
            org.json.JSONObject status = profile.totp.getValue();
            boolean smart = status != null && status.optBoolean("enabled");
            if (code.matches("[0-9]{6}")) {
                if (smart) confirmSmartOtpSetup(profile, code, status.optBoolean("legacyActive"));
                else profile.activateTotp(code);
            }
            else if (smart) binding.tvTotp.setText(R.string.smart_otp_pin);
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

    private android.widget.EditText secureCodeField(int hint) {
        android.widget.EditText field = new com.google.android.material.textfield.TextInputEditText(requireContext());
        field.setHint(hint);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        field.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(6)});
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    private void addSecureField(android.widget.LinearLayout form, android.widget.EditText field) {
        var container = new com.google.android.material.textfield.TextInputLayout(
                requireContext(), null, com.google.android.material.R.attr.textInputOutlinedStyle);
        container.setBoxBackgroundMode(com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_OUTLINE);
        var params = new android.widget.LinearLayout.LayoutParams(-1, -2);
        params.topMargin = Math.round(10 * getResources().getDisplayMetrics().density);
        container.addView(field, new android.widget.LinearLayout.LayoutParams(-1, -2));
        form.addView(container, params);
    }

    private void confirmSmartOtpSetup(ProfileViewModel profile, String pin, boolean migrate) {
        AuthRepository session = AuthRepository.getInstance();
        long generation = session.bankGeneration();
        android.widget.EditText repeatedPin = secureCodeField(R.string.smart_otp_pin_repeat);
        android.widget.EditText legacyOtp = migrate ? secureCodeField(R.string.transfer_otp) : null;
        android.widget.LinearLayout form = new android.widget.LinearLayout(requireContext());
        form.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        addSecureField(form, repeatedPin);
        if (legacyOtp != null) addSecureField(form, legacyOtp);
        var prompt = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(migrate ? R.string.smart_otp_migrate : R.string.smart_otp_activate)
                .setMessage(migrate ? R.string.smart_otp_legacy : R.string.smart_otp_confirm_setup)
                .setView(form)
                .setNegativeButton(R.string.smart_otp_cancel, null)
                .setPositiveButton(R.string.smart_otp_activate, null)
                .create();
        prompt.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        prompt.setOnDismissListener(ignored -> {
            repeatedPin.setText("");
            if (legacyOtp != null) legacyOtp.setText("");
        });
        prompt.show();
        prompt.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!session.bankCurrent(generation)) {
                prompt.dismiss();
                return;
            }
            if (!pin.contentEquals(repeatedPin.getText())) {
                repeatedPin.setError(getString(R.string.smart_otp_pin_mismatch));
                return;
            }
            String otp = legacyOtp == null ? null : legacyOtp.getText().toString();
            if (otp != null && !otp.matches("[0-9]{6}")) {
                legacyOtp.setError(getString(R.string.transfer_otp));
                return;
            }
            prompt.dismiss();
            profile.enrollSmartOtp(pin, otp);
        });
    }

    private void renderTotp(ProfileViewModel profile) {
        org.json.JSONObject status = profile.totp.getValue();
        org.json.JSONObject setup = profile.enrollment.getValue();
        boolean busy = Boolean.TRUE.equals(profile.totpBusy.getValue());
        boolean smart = status != null && status.optBoolean("enabled");
        binding.btnMoveSmartOtp.setVisibility(View.GONE);
        binding.securityHeading.setText(smart ? R.string.smart_otp_heading : R.string.totp_heading);
        if (smart) {
            boolean confirmed = status.optBoolean("confirmed");
            boolean legacy = status.optBoolean("legacyActive");
            AuthRepository.State session = AuthRepository.getInstance().state().getValue();
            String uid = session.profile == null ? "" : session.profile.uid;
            boolean local = com.example.monebank.repository.BankRepository.hasSmartOtpKey(uid, status.optString("enrollmentId"));
            String error = profile.totpError.getValue();
            int label = confirmed ? R.string.smart_otp_active : legacy
                    ? R.string.smart_otp_legacy : R.string.smart_otp_setup;
            if (confirmed && !local) label = R.string.smart_otp_other_device;
            if (busy) label = R.string.bank_loading;
            else if ("RECENT_LOGIN_REQUIRED".equals(error)) label = R.string.totp_recent_login;
            else if ("OTP_INVALID_OR_REPLAYED".equals(error)) label = R.string.totp_invalid;
            else if ("SMART_OTP_INVALID".equals(error)) label = R.string.smart_otp_move_invalid_pin;
            else if ("SMART_OTP_LOCKED".equals(error)) label = R.string.smart_otp_move_locked;
            else if ("SMART_OTP_ENROLLMENT_INVALID".equals(error)) label = R.string.smart_otp_move_expired;
            else if ("KYC_FACE_MISMATCH".equals(error)) label = R.string.verify_face_mismatch;
            else if ("KYC_APPROVAL_REQUIRED".equals(error)) label = R.string.verify_kyc_required;
            else if (error != null && error.startsWith("KYC_")) label = KycFragment.errorMessage(error);
            else if ("CAMERA_DENIED".equals(error)) label = R.string.kyc_camera_denied;
            else if (error != null && !error.isEmpty()) label = R.string.smart_otp_setup_failed;
            binding.tvTotp.setText(label);
            binding.btnMoveSmartOtp.setVisibility(confirmed && !local ? View.VISIBLE : View.GONE);
            binding.btnMoveSmartOtp.setEnabled(!busy);
            binding.btnMoveSmartOtp.setText(profile.replacement.getValue() == null
                    ? R.string.smart_otp_move : R.string.smart_otp_move_continue);
            binding.btnTotpStatus.setEnabled(!busy);
            binding.btnEnroll.setVisibility(View.GONE);
            binding.totpSetup.setVisibility(View.GONE);
            binding.btnAuthenticator.setVisibility(View.GONE);
            binding.editTotp.setHint(R.string.smart_otp_pin);
            binding.editTotp.setVisibility(confirmed ? View.GONE : View.VISIBLE);
            binding.btnActivate.setVisibility(confirmed ? View.GONE : View.VISIBLE);
            binding.btnActivate.setEnabled(!busy);
            binding.btnActivate.setText(legacy ? R.string.smart_otp_migrate : R.string.smart_otp_activate);
            return;
        }
        binding.editTotp.setHint(R.string.transfer_otp);
        binding.btnActivate.setText(R.string.totp_activate);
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

    private void showMovePin() {
        android.widget.EditText pin = secureCodeField(R.string.smart_otp_pin);
        android.widget.LinearLayout form = new android.widget.LinearLayout(requireContext());
        form.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = getResources().getDimensionPixelSize(R.dimen.space_16);
        form.setPadding(padding, padding, padding, padding); addSecureField(form, pin);
        androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                binding.getRoot().getContext()).setTitle(R.string.smart_otp_move)
                .setMessage(R.string.smart_otp_move_explanation).setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.transfer_continue, null).create();
        movePinDialog = dialog;
        dialog.setOnDismissListener(v -> { pin.setText(""); movePinDialog = null; });
        dialog.setOnShowListener(v -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(button -> {
                    String entered = pin.getText().toString(); pin.setText("");
                    if (!entered.matches("[0-9]{6}")) { pin.setError(getString(R.string.smart_otp_pin)); return; }
                    dialog.dismiss(); profile.beginDeviceMove(entered);
                }));
        dialog.show();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void startMoveScan() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) openMoveScan();
        else cameraPermission.launch(android.Manifest.permission.CAMERA);
    }

    private void openMoveScan() {
        if (binding == null || !isResumed() || moveScan != null || profile.replacement.getValue() == null) return;
        String id = profile.replacement.getValue().optString("enrollmentId");
        moveScan = new VerifyTransactionFragment.FaceScan(this, id,
                () -> binding != null && isResumed() && profile.replacement.getValue() != null
                        && id.equals(profile.replacement.getValue().optString("enrollmentId")),
                photo -> profile.completeDeviceMove(photo),
                message -> { if (binding != null) binding.tvTotp.setText(message); },
                () -> moveScan = null);
        moveScan.hintText = R.string.smart_otp_move_face_hint;
        moveScan.open();
    }

    @Override public void onStop() {
        if (moveScan != null) moveScan.dialog.dismiss();
        if (movePinDialog != null) movePinDialog.dismiss();
        if (binding != null) binding.editTotp.setText("");
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        if (moveScan != null) moveScan.dialog.dismiss();
        if (movePinDialog != null) movePinDialog.dismiss();
        super.onDestroyView();
        binding = null;
    }
}
