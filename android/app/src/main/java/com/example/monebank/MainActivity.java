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

/**
 * Authenticated shell; server authorization is still required on every API call.
 */
public final class MainActivity extends AppCompatActivity {
    private ActivityMainBinding binding;
    private SessionViewModel session;
    private NavController nav;
    private String renderedIdentity;
    private boolean foreground;
    private String restoredIdentity;
    private String displayedProfileUid;
    private String displayedProfileName = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        getDelegate().setLocalNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
        if (savedInstanceState != null) restoredIdentity = savedInstanceState.getString("m3Identity");
        super.onCreate(savedInstanceState);
        session = new ViewModelProvider(this).get(SessionViewModel.class);
        // Revalidate before inflating/restoring business Fragments. A READY
        // emitted by Login must not launch their requests under its old ticket.
        session.resume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        EdgeToEdge.enable(this);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        androidx.core.view.WindowInsetsControllerCompat systemBarAppearance = androidx.core.view.WindowCompat.getInsetsController(
                getWindow(),
                getWindow().getDecorView()
        );
        systemBarAppearance.setAppearanceLightStatusBars(true);
        systemBarAppearance.setAppearanceLightNavigationBars(true);
        ViewCompat.setOnApplyWindowInsetsListener(
                binding.getRoot(),
                (view, insets) -> {
                    Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
                    Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
                    view.setPadding(
                            bars.left,
                            bars.top,
                            bars.right,
                            Math.max(bars.bottom, keyboard.bottom)
                    );
                    return WindowInsetsCompat.CONSUMED;
                }
        );
        binding.shell.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    int width = Math.min(
                            binding.shell.getWidth(),
                            getResources().getDimensionPixelSize(R.dimen.page_max_width)
                    );
                    if (width > 0 && binding.navHost.getLayoutParams().width != width) {
                        android.view.ViewGroup.LayoutParams params = binding.navHost.getLayoutParams();
                        params.width = width;
                        binding.navHost.setLayoutParams(params);
                    }
                }
        );
        NavHostFragment host = (NavHostFragment) getSupportFragmentManager().findFragmentById(R.id.navHost);
        nav = host.getNavController();
        nav.addOnDestinationChangedListener(
                (controller, destination, args) -> {
                    AuthRepository.State state = session.state().getValue();
                    if (state.phase != AuthRepository.Phase.READY || !ScreenNavigator.allowed(
                            state.profile,
                            destination.getId()
                    )) {
                        binding.shell.setVisibility(View.GONE);
                        if (state.phase == AuthRepository.Phase.READY) {
                            nav.navigate(
                                    "OFFICER".equals(state.profile.role) ? R.id.officerFragment :
                                            R.id.homeFragment,
                                    null,
                                    new NavOptions.Builder().setPopUpTo(
                                            R.id.mainNavigation,
                                            false
                                    ).build()
                            );
                            binding.shell.setVisibility(View.VISIBLE);
                        }
                    } else {
                        applyPalette(
                                "CUSTOMER".equals(state.profile.role) &&
                                        destination.getId() != R.id.homeFragment
                        );
                        if (destination.getId() == R.id.homeFragment) {
                            binding.toolbar.setTitle(R.string.app_name);
                            android.graphics.drawable.Drawable logo = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                                    this,
                                    R.drawable.logo_monebank
                            );
                            int width = Math.round(28 * getResources().getDisplayMetrics().density);
                            logo.setBounds(0, 0, width, Math.round(width * 1184f / 1920f));
                            binding.toolbar.setLogo(logo);
                            for (int i = 0; i < binding.toolbar.getChildCount(); i++) {
                                View child = binding.toolbar.getChildAt(i);
                                if (child instanceof android.widget.ImageView &&
                                        ((android.widget.ImageView) child).getDrawable() == logo) {
                                    android.view.ViewGroup.LayoutParams params = child.getLayoutParams();
                                    params.width = width;
                                    params.height = Math.round(width * 1184f / 1920f);
                                    if (params instanceof android.view.ViewGroup.MarginLayoutParams) {
                                        ((android.view.ViewGroup.MarginLayoutParams) params).setMarginEnd(
                                                Math.round(
                                                        12 *
                                                                getResources().getDisplayMetrics().density
                                                )
                                        );
                                    }
                                    child.setLayoutParams(params);
                                }
                            }
                        } else {
                            binding.toolbar.setLogo(null);
                            binding.toolbar.setTitle(destination.getLabel());
                        }
                        updateNavigation(destination.getId());
                        boolean detail = destination.getId() == R.id.mapFragment || destination.getId() == R.id.chatFragment || destination.getId() == R.id.accountDetailFragment ||
                                destination.getId() == R.id.customerEditorFragment ||
                                destination.getId() == R.id.kycFragment || destination.getId() == R.id.transferFragment ||
                                destination.getId() == R.id.verifyTransactionFragment;
                        binding.toolbar.setNavigationIcon(
                                detail ?
                                        androidx.appcompat.content.res.AppCompatResources.getDrawable(
                                                this,
                                                R.drawable.ic_back
                                        ) : null
                        );
                        if (binding.toolbar.getNavigationIcon() != null)
                            binding.toolbar.getNavigationIcon().mutate().setTint(
                                    themeColor(
                                            new androidx.appcompat.view.ContextThemeWrapper(
                                                    this,
                                                    "CUSTOMER".equals(state.profile.role) &&
                                                            destination.getId() !=
                                                                    R.id.homeFragment ?
                                                            R.style.Theme_MoneBank_Customer :
                                                            R.style.Theme_MoneBank
                                            ),
                                            R.attr.mbTextPrimary
                                    )
                            );
                        binding.toolbar.setNavigationContentDescription(R.string.action_up);
                    }
                }
        );
        binding.toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        binding.btnSessionLogout.setOnClickListener(view -> session.signOut());
        binding.btnRetry.setOnClickListener(view -> session.resume());
        session.state().observe(
                this,
                state -> {
                    if (foreground) render(state);
                }
        );
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (retainedDestination()) {
            outState.putString("m3Identity", renderedIdentity != null ? renderedIdentity : restoredIdentity);
        }
        super.onSaveInstanceState(outState);
    }

    private void updateNavigation(int destination) {
        boolean focused = destination == R.id.transferFragment || destination == R.id.verifyTransactionFragment;
        binding.navigation.setVisibility(focused ? View.GONE : View.VISIBLE);
        if (destination == R.id.mapFragment || destination == R.id.chatFragment ||
                destination == R.id.accountDetailFragment) {
            android.view.MenuItem home = binding.navigation.getMenu().findItem(R.id.homeFragment);
            if (home != null) home.setChecked(true);
        }
    }

    private boolean retainedDestination() {
        if (nav.getCurrentDestination() == null) return false;
        int id = nav.getCurrentDestination().getId();
        return id == R.id.officerFragment || id == R.id.kycFragment || id == R.id.profileFragment || id == R.id.transferFragment
                || id == R.id.verifyTransactionFragment || id == R.id.historyFragment || id == R.id.accountDetailFragment
                || id == R.id.servicesFragment || id == R.id.mapFragment || id == R.id.chatFragment;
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
        foreground = false;
        binding.shell.setVisibility(View.GONE);
        if (!isChangingConfigurations()) session.background();
        super.onPause();
    }

    private void render(AuthRepository.State state) {
        if (isFinishing()) return;
        boolean ready = state.phase == AuthRepository.Phase.READY;
        binding.btnSessionLogout.setVisibility(ready ? View.GONE : View.VISIBLE);
        binding.shell.setVisibility(ready ? View.VISIBLE : View.GONE);
        binding.tvSessionMessage.setVisibility(ready ? View.GONE : View.VISIBLE);
        binding.progressSession.setVisibility(state.busy() ? View.VISIBLE : View.GONE);
        binding.btnRetry.setVisibility(
                state.phase == AuthRepository.Phase.RETRY ||
                        state.phase == AuthRepository.Phase.DENIED ? View.VISIBLE : View.GONE
        );
        if (state.phase == AuthRepository.Phase.SIGNED_OUT) {
            startActivity(
                    new Intent(
                            this,
                            LoginActivity.class
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
            );
            finish();
            return;
        }
        if (!ready) {
            applyPalette(false);
            // A camera or authenticator handoff needs its fragment during revalidation.
            // The shell stays hidden until the same principal is verified again.
            if (!(state.phase == AuthRepository.Phase.CHECKING && retainedDestination() &&
                    (renderedIdentity != null || restoredIdentity != null))) {
                renderedIdentity = null;
                restoredIdentity = null;
                displayedProfileUid = null;
                displayedProfileName = "";
                if (nav.getCurrentDestination() != null) nav.popBackStack(R.id.mainNavigation, true);
                binding.navigation.getMenu().clear();
            }
            binding.tvSessionMessage.setText(
                    state.phase == AuthRepository.Phase.DENIED ? R.string.profile_denied :
                            state.phase == AuthRepository.Phase.RETRY ?
                                    R.string.backend_unavailable : R.string.profile_loading
            );
            return;
        }
        String identity = state.profile.uid + ":" + state.profile.role;
        if (!identity.equals(renderedIdentity) || nav.getCurrentDestination() == null) {
            renderedIdentity = identity;
            boolean officer = "OFFICER".equals(state.profile.role);
            binding.navigation.getMenu().clear();
            binding.navigation.inflateMenu(
                    officer ? R.menu.officer_navigation : R.menu.customer_navigation
            );
            if (!(identity.equals(restoredIdentity) && retainedDestination())) {
                if (nav.getCurrentDestination() != null) nav.popBackStack(R.id.mainNavigation, true);
                NavGraph graph = nav.getNavInflater().inflate(R.navigation.main_navigation);
                graph.setStartDestination(officer ? R.id.officerFragment : R.id.homeFragment);
                nav.setGraph(graph);
            }
            restoredIdentity = null;
            // An equivalent graph may be retained after its back stack was cleared.
            if (nav.getCurrentDestination() == null)
                nav.navigate(officer ? R.id.officerFragment : R.id.homeFragment);
            NavigationUI.setupWithNavController(binding.navigation, nav);
            binding.navigation.setOnItemSelectedListener(
                    item -> session.state().getValue().phase == AuthRepository.Phase.READY &&
                            nav.getCurrentDestination() != null &&
                            ScreenNavigator.allowed(
                                    session.state().getValue().profile,
                                    item.getItemId()
                            ) && NavigationUI.onNavDestinationSelected(item, nav)
            );
            binding.navigation.setOnItemReselectedListener(
                    item -> {
                        if (session.state().getValue().phase == AuthRepository.Phase.READY &&
                                ScreenNavigator.allowed(
                                        session.state().getValue().profile,
                                        item.getItemId()
                                ) && nav.getCurrentDestination() != null &&
                                nav.getCurrentDestination().getId() != item.getItemId()) {
                            if (!nav.popBackStack(item.getItemId(), false))
                                nav.navigate(item.getItemId());
                        }
                    }
            );
        }
        if (getIntent().getBooleanExtra("vnpayReturn", false) && "CUSTOMER".equals(state.profile.role)) {
            getIntent().removeExtra("vnpayReturn");
            nav.navigate(R.id.servicesFragment);
        }
        if (retainedDestination()) {
            int destination = nav.getCurrentDestination().getId();
            updateNavigation(destination);
            applyPalette("CUSTOMER".equals(state.profile.role));
            binding.toolbar.setLogo(null);
            binding.toolbar.setTitle(nav.getCurrentDestination().getLabel());
            android.graphics.drawable.Drawable back = (destination == R.id.mapFragment || destination == R.id.chatFragment || destination == R.id.kycFragment ||
                    destination == R.id.transferFragment || destination == R.id.verifyTransactionFragment || destination == R.id.accountDetailFragment) ?
                    androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_back) : null;
            if (back != null) back.mutate().setTint(themeColor(
                    new androidx.appcompat.view.ContextThemeWrapper(this,
                            "CUSTOMER".equals(state.profile.role) ? R.style.Theme_MoneBank_Customer :
                                    R.style.Theme_MoneBank), R.attr.mbTextPrimary));
            binding.toolbar.setNavigationIcon(back);
            binding.toolbar.setNavigationContentDescription(R.string.action_up);
        }
        if (nav.getCurrentDestination() != null &&
                !ScreenNavigator.allowed(state.profile, nav.getCurrentDestination().getId())) {
            nav.navigate(
                    "OFFICER".equals(state.profile.role) ? R.id.officerFragment :
                            R.id.homeFragment
            );
        }
    }

    public void displayProfileName(String uid, String name) {
        AuthRepository.State state = session.state().getValue();
        if (state.phase == AuthRepository.Phase.READY && state.profile.uid.equals(uid)) {
            displayedProfileUid = uid;
            displayedProfileName = name;
        }
    }

    public String profileDisplayName(String uid) {
        if (uid.equals(displayedProfileUid)) return displayedProfileName;
        AuthRepository.State state = session.state().getValue();
        return state.phase == AuthRepository.Phase.READY && uid.equals(state.profile.uid) ?
                state.profile.displayName : "";
    }

    public static android.content.Context screenContext(androidx.fragment.app.Fragment fragment) {
        AuthRepository.State state = AuthRepository.getInstance().state().getValue();
        boolean customer = state.phase == AuthRepository.Phase.READY &&
                "CUSTOMER".equals(state.profile.role);
        boolean retainedScreen = fragment instanceof com.example.monebank.ui.ChatFragment || fragment instanceof com.example.monebank.ui.KycFragment ||
                fragment instanceof com.example.monebank.ui.ProfileFragment ||
                fragment instanceof com.example.monebank.ui.TransferFragment ||
                fragment instanceof com.example.monebank.ui.VerifyTransactionFragment ||
                fragment instanceof com.example.monebank.ui.HistoryFragment || fragment instanceof com.example.monebank.ui.AccountDetailFragment
                || fragment instanceof com.example.monebank.ui.ServicesFragment || fragment instanceof com.example.monebank.ui.MapFragment;
        if (state.phase == AuthRepository.Phase.CHECKING && retainedScreen &&
                fragment.requireActivity() instanceof MainActivity) {
            MainActivity activity = (MainActivity) fragment.requireActivity();
            String identity = activity.restoredIdentity != null ?
                    activity.restoredIdentity : activity.renderedIdentity;
            // Saved identity selects colors only. The shell still requires server READY.
            customer = identity != null && identity.endsWith(":CUSTOMER");
        }
        boolean light = customer && !(fragment instanceof com.example.monebank.ui.HomeFragment);
        return new androidx.appcompat.view.ContextThemeWrapper(
                fragment.requireContext(),
                light ? R.style.Theme_MoneBank_Customer : R.style.Theme_MoneBank
        );
    }

    public static android.view.LayoutInflater screenInflater(
            androidx.fragment.app.Fragment fragment,
            android.view.LayoutInflater inflater
    ) {
        return inflater.cloneInContext(screenContext(fragment));
    }

    public static int themeColor(android.content.Context context, int attribute) {
        android.util.TypedValue value = new android.util.TypedValue();
        if (!context.getTheme().resolveAttribute(attribute, value, true))
            throw new IllegalArgumentException("Missing semantic color");
        return value.resourceId == 0 ? value.data : androidx.core.content.ContextCompat.getColor(
                context,
                value.resourceId
        );
    }

    private void applyPalette(boolean light) {
        android.content.Context context = new androidx.appcompat.view.ContextThemeWrapper(
                this,
                light ? R.style.Theme_MoneBank_Customer : R.style.Theme_MoneBank
        );
        int background = themeColor(context, R.attr.mbBackground);
        int surface = themeColor(context, R.attr.mbSurface);
        int primary = themeColor(context, R.attr.mbBrand);
        int secondary = themeColor(context, R.attr.mbTextSecondary);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(background));
        binding.toolbar.setBackgroundColor(surface);
        binding.toolbar.setTitleTextColor(themeColor(context, R.attr.mbWordmark));
        binding.toolbar.setNavigationIconTint(themeColor(context, R.attr.mbTextPrimary));
        binding.navigation.setBackgroundColor(surface);
        android.content.res.ColorStateList navigationColors = new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{primary, secondary}
        );
        binding.navigation.setItemIconTintList(navigationColors);
        binding.navigation.setItemTextColor(navigationColors);
        binding.navigation.setItemActiveIndicatorColor(
                android.content.res.ColorStateList.valueOf(
                        themeColor(context, R.attr.mbSurfaceSoft)
                )
        );
        androidx.core.view.WindowInsetsControllerCompat bars = androidx.core.view.WindowCompat.getInsetsController(
                getWindow(),
                getWindow().getDecorView()
        );
        bars.setAppearanceLightStatusBars(true);
        bars.setAppearanceLightNavigationBars(true);
        if (android.os.Build.VERSION.SDK_INT < 27)
            getWindow().setNavigationBarColor(
                    androidx.core.content.ContextCompat.getColor(
                            this,
                            R.color.background
                    )
            );
    }

}
