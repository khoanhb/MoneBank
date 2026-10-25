package com.example.monebank;

import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.monebank.databinding.ActivityLoginBinding;
import android.util.Patterns;
import android.content.Intent;
import android.view.View;
import androidx.lifecycle.ViewModelProvider;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;

public class LoginActivity extends AppCompatActivity {
    private ActivityLoginBinding binding;
    private SessionViewModel session;
    private boolean foreground;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);

        // Tạo giao diện đăng nhập và truy cập các ô nhập/nút qua ViewBinding
        binding = ActivityLoginBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        session = new ViewModelProvider(this).get(SessionViewModel.class);
        session.state().observe(this, state -> { if (foreground) render(state); });
        binding.btnLogin.setOnClickListener(view -> login());
        binding.btnRetry.setOnClickListener(view -> session.resume());
        binding.btnLogout.setOnClickListener(view -> session.signOut());
    }

    @Override protected void onResume() {
        super.onResume();
        session.resume();
        foreground = true;
        render(session.state().getValue());
    }

    @Override protected void onPause() { foreground = false; super.onPause(); }

    private void render(AuthRepository.State state) {
        if (isFinishing()) return;
        if (state.phase == AuthRepository.Phase.READY) {
            binding.editPassword.setText("");
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            return;
        }
        boolean form = state.phase == AuthRepository.Phase.SIGNED_OUT;
        binding.editEmail.setEnabled(form);
        binding.editPassword.setEnabled(form);
        binding.btnLogin.setEnabled(form);
        binding.btnLogin.setVisibility(form ? View.VISIBLE : View.GONE);
        binding.progressSession.setVisibility(state.busy() ? View.VISIBLE : View.GONE);
        binding.btnRetry.setVisibility(state.phase == AuthRepository.Phase.RETRY
                || state.phase == AuthRepository.Phase.DENIED ? View.VISIBLE : View.GONE);
        binding.btnLogout.setVisibility(form ? View.GONE : View.VISIBLE);
        if (!form) binding.editPassword.setText("");
        int message = state.phase == AuthRepository.Phase.SIGNING_IN ? R.string.login_loading
                : state.phase == AuthRepository.Phase.CHECKING ? R.string.profile_loading
                : state.problem == AuthRepository.Problem.PROFILE ? R.string.profile_denied
                : state.problem == AuthRepository.Problem.NETWORK ? R.string.backend_unavailable
                : state.problem == AuthRepository.Problem.EXPIRED ? R.string.session_expired
                : state.problem == AuthRepository.Problem.LOGIN ? R.string.login_failed : R.string.login_help;
        binding.tvSessionMessage.setText(message);
    }

    private void login() {
        String email = binding.editEmail.getText().toString().trim();

        // Giữ nguyên mật khẩu: khoảng trắng có thể là một phần mật khẩu
        String password = binding.editPassword.getText().toString();

        // Xóa lỗi cũ trước khi kiểm tra lần nhập mới
        binding.editEmail.setError(null);
        binding.editPassword.setError(null);

        if (email.isEmpty()) {
            binding.editEmail.setError(getString(R.string.email_required));
            binding.editEmail.requestFocus();
            return;
        }

        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.editEmail.setError(getString(R.string.email_invalid));
            binding.editEmail.requestFocus();
            return;
        }

        if (password.isEmpty()) {
            binding.editPassword.setError(getString(R.string.password_required));
            binding.editPassword.requestFocus();
            return;
        }

        session.signIn(email, password);
    }
}
