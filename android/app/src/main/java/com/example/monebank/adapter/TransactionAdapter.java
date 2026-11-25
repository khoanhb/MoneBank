package com.example.monebank.adapter;

import android.view.LayoutInflater;
import android.widget.LinearLayout;
import com.example.monebank.databinding.ItemTransactionBinding;
import com.example.monebank.model.TransactionRecord;
import com.example.monebank.ui.VerifyTransactionFragment;

/** Appends a page of server-written history without discarding earlier pages. */
public final class TransactionAdapter {
    private TransactionAdapter() { }

    public static void append(LinearLayout list, TransactionRecord record, Runnable open) {
        ItemTransactionBinding row = ItemTransactionBinding.inflate(LayoutInflater.from(list.getContext()), list, false);
        row.tvTitle.setText(record.title());
        row.tvCounterparty.setText(record.data.optString("counterpartyName"));
        row.tvTime.setText(VerifyTransactionFragment.localTime(record.data.optString("createdAt")));
        row.getRoot().setOnClickListener(view -> open.run());
        list.addView(row.getRoot());
    }
}
