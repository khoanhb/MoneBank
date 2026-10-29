package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.R;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentServicesBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.SessionViewModel;

public final class ServicesFragment extends Fragment {
    private FragmentServicesBinding binding;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedState) {
        binding = FragmentServicesBinding.inflate(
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
        SessionViewModel session = new ViewModelProvider(requireActivity()).get(SessionViewModel.class);
        session.state().observe(
                getViewLifecycleOwner(),
                state -> {
                    boolean allowed =
                            state.phase == AuthRepository.Phase.READY && ScreenNavigator.allowed(
                                    state.profile,
                                    R.id.servicesFragment
                            );
                    binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
                    if (allowed) {
                        binding.tvContent.setText(R.string.services_shell);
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