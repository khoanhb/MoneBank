package com.example.monebank.viewmodel;

import android.location.Location;
import android.os.SystemClock;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.IntegrationRepository;
import com.example.monebank.model.Branch;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

public final class MapViewModel extends ViewModel {
    public final MutableLiveData<List<Branch>> branches = new MutableLiveData<>(new ArrayList<>());
    public final MutableLiveData<JSONObject> route = new MutableLiveData<>();
    public final MutableLiveData<String> message = new MutableLiveData<>("Tải chi nhánh để bắt đầu.");
    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Location> location = new MutableLiveData<>();
    private final IntegrationRepository repository = new IntegrationRepository();
    private long branchTicket, routeTicket, lastSearch = -60000;
    private boolean loaded, loading;
    private String owner = "";
    private final androidx.lifecycle.Observer<AuthRepository.State> observer = state -> {
        if (state.phase == AuthRepository.Phase.CHECKING) {
            branchTicket++; loading = false; routeTicket++; busy.setValue(false);
        } else if (state.phase == AuthRepository.Phase.READY) {
            if (!state.profile.uid.equals(owner)) clear();
            owner = state.profile.uid; load(false);
        } else { owner = ""; clear(); }
    };
    public MapViewModel() { AuthRepository.getInstance().state().observeForever(observer); }
    private void clear() {
        branchTicket++; routeTicket++; loaded = false; loading = false;
        branches.setValue(new ArrayList<>()); route.setValue(null); location.setValue(null);
        busy.setValue(false); message.setValue("");
    }
    public void load(boolean explicit) {
        if (loading || (loaded && !explicit)) return;
        loading = true; long ticket = ++branchTicket;
        long generation = AuthRepository.getInstance().bankGeneration();
        repository.branches().addOnCompleteListener(task -> {
            if (ticket != branchTicket || !AuthRepository.getInstance().bankCurrent(generation)) {
                if (ticket == branchTicket) loading = false;
                return;
            }
            loading = false;
            if (!task.isSuccessful()) { message.setValue("Không tải được chi nhánh. Kiểm tra mạng và bấm Tải chi nhánh."); return; }
            try {
                List<Branch> rows = new ArrayList<>();
                org.json.JSONArray data = task.getResult().getJSONArray("branches");
                for (int i = 0; i < data.length(); i++) rows.add(new Branch(data.getJSONObject(i)));
                branches.setValue(rows); loaded = true; routeTicket++; route.setValue(null); busy.setValue(false);
                message.setValue(rows.isEmpty() ? "Chưa có chi nhánh được công bố." : "Đã tải " + rows.size() + " điểm. Chọn điểm để xem tên và tình trạng cổng vào.");
            } catch (Exception e) { branches.setValue(new ArrayList<>()); message.setValue("Dữ liệu chi nhánh không hợp lệ."); }
        });
    }
    public static boolean fresh(Location fix) {
        if (fix == null || !fix.hasAccuracy() || !Float.isFinite(fix.getAccuracy()) || fix.getAccuracy() < 0
                || !Double.isFinite(fix.getLatitude()) || !Double.isFinite(fix.getLongitude())
                || Math.abs(fix.getLatitude()) > 90 || Math.abs(fix.getLongitude()) > 180) return false;
        long age = SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
        return age >= 0 && age <= 120_000_000_000L;
    }
    public void setLocation(Location fix) {
        if (route.getValue() != null) message.setValue("Vị trí thay đổi hoặc không còn hợp lệ. Bấm tìm để tính tuyến mới.");
        routeTicket++; busy.setValue(false); route.setValue(null);
        location.setValue(fresh(fix) ? new Location(fix) : null);
    }
    public void invalidateLocation() { setLocation(null); }
    public void search() {
        Location fix = location.getValue();
        if (!fresh(fix) || fix.getAccuracy() > 100) {
            route.setValue(null); message.setValue("Vị trí thiếu, đã cũ hoặc sai số trên 100 m. Lấy vị trí mới/chọn quyền chính xác để tìm tuyến."); return;
        }
        if (Boolean.TRUE.equals(busy.getValue()) || branches.getValue().isEmpty()) return;
        if (SystemClock.elapsedRealtime() - lastSearch < 60000) {
            message.setValue("Chờ ít nhất 60 giây giữa hai yêu cầu. Vị trí/render/xoay màn hình không tự gọi định tuyến."); return;
        }
        lastSearch = SystemClock.elapsedRealtime(); long ticket = ++routeTicket;
        long generation = AuthRepository.getInstance().bankGeneration();
        busy.setValue(true); route.setValue(null); message.setValue("Đang so tuyến đi bộ trên toàn tập chi nhánh…");
        repository.walking(fix.getLongitude(), fix.getLatitude()).addOnCompleteListener(task -> {
            if (ticket != routeTicket) return;
            busy.setValue(false);
            if (!AuthRepository.getInstance().bankCurrent(generation) || !fresh(location.getValue())) return;
            if (!task.isSuccessful()) {
                Exception error = task.getException();
                String code = error instanceof com.example.monebank.api.ApiClient.Failure
                        ? ((com.example.monebank.api.ApiClient.Failure) error).code : "";
                message.setValue(code.contains("WAIT") || code.contains("QUOTA") || code.contains("BUDGET")
                        ? "Đã chạm giới hạn định tuyến. Chờ rồi chủ động thử lại; chưa xác định gần nhất toàn tập."
                        : "Chưa lấy được tuyến (mạng, hết thời gian chờ hoặc cấu hình máy chủ). Không có kết luận gần nhất; thử lại sau.");
                return;
            }
            route.setValue(task.getResult());
            boolean complete = "COMPLETE".equals(task.getResult().optString("status"));
            org.json.JSONArray available = task.getResult().optJSONArray("routes");
            String destination = available != null && available.length() > 0
                    ? " Tuyến " + (complete ? "gần nhất: " : "tham khảo: ") + available.optJSONObject(0).optString("name") + "." : " Chưa có tuyến để vẽ.";
            String failure = "";
            org.json.JSONArray failures = task.getResult().optJSONArray("failures");
            if (failures != null && failures.length() > 0) {
                String reasons = failures.toString();
                failure = reasons.contains("QUOTA") ? " Đã hết hạn mức, dừng tra cứu."
                        : reasons.contains("TIMEOUT") ? " Dịch vụ định tuyến quá thời gian chờ."
                        : reasons.contains("PROVIDER_AUTH") ? " Dịch vụ định tuyến chưa chấp nhận cấu hình máy chủ."
                        : " Có điểm đến thiếu tuyến hoặc chưa xác minh đường ngắn nhất, điểm nối vào đường.";
            }
            message.setValue((complete ? "Gần nhất theo dữ liệu đường đi bộ của dịch vụ định tuyến. " : "Kết quả một phần: chưa xác định gần nhất toàn tập/cổng vào. ")
                    + task.getResult().optInt("comparedCount") + "/" + task.getResult().optInt("publishedCount")
                    + " tuyến; " + task.getResult().optInt("providerCalls") + " lượt tra cứu"
                    + (task.getResult().optBoolean("cached") ? " (kết quả lưu tạm)." : ".")
                    + destination + failure + " Kiểm biển báo và quyền đi qua thực tế.");
        });
    }
    public void suspendRequests() { routeTicket++; busy.setValue(false); }
    @Override protected void onCleared() {
        branchTicket++; routeTicket++;
        AuthRepository.getInstance().state().removeObserver(observer);
    }
}
