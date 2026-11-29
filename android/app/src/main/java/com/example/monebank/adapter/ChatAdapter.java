package com.example.monebank.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.example.monebank.R;
import com.example.monebank.databinding.ItemChatMessageBinding;
import com.example.monebank.model.ChatReply;
import com.example.monebank.viewmodel.ChatViewModel.Message;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

public final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {
    private List<Message> rows = Collections.emptyList();
    private final Consumer<ChatReply> onOpen;

    public ChatAdapter(Consumer<ChatReply> onOpen) { this.onOpen = onOpen; }

    public void submit(List<Message> next) {
        int old = rows.size();
        rows = next;
        if (next.size() > old) notifyItemRangeInserted(old, next.size() - old);
        else if (next.size() < old) notifyItemRangeRemoved(next.size(), old - next.size());
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemChatMessageBinding row;
        Holder(ItemChatMessageBinding row) { super(row.getRoot()); this.row = row; }
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(ItemChatMessageBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        Message msg = rows.get(position);
        ItemChatMessageBinding row = holder.row;
        boolean fromUser = msg.reply == null;
        row.author.setText(fromUser ? R.string.chat_user : R.string.nav_chat);
        row.getRoot().setGravity(fromUser ? android.view.Gravity.END : android.view.Gravity.START);
        android.content.Context context = row.message.getContext();
        float density = context.getResources().getDisplayMetrics().density;
        int windowDp = context.getResources().getConfiguration().screenWidthDp;
        row.message.setMaxWidth(Math.round(Math.min(560, (windowDp - 32) * .82f) * density));
        android.graphics.drawable.GradientDrawable bubble = new android.graphics.drawable.GradientDrawable();
        bubble.setCornerRadius(density * 12);
        bubble.setColor(androidx.core.content.ContextCompat.getColor(context,
                fromUser ? R.color.action_surface : R.color.saving_surface));
        row.message.setBackground(bubble);
        row.message.setText(msg.text());
        row.open.setVisibility(View.GONE);
        row.open.setOnClickListener(null);
        if (msg.reply == null) return;
        switch (msg.reply.action) {
            case OPEN_BILLS: row.open.setText(R.string.chat_bills); break;
            case OPEN_TOPUP: row.open.setText(R.string.chat_topup); break;
            case OPEN_HISTORY: row.open.setText(row.getRoot().getResources().getString(R.string.chat_history, msg.reply.period)); break;
            default: return;
        }
        row.open.setVisibility(View.VISIBLE);
        row.open.setOnClickListener(v -> onOpen.accept(msg.reply));
    }

    @Override public int getItemCount() { return rows.size(); }
}
