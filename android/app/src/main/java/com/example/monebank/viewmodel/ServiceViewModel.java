package com.example.monebank.viewmodel;

import androidx.lifecycle.ViewModel;
import androidx.lifecycle.MutableLiveData;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.BankRepository;
import com.example.monebank.repository.IntegrationRepository;
import org.json.JSONObject;

public final class ServiceViewModel extends ViewModel {
    public final MutableLiveData<JSONObject> data = new MutableLiveData<>();
    public final MutableLiveData<String> message = new MutableLiveData<>("");
    private long request;
    private final androidx.lifecycle.Observer<AuthRepository.State> observer = state -> {
        if (state.phase != AuthRepository.Phase.READY) { request++; data.setValue(null); message.setValue(""); }
    };
    public ServiceViewModel() { AuthRepository.getInstance().state().observeForever(observer); }
    public void checkout(String id, java.util.function.Consumer<String> open) {
        long generation = AuthRepository.getInstance().bankGeneration();
        new IntegrationRepository().checkout(id).addOnCompleteListener(task -> {
            if (!AuthRepository.getInstance().bankCurrent(generation)) return;
            if (!task.isSuccessful()) { message.setValue("Chưa mở được checkout. Giữ đơn và tra lại; hết hạn không có nghĩa đã thất bại."); return; }
            String url = task.getResult().optString("checkoutUrl");
            android.net.Uri uri = android.net.Uri.parse(url);
            if ("https".equals(uri.getScheme()) && "sandbox.vnpayment.vn".equals(uri.getHost())
                    && "/paymentv2/vpcpay.html".equals(uri.getPath()) && uri.getUserInfo() == null && uri.getPort() == -1)
                open.accept(url);
        });
    }
    public void reconcile(String id, Runnable refresh) {
        long generation = AuthRepository.getInstance().bankGeneration();
        new IntegrationRepository().reconcile(id).addOnCompleteListener(task -> {
            if (!AuthRepository.getInstance().bankCurrent(generation)) return;
            message.setValue(task.isSuccessful() ? "Đã tra kết quả máy chủ." : "Chưa có kết quả mới. Đối soát cách nhau ít nhất 5 phút; giữ đơn hiện tại.");
            refresh.run(); load();
        });
    }
    public void load() {
        long ticket = ++request;
        message.setValue("Đang tải dịch vụ mô phỏng…");
        new IntegrationRepository().load().onSuccessTask(services -> new BankRepository().loadAccounts(null)
                .continueWith(accounts -> {
                    if (!accounts.isSuccessful()) throw accounts.getException();
                    return services.put("accounts", accounts.getResult().getJSONArray("accounts"));
                })).addOnCompleteListener(task -> {
                    if (ticket != request) return;
                    data.setValue(task.isSuccessful() ? task.getResult() : null);
                    message.setValue(task.isSuccessful() ? "" : "Không tải được dịch vụ. Thử tải lại.");
                });
    }
    @Override protected void onCleared() { AuthRepository.getInstance().state().removeObserver(observer); }
}
