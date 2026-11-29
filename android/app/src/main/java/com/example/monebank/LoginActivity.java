package com.example.monebank;

import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.monebank.databinding.ActivityLoginBinding;

import android.content.Intent;
import android.view.View;

import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;

public class LoginActivity extends AppCompatActivity {
    private ActivityLoginBinding binding;
    private SessionViewModel session;
    private boolean foreground;
    private boolean keyboardVisible;
    private android.content.SharedPreferences remembered;
    private androidx.appcompat.app.AlertDialog resetDialog;
    private AuthRepository.State lastNoticeState;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        getDelegate().setLocalNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);

        // Tạo giao diện đăng nhập và truy cập các ô nhập/nút qua ViewBinding
        binding = ActivityLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.editPasswordLayout.setEndIconOnClickListener(v -> {
            boolean reveal = binding.editPassword.getTransformationMethod() != null;
            int cursor = binding.editPassword.getSelectionEnd();
            binding.editPassword.setTransformationMethod(reveal ? null :
                    android.text.method.PasswordTransformationMethod.getInstance());
            binding.editPassword.setSelection(Math.max(0, cursor));
            binding.editPasswordLayout.setEndIconContentDescription(
                    reveal ? R.string.hide_password : R.string.show_password);
        });
        remembered = getSharedPreferences("remembered-login", MODE_PRIVATE);
        String savedPhone = remembered.getString("phone", "");
        binding.editEmail.setText(savedPhone);
        showRemembered(!savedPhone.isEmpty());
        binding.btnOtherAccount.setOnClickListener(
                v -> {
                    remembered.edit().clear().apply();
                    binding.editEmail.setText("");
                    binding.editPassword.setText("");
                    binding.editPasswordLayout.setError(null);
                    showRemembered(false);
                    binding.editEmail.requestFocus();
                }
        );
        binding.btnForgotPassword.setOnClickListener(v -> showPasswordReset());
        binding.btnSupport.setOnClickListener(
                v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                        this
                )
                        .setTitle(R.string.login_support)
                        .setMessage(R.string.support_login_body)
                        .setPositiveButton(
                                android.R.string.ok,
                                null
                        )
                        .show()
        );
        androidx.core.view.WindowInsetsControllerCompat systemBarAppearance = androidx.core.view.WindowCompat.getInsetsController(
                getWindow(),
                getWindow().getDecorView()
        );
        systemBarAppearance.setAppearanceLightStatusBars(true);
        systemBarAppearance.setAppearanceLightNavigationBars(true);

        ViewCompat.setOnApplyWindowInsetsListener(
                binding.getRoot(),
                (v, insets) -> {
                    Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
                    Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
                    keyboardVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
                    binding.heroSpace.setVisibility(keyboardVisible ||
                            getResources().getConfiguration().screenHeightDp < 480 ? View.GONE : View.VISIBLE);
                    v.setPadding(
                            systemBars.left,
                            systemBars.top,
                            systemBars.right,
                            Math.max(systemBars.bottom, keyboard.bottom)
                    );
                    return WindowInsetsCompat.CONSUMED;
                }
        );

        binding.getRoot().getViewTreeObserver().addOnGlobalLayoutListener(
                () -> {
                    View focused = getCurrentFocus();
                    if (keyboardVisible && focused instanceof android.widget.EditText) {
                        int[] position = new int[2];
                        focused.getLocationInWindow(position);
                        int bottom = binding.getRoot().getHeight() -
                                binding.getRoot().getPaddingBottom();
                        int top = binding.getRoot().getPaddingTop();
                        if (position[1] + focused.getHeight() > bottom) {
                            binding.getRoot().scrollBy(
                                    0,
                                    position[1] + focused.getHeight() - bottom
                            );
                        } else if (position[1] < top) binding.getRoot().scrollBy(
                                0,
                                position[1] - top
                        );
                    }
                }
        );

        binding.getRoot().addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    android.view.View content = binding.getRoot().getChildAt(0);
                    int available =
                            binding.getRoot().getWidth() - binding.getRoot().getPaddingLeft() -
                                    binding.getRoot().getPaddingRight();
                    int width = Math.min(
                            available,
                            getResources().getDimensionPixelSize(R.dimen.login_max_width)
                    );
                    if (width > 0 && content.getLayoutParams().width != width) {
                        android.view.ViewGroup.LayoutParams params = content.getLayoutParams();
                        params.width = width;
                        content.setLayoutParams(params);
                    }
                }
        );

        session = new ViewModelProvider(this).get(SessionViewModel.class);
        session.state().observe(
                this,
                state -> {
                    if (foreground) render(state);
                }
        );
        binding.btnLogin.setOnClickListener(view -> login());
    }

    @Override
    protected void onResume() {
        super.onResume();
        session.resume();
        foreground = true;
        render(session.state().getValue());
    }

    @Override
    protected void onPause() {
        binding.editPassword.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        binding.editPasswordLayout.setEndIconContentDescription(R.string.show_password);
        foreground = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (!isFinishing() && !isChangingConfigurations()) session.background();
        super.onStop();
    }

    private void render(AuthRepository.State state) {
        if (isFinishing()) return;
        if (state.phase == AuthRepository.Phase.RETRY ||
                state.phase == AuthRepository.Phase.DENIED) {
            int message = state.phase == AuthRepository.Phase.RETRY
                    ? R.string.connection_failed : R.string.profile_denied;
            // An incomplete login cannot retain an authenticated shell or require a retry control.
            session.signOut();
            com.google.android.material.snackbar.Snackbar.make(
                    binding.getRoot(),
                    message,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            ).show();
            return;
        }
        if (state.phase == AuthRepository.Phase.READY) {
            if (!state.profile.phone.isEmpty()) {
                remembered.edit().remove("enabled").putString(
                        "phone",
                        state.profile.phone
                ).putString(
                        "name",
                        state.profile.displayName
                ).apply();
            } else remembered.edit().clear().apply();
            binding.editPassword.setText("");
            startActivity(
                    new Intent(
                            this,
                            MainActivity.class
                    ).putExtra("vnpayReturn", getIntent().getData() != null
                            && "monebank".equals(getIntent().getData().getScheme())
                            && "vnpay".equals(getIntent().getData().getHost())
                            && "/return".equals(getIntent().getData().getPath()))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
            );
            finish();
            return;
        }
        boolean form = state.phase == AuthRepository.Phase.SIGNED_OUT;
        binding.editEmail.setEnabled(form);
        binding.editPassword.setEnabled(form);
        binding.btnLogin.setEnabled(form);
        binding.btnOtherAccount.setEnabled(form);
        binding.btnForgotPassword.setEnabled(form);
        binding.btnLogin.setVisibility(View.VISIBLE);
        binding.progressSession.setVisibility(state.busy() ? View.VISIBLE : View.GONE);
        if (!form) binding.editPassword.setText("");
        boolean networkError = !state.busy() && state.problem == AuthRepository.Problem.NETWORK;
        if (networkError && lastNoticeState != state) {
            com.google.android.material.snackbar.Snackbar.make(
                    binding.getRoot(),
                    R.string.connection_failed,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            ).show();
        }
        lastNoticeState = state;
        int message = state.problem == AuthRepository.Problem.PROFILE ? R.string.profile_denied :
                state.problem == AuthRepository.Problem.EXPIRED ? R.string.session_expired :
                        R.string.login_failed;
        binding.tvSessionMessage.setText(message);
        binding.tvSessionMessage.setVisibility(
                !state.busy() && !networkError && state.problem != AuthRepository.Problem.NONE ?
                        View.VISIBLE : View.GONE
        );
    }

    private void login() {
        String phone = binding.editEmail.getText().toString().trim();

        // Giữ nguyên mật khẩu: khoảng trắng có thể là một phần mật khẩu
        String password = binding.editPassword.getText().toString();

        // Xóa lỗi cũ trước khi kiểm tra lần nhập mới
        binding.editEmailLayout.setError(null);
        binding.editPasswordLayout.setError(null);

        if (phone.isEmpty()) {
            binding.editEmailLayout.setError(getString(R.string.phone_required));
            binding.editEmail.requestFocus();
            return;
        }

        if (!phone.matches("(?:0|\\+84)[35789][0-9]{8}")) {
            binding.editEmailLayout.setError(getString(R.string.phone_invalid));
            binding.editEmail.requestFocus();
            return;
        }

        if (password.isEmpty()) {
            binding.editPasswordLayout.setError(getString(R.string.password_required));
            binding.editPassword.requestFocus();
            return;
        }

        session.signIn(phone, password);
    }

    private void showRemembered(boolean show) {
        binding.editEmailLayout.setVisibility(show ? View.GONE : View.VISIBLE);
        binding.loginCaption.setVisibility(show ? View.GONE : View.VISIBLE);
        binding.btnOtherAccount.setVisibility(show ? View.VISIBLE : View.GONE);
        String name = remembered.getString("name", "");
        binding.tvWelcome.setText(
                show && !name.isEmpty() ? getString(
                        R.string.home_greeting,
                        name
                ) : getString(R.string.login_welcome)
        );
    }

    private com.google.android.material.textfield.TextInputEditText resetField(
            android.widget.LinearLayout parent,
            int label,
            int inputType
    ) {
        com.google.android.material.textfield.TextInputLayout layout = new com.google.android.material.textfield.TextInputLayout(
                this
        );
        layout.setHint(getString(label));
        com.google.android.material.textfield.TextInputEditText input = new com.google.android.material.textfield.TextInputEditText(
                layout.getContext()
        );
        input.setInputType(inputType);
        input.setSaveEnabled(false);
        input.setMinHeight(Math.round(56 * getResources().getDisplayMetrics().density));
        layout.addView(input, new android.widget.LinearLayout.LayoutParams(-1, -2));
        parent.addView(layout, new android.widget.LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    private void showPasswordReset() {
        if (resetDialog != null && resetDialog.isShowing()) return;
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        android.widget.LinearLayout fields = new android.widget.LinearLayout(this);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        fields.setPadding(pad, pad, pad, pad);
        scroll.addView(fields);
        android.widget.TextView help = new android.widget.TextView(this);
        help.setText(R.string.reset_help);
        help.setPadding(0, 0, 0, pad);
        fields.addView(help);
        com.google.android.material.textfield.TextInputEditText name = resetField(
                fields,
                R.string.field_name,
                android.text.InputType.TYPE_CLASS_TEXT |
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        );
        com.google.android.material.textfield.TextInputEditText phone = resetField(
                fields,
                R.string.login_phone_label,
                android.text.InputType.TYPE_CLASS_PHONE
        );
        phone.setText(binding.editEmail.getText());
        name.setText(remembered.getString("name", ""));
        com.google.android.material.textfield.TextInputEditText type = resetField(
                fields,
                R.string.field_identity_type,
                android.text.InputType.TYPE_NULL
        );
        type.setText(R.string.identity_type_national);
        type.setFocusable(false);
        com.google.android.material.textfield.TextInputEditText number = resetField(
                fields,
                R.string.field_identity_number,
                android.text.InputType.TYPE_CLASS_NUMBER
        );
        number.setFilters(
                new android.text.InputFilter[]{
                        new android.text.InputFilter.LengthFilter(12)
                }
        );
        android.widget.TextView result = new android.widget.TextView(this);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        fields.addView(result);
        resetDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(
                        R.string.forgot_password
                )
                .setView(scroll)
                .setNegativeButton(
                        R.string.action_cancel,
                        null
                )
                .setPositiveButton(R.string.reset_send, null)
                .create();
        resetDialog.setOnDismissListener(
                dialog -> {
                    name.setText("");
                    phone.setText("");
                    number.setText("");
                    resetDialog = null;
                }
        );
        resetDialog.setOnShowListener(
                dialog -> resetDialog
                        .getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(
                                v -> {
                                    if (name.getText().toString().trim().isEmpty()) {
                                        name.setError(getString(R.string.reset_name_required));
                                        name.requestFocus();
                                        return;
                                    }
                                    if (!phone.getText().toString().trim().matches("(?:0|\\+84)[35789][0-9]{8}")) {
                                        phone.setError(getString(R.string.phone_invalid));
                                        phone.requestFocus();
                                        return;
                                    }
                                    if (!number.getText().toString().matches("[0-9]{12}")) {
                                        number.setError(getString(R.string.reset_id_invalid));
                                        number.requestFocus();
                                        return;
                                    }
                                    org.json.JSONObject body = new org.json.JSONObject();
                                    try {
                                        body
                                                .put(
                                                        "displayName",
                                                        name.getText().toString().trim()
                                                )
                                                .put(
                                                        "phone",
                                                        phone.getText().toString().trim()
                                                )
                                                .put("identityType", "NATIONAL_ID")
                                                .put(
                                                        "identityNumber",
                                                        number.getText().toString()
                                                );
                                    } catch (org.json.JSONException invalid) {
                                        result.setText(R.string.validation_contact);
                                        return;
                                    }
                                    final androidx.appcompat.app.AlertDialog target = resetDialog;
                                    target
                                            .getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                                            .setEnabled(
                                                    false
                                            );
                                    session.resetPassword(body).addOnCompleteListener(
                                            task -> {
                                                if (isFinishing() || isDestroyed() ||
                                                        !target.isShowing())
                                                    return;
                                                Exception error = task.getException();
                                                int status =
                                                        error instanceof com.example.monebank.api.ApiClient.Failure ?
                                                                ((com.example.monebank.api.ApiClient.Failure) error).status :
                                                                0;
                                                result.setText(
                                                        task.isSuccessful() ? R.string.reset_sent :
                                                                status == 429 ?
                                                                        R.string.reset_rate_limited :
                                                                        R.string.reset_failed
                                                );
                                                target
                                                        .getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                                                        .setEnabled(
                                                                !task.isSuccessful()
                                                        );
                                                if (task.isSuccessful()) {
                                                    number.setText("");
                                                    name.setText("");
                                                }
                                            }
                                    );
                                }
                        )
        );
        resetDialog.show();
    }

    @Override
    protected void onDestroy() {
        if (resetDialog != null) resetDialog.dismiss();
        if (binding != null) binding.editPassword.setText("");
        super.onDestroy();
    }
}
