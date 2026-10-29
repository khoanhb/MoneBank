package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.databinding.FragmentCustomerEditorBinding;
import com.example.monebank.viewmodel.OfficerViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;
import org.json.JSONException;

public final class CustomerEditorFragment extends Fragment {
    private FragmentCustomerEditorBinding binding;
    private OfficerViewModel model;
    private androidx.appcompat.app.AlertDialog reviewDialog;
    private static final String[] TYPES = {"CHECKING", "SAVING", "MORTGAGE"};

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle saved) {
        binding = FragmentCustomerEditorBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle saved) {
        binding.tvResult.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence text,
                            int start,
                            int count,
                            int after
                    ) {
                    }

                    public void onTextChanged(CharSequence text, int start, int before, int count) {
                        binding.resultCard.setVisibility(
                                text.length() == 0 ? View.GONE : View.VISIBLE
                        );
                    }

                    public void afterTextChanged(android.text.Editable text) {
                    }
                }
        );
        model = new ViewModelProvider(requireActivity()).get(OfficerViewModel.class);
        binding.tvContent.setText(R.string.customer_editor_intro);
        JSONObject data = model.submitted() ? model.storedPayload() : model.selected;
        if (data != null) {
            binding.editEmail.setText(
                    data.optString(
                            "email",
                            model.selected == null ? "" : model.selected.optString("email")
                    )
            );
            binding.editName.setText(
                    data.optString(
                            "displayName",
                            model.selected == null ? "" : model.selected.optString("displayName")
                    )
            );
            binding.editPhone.setText(
                    data.optString(
                            "phone",
                            model.selected == null ? "" : model.selected.optString("phone")
                    )
            );
            binding.editAddress.setText(
                    data.optString(
                            "contactAddress",
                            model.selected == null ? "" : model.selected.optString("contactAddress")
                    )
            );
            binding.editBirthDate.setText(data.optString("dateOfBirth"));
            binding.editIdentityNumber.setText(
                    data.optString(
                            "identityNumber",
                            data.optString("identityNumberMasked")
                    )
            );
            for (int i = 0; i < TYPES.length; i++)
                if (TYPES[i].equals(data.optString("type"))) binding.spinnerType.setSelection(i);
        }
        boolean existing = model.selected != null || model.target() != null;
        binding.editEmail.setEnabled(!existing && !model.submitted());
        binding.editPasswordLayout.setVisibility(existing ? View.GONE : View.VISIBLE);
        binding.editReasonLayout.setVisibility(existing ? View.VISIBLE : View.GONE);
        binding.btnSave.setVisibility(existing && !model.submitted() ? View.VISIBLE : View.GONE);
        lockIntent();
        binding.btnReview.setOnClickListener(v -> review());
        binding.btnNext.setOnClickListener(
                v -> {
                    if (!contactsValid()) return;
                    if (existing && !model.submitted() && model.selected != null &&
                            (!binding.editName.getText().toString().trim().equals(
                                    model.selected.optString("displayName")
                            ) || !binding.editPhone.getText().toString().trim().equals(
                                    model.selected.optString("phone")
                            ) || !binding.editAddress.getText().toString().trim().equals(
                                    model.selected.optString("contactAddress")
                            ))) {
                        binding.tvResult.setText(R.string.save_before_account);
                        return;
                    }
                    if (!existing && (binding.editPassword.length() < 12 ||
                            binding.editPassword.length() > 128 ||
                            !android.util.Patterns.EMAIL_ADDRESS.matcher(
                                    binding.editEmail.getText().toString().trim()
                            ).matches())) {
                        binding.tvResult.setText(R.string.validation_email_password);
                        return;
                    }
                    binding.contactGroup.setVisibility(View.GONE);
                    binding.accountGroup.setVisibility(View.VISIBLE);
                    binding.tvStep.setText(R.string.step_account);
                }
        );
        binding.btnDetails.setOnClickListener(
                v -> {
                    binding.accountGroup.setVisibility(View.GONE);
                    binding.contactGroup.setVisibility(View.VISIBLE);
                    binding.tvStep.setText(R.string.step_contact);
                }
        );
        binding.btnSave.setOnClickListener(v -> save());
        model.result.observe(
                getViewLifecycleOwner(),
                result -> {
                    if (result == null) return;
                    if (result.has("state")) {
                        boolean done = "DONE".equals(result.optString("state"));
                        binding.tvStep.setText(R.string.step_result);
                        binding.tvContent.setVisibility(View.GONE);
                        binding.tvResult.setText(
                                done ? R.string.result_done_title : R.string.result_pending_title
                        );
                        binding.tvResult.setTextAppearance(com.example.monebank.R.style.Text_MoneBank_Section);
                        binding.tvResult.setTextColor(
                                com.example.monebank.MainActivity.themeColor(
                                        binding.getRoot().getContext(),
                                        done ? R.attr.mbSuccess : R.attr.mbPending
                                )
                        );
                        binding.resultDetails.setVisibility(View.VISIBLE);
                        binding.resultSupport.setVisibility(View.VISIBLE);
                        binding.tvResultName.setText(
                                binding.editName.length() == 0 ? getString(R.string.no_value) :
                                        binding.editName.getText()
                        );
                        binding.tvResultEmail.setText(
                                binding.editEmail.length() == 0 ? getString(R.string.no_value) :
                                        binding.editEmail.getText()
                        );
                        binding.tvResultType.setText(
                                binding.spinnerType
                                        .getSelectedItem()
                                        .toString()
                        );
                        String number = result.optString("accountNumber");
                        binding.tvResultAccount.setText(
                                number.isEmpty() ? getString(R.string.no_value) : number
                        );
                        binding.tvResultRequest.setText(result.optString("requestId"));
                        binding.tvResultHelp.setText(
                                done ? R.string.result_done_help : R.string.result_pending_help
                        );
                        binding.btnReview.setEnabled(!"DONE".equals(result.optString("state")));
                        if ("DONE".equals(result.optString("state"))) {
                            binding.contactGroup.setVisibility(View.GONE);
                            binding.accountGroup.setVisibility(View.GONE);
                            binding.getRoot().post(
                                    () -> {
                                        if (binding != null) binding.getRoot().scrollTo(0, 0);
                                    }
                            );
                        }
                        binding.editPassword.setText("");
                    } else binding.tvResult.setText(R.string.contact_saved);
                }
        );
        model.busy.observe(
                getViewLifecycleOwner(),
                busy -> {
                    binding.btnSave.setEnabled(!busy);
                    binding.btnNext.setEnabled(!busy);
                    binding.btnDetails.setEnabled(!busy);
                    JSONObject result = model.result.getValue();
                    binding.btnReview.setEnabled(
                            !busy && (result == null || !"DONE".equals(
                                    result.optString(
                                            "state"
                                    )
                            ))
                    );
                    if (busy) {
                        binding.resultDetails.setVisibility(View.GONE);
                        binding.resultSupport.setVisibility(View.GONE);
                        binding.tvResult.setTextAppearance(R.style.Text_MoneBank_Body);
                        binding.tvResult.setTextColor(
                                com.example.monebank.MainActivity.themeColor(
                                        binding.getRoot().getContext(),
                                        R.attr.mbTextSecondary
                                )
                        );
                        binding.tvResult.setText(R.string.bank_loading);
                    }
                }
        );
        model.failed.observe(
                getViewLifecycleOwner(),
                failed -> {
                    lockIntent();
                    if (failed) {
                        String code = model.errorCode.getValue();
                        int message = "PHONE_ALREADY_EXISTS".equals(code) ? R.string.phone_exists :
                                "EMAIL_ALREADY_EXISTS".equals(
                                        code
                                ) ? R.string.email_exists : "PROFILE_VERSION_CONFLICT".equals(
                                        code
                                ) ? R.string.profile_conflict : R.string.bank_failed;
                        binding.resultDetails.setVisibility(View.GONE);
                        binding.resultSupport.setVisibility(View.VISIBLE);
                        binding.tvResultRequest.setText(model.requestId());
                        binding.tvResult.setTextColor(
                                com.example.monebank.MainActivity.themeColor(
                                        binding.getRoot().getContext(),
                                        R.attr.mbError
                                )
                        );
                        binding.tvResult.setText(message);
                    }
                }
        );
        if (model.submitted() && model.result.getValue() == null) model.checkStatus();
    }

    private void lockIntent() {
        boolean editable = !model.submitted();
        boolean create = editable && model.selected == null && model.target() == null;
        binding.editName.setEnabled(create);
        binding.editPhone.setEnabled(create);
        binding.editBirthDate.setEnabled(create);
        binding.editIdentityNumber.setEnabled(create);
        binding.editAddress.setEnabled(editable);
        binding.spinnerType.setEnabled(editable);
        if (!editable) binding.btnSave.setVisibility(View.GONE);
    }

    private boolean contactsValid() {
        String name = binding.editName.getText().toString().trim(), phone = binding.editPhone
                .getText()
                .toString()
                .trim();
        String address = binding.editAddress.getText().toString().trim();
        if (name.isEmpty() || name.length() > 100 || !phone.matches("\\+?[0-9]{9,15}") ||
                address.isEmpty() || address.length() > 250) {
            binding.tvResult.setText(R.string.validation_contact);
            return false;
        }
        if (model.selected == null && model.target() == null) {
            try {
                String birth = binding.editBirthDate.getText().toString().trim();
                java.time.LocalDate parsed = java.time.LocalDate.parse(birth);
                if (!parsed.toString().equals(birth) || parsed.isAfter(
                        java.time.LocalDate.now(
                                java.time.ZoneId.of(
                                        "Asia/Ho_Chi_Minh"
                                )
                        )
                ) || !binding.editIdentityNumber.getText().toString().matches(
                        "[0-9]{12}"
                )) throw new IllegalArgumentException();
            } catch (RuntimeException invalid) {
                binding.tvResult.setText(R.string.identity_validation);
                return false;
            }
        }
        return true;
    }

    private JSONObject contactBody() throws JSONException {
        JSONObject result = new JSONObject().put(
                "contactAddress",
                binding.editAddress.getText().toString().trim()
        );
        if (model.selected == null && model.target() == null) {
            result.put("displayName", binding.editName.getText().toString().trim()).put(
                    "phone",
                    binding.editPhone.getText().toString().trim()
            ).put("dateOfBirth", binding.editBirthDate.getText().toString().trim()).put(
                    "identityType",
                    "NATIONAL_ID"
            ).put("identityNumber", binding.editIdentityNumber.getText().toString().trim());
        }
        return result;
    }

    private void save() {
        if (!contactsValid() || model.selected == null) return;
        String reason = binding.editReason.getText().toString().trim();
        if (reason.length() < 5 || reason.length() > 250) {
            binding.tvResult.setText(R.string.validation_reason);
            return;
        }
        try {
            model.edit(
                    contactBody().put("version", model.selected.optInt("version")).put(
                            "reason",
                            reason
                    )
            );
        } catch (JSONException error) {
            binding.tvResult.setText(R.string.bank_failed);
        }
    }

    private void review() {
        try {
            boolean existing = model.selected != null || model.target() != null;
            String uid = model.submitted() ? model.target() : existing ? model.selected.optString(
                    "uid"
            ) : null;
            JSONObject body;
            if (model.submitted()) body = model.storedPayload();
            else {
                if (!contactsValid()) return;
                body = existing ? new JSONObject() : contactBody();
                body.put("type", TYPES[binding.spinnerType.getSelectedItemPosition()]);
                if (!existing) body.put("email", binding.editEmail.getText().toString().trim());
            }
            if (body == null) return;
            if (!existing) {
                String password = binding.editPassword.getText().toString();
                if (!android.util.Patterns.EMAIL_ADDRESS
                        .matcher(body.optString("email"))
                        .matches() || password.length() < 12 || password.length() > 128) {
                    binding.tvResult.setText(R.string.validation_email_password);
                    return;
                }
                body.put("password", password);
            }
            com.example.monebank.databinding.DialogReviewOperationBinding review = com.example.monebank.databinding.DialogReviewOperationBinding.inflate(
                    getLayoutInflater()
            );
            review.tvReviewName.setText(binding.editName.getText());
            review.tvReviewEmail.setText(binding.editEmail.getText());
            review.tvReviewPhone.setText(binding.editPhone.getText());
            review.tvReviewAddress.setText(binding.editAddress.getText());
            String number = binding.editIdentityNumber.getText().toString();
            String masked = number.length() > 4 ? "••••••••" + number.substring(
                    number.length() - 4
            ) : number;
            review.tvReviewIdentity.setText(
                    getString(
                            R.string.profile_identity_details,
                            binding.editEmail.getText(),
                            binding.editBirthDate.getText(),
                            getString(R.string.identity_type_national),
                            masked
                    )
            );
            review.tvReviewType.setText(binding.spinnerType.getSelectedItem().toString());
            review.tvReviewRequest.setText(model.requestId());
            MaterialAlertDialogBuilder reviewBuilder = new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.review_heading)
                    .setView(
                            review.getRoot()
                    );
            android.graphics.drawable.Drawable dialogBackground = reviewBuilder.getBackground();
            if (dialogBackground != null) {
                dialogBackground = dialogBackground.mutate();
                dialogBackground.setTint(com.example.monebank.MainActivity.themeColor(
                        review.getRoot().getContext(), R.attr.mbBackground
                ));
                reviewBuilder.setBackground(dialogBackground);
            }
            reviewDialog = reviewBuilder.create();
            review.btnReviewCancel.setOnClickListener(v -> reviewDialog.dismiss());
            review.btnReviewConfirm.setOnClickListener(
                    v -> {
                        model.submit(body, uid);
                        lockIntent();
                        reviewDialog.dismiss();
                    }
            );
            reviewDialog.show();
        } catch (JSONException error) {
            binding.tvResult.setText(R.string.bank_failed);
        }
    }

    @Override
    public void onDestroyView() {
        if (reviewDialog != null) {
            reviewDialog.dismiss();
            reviewDialog = null;
        }
        if (binding != null) binding.editPassword.setText("");
        super.onDestroyView();
        binding = null;
    }
}
