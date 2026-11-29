package com.example.monebank.ui;

import android.os.Bundle;
import android.view.*;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.example.monebank.MainActivity;
import com.example.monebank.adapter.ChatAdapter;
import com.example.monebank.common.ScreenNavigator;
import com.example.monebank.databinding.FragmentChatBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.ChatViewModel;

public final class ChatFragment extends Fragment {
    private FragmentChatBinding binding;
    @Override public View onCreateView(LayoutInflater inflater, ViewGroup parent, Bundle state) {
        binding = FragmentChatBinding.inflate(MainActivity.screenInflater(this, inflater), parent, false);
        return binding.getRoot();
    }
    @Override public void onViewCreated(View view, Bundle state) {
        ChatViewModel chat = new ViewModelProvider(requireActivity()).get(ChatViewModel.class);
        ChatAdapter adapter = new ChatAdapter(reply -> ScreenNavigator.openChatAction(
                NavHostFragment.findNavController(this), chat.ownerOf(reply), reply));
        binding.messages.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.messages.setAdapter(adapter);
        binding.send.setOnClickListener(v -> {
            if (chat.send(binding.question.getText().toString())) binding.question.setText("");
        });
        chat.rows().observe(getViewLifecycleOwner(), rows -> {
            adapter.submit(rows);
            if (!rows.isEmpty()) binding.messages.scrollToPosition(rows.size() - 1);
        });
        chat.loading().observe(getViewLifecycleOwner(), busy -> {
            binding.progress.setVisibility(busy ? View.VISIBLE : View.GONE);
            binding.send.setEnabled(!busy && chat.ready());
        });
        chat.status().observe(getViewLifecycleOwner(), binding.status::setText);
        AuthRepository.getInstance().state().observe(getViewLifecycleOwner(), s -> {
            binding.getRoot().setVisibility(chat.ready() ? View.VISIBLE : View.GONE);
            binding.send.setEnabled(chat.ready() && !Boolean.TRUE.equals(chat.loading().getValue()));
            if (!chat.ready()) binding.question.setText("");
        });
    }
    @Override public void onDestroyView() {
        binding.messages.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }
}
