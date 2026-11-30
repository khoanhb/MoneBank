package com.example.monebank.viewmodel;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModel;

import com.example.monebank.api.ApiClient;
import com.example.monebank.model.KycCase;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.repository.BankRepository;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class KycViewModel extends ViewModel {
    private static final int MAX_IMAGE = 2 * 1024 * 1024;
    public static final int REFERENCE = 0;
    public static final int SELFIE = 1;

    public final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    public final MutableLiveData<Boolean> reading = new MutableLiveData<>(false);
    public final MutableLiveData<String> error = new MutableLiveData<>("");
    public final MutableLiveData<JSONArray> queue = new MutableLiveData<>();
    public final MutableLiveData<KycCase> selected = new MutableLiveData<>();
    public final MutableLiveData<Bitmap[]> previews = new MutableLiveData<>(new Bitmap[2]);

    private final AuthRepository session = AuthRepository.getInstance();
    private final BankRepository bank = new BankRepository();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final byte[][] photos = new byte[2][];
    private String identity;
    private String assistedUid;
    private int selection;
    private File capture;
    private int captureKind;
    private int pickerKind = SELFIE;
    private Challenge capturedChallenge;
    private byte[][] poseFrames;

    public static final class Challenge {
        public final String id;
        public final String first;
        public final String second;
        public final long deadline;
        private final int selection;
        private final long generation;

        private Challenge(JSONObject data, int selection, long generation) throws JSONException {
            id = data.getString("challengeId");
            JSONArray directions = data.getJSONArray("directions");
            first = directions.getString(0);
            second = directions.getString(1);
            int lifetime = data.getInt("expiresInSeconds");
            if (!id.matches("[a-f0-9]{32}") || directions.length() != 2 ||
                    !first.matches("LEFT|RIGHT|UP|DOWN") || !second.matches("LEFT|RIGHT|UP|DOWN") ||
                    first.equals(second) || lifetime <= 0 || lifetime > 90) {
                throw new JSONException("Invalid challenge");
            }
            deadline = android.os.SystemClock.elapsedRealtime() + lifetime * 1000L;
            this.selection = selection;
            this.generation = generation;
        }
    }

    private final Observer<AuthRepository.State> sessionObserver = state -> {
        busy.setValue(false);
        if (state.phase == AuthRepository.Phase.CHECKING ||
                (state.phase == AuthRepository.Phase.RETRY && state.problem == AuthRepository.Problem.NONE))
            return;
        String current = state.profile == null ? null : state.profile.uid + ":" + state.profile.role;
        if (!java.util.Objects.equals(identity, current)) {
            clearSelection();
            queue.setValue(null);
            error.setValue("");
        }
        identity = current;
    };

    public KycViewModel() {
        session.state().observeForever(sessionObserver);
    }

    public boolean isAssisting() {
        return assistedUid != null;
    }

    public void refresh(boolean officer) {
        KycCase current = selected.getValue();
        if (officer && assistedUid == null && current != null) {
            request("GET", "/kyc/cases/" + current.id, null,
                    data -> selected.setValue(new KycCase(data)));
        } else {
            String path = officer && assistedUid == null ? "/officer/kyc" : customerPath();
            request("GET", path, null, data -> {
                if (officer && assistedUid == null) queue.setValue(data.optJSONArray("cases"));
                else {
                    KycCase updated = new KycCase(data);
                    if (current != null && current.version != updated.version) clearPhotos();
                    selected.setValue(updated);
                }
            });
        }
    }

    public void assist(String uid) {
        if (!uid.matches("[a-zA-Z0-9_-]{1,128}")) {
            error.setValue("KYC_CUSTOMER_NOT_FOUND");
            return;
        }
        clearSelection();
        assistedUid = uid;
        refresh(true);
    }

    public void showQueue() {
        clearSelection();
        refresh(true);
    }

    public void select(JSONObject data) {
        clearSelection();
        KycCase current = new KycCase(data);
        selected.setValue(current);
        loadEvidence(current);
    }

    public boolean canUpload() {
        KycCase current = selected.getValue();
        return current != null && current.canSubmit() && photos[REFERENCE] != null &&
                photos[SELFIE] != null && (!current.livenessRequired || challengeCurrent(capturedChallenge));
    }

    private boolean challengeCurrent(Challenge challenge) {
        return challenge != null && challenge.selection == selection
                && session.bankCurrent(challenge.generation)
                && android.os.SystemClock.elapsedRealtime() < challenge.deadline;
    }

    public void startLiveness(java.util.function.Consumer<Challenge> openCamera) {
        KycCase current = selected.getValue();
        if (current == null || !current.canSubmit() || !current.livenessRequired
                || Boolean.TRUE.equals(busy.getValue())) return;
        if (photos[REFERENCE] == null) {
            error.setValue("KYC_LIVENESS_REFERENCE_FIRST");
            return;
        }
        capturedChallenge = null;
        poseFrames = null;
        photos[SELFIE] = null;
        Bitmap[] updated = previews.getValue().clone();
        updated[SELFIE] = null;
        previews.setValue(updated);
        final int ticket = selection;
        final long generation = session.bankGeneration();
        try {
            request("POST", customerPath() + "/liveness/challenges",
                    new JSONObject().put("version", current.version), data -> {
                        try {
                            openCamera.accept(new Challenge(data, ticket, generation));
                        } catch (JSONException failure) {
                            error.setValue("KYC_LIVENESS_UNAVAILABLE");
                        }
                    });
        } catch (JSONException failure) {
            error.setValue("INVALID_REQUEST");
        }
    }

    public void completeLiveness(Challenge challenge, byte[][] frames, byte[] selfie, Bitmap thumbnail) {
        if (!challengeCurrent(challenge)) {
            thumbnail.recycle();
            error.setValue("KYC_LIVENESS_EXPIRED");
            return;
        }
        capturedChallenge = challenge;
        poseFrames = frames;
        photos[SELFIE] = selfie;
        Bitmap[] updated = previews.getValue().clone();
        updated[SELFIE] = thumbnail;
        previews.setValue(updated);
    }

    public void transactionSelfie(byte[] data) {
        readPhoto(SELFIE, () -> new java.io.ByteArrayInputStream(data), null);
    }

    private String renewalRequestId;
    private int renewalVersion = -1;
    private String renewalReason;

    public void renew(String reason) {
        KycCase current = selected.getValue();
        if (current == null || !"APPROVED".equals(current.status) || isAssisting()
                || Boolean.TRUE.equals(busy.getValue())) return;
        if (renewalRequestId == null || renewalVersion != current.version || !reason.equals(renewalReason)) {
            renewalRequestId = java.util.UUID.randomUUID().toString();
            renewalVersion = current.version;
            renewalReason = reason;
        }
        try {
            request("POST", "/kyc/renew", new JSONObject().put("version", current.version)
                    .put("requestId", renewalRequestId).put("reason", reason), data -> {
                clearPhotos();
                selected.setValue(new KycCase(data));
                renewalRequestId = null;
            });
        } catch (JSONException failure) { error.setValue("INVALID_REQUEST"); }
    }

    public void proof(String operationId, java.util.function.Consumer<JSONObject> success) {
        if (photos[SELFIE] == null || Boolean.TRUE.equals(reading.getValue())) return;
        try {
            request("POST", "/operations/" + operationId + "/biometric-proof",
                    new JSONObject().put("selfie", Base64.encodeToString(photos[SELFIE], Base64.NO_WRAP)), data -> {
                        clearPhotos(); success.accept(data);
                    });
        } catch (JSONException failure) { error.setValue("INVALID_REQUEST"); }
    }

    public void submit() {
        if (!canUpload()) {
            if (capturedChallenge != null) error.setValue("KYC_LIVENESS_EXPIRED");
            return;
        }
        try {
            JSONObject body = new JSONObject().put("version", selected.getValue().version)
                    .put("reference", Base64.encodeToString(photos[REFERENCE], Base64.NO_WRAP))
                    .put("selfie", Base64.encodeToString(photos[SELFIE], Base64.NO_WRAP));
            if (selected.getValue().livenessRequired) {
                JSONArray frames = new JSONArray();
                for (byte[] frame : poseFrames) frames.put(Base64.encodeToString(frame, Base64.NO_WRAP));
                body.put("challengeId", capturedChallenge.id).put("poseFrames", frames);
            }
            request("POST", customerPath(), body, data -> {
                clearPhotos();
                selected.setValue(new KycCase(data));
            });
        } catch (JSONException failure) {
            error.setValue("INVALID_REQUEST");
        }
    }

    public void review(String decision, String reason) {
        KycCase current = selected.getValue();
        if (current == null || !"PENDING_REVIEW".equals(current.status)) return;
        if (reason.length() < 5 || reason.length() > 250) {
            error.setValue("KYC_REASON_REQUIRED");
            return;
        }
        try {
            request("POST", "/officer/kyc/" + current.id + "/review",
                    new JSONObject().put("version", current.version).put("decision", decision)
                            .put("reason", reason), data -> selected.setValue(new KycCase(data)));
        } catch (JSONException failure) {
            error.setValue("INVALID_REQUEST");
        }
    }

    public void loadEvidence(KycCase current) {
        if (current == null || current.id.isEmpty() || Boolean.TRUE.equals(busy.getValue())) return;
        String path = "/kyc/cases/" + current.id + "/images/";
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation)) return;
        int ticket = selection;
        busy.setValue(true);
        error.setValue("");
        bank.call("GET", path + "reference", null).onSuccessTask(reference ->
                bank.call("GET", path + "selfie", null).onSuccessTask(selfie -> Tasks.call(io,
                        () -> new Bitmap[] { serverPreview(reference), serverPreview(selfie) })))
                .addOnCompleteListener(task -> {
                    if (ticket != selection || !session.bankCurrent(generation)) return;
                    busy.setValue(false);
                    if (task.isSuccessful()) previews.setValue(task.getResult());
                    else report(task.getException());
                });
    }

    private static Bitmap serverPreview(JSONObject body) throws JSONException, IOException {
        return preview(Base64.decode(body.getString("image"), Base64.DEFAULT));
    }

    public void preparePicker(int kind) {
        pickerKind = kind;
    }

    public void picked(ContentResolver resolver, Uri uri) {
        if (uri != null) readPhoto(pickerKind, () -> resolver.openInputStream(uri), null);
    }

    public File prepareCapture(File cache, int kind) throws IOException {
        discardCapture();
        File directory = new File(cache, "kyc-capture");
        if (!directory.isDirectory() && !directory.mkdir()) throw new IOException();
        File[] stale = directory.listFiles(file -> file.lastModified() <
                System.currentTimeMillis() - 24 * 60 * 60 * 1000L);
        if (stale != null) for (File file : stale) file.delete();
        capture = File.createTempFile("capture-", ".jpg", directory);
        captureKind = kind;
        return capture;
    }

    public void captured(boolean success) {
        File file = capture;
        capture = null;
        if (file == null) return;
        if (success) readPhoto(captureKind, () -> new FileInputStream(file), file);
        else file.delete();
    }

    public void discardCapture() {
        if (capture != null) capture.delete();
        capture = null;
    }

    private interface OpenPhoto {
        InputStream open() throws IOException;
    }

    private void readPhoto(int kind, OpenPhoto source, File temporary) {
        int ticket = selection;
        reading.setValue(true);
        error.setValue("");
        Tasks.call(io, () -> {
            try (InputStream input = source.open(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                if (input == null) throw new IOException("KYC_IMAGE_INVALID");
                int inputLimit = temporary == null ? MAX_IMAGE : 32 * 1024 * 1024;
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > inputLimit) throw new IOException("KYC_IMAGE_SIZE");
                    output.write(buffer, 0, count);
                }
                byte[] data = output.toByteArray();
                if (temporary == null) return new Photo(data, preview(data));
                Bitmap image = decodePreview(data, 100_000_000L, 1280);
                try (ByteArrayOutputStream normalized = new ByteArrayOutputStream()) {
                    if (!image.compress(Bitmap.CompressFormat.JPEG, 90, normalized))
                        throw new IOException("KYC_IMAGE_INVALID");
                    if (normalized.size() > MAX_IMAGE) {
                        normalized.reset();
                        if (!image.compress(Bitmap.CompressFormat.JPEG, 70, normalized))
                            throw new IOException("KYC_IMAGE_INVALID");
                    }
                    if (normalized.size() > MAX_IMAGE) throw new IOException("KYC_IMAGE_SIZE");
                    return new Photo(normalized.toByteArray(), image);
                } catch (IOException failure) {
                    image.recycle();
                    throw failure;
                }
            } finally {
                if (temporary != null) temporary.delete();
            }
        }).addOnCompleteListener(task -> {
            if (ticket != selection) return;
            reading.setValue(false);
            if (!task.isSuccessful()) {
                Exception failure = task.getException();
                String code = failure instanceof IOException ? failure.getMessage() : null;
                error.setValue(code != null && code.startsWith("KYC_") ? code : "KYC_IMAGE_INVALID");
                return;
            }
            Photo photo = task.getResult();
            photos[kind] = photo.data;
            Bitmap[] updated = previews.getValue().clone();
            updated[kind] = photo.preview;
            previews.setValue(updated);
        });
    }

    private static Bitmap preview(byte[] data) throws IOException {
        return decodePreview(data, 16_000_000L, 640);
    }

    private static Bitmap decodePreview(byte[] data, long maxPixels, int maxEdge) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (!"image/jpeg".equals(options.outMimeType) && !"image/png".equals(options.outMimeType))
            throw new IOException("KYC_IMAGE_TYPE");
        if (Math.min(options.outWidth, options.outHeight) < 64 ||
                (long) options.outWidth * options.outHeight > maxPixels)
            throw new IOException("KYC_IMAGE_INVALID");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge)
            options.inSampleSize *= 2;
        Bitmap result = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (result == null) throw new IOException("KYC_IMAGE_INVALID");
        if ("image/jpeg".equals(options.outMimeType)) {
            androidx.exifinterface.media.ExifInterface exif = new androidx.exifinterface.media.ExifInterface(
                    new java.io.ByteArrayInputStream(data));
            android.graphics.Matrix transform = new android.graphics.Matrix();
            transform.setRotate(exif.getRotationDegrees());
            if (exif.isFlipped()) transform.postScale(-1, 1);
            Bitmap oriented = Bitmap.createBitmap(result, 0, 0, result.getWidth(),
                    result.getHeight(), transform, true);
            if (oriented != result) result.recycle();
            return oriented;
        }
        return result;
    }

    private static final class Photo {
        final byte[] data;
        final Bitmap preview;

        Photo(byte[] data, Bitmap preview) {
            this.data = data;
            this.preview = preview;
        }
    }

    private String customerPath() {
        return assistedUid == null ? "/kyc" : "/officer/kyc/customers/" + assistedUid;
    }

    private void request(String method, String path, JSONObject body,
                         java.util.function.Consumer<JSONObject> success) {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        long generation = session.bankGeneration();
        if (!session.bankCurrent(generation)) return;
        int ticket = selection;
        busy.setValue(true);
        error.setValue("");
        bank.call(method, path, body).addOnCompleteListener(task -> {
            if (ticket != selection || !session.bankCurrent(generation)) return;
            busy.setValue(false);
            if (task.isSuccessful()) success.accept(task.getResult());
            else report(task.getException());
        });
    }

    private void report(Exception failure) {
        error.setValue(failure instanceof ApiClient.Failure ? ((ApiClient.Failure) failure).code : "NETWORK");
    }

    private void clearPhotos() {
        capturedChallenge = null;
        poseFrames = null;
        photos[REFERENCE] = null;
        photos[SELFIE] = null;
        previews.setValue(new Bitmap[2]);
    }

    private void clearSelection() {
        selection++;
        renewalRequestId = null;
        renewalVersion = -1;
        renewalReason = null;
        assistedUid = null;
        discardCapture();
        clearPhotos();
        selected.setValue(null);
        reading.setValue(false);
        busy.setValue(false);
    }

    @Override
    protected void onCleared() {
        session.state().removeObserver(sessionObserver);
        clearSelection();
        io.shutdown();
    }
}
