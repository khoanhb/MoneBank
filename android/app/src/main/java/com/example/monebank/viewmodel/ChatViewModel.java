package com.example.monebank.viewmodel;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.*;
import androidx.lifecycle.Observer;
import com.example.monebank.model.ChatReply;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.ChatRepository;
import com.google.common.util.concurrent.*;
import com.google.firebase.ai.type.Content;
import java.util.*;
import java.util.concurrent.Executor;

public final class ChatViewModel extends ViewModel {
    public static final class Message {
        public final String question;
        public final ChatReply reply;
        private Message(String question, ChatReply reply) { this.question = question; this.reply = reply; }
        public String text() { return reply == null ? question : reply.text; }
    }

    private final AuthRepository auth = AuthRepository.getInstance();
    private final ChatRepository chat;
    private final Executor main = new Handler(Looper.getMainLooper())::post;
    private final List<Message> messages = new ArrayList<>();
    private final MutableLiveData<List<Message>> rows = new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<Boolean> loading = new MutableLiveData<>(false);
    private final MutableLiveData<String> status = new MutableLiveData<>("");
    private final Observer<AuthRepository.State> observer = this::sessionChanged;
    private String owner;
    private ListenableFuture<ChatReply> pending;

    public ChatViewModel() { this(new ChatRepository()); }
    public ChatViewModel(ChatRepository chat) {
        this.chat = chat;
        auth.state().observeForever(observer);
    }
    public LiveData<List<Message>> rows() { return rows; }
    public LiveData<Boolean> loading() { return loading; }
    public LiveData<String> status() { return status; }

    private void sessionChanged(AuthRepository.State session) {
        String principal = auth.signedInUid();
        if (!Objects.equals(owner, principal) || session.phase == AuthRepository.Phase.DENIED
                || session.phase == AuthRepository.Phase.SIGNED_OUT || session.phase == AuthRepository.Phase.SIGNING_IN) {
            clear();
        }
        if (session.phase == AuthRepository.Phase.READY && "CUSTOMER".equals(session.profile.role)
                && session.profile.uid.equals(principal)) owner = principal;
        else if (session.phase == AuthRepository.Phase.READY) clear();
    }

    public boolean ready() {
        AuthRepository.State s = auth.state().getValue();
        return owner != null && auth.bankCurrent(auth.bankGeneration())
                && owner.equals(s.profile.uid) && "CUSTOMER".equals(s.profile.role);
    }

    public String ownerOf(ChatReply reply) {
        if (ready()) for (Message row : messages) if (row.reply == reply && reply != null) return owner;
        return null;
    }

    public boolean send(String input) {
        if (!ready() || pending != null) return false;
        String question = ChatRepository.publicQuestion(input);
        if (question == null) {
            status.setValue("Hãy đặt câu hỏi chung về chức năng ngân hàng. Chỉ nhập số khi ghi tháng hoặc năm.");
            return false;
        }
        List<Content> context = new ArrayList<>();
        // Include only the last completed exchanges. An unanswered turn can be retried independently.
        for (int i = 1; i < messages.size(); i++) {
            Message answer = messages.get(i), previous = messages.get(i - 1);
            if (answer.reply == null || previous.question == null) continue;
            context.add(new Content.Builder().setRole("user").addText(previous.question).build());
            context.add(new Content.Builder().setRole("model").addText(answer.reply.text).build());
            if (context.size() > 4) context.subList(0, 2).clear();
        }
        messages.add(new Message(question, null));
        publish();
        loading.setValue(true);
        status.setValue("");
        String sender = owner;
        try {
            ListenableFuture<ChatReply> request = chat.ask(context, question, () -> sender.equals(owner) && ready());
            pending = request;
            Futures.addCallback(request, new FutureCallback<ChatReply>() {
                public void onSuccess(ChatReply reply) {
                    if (!finish()) return;
                    messages.add(new Message(null, reply));
                    publish();
                }
                public void onFailure(Throwable error) {
                    if (finish()) status.setValue(ChatRepository.errorMessage(error));
                }
                private boolean finish() {
                    if (request != pending || !sender.equals(owner) || !sender.equals(auth.signedInUid())) return false;
                    pending = null;
                    loading.setValue(false);
                    return true;
                }
            }, main);
        } catch (RuntimeException error) {
            loading.setValue(false);
            status.setValue(ChatRepository.errorMessage(error));
        }
        return true;
    }

    private void publish() { rows.setValue(Collections.unmodifiableList(new ArrayList<>(messages))); }
    private void clear() {
        owner = null;
        if (pending != null) pending.cancel(true);
        pending = null;
        messages.clear();
        publish();
        loading.setValue(false);
        status.setValue("");
    }
    @Override protected void onCleared() { auth.state().removeObserver(observer); clear(); }
}
