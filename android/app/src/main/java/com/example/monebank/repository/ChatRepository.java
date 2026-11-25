package com.example.monebank.repository;

import android.os.Handler;
import android.os.Looper;
import com.example.monebank.BuildConfig;
import com.example.monebank.model.ChatReply;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.firebase.FirebaseApp;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.java.GenerativeModelFutures;
import com.google.firebase.ai.type.*;
import com.google.firebase.appcheck.FirebaseAppCheck;
import java.io.IOException;
import java.text.Normalizer;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

public class ChatRepository {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Executor main = handler::post;
    private static final String MODEL = "gemini-3.5-flash-lite";
    private static final String INSTRUCTION =
            "Bạn là trợ lý MoneBank. Viết câu trả lời ngắn bằng tiếng Việt đầy đủ dấu thanh và dấu chữ, "
            + "kể cả khi câu hỏi không có dấu. Giải thích chức năng và an toàn ngân hàng. "
            + "Bạn không có dữ liệu cá nhân, số dư hay lịch sử. Không hỏi thông tin riêng tư, không cung cấp URL, "
            + "không chuyển tiền, không xác thực hay tuyên bố đã thực hiện giao dịch. "
            + "Chỉ gợi ý nút khi người dùng muốn mở màn hình. OPEN_BILLS mở hóa đơn điện hoặc nước, "
            + "OPEN_TOPUP mở nạp điện thoại, OPEN_HISTORY mở lịch sử theo tháng. Chỉ OPEN_HISTORY có period YYYY-MM. "
            + "Nếu chỉ có tháng thì lấy năm hiện tại. Nếu thiếu tháng và không suy ra được hãy hỏi lại. "
            + "Câu hỏi giải thích và yêu cầu thực hiện giao dịch dùng NONE. Người dùng luôn tự bấm nút.";

    // Only public vocabulary and calendar dates can leave the device. The model selects the reply and action.
    private static final Set<String> WORDS = new HashSet<>(Arrays.asList((
            "a à ạ ai anh an app atm ấn ở ấy ba bạn bán bảo bao bằng bắt bấm bật bây bảy bên biết biên bị bình "
            + "bốn bộ bước cái các cách cần cảm cấp câu cây chạm chặn chậm chắn chào chỉ chỉn chia chi chính chị "
            + "chính cho chọn chờ chỗ chủ chưa chứa chuẩn chung chúng chuyển chương chuyện có còn con cùng cũng "
            + "của cũ cứ cước cực cung cục làm lại lãi lên liên liệu loại lúc luôn lưu lương lỗi lớn "
            + "đã đang đây đầu đâu đầy đặt đăng đắt để đến đều điều điện điểm địa định đó đọc đổi đối đồng đóng "
            + "đơn đúng được đường đưa đủ dùng dụng dự dư dưới dịch dễ em gửi giúp giờ gần giải giao gì giữ giống "
            + "gọi gồm góp hai hay hả hạn hàng hành hao hay hằng hết hệ hiện hiểu hiển hình hóa hoá hoàn hoặc "
            + "hỏi hồ hôm hủy huỷ hướng hưởng in ít ích internet kẻ kèm kỳ kéo kết kê kênh khác khách khả khoản "
            + "khẩn khi khiến kiểm khóa khoá không khỏi khôi khoảng khu ký kỷ là lạ lẫn lần lấy lệnh lệ lý lịch "
            + "mà mã màn mang mạng mất mặt mật mấy máy mẹo miền miễn mình một monebank mở mỗi mới muốn mua mục mức "
            + "khẩu này năm nằm nạp nào nay nếu ngay ngày ngân nghe nghĩa người ngừng nguyên nha nhé nhanh nhánh nhập nhận "
            + "nhất nhật nhẹ nhờ những như nhưng nhiều nhầm nhấn nhỏ nhớ nhà nhân nữa nơi nợ nó nói nội nước "
            + "online otp phí phải phản phần phân phát phép phiếu phim phòng phù phục phụ pin phố qua quá quên "
            + "quả quan quản quay quen quyền quyết quy ra rất rồi rằng rõ rút sao sáng sánh sau sáu sẽ sẻ sử số "
            + "sổ sớm sơ sợ sắp sự suất sửa sức tám tạm tạo tại tái tải tăng tắt tặng tất tài tên tế tiếp "
            + "tiện tiền tiết tin tính tìm từng từ tự tư tức tới tốn tôi tối tốt totp toàn toán tờ tới trên "
            + "tra trả trái trạng trễ trị trình trong trợ trước trực trừ trung truy truyền trường tránh trở "
            + "tháng thanh thẻ theo thêm thế thể thiết thiếu thiệt thủ thu thuật thụ thuê thử thứ thực thức "
            + "thường thì thị thời thoại thoát thông thôi thật thất thân thay thành thấy thấp thập thành thụ "
            + "tuyến tùy tuỳ tuy tỷ ứng ưu ủy vào và vay về vé vì ví việc việt vị vẫn vấn vốn với vừa vui "
            + "xác xấu xem xin xử xuất xong xuống xóa xoá yêu yếu yên ý FAQ kyc qr sms smart banking mobile "
            + "vnd vnđ vn hãy giản vâng dạ ok cảm ơn quầy viễn sao kê an toàn bí quyết đăng nhập sao lưu giải thích ví dụ ngắn gọn nhắc sánh "
            + "sinh trắc học giả mạo lừa đảo bảo vệ liên kết đồng ý đặc biệt hướng dẫn thế nào tài chính "
            + "bạn ơi được nhỉ giùm dùm hộ dùm nhé viễn thông sim trả trước bưu chính tiên đầu cuối trước "
            + "chín mười một hai ba bốn tư lăm sáu bảy tám chín mốt mươi tư vấn chi tiêu tiền gửi tiết kiệm"
    ).toLowerCase(Locale.ROOT).split(" ")));

    public static String publicQuestion(String raw) {
        if (raw == null || raw.length() > 400) return null;
        String q = Normalizer.normalize(raw, Normalizer.Form.NFC).trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty() || !q.matches("[\\p{L}0-9 .,?!/\\-]+")) return null;
        if (q.matches(".*(?:mật khẩu|mã (?:pin|otp|xác thực)|bí mật|số dư|số tài khoản|số điện thoại|otp|pin)"
                + " *(?:(?:của )?(?:tôi|mình|em) *|(?:hiện tại|hiện có) *)?(?:là|gồm|bằng|có) (?!gì[ ?.!,]*$).*")
                || q.matches(".*(?:tôi|mình|em|vừa|đã) (?:vừa |đã )?(?:chuyển|trả|nạp|rút|nhận|mua) .*"))
            return null;
        // Digits are accepted only as a month or year explicitly introduced as a calendar period.
        String words = q.replaceAll("\\btháng +(0?[1-9]|1[0-2])(?:[/-](?:20[0-9]{2}|2100))?\\b", "tháng")
                .replaceAll("\\bnăm +(20[0-9]{2}|2100)\\b", "năm");
        if (words.matches(".*[0-9/\\-].*")) return null;
        for (String word : words.split("[ .,?!]+")) if (!WORDS.contains(word)) return null;
        return q;
    }

    public ListenableFuture<ChatReply> ask(List<Content> context, String question, BooleanSupplier permitted) {
        SettableFuture<ChatReply> result = SettableFuture.create();
        if (publicQuestion(question) == null || !permitted.getAsBoolean()) {
            result.cancel(false);
            return result;
        }
        FirebaseApp app = FirebaseApp.getInstance();
        FirebaseAppCheck check = FirebaseAppCheck.getInstance(app);
        check.installAppCheckProviderFactory(BuildConfig.CHAT_ATTESTATION);
        Runnable timeout = () -> result.setException(new java.util.concurrent.TimeoutException());
        handler.postDelayed(timeout, 55000);
        result.addListener(() -> handler.removeCallbacks(timeout), main);
        check.getAppCheckToken(false).addOnCompleteListener(task -> {
            if (result.isDone()) return;
            if (!task.isSuccessful() || task.getResult().getToken().isEmpty()) {
                result.setException(new SecurityException("App Check", task.getException()));
                return;
            }
            // Activity recreation may temporarily put the same customer back into CHECKING.
            // Wait for READY. A sign-out or identity change cancels this future in the ViewModel.
            androidx.lifecycle.LiveData<AuthRepository.State> session = AuthRepository.getInstance().state();
            androidx.lifecycle.Observer<AuthRepository.State> observer = new androidx.lifecycle.Observer<AuthRepository.State>() {
                @Override public void onChanged(AuthRepository.State state) {
                    if (result.isDone() || !permitted.getAsBoolean()) return;
                    session.removeObserver(this);
                    generate(app, context, question, result);
                }
            };
            result.addListener(() -> session.removeObserver(observer), main);
            session.observeForever(observer);
        });
        return result;
    }

    private void generate(FirebaseApp app, List<Content> context, String question, SettableFuture<ChatReply> result) {
        try {
            Map<String, Schema> fields = new LinkedHashMap<>();
            fields.put("text", Schema.str());
            fields.put("action", Schema.enumeration(Arrays.asList("NONE", "OPEN_BILLS", "OPEN_TOPUP", "OPEN_HISTORY")));
            fields.put("period", Schema.str());
            GenerationConfig config = new GenerationConfig.Builder().setResponseMimeType("application/json")
                    .setResponseSchema(Schema.obj(fields, Collections.singletonList("period")))
                    .setMaxOutputTokens(900).build();
            Content instruction = new Content.Builder().addText(INSTRUCTION + " Tháng hiện tại "
                    + YearMonth.now(ZoneId.of("Asia/Ho_Chi_Minh"))).build();
            GenerativeModelFutures model = GenerativeModelFutures.from(FirebaseAI
                    .getInstance(app, GenerativeBackend.googleAI(), true)
                    .generativeModel(MODEL, config, null, null, null, instruction, new RequestOptions(35000L)));
            List<Content> turns = new ArrayList<>(context);
            turns.add(new Content.Builder().addText(question).build());
            Content first = turns.remove(0);
            ListenableFuture<GenerateContentResponse> generation = model.generateContent(first, turns.toArray(new Content[0]));
            result.addListener(() -> { if (!generation.isDone()) generation.cancel(true); }, main);
            Futures.addCallback(generation, new FutureCallback<GenerateContentResponse>() {
                public void onSuccess(GenerateContentResponse response) {
                    try { result.set(ChatReply.parse(response.getText())); }
                    catch (IOException invalid) { result.setException(new IllegalArgumentException("JSON")); }
                    catch (RuntimeException failure) { result.setException(failure); }
                }
                public void onFailure(Throwable error) { result.setException(error); }
            }, main);
        } catch (RuntimeException error) { result.setException(error); }
    }

    public static String errorMessage(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof QuotaExceededException) return "Đã đạt hạn mức trợ lý. Vui lòng thử lại sau.";
            if (cause instanceof IOException || cause instanceof RequestTimeoutException
                    || cause instanceof java.util.concurrent.TimeoutException || cause instanceof com.google.firebase.FirebaseNetworkException)
                return "Không kết nối được với trợ lý. Kiểm tra mạng rồi thử lại.";
        }
        if (error instanceof SecurityException) return "Chưa xác minh được ứng dụng. Kiểm tra kết nối rồi thử lại.";
        if (error instanceof IllegalArgumentException) return "Phản hồi không hợp lệ. Vui lòng gửi lại câu hỏi.";
        return "Trợ lý tạm thời chưa phản hồi. Vui lòng thử lại sau.";
    }
}
