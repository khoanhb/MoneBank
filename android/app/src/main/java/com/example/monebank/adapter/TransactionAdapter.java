package com.example.monebank.adapter;

import android.view.LayoutInflater;
import android.widget.LinearLayout;
import com.example.monebank.databinding.ItemTransactionBinding;
import com.example.monebank.model.TransactionRecord;
import com.example.monebank.ui.VerifyTransactionFragment;

/** Appends a page of server-written history without discarding earlier pages. */
public final class TransactionAdapter {
    private TransactionAdapter() { }

    public static void append(LinearLayout list, TransactionRecord record, String selectedAccount, Runnable open) {
        ItemTransactionBinding row = ItemTransactionBinding.inflate(LayoutInflater.from(list.getContext()), list, false);
        row.tvTitle.setText(record.operationLabel());
        row.tvAmount.setText(record.displayAmount(selectedAccount));
        if (list.getResources().getConfiguration().fontScale > 1.3f) {
            row.summary.setOrientation(LinearLayout.VERTICAL);
            row.tvTitle.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        }
        row.tvCounterparty.setText(record.data.optString("counterpartyName"));
        if (row.tvCounterparty.length() == 0) row.tvCounterparty.setVisibility(android.view.View.GONE);
        String timestamp = VerifyTransactionFragment.localTime(record.data.optString("createdAt"));
        String time = timestamp;
        if (timestamp.matches("[0-9]{2}/[0-9]{2}/[0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2}")) {
            String day = timestamp.substring(0, 10);
            time = timestamp.substring(11, 16);
            int last = list.getChildCount() - 1;
            if (last < 0 || !day.equals(list.getChildAt(last).getTag())) {
                android.widget.TextView heading = new android.widget.TextView(list.getContext());
                heading.setTextAppearance(com.example.monebank.R.style.Text_MoneBank_Section);
                heading.setPadding(0, list.getResources().getDimensionPixelSize(com.example.monebank.R.dimen.space_16), 0, 0);
                heading.setText(day);
                androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
                list.addView(heading);
            }
            row.getRoot().setTag(day);
        }
        String state = com.example.monebank.model.MoneyOperation.stateLabel(record.data.optString("status"));
        row.tvTime.setText(time.isEmpty() ? state : time + " · " + state);
        row.getRoot().setOnClickListener(view -> open.run());
        list.addView(row.getRoot());
    }
}
