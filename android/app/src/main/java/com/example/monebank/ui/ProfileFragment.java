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

public final class ProfileFragment extends Fragment {
    private FragmentProfileBinding binding;

    @Override public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentProfileBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(View view, Bundle savedState) {
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(getViewLifecycleOwner(), state -> {
            boolean allowed = state.phase == AuthRepository.Phase.READY
                    && ScreenNavigator.allowed(state.profile, R.id.profileFragment);
            binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
            if (allowed) {
                binding.tvContent.setText(getString(R.string.profile_session, state.profile.uid,
                    getString("OFFICER".equals(state.profile.role) ? R.string.role_officer : R.string.role_customer)));
            } else binding.tvContent.setText("");
        });
    }

    @Override public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}