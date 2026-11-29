package com.example.monebank.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import com.example.monebank.R;
import com.example.monebank.databinding.FragmentServicesBinding;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.ServiceViewModel;
import com.example.monebank.viewmodel.TransactionViewModel;
import com.example.monebank.model.ServiceOrder;
import com.example.monebank.model.MoneyOperation;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

public final class ServicesFragment extends Fragment {
    private FragmentServicesBinding binding;
    private ServiceViewModel services;
    private TransactionViewModel money;
    private final ArrayList<String> accountIds = new ArrayList<>();
    private final ArrayList<JSONObject> items = new ArrayList<>();
    private JSONObject data;
    private static final int[] SERVICE_LABELS = {
            R.string.service_electricity, R.string.service_water, R.string.service_topup, R.string.service_movie
    };
    private int selectedService;
    private boolean choosingService;
    private final String[] types = {"ELECTRICITY", "WATER", "TOPUP", "MOVIE"};
    @Override public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle saved) {
        binding = FragmentServicesBinding.inflate(com.example.monebank.MainActivity.screenInflater(this, inflater), container, false);
        return binding.getRoot();
    }
    @Override public void onSaveInstanceState(Bundle out) {
        out.putInt("selectedService", selectedService);
        out.putBoolean("choosingService", choosingService);
        super.onSaveInstanceState(out);
    }

    @Override public void onViewCreated(View view, Bundle saved) {
        services = new ViewModelProvider(this).get(ServiceViewModel.class);
        money = new ViewModelProvider(requireActivity()).get(TransactionViewModel.class);
        binding.spinnerServiceMethod.setAdapter(adapter(java.util.Arrays.asList(getString(R.string.service_money_method), getString(R.string.service_vnpay_method))));
        binding.btnServiceCheckout.setOnClickListener(v -> {
            JSONObject op = money.operation.getValue();
            if (op != null) services.checkout(op.optString("id"), this::openCheckout);
        });
        binding.btnServiceReconcile.setOnClickListener(v -> {
            JSONObject op = money.operation.getValue();
            if (op != null) services.reconcile(op.optString("id"), () -> money.poll());
        });
        Bundle arguments = getArguments();
        selectedService = saved == null ? (arguments != null && arguments.getBoolean("openTopup") ? 2 : 0)
                : saved.getInt("selectedService");
        choosingService = saved == null ? arguments == null || !arguments.containsKey("openTopup")
                : saved.getBoolean("choosingService", true);
        binding.chooseElectricity.setOnClickListener(v -> chooseService(0));
        binding.chooseWater.setOnClickListener(v -> chooseService(1));
        binding.chooseTopup.setOnClickListener(v -> chooseService(2));
        binding.chooseMovie.setOnClickListener(v -> chooseService(3));
        binding.changeService.setOnClickListener(v -> {
            choosingService = true;
            render();
        });
        binding.spinnerServiceItem.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
                binding.tvServiceItemDetails.setText("");
                render();
            }
            public void onItemSelected(android.widget.AdapterView<?> parent, View selected, int position, long id) {
                binding.tvServiceItemDetails.setText(position < items.size() ? ServiceOrder.label(items.get(position)) : "");
                render();
            }
        });
        binding.btnServiceRefresh.setOnClickListener(v -> { services.load(); if (money.hasIntent()) money.poll(); });
        binding.btnServiceDraft.setOnClickListener(v -> draft());
        binding.btnServiceReview.setOnClickListener(v -> review());
        binding.btnServicePoll.setOnClickListener(v -> money.poll());
        binding.btnServiceNew.setOnClickListener(v -> { money.newIntent(); services.load(); render(); });
        money.busy.observe(getViewLifecycleOwner(), value -> render());
        money.operation.observe(getViewLifecycleOwner(), value -> render());
        money.message.observe(getViewLifecycleOwner(), value -> {
            boolean alreadyShown = binding.servicePaymentHelp.getVisibility() == View.VISIBLE
                    && MoneyOperation.stateLabel("PENDING_VNPAY").equals(value);
            binding.tvServiceOperation.setText(alreadyShown ? "" : value);
        });
        services.message.observe(getViewLifecycleOwner(), value -> binding.tvServiceStatus.setText(value));
        services.data.observe(getViewLifecycleOwner(), value -> {
            data = value;
            accountIds.clear(); ArrayList<String> labels = new ArrayList<>();
            JSONArray accounts = data == null ? null : data.optJSONArray("accounts");
            if (accounts != null) for (int i = 0; i < accounts.length(); i++) {
                JSONObject account = accounts.optJSONObject(i);
                if ("CHECKING".equals(account.optString("type")) && "ACTIVE".equals(account.optString("status"))) {
                    accountIds.add(account.optString("id")); labels.add(account.optString("accountNumber"));
                }
            }
            binding.spinnerServiceSource.setAdapter(adapter(labels));
            binding.serviceOrderRows.removeAllViews();
            JSONArray rows = data == null ? null : data.optJSONArray("orders");
            if (rows != null) for (int i = 0; i < rows.length(); i++) {
                JSONObject order = rows.optJSONObject(i);
                boolean externalPayment = "VNPAY".equals(order.optString("paymentMethod"));
                String state = order.optString("state");
                StringBuilder orders = new StringBuilder(getString(externalPayment ? R.string.service_vnpay_method :
                        R.string.service_money_method)).append(" · ")
                        .append(com.example.monebank.common.MoneyFormatter.vnd(order.optLong("amountVnd")));
                String fulfillment = order.optString("fulfillmentStatus");
                if (externalPayment && "PENDING_VNPAY".equals(state)) orders.append("\n").append(getString(R.string.vnpay_pending_progress));
                else if (externalPayment && "PAID".equals(state) && "REVIEW_REQUIRED".equals(fulfillment)) {
                    orders.append("\n").append(getString(R.string.vnpay_ticket_review));
                } else if (externalPayment && "PAID".equals(state) && "FULFILLED".equals(fulfillment)) {
                    orders.append("\n").append(getString(R.string.vnpay_paid_ticket));
                } else orders.append("\n").append(MoneyOperation.stateLabel(state));
                JSONObject q = order.optJSONObject("quote");
                if (q != null) orders.append("\n").append(ServiceOrder.quoteDescription(q));
                orders.append("\n").append(getString(R.string.history_reference, order.optString("id")));
                android.widget.TextView row = new android.widget.TextView(binding.getRoot().getContext());
                row.setTextAppearance(R.style.Text_MoneBank_Body);
                row.setPadding(0, 16, 0, 24); row.setTextIsSelectable(true); row.setText(orders.toString());
                binding.serviceOrderRows.addView(row);
                if (externalPayment) {
                    android.widget.Button query = new android.widget.Button(binding.getRoot().getContext());
                    query.setText(R.string.vnpay_reconcile);
                    query.setOnClickListener(v -> services.reconcile(order.optString("id"), () -> { if (money.hasIntent()) money.poll(); }));
                    binding.serviceOrderRows.addView(query);
                }
            }
            binding.tvServiceOrders.setText(data == null ? "" : "Đơn của bạn · 30 đơn gần nhất (mô phỏng)");
            renderItems();
        });
        AuthRepository.getInstance().state().observe(getViewLifecycleOwner(), session -> {
            boolean allowed = session.phase == AuthRepository.Phase.READY && session.profile != null && "CUSTOMER".equals(session.profile.role);
            binding.getRoot().setVisibility(allowed ? View.VISIBLE : View.GONE);
            if (allowed) { money.bind(session.profile.uid); services.load(); if (money.hasIntent()) money.poll(); }
            else { data = null; accountIds.clear(); items.clear(); binding.tvServiceOrders.setText(""); binding.serviceOrderRows.removeAllViews(); }
        });
    }
    private ArrayAdapter<String> adapter(java.util.List<String> values) {
        return new ArrayAdapter<>(binding.getRoot().getContext(), android.R.layout.simple_spinner_dropdown_item, values);
    }
    private void chooseService(int index) {
        if (money.hasIntent() || Boolean.TRUE.equals(money.busy.getValue())) return;
        if (selectedService != index || items.isEmpty()) {
            selectedService = index;
            renderItems();
        }
        choosingService = false;
        render();
    }

    private void renderItems() {
        if (binding == null) return;
        int index = selectedService;
        binding.serviceItemLabel.setText(index < 2 ? R.string.service_bill_item :
                index == 2 ? R.string.service_topup_item : R.string.service_movie_item);
        items.clear(); ArrayList<String> labels = new ArrayList<>();
        JSONArray rows = data == null ? null : data.optJSONArray(index < 2 ? "bills" : "catalog");
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (types[index].equals(row.optString("type")) && (index < 2 || row.optBoolean("active"))) {
                items.add(row); labels.add(ServiceOrder.label(row));
            }
        }
        binding.spinnerServiceItem.setAdapter(adapter(labels));
        binding.tvServiceEmpty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        binding.editServicePhone.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
        binding.editServiceQuantity.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
        binding.spinnerServiceMethod.setVisibility(index == 3 ? View.VISIBLE : View.GONE);
        render();
    }
    private void draft() {
        int account = binding.spinnerServiceSource.getSelectedItemPosition(), item = binding.spinnerServiceItem.getSelectedItemPosition();
        if (account < 0 || account >= accountIds.size() || item < 0 || item >= items.size()) return;
        int type = selectedService;
        try {
            JSONObject body = new JSONObject().put("kind", type < 2 ? "BILL_PAYMENT" : type == 2 ? "PHONE_TOPUP" : "MOVIE_PURCHASE")
                    .put("sourceAccountId", accountIds.get(account)).put("paymentMethod", type == 3 && binding.spinnerServiceMethod.getSelectedItemPosition() == 1 ? "VNPAY" : "INTERNAL")
                    .put(type < 2 ? "billId" : "catalogId", items.get(item).getString("id"));
            if (type == 2) {
                String phone = binding.editServicePhone.getText().toString().trim();
                if (!phone.matches("(?:0|\\+84)[35789][0-9]{8}")) throw new IllegalArgumentException();
                body.put("phone", phone);
            }
            if (type == 3) {
                String raw = binding.editServiceQuantity.getText().toString();
                if (!raw.matches("[0-9]{1,2}")) throw new IllegalArgumentException();
                int quantity = Integer.parseInt(raw);
                if (quantity < 1 || quantity > 10) throw new IllegalArgumentException();
                body.put("quantity", quantity);
            }
            money.draft(body);
        } catch (org.json.JSONException | IllegalArgumentException invalid) { binding.tvServiceOperation.setText(R.string.transfer_invalid); }
    }
    private void review() {
        JSONObject op = money.operation.getValue();
        if (op == null) return;
        if (new MoneyOperation(op).terminal() || "PENDING_VNPAY".equals(op.optString("state"))) {
            VerifyTransactionFragment.showResult(this, op);
            return;
        }
        VerifyTransactionFragment.showReview(this, op, () -> androidx.navigation.fragment.NavHostFragment.findNavController(this).navigate(R.id.verifyTransactionFragment));
    }
    private void render() {
        if (binding == null || money == null) return;
        boolean busy = Boolean.TRUE.equals(money.busy.getValue()), editing = !money.hasIntent() && !busy;
        binding.serviceForm.setVisibility(money.hasIntent() ? View.GONE : View.VISIBLE);
        JSONObject op = money.operation.getValue();
        boolean vnpay = op != null && "PENDING_VNPAY".equals(op.optString("state"));
        binding.servicePaymentHelp.setText(getString(R.string.vnpay_pending_progress) + "\n" + getString(R.string.service_method));
        binding.servicePaymentHelp.setVisibility(vnpay ? View.VISIBLE : View.GONE);
        binding.btnServiceCheckout.setVisibility(vnpay ? View.VISIBLE : View.GONE);
        binding.btnServiceReconcile.setVisibility(vnpay ? View.VISIBLE : View.GONE);
        binding.btnServiceCheckout.setEnabled(!busy); binding.btnServiceReconcile.setEnabled(!busy);
        JSONObject quote = op == null ? null : op.optJSONObject("quote");
        binding.tvServiceIntent.setText(quote == null ? "" :
                com.example.monebank.common.MoneyFormatter.vnd(quote.optLong("amountVnd")) + "\n"
                + getString(R.string.transfer_source) + " · " + op.optString("sourceAccountNumber") + "\n"
                + ServiceOrder.quoteDescription(quote) + "\n"
                + getString(R.string.history_reference, op.optString("id")));
        binding.serviceChoices.setVisibility(choosingService ? View.VISIBLE : View.GONE);
        binding.serviceFields.setVisibility(choosingService ? View.GONE : View.VISIBLE);
        binding.selectedServiceLabel.setText(SERVICE_LABELS[selectedService]);
        binding.chooseElectricity.setEnabled(editing);
        binding.chooseWater.setEnabled(editing);
        binding.chooseTopup.setEnabled(editing);
        binding.chooseMovie.setEnabled(editing);
        binding.changeService.setEnabled(editing);
        binding.spinnerServiceSource.setEnabled(editing);
        binding.spinnerServiceItem.setEnabled(editing); binding.editServicePhone.setEnabled(editing); binding.editServiceQuantity.setEnabled(editing);
        binding.btnServiceDraft.setVisibility(!choosingService && !money.hasIntent() ? View.VISIBLE : View.GONE);
        int itemPosition = binding.spinnerServiceItem.getSelectedItemPosition();
        boolean itemReady = itemPosition >= 0 && itemPosition < items.size()
                && (selectedService >= 2 || !"PAID".equals(items.get(itemPosition).optString("state")));
        binding.btnServiceDraft.setEnabled(editing && !accountIds.isEmpty() && itemReady);
        binding.btnServiceReview.setText(vnpay || (op != null && new MoneyOperation(op).terminal()) ?
                R.string.service_order_status : R.string.service_review);
        binding.btnServiceReview.setVisibility(op == null ? View.GONE : View.VISIBLE);
        binding.btnServiceReview.setEnabled(!busy);
        binding.btnServicePoll.setVisibility(money.hasIntent() ? View.VISIBLE : View.GONE); binding.btnServicePoll.setEnabled(!busy);
        binding.btnServiceNew.setVisibility(money.hasIntent() && !money.pending() ? View.VISIBLE : View.GONE);
    }
    @Override public void onDestroyView() { binding = null; super.onDestroyView(); }
    private void openCheckout(String url) {
        if (!isAdded() || binding == null) return;
        try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException unavailable) { binding.tvServiceStatus.setText("Chưa có trình duyệt. Giữ đơn và tra lại."); }
    }
}
