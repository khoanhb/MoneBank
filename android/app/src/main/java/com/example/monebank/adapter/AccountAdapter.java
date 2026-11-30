package com.example.monebank.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.example.monebank.R;
import com.example.monebank.common.MoneyFormatter;
import com.example.monebank.databinding.ItemAccountBinding;
import com.example.monebank.model.BankAccount;

import java.util.function.Consumer;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Presentation of the account fields returned by the verified repository.
 */
public final class AccountAdapter {
    private AccountAdapter() {
    }

    public static int typeLabel(String type) {
        return "SAVING".equals(type) ? R.string.type_saving :
                "MORTGAGE".equals(type) ? R.string.type_mortgage : R.string.type_checking;
    }

    public static int statusLabel(String status) {
        switch (status) {
            case "ACTIVE":
                return R.string.status_active;
            case "KYC_PENDING":
                return R.string.status_kyc_pending;
            case "LOCKED":
                return R.string.status_locked;
            case "NOT_SUBMITTED":
                return R.string.status_not_submitted;
            case "PENDING_REVIEW":
                return R.string.status_pending_review;
            case "APPROVED":
                return R.string.status_approved;
            case "REJECTED":
                return R.string.status_rejected;
            case "PROVISIONING":
                return R.string.status_provisioning;
            default:
                return R.string.status_unknown;
        }
    }

    public static void bindStatus(TextView view, String status) {
        view.setText(statusLabel(status));
        boolean success = "ACTIVE".equals(status) || "APPROVED".equals(status);
        boolean error = "LOCKED".equals(status) || "REJECTED".equals(status);
        view.setTextColor(
                com.example.monebank.MainActivity.themeColor(
                        view.getContext(),
                        success ? R.attr.mbSuccess : error ? R.attr.mbError : R.attr.mbPending
                )
        );
        android.graphics.drawable.GradientDrawable badge = new android.graphics.drawable.GradientDrawable();
        badge.setColor(
                com.example.monebank.MainActivity.themeColor(
                        view.getContext(),
                        success ? R.attr.mbSuccessSurface :
                                error ? R.attr.mbErrorSurface : R.attr.mbPendingSurface
                )
        );
        badge.setCornerRadius(8 * view.getResources().getDisplayMetrics().density);
        view.setBackground(badge);
    }

    public static int surfaceColor(String type) {
        if ("SAVING".equals(type)) return R.color.saving_surface;
        if ("MORTGAGE".equals(type)) return R.color.loan_surface;
        return R.color.surface;
    }

    public static int amountLabel(JSONObject data) {
        String type = data.optString("type");
        JSONObject product = data.optJSONObject("product");
        if ("SAVING".equals(type) && product != null && !product.isNull("principalVnd"))
            return R.string.saving_principal_label;
        return "SAVING".equals(type) ? R.string.saving_balance_label :
                "MORTGAGE".equals(type) ? R.string.outstanding_label : R.string.available_label;
    }

    public static String amount(Context context, JSONObject data) {
        String type = data.optString("type");
        JSONObject source = "CHECKING".equals(type) ? data : data.optJSONObject("product");
        String field = "CHECKING".equals(type) ? "availableVnd" :
                "SAVING".equals(type) ? (source != null && !source.isNull("principalVnd") ?
                        "principalVnd" : "balanceVnd") : "outstandingVnd";
        return source == null || !source.has(field) || source.isNull(field) ?
                context.getString(R.string.no_value) : MoneyFormatter.vnd(
                source.optLong(field)
        );
    }

    public static void render(LinearLayout list, LinearLayout others, JSONArray accounts, Consumer<String> open) {
        list.removeAllViews();
        int primaryIndex = 0;
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject data = accounts.optJSONObject(i);
            if ("CHECKING".equals(data.optString("type")) && "ACTIVE".equals(data.optString("status"))) {
                primaryIndex = i;
                break;
            }
        }
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject data = accounts.optJSONObject(i);
            BankAccount account = new BankAccount(data);
            ItemAccountBinding row = ItemAccountBinding.inflate(
                    LayoutInflater.from(list.getContext()),
                    list,
                    false
            );
            boolean featured = i == primaryIndex && "CHECKING".equals(account.type) && "ACTIVE".equals(account.status);
            if (featured) {
                android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        new int[]{
                                ContextCompat.getColor(list.getContext(), R.color.home_hero_start),
                                ContextCompat.getColor(list.getContext(), R.color.home_hero_end)
                        }
                );
                background.setCornerRadius(16 * list.getResources().getDisplayMetrics().density);
                row.accountContent.setBackground(background);
                int onInk = ContextCompat.getColor(list.getContext(), R.color.on_button);
                row.tvAmount.setTextColor(onInk);
                row.tvAmountLabel.setTextColor(onInk);
                row.tvType.setTextColor(onInk);
                row.tvNumberLabel.setTextColor(onInk);
                row.tvNumber.setTextColor(onInk);
                row.tvOpen.setTextColor(onInk);
                row.accountIcon.setImageTintList(android.content.res.ColorStateList.valueOf(onInk));
                row.getRoot().setStrokeColor(
                        ContextCompat.getColor(
                                list.getContext(),
                                R.color.home_hero_outline
                        )
                );
                row.brandLines.setVisibility(list.getResources().getConfiguration().fontScale <= 1.3f ?
                        android.view.View.VISIBLE : android.view.View.GONE);
            } else {
                row.tvAmount.setTextAppearance(R.style.Text_MoneBank_Title);
                row.getRoot().setCardBackgroundColor(ContextCompat.getColor(list.getContext(), surfaceColor(account.type)));
            }
            row.tvType.setText(typeLabel(account.type));
            row.tvNumber.setText(account.number);
            bindStatus(row.tvStatus, account.status);
            row.tvAmountLabel.setText(amountLabel(data));
            row.tvAmount.setText(amount(list.getContext(), data));
            row.getRoot().setOnClickListener(v -> open.accept(account.id));
            (i == primaryIndex ? list : others).addView(row.getRoot());
        }
    }
}
