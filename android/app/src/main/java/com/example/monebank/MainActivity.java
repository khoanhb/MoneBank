package com.example.monebank;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavGraph;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.NavigationUI;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.ActivityMainBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;

/** Authenticated shell; server authorization is still required on every API call. */
public final class MainActivity extends AppCompatActivity {
    private ActivityMainBinding binding;
    private SessionViewModel session;
    private NavController nav;
    private String renderedIdentity;
    private boolean foreground;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        EdgeToEdge.enable(this);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        session = new ViewModelProvider(this).get(SessionViewModel.class);
        NavHostFragment host = (NavHostFragment) getSupportFragmentManager().findFragmentById(R.id.navHost);
        nav = host.getNavController();
        nav.addOnDestinationChangedListener((controller, destination, args) -> {
            AuthRepository.State state = session.state().getValue();
            if (state.phase != AuthRepository.Phase.READY
                    || !ScreenNavigator.allowed(state.profile, destination.getId())) {
                binding.shell.setVisibility(View.GONE);
                if (state.phase == AuthRepository.Phase.READY) {
                    nav.navigate("OFFICER".equals(state.profile.role) ? R.id.officerFragment : R.id.homeFragment,
                            null, new NavOptions.Builder().setPopUpTo(R.id.mainNavigation, false).build());
                    binding.shell.setVisibility(View.VISIBLE);
                }
            } else binding.toolbar.setTitle(destination.getLabel());
        });
        binding.btnLogout.setOnClickListener(view -> session.signOut());
        binding.btnRetry.setOnClickListener(view -> session.resume());
        session.state().observe(this, state -> { if (foreground) render(state); });
    }

    @Override protected void onResume() {
        super.onResume();
        session.resume();
        foreground = true;
        render(session.state().getValue());
    }

    @Override protected void onPause() {
        foreground = false;
        binding.shell.setVisibility(View.GONE);
        super.onPause();
    }

    private void render(AuthRepository.State state) {
        if (isFinishing()) return;
        boolean ready = state.phase == AuthRepository.Phase.READY;
        binding.shell.setVisibility(ready ? View.VISIBLE : View.GONE);
        binding.tvSessionMessage.setVisibility(ready ? View.GONE : View.VISIBLE);
        binding.progressSession.setVisibility(state.busy() ? View.VISIBLE : View.GONE);
        binding.btnRetry.setVisibility(state.phase == AuthRepository.Phase.RETRY
                || state.phase == AuthRepository.Phase.DENIED ? View.VISIBLE : View.GONE);
        if (state.phase == AuthRepository.Phase.SIGNED_OUT) {
            startActivity(new Intent(this, LoginActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            return;
        }
        if (!ready) {
            // Remove the old user's view/back stack before retry or a different session.
            renderedIdentity = null;
            if (nav.getCurrentDestination() != null) nav.popBackStack(R.id.mainNavigation, true);
            binding.navigation.getMenu().clear();
            binding.tvSessionMessage.setText(state.phase == AuthRepository.Phase.DENIED
                    ? R.string.profile_denied : state.phase == AuthRepository.Phase.RETRY
                    ? R.string.backend_unavailable : R.string.profile_loading);
            return;
        }
        String identity = state.profile.uid + ":" + state.profile.role;
        if (!identity.equals(renderedIdentity)) {
            renderedIdentity = identity;
            boolean officer = "OFFICER".equals(state.profile.role);
            binding.navigation.getMenu().clear();
            binding.navigation.inflateMenu(officer ? R.menu.officer_navigation : R.menu.customer_navigation);
            NavGraph graph = nav.getNavInflater().inflate(R.navigation.main_navigation);
            graph.setStartDestination(officer ? R.id.officerFragment : R.id.homeFragment);
            nav.setGraph(graph);
            NavigationUI.setupWithNavController(binding.navigation, nav);
            binding.navigation.setOnItemSelectedListener(item ->
                    session.state().getValue().phase == AuthRepository.Phase.READY
                            && ScreenNavigator.allowed(session.state().getValue().profile, item.getItemId())
                            && NavigationUI.onNavDestinationSelected(item, nav));
        }
        if (!ScreenNavigator.allowed(state.profile, nav.getCurrentDestination().getId())) {
            nav.navigate("OFFICER".equals(state.profile.role) ? R.id.officerFragment : R.id.homeFragment);
        }
    }
}
