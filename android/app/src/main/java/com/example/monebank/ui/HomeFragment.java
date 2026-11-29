package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentHomeBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;
import com.example.monebank.viewmodel.AccountViewModel;
import com.example.monebank.adapter.AccountAdapter;

import androidx.navigation.fragment.NavHostFragment;

import org.json.JSONArray;

public final class HomeFragment extends Fragment {
    private FragmentHomeBinding binding;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle savedState) {
        AccountViewModel accounts = new ViewModelProvider(this).get(AccountViewModel.class);
        android.content.res.Configuration config = getResources().getConfiguration();
        if (config.fontScale > 1.3f || config.screenWidthDp < 340) {
            binding.shortcuts.setOrientation(android.widget.LinearLayout.VERTICAL);
            for (int i = 0; i < binding.shortcuts.getChildCount(); i++) {
                View shortcut = binding.shortcuts.getChildAt(i);
                shortcut.setLayoutParams(new android.widget.LinearLayout.LayoutParams(-1, -2));
            }
        }
        binding.btnTransfer.setOnClickListener(
                v -> NavHostFragment.findNavController(this).navigate(
                        R.id.transferFragment
                )
        );
        binding.btnRefresh.setOnClickListener(v -> accounts.load(null));
        binding.btnMap.setOnClickListener(v -> NavHostFragment.findNavController(this).navigate(R.id.mapFragment));
        binding.btnChat.setOnClickListener(v -> NavHostFragment.findNavController(this).navigate(R.id.chatFragment));
        accounts.data.observe(
                getViewLifecycleOwner(),
                data -> {
                    binding.tvContent.setTextColor(
                            com.example.monebank.MainActivity.themeColor(
                                    binding.getRoot().getContext(),
                                    R.attr.mbTextSecondary
                            )
                    );
                    binding.accountsList.removeAllViews();
                    binding.otherAccounts.removeAllViews();
                    if (data == null) return;
                    JSONArray rows = data.optJSONArray("accounts");
                    binding.tvContent.setVisibility(
                            rows == null || rows.length() == 0 ? View.VISIBLE : View.GONE
                    );
                    binding.tvContent.setText(
                            rows == null || rows.length() == 0 ? R.string.bank_empty :
                                    R.string.home_shell
                    );
                    if (rows != null) AccountAdapter.render(
                            binding.accountsList, binding.otherAccounts,
                            rows,
                            id -> {
                                Bundle args = new Bundle();
                                args.putString("accountId", id);
                                NavHostFragment.findNavController(this).navigate(
                                        R.id.accountDetailFragment,
                                        args
                                );
                            }
                    );
                }
        );
        accounts.busy.observe(
                getViewLifecycleOwner(),
                busy -> {
                    binding.btnRefresh.setEnabled(!busy);
                    if (busy) {
                        binding.tvContent.setVisibility(View.VISIBLE);
                        binding.tvContent.setText(R.string.bank_loading);
                        binding.accountsList.removeAllViews();
                    binding.otherAccounts.removeAllViews();
                    }
                }
        );
        accounts.failed.observe(
                getViewLifecycleOwner(),
                failed -> {
                    if (failed) {
                        binding.tvContent.setVisibility(View.VISIBLE);
                        binding.tvContent.setText(R.string.accounts_load_failed);
                        binding.tvContent.setTextColor(
                                com.example.monebank.MainActivity.themeColor(
                                        binding.getRoot().getContext(),
                                        R.attr.mbError
                                )
                        );
                    }
                }
        );
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(
                getViewLifecycleOwner(),
                state -> {
                    boolean allowed =
                            state.phase == AuthRepository.Phase.READY && ScreenNavigator.allowed(
                                    state.profile,
                                    R.id.homeFragment
                            );
                    binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
                    if (allowed) {
                        String fullName = ((com.example.monebank.MainActivity) requireActivity()).profileDisplayName(
                                state.profile.uid
                        );
                        binding.tvGreeting.setText(
                                fullName.isEmpty() ? getString(R.string.home_greeting_fallback) :
                                        getString(
                                                R.string.home_greeting,
                                                fullName
                                        )
                        );
                        accounts.load(null);
                        final String uid = state.profile.uid;
                        AuthRepository.getInstance().bank(
                                "POST",
                                "/api/v1/me/birthday-greeting",
                                new org.json.JSONObject()
                        ).addOnCompleteListener(
                                task -> {
                                    if (binding == null || !task.isSuccessful()) return;
                                    AuthRepository.State current = session.state().getValue();
                                    if (current.phase != AuthRepository.Phase.READY || !uid.equals(
                                            current.profile.uid
                                    ))
                                        return;
                                    String event = task.getResult().optString("eventId");
                                    android.content.SharedPreferences shown = requireContext().getSharedPreferences(
                                            "birthday-greeting",
                                            android.content.Context.MODE_PRIVATE
                                    );
                                    if (!event.isEmpty() && !event.equals(
                                            shown.getString(
                                                    uid,
                                                    ""
                                            )
                                    )) {
                                        binding.tvBirthday.setText(
                                                task.getResult().optString(
                                                        "message"
                                                )
                                        );
                                        binding.tvBirthday.setVisibility(View.VISIBLE);
                                        shown.edit().putString(uid, event).apply();
                                    }
                                }
                        );
                    } else {
                        binding.tvBirthday.setText("");
                        binding.tvBirthday.setVisibility(View.GONE);
                        binding.tvContent.setText("");
                        binding.tvGreeting.setText(R.string.home_greeting_fallback);
                    }
                }
        );
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
