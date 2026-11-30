package com.example.monebank.ui;

import android.Manifest;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.ViewPort;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.monebank.MainActivity;
import com.example.monebank.R;
import com.example.monebank.adapter.AccountAdapter;
import com.example.monebank.databinding.FragmentKycBinding;
import com.example.monebank.model.KycCase;
import com.example.monebank.repository.AuthRepository;
import com.example.monebank.viewmodel.KycViewModel;
import com.google.android.material.button.MaterialButton;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class KycFragment extends Fragment {
    private FragmentKycBinding binding;
    private KycViewModel model;
    private boolean officer;
    private boolean ready;
    private int pendingCameraKind = KycViewModel.SELFIE;
    private LivenessCamera livenessCamera;
    private int cameraGeneration;

    private final ActivityResultLauncher<String[]> picker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            uri -> model.picked(requireContext().getContentResolver(), uri));
    private final ActivityResultLauncher<Uri> camera = registerForActivityResult(
            new ActivityResultContracts.TakePicture(), success -> model.captured(success));
    private final ActivityResultLauncher<String> permission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), allowed -> {
                if (allowed) launchCamera(pendingCameraKind);
                else model.error.setValue("CAMERA_DENIED");
            });

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        model = new ViewModelProvider(this).get(KycViewModel.class);
        if (state != null) pendingCameraKind = state.getInt("cameraKind", KycViewModel.SELFIE);
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        outState.putInt("cameraKind", pendingCameraKind);
        super.onSaveInstanceState(outState);
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle state) {
        binding = FragmentKycBinding.inflate(MainActivity.screenInflater(this, inflater), container, false);
        binding.getRoot().setVisibility(View.GONE);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(View view, Bundle state) {
        binding.refresh.setOnClickListener(v -> model.refresh(officer));
        binding.renewKyc.setOnClickListener(v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                binding.getRoot().getContext())
                .setTitle(R.string.kyc_renew)
                .setMessage(R.string.kyc_renew_explanation)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.kyc_renew, (dialog, which) ->
                        model.renew(getString(R.string.kyc_renew_reason)))
                .show());
        binding.backToQueue.setOnClickListener(v -> {
            binding.reason.setText("");
            model.showQueue();
        });
        binding.assist.setOnClickListener(v -> model.assist(binding.assistedUid.getText().toString().trim()));
        binding.pickReference.setOnClickListener(v -> pick(KycViewModel.REFERENCE));
        binding.pickSelfie.setOnClickListener(v -> pick(KycViewModel.SELFIE));
        binding.captureReference.setOnClickListener(v -> capture(KycViewModel.REFERENCE));
        binding.captureSelfie.setOnClickListener(v -> capture(KycViewModel.SELFIE));
        binding.submit.setOnClickListener(v -> model.submit());
        binding.viewEvidence.setOnClickListener(v -> model.loadEvidence(model.selected.getValue()));
        binding.approve.setOnClickListener(v -> review("APPROVED"));
        binding.reject.setOnClickListener(v -> review("REJECTED"));
        model.queue.observe(getViewLifecycleOwner(), this::renderQueue);
        model.selected.observe(getViewLifecycleOwner(), data -> render());
        model.busy.observe(getViewLifecycleOwner(), busy -> render());
        model.reading.observe(getViewLifecycleOwner(), reading -> render());
        model.error.observe(getViewLifecycleOwner(), error -> render());
        model.previews.observe(getViewLifecycleOwner(), previews -> render());
        AuthRepository.getInstance().state().observe(getViewLifecycleOwner(), session -> {
            ready = session.phase == AuthRepository.Phase.READY;
            officer = ready && "OFFICER".equals(session.profile.role);
            if (!ready) closeLiveness();
            render();
            if (ready && model.selected.getValue() == null) model.refresh(officer);
        });
    }

    private void pick(int kind) {
        model.preparePicker(kind);
        try {
            picker.launch(new String[] { "image/jpeg", "image/png" });
        } catch (ActivityNotFoundException failure) {
            model.error.setValue("KYC_PICKER_UNAVAILABLE");
        }
    }

    private void capture(int kind) {
        pendingCameraKind = kind;
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED) launchCamera(kind);
        else permission.launch(Manifest.permission.CAMERA);
    }

    private void launchCamera(int kind) {
        KycCase current = model.selected.getValue();
        if (kind == KycViewModel.SELFIE && current != null && current.livenessRequired) {
            final int generation = ++cameraGeneration;
            model.startLiveness(challenge -> {
                if (binding != null && ready && generation == cameraGeneration
                        && getViewLifecycleOwner().getLifecycle().getCurrentState()
                        .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    livenessCamera = new LivenessCamera(challenge);
                    livenessCamera.open();
                }
            });
            return;
        }
        try {
            File file = model.prepareCapture(requireContext().getCacheDir(), kind);
            Uri uri = FileProvider.getUriForFile(requireContext(), requireContext().getPackageName() + ".kyc", file);
            camera.launch(uri);
        } catch (IOException | IllegalArgumentException | SecurityException | ActivityNotFoundException failure) {
            model.discardCapture();
            model.error.setValue("CAMERA_UNAVAILABLE");
        }
    }

    private void review(String decision) {
        model.review(decision, binding.reason.getText().toString().trim());
    }

    private void renderQueue(JSONArray cases) {
        binding.cases.removeAllViews();
        if (cases != null) for (int index = 0; index < cases.length(); index++) {
            JSONObject item = cases.optJSONObject(index);
            if (item == null) continue;
            MaterialButton button = new MaterialButton(binding.getRoot().getContext());
            button.setAllCaps(false);
            button.setText(getString(R.string.kyc_queue_item, item.optString("displayName"), item.optString("caseId")));
            button.setOnClickListener(v -> {
                if (!Boolean.TRUE.equals(model.busy.getValue())) {
                    binding.reason.setText("");
                    model.select(item);
                }
            });
            binding.cases.addView(button);
        }
        render();
    }

    private void render() {
        binding.getRoot().setVisibility(ready ? View.VISIBLE : View.GONE);
        if (!ready) return;
        KycCase current = model.selected.getValue();
        boolean queueMode = officer && !model.isAssisting() && current == null;
        boolean busy = Boolean.TRUE.equals(model.busy.getValue()) ||
                Boolean.TRUE.equals(model.reading.getValue());
        boolean submitMode = current != null && current.canSubmit();
        boolean reviewMode = officer && !model.isAssisting() && current != null &&
                "PENDING_REVIEW".equals(current.status);
        Bitmap[] photos = model.previews.getValue();

        binding.status.setTextAppearance(R.style.Text_MoneBank_Body);
        binding.status.setText(queueMode ? getString(R.string.kyc_queue) : "");
        if (current != null) AccountAdapter.bindStatus(binding.status, current.status);
        boolean hasCase = current != null && !current.id.isEmpty();
        String message = "";
        if (busy) message = getString(R.string.bank_loading);
        else if (model.error.getValue() != null && !model.error.getValue().isEmpty())
            message = getString(errorMessage(model.error.getValue()));
        else if (submitMode) message = getString(R.string.kyc_demo_hint);
        else if (hasCase) message = getString(R.string.kyc_case_info, current.name,
                "MATCH".equals(current.match) ? getString(R.string.kyc_match) : "",
                current.reason);
        else if (queueMode && model.queue.getValue() != null && model.queue.getValue().length() == 0)
            message = getString(R.string.kyc_queue_empty);
        binding.message.setText(message);

        control(binding.refresh, true, !busy);
        control(binding.renewKyc, !officer && current != null && "APPROVED".equals(current.status), !busy);
        control(binding.backToQueue, officer && !queueMode, !busy);
        control(binding.assistedUid, queueMode, !busy);
        control(binding.assist, queueMode, !busy);
        control(binding.cases, queueMode, !busy);
        control(binding.pickReference, submitMode, !busy);
        boolean guided = submitMode && current.livenessRequired;
        control(binding.pickSelfie, submitMode && !guided, !busy);
        control(binding.captureReference, submitMode, !busy);
        control(binding.captureSelfie, submitMode, !busy);
        binding.captureSelfie.setText(guided ? R.string.kyc_liveness_start : R.string.kyc_capture_selfie);
        control(binding.submit, submitMode, !busy && model.canUpload());
        control(binding.viewEvidence, hasCase && !submitMode, !busy);
        control(binding.reason, reviewMode, !busy);
        boolean bothVisible = photos[0] != null && photos[1] != null;
        control(binding.approve, reviewMode, !busy && bothVisible);
        control(binding.reject, reviewMode, !busy && bothVisible);
        binding.reference.setImageBitmap(photos[0]);
        binding.selfie.setImageBitmap(photos[1]);
        control(binding.referenceTitle, submitMode || photos[0] != null, true);
        control(binding.selfieTitle, submitMode || photos[1] != null, true);
        control(binding.reference, photos[0] != null, true);
        control(binding.selfie, photos[1] != null, true);
    }

    private static void control(View view, boolean visible, boolean enabled) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
        view.setEnabled(enabled);
    }

    static int errorMessage(String code) {
        switch (code) {
            case "CAMERA_DENIED": return R.string.kyc_camera_denied;
            case "CAMERA_UNAVAILABLE": return R.string.kyc_camera_unavailable;
            case "KYC_IMAGE_SIZE": return R.string.kyc_image_size;
            case "KYC_IMAGE_TYPE": return R.string.kyc_image_type;
            case "KYC_IMAGE_INVALID": return R.string.kyc_image_invalid;
            case "KYC_NO_FACE": return R.string.kyc_no_face;
            case "KYC_REFERENCE_NO_FACE": return R.string.kyc_reference_no_face;
            case "KYC_SELFIE_NO_FACE": return R.string.kyc_selfie_no_face;
            case "KYC_MULTIPLE_FACES": return R.string.kyc_multiple_faces;
            case "KYC_FACE_MISMATCH": return R.string.kyc_mismatch;
            case "KYC_MODEL_UNAVAILABLE": return R.string.kyc_model_unavailable;
            case "KYC_STORAGE_UNAVAILABLE": return R.string.kyc_storage_unavailable;
            case "RECENT_LOGIN_REQUIRED": return R.string.kyc_renew_recent_login;
            case "KYC_RENEWAL_NOT_ALLOWED": return R.string.kyc_conflict;
            case "KYC_PICKER_UNAVAILABLE": return R.string.kyc_picker_unavailable;
            case "KYC_VERSION_CONFLICT":
            case "KYC_ALREADY_SUBMITTED": return R.string.kyc_conflict;
            case "KYC_REASON_REQUIRED": return R.string.kyc_reason_required;
            case "KYC_CUSTOMER_NOT_FOUND": return R.string.kyc_customer_not_found;
            case "KYC_LIVENESS_REFERENCE_FIRST": return R.string.kyc_liveness_reference_first;
            case "KYC_LIVENESS_REQUIRED":
            case "KYC_LIVENESS_SEQUENCE": return R.string.kyc_liveness_retry;
            case "KYC_LIVENESS_EXPIRED": return R.string.kyc_liveness_expired;
            case "KYC_LIVENESS_DISABLED":
            case "KYC_LIVENESS_UNAVAILABLE": return R.string.kyc_liveness_unavailable;
            default: return R.string.kyc_retry;
        }
    }

    @Override
    public void onPause() {
        closeLiveness();
        super.onPause();
    }

    private void closeLiveness() {
        cameraGeneration++;
        if (livenessCamera != null) livenessCamera.dialog.dismiss();
    }

    static final class LivenessGuide extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mask = new Path();
        private final RectF oval = new RectF();
        private final float density = getResources().getDisplayMetrics().density;
        private final DashPathEffect dashes = new DashPathEffect(new float[] {6 * density, 5 * density}, 0);

        LivenessGuide(android.content.Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private static float ovalHeight(float width, float height) {
            return Math.min(height * .85f, width * .8f * 1.36f);
        }

        static boolean containsFaceCenter(int width, int height, float x, float y) {
            float radiusY = ovalHeight(width, height) / 2;
            float radiusX = radiusY / 1.36f;
            float relativeX = (x - width / 2f) / radiusX;
            float relativeY = (y - height / 2f) / radiusY;
            return relativeX * relativeX + relativeY * relativeY <= .75f * .75f;
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            float ovalHeight = ovalHeight(width, height);
            float ovalWidth = ovalHeight / 1.36f;
            oval.set((width - ovalWidth) / 2, (height - ovalHeight) / 2,
                    (width + ovalWidth) / 2, (height + ovalHeight) / 2);
            mask.reset();
            mask.setFillType(Path.FillType.EVEN_ODD);
            mask.addRect(0, 0, width, height, Path.Direction.CW);
            mask.addOval(oval, Path.Direction.CW);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            paint.setPathEffect(null);
            canvas.drawPath(mask, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * density);
            paint.setColor(0xff274862);
            paint.setPathEffect(dashes);
            canvas.drawOval(oval, paint);
        }
    }

    private final class LivenessCamera {
        private final KycViewModel.Challenge challenge;
        private final Dialog dialog = new Dialog(requireContext());
        private final Handler main = new Handler(Looper.getMainLooper());
        private final ExecutorService analyzer = Executors.newSingleThreadExecutor();
        private final FaceDetector detector = FaceDetection.getClient(new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .enableTracking().build());
        private final byte[][] frames = new byte[4][];
        private final String[] directions;
        private final TextView hint = new TextView(requireContext());
        private final PreviewView surface = new PreviewView(requireContext());
        private final Runnable expire = () -> fail("KYC_LIVENESS_EXPIRED");
        private ProcessCameraProvider provider;
        private Preview preview;
        private ImageAnalysis analysis;
        private volatile boolean closed;
        private int step;
        private Integer trackingId;
        private long stableSince = -1;
        private float initialPitch, initialYaw;
        private float centerPitch, centerYaw;
        private float samplePitch, sampleYaw;

        LivenessCamera(KycViewModel.Challenge challenge) {
            this.challenge = challenge;
            directions = new String[] {"CENTER", challenge.first, "CENTER", challenge.second, "CENTER"};
        }

        void open() {
            android.content.Context context = requireContext();
            LinearLayout content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setBackgroundColor(Color.WHITE);
            content.setPadding(dp(16), dp(16), dp(16), dp(16));
            hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            hint.setTextAppearance(R.style.Text_MoneBank_Body);
            hint.setTextColor(0xff173348);
            hint.setMinLines(2);
            content.addView(hint, new LinearLayout.LayoutParams(-1, -2));
            showStep(0, R.string.kyc_liveness_center);

            FrameLayout frame = new FrameLayout(context);
            surface.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
            frame.addView(surface, new FrameLayout.LayoutParams(-1, -1));
            frame.addView(new LivenessGuide(context), new FrameLayout.LayoutParams(-1, -1));
            int height = Math.min(340, context.getResources().getConfiguration().screenHeightDp / 2);
            content.addView(frame, new LinearLayout.LayoutParams(-1, dp(height)));

            MaterialButton cancel = new MaterialButton(context);
            cancel.setText(android.R.string.cancel);
            cancel.setOnClickListener(view -> dialog.dismiss());
            content.addView(cancel, new LinearLayout.LayoutParams(-1, -2));
            dialog.setContentView(content);
            dialog.setOnDismissListener(ignored -> release());
            dialog.show();
            dialog.getWindow().setLayout(-1, -2);
            WindowManager.LayoutParams window = dialog.getWindow().getAttributes();
            window.screenBrightness = 0.85f;
            dialog.getWindow().setAttributes(window);
            main.postDelayed(expire, Math.max(0, challenge.deadline - SystemClock.elapsedRealtime()));
            var future = ProcessCameraProvider.getInstance(context);
            future.addListener(() -> {
                if (closed || livenessCamera != this || binding == null) return;
                try {
                    provider = future.get();
                    if (surface.getViewPort() != null) {
                        bindCamera();
                    } else {
                        surface.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                            @Override
                            public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                                if (surface.getViewPort() == null) return;
                                surface.removeOnLayoutChangeListener(this);
                                bindCamera();
                            }
                        });
                    }
                } catch (Exception failure) {
                    fail("CAMERA_UNAVAILABLE");
                }
            }, ContextCompat.getMainExecutor(context));
        }

        private void bindCamera() {
            if (closed || livenessCamera != this || binding == null) return;
            ViewPort viewPort = surface.getViewPort();
            if (viewPort == null) return;
            try {
                int rotation = surface.getDisplay().getRotation();
                preview = new Preview.Builder().setTargetRotation(rotation).build();
                preview.setSurfaceProvider(surface.getSurfaceProvider());
                analysis = new ImageAnalysis.Builder().setTargetRotation(rotation)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();
                analysis.setAnalyzer(analyzer, this::analyze);
                UseCaseGroup camera = new UseCaseGroup.Builder().setViewPort(viewPort)
                        .addUseCase(preview).addUseCase(analysis).build();
                provider.bindToLifecycle(getViewLifecycleOwner(), CameraSelector.DEFAULT_FRONT_CAMERA, camera);
            } catch (RuntimeException failure) {
                fail("CAMERA_UNAVAILABLE");
            }
        }

        private int dp(int value) {
            return Math.round(value * hint.getResources().getDisplayMetrics().density);
        }

        private void showStep(int index, int message) {
            if (closed || livenessCamera != this) return;
            String text = getString(R.string.kyc_liveness_progress, index + 1, getString(message));
            if (!text.contentEquals(hint.getText())) hint.setText(text);
        }

        private int nextInstruction(String direction) {
            switch (direction) {
                case "LEFT": return R.string.kyc_liveness_left;
                case "RIGHT": return R.string.kyc_liveness_right;
                case "UP": return R.string.kyc_liveness_up;
                case "DOWN": return R.string.kyc_liveness_down;
                default: return R.string.kyc_liveness_center;
            }
        }

        private void analyze(ImageProxy proxy) {
            Bitmap upright = null;
            boolean handedToMain = false;
            try {
                if (closed || step == directions.length) return;
                Bitmap pixels = proxy.toBitmap();
                try {
                    android.graphics.Rect crop = proxy.getCropRect();
                    Matrix rotation = new Matrix();
                    rotation.setRotate(proxy.getImageInfo().getRotationDegrees());
                    float scale = Math.min(1f, 720f / Math.max(crop.width(), crop.height()));
                    rotation.postScale(scale, scale);
                    upright = Bitmap.createBitmap(pixels, crop.left, crop.top, crop.width(), crop.height(),
                            rotation, true);
                } finally {
                    if (pixels != upright) pixels.recycle();
                }
                List<Face> faces = Tasks.await(detector.process(InputImage.fromBitmap(upright, 0)),
                        2, TimeUnit.SECONDS);
                if (closed) return;
                int instruction = instruction(upright, faces);
                if (instruction != 0) {
                    stableSince = -1;
                    final int current = step;
                    main.post(() -> showStep(current, instruction));
                    return;
                }
                long stamp = SystemClock.elapsedRealtime();
                if (stableSince < 0) stableSince = stamp;
                if (stamp - stableSince < 300) return;
                byte[] encoded = encodeFrame(upright);
                stableSince = -1;
                if ("CENTER".equals(directions[step])) {
                    if (step == 0) {
                        initialPitch = samplePitch;
                        initialYaw = sampleYaw;
                    }
                    centerPitch = samplePitch;
                    centerYaw = sampleYaw;
                }
                if (step < frames.length) {
                    frames[step++] = encoded;
                    final int current = step;
                    main.post(() -> showStep(current, nextInstruction(directions[current])));
                } else {
                    step++;
                    Bitmap selfie = upright;
                    handedToMain = true;
                    main.post(() -> {
                        if (closed || livenessCamera != this) {
                            selfie.recycle();
                            return;
                        }
                        model.completeLiveness(challenge, frames, encoded, selfie);
                        dialog.dismiss();
                    });
                }
            } catch (Exception failure) {
                main.post(() -> fail("KYC_LIVENESS_UNAVAILABLE"));
            } finally {
                if (upright != null && !handedToMain) upright.recycle();
                proxy.close();
            }
        }

        private int instruction(Bitmap frame, List<Face> faces) {
            if (faces.size() != 1) return R.string.kyc_liveness_one_face;
            Face face = faces.get(0);
            android.graphics.Rect bounds = face.getBoundingBox();
            if (!LivenessGuide.containsFaceCenter(frame.getWidth(), frame.getHeight(),
                    bounds.exactCenterX(), bounds.exactCenterY())) return R.string.kyc_liveness_align;
            float distance = Math.max((float) bounds.width() / frame.getWidth(),
                    (float) bounds.height() / frame.getHeight());
            if (distance < .20f) return R.string.kyc_liveness_closer;
            if (distance > .92f || bounds.left < 0 || bounds.top < 0
                    || bounds.right > frame.getWidth() || bounds.bottom > frame.getHeight()) {
                return R.string.kyc_liveness_farther;
            }
            int sample = frame.getPixel(bounds.centerX(), bounds.centerY());
            if ((Color.red(sample) + Color.green(sample) + Color.blue(sample)) / 3 < 38)
                return R.string.kyc_liveness_light;
            Integer track = face.getTrackingId();
            if (trackingId != null && track != null && !trackingId.equals(track)) {
                step = 0;
                java.util.Arrays.fill(frames, null);
                trackingId = track;
                return R.string.kyc_liveness_center;
            }
            if (track != null) trackingId = track;
            samplePitch = face.getHeadEulerAngleX();
            // The unmirrored image's right is the subject's left.
            sampleYaw = -face.getHeadEulerAngleY();
            float pitch = samplePitch - centerPitch;
            float yaw = sampleYaw - centerYaw;
            String direction = directions[step];
            boolean matches;
            switch (direction) {
                case "LEFT": matches = turn(-yaw, pitch); break;
                case "RIGHT": matches = turn(yaw, pitch); break;
                case "UP": matches = turn(pitch, yaw); break;
                case "DOWN": matches = turn(-pitch, yaw); break;
                default:
                    if (step == 0) {
                        matches = Math.abs(samplePitch) <= 12 && Math.abs(sampleYaw) <= 12;
                    } else {
                        matches = Math.abs(samplePitch - initialPitch) <= 10
                                && Math.abs(sampleYaw - initialYaw) <= 10;
                    }
            }
            return matches ? 0 : nextInstruction(direction);
        }

        private boolean turn(float angle, float crossAxis) {
            return angle >= 18 && angle <= 45 && Math.abs(crossAxis) <= 15;
        }

        private byte[] encodeFrame(Bitmap frame) throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            for (int quality = 82; quality >= 52; quality -= 15) {
                output.reset();
                if (frame.compress(Bitmap.CompressFormat.JPEG, quality, output)
                        && output.size() <= 256 * 1024) return output.toByteArray();
            }
            throw new IOException("Could not encode pose frame");
        }

        private void fail(String code) {
            if (closed || livenessCamera != this) return;
            model.error.setValue(code);
            dialog.dismiss();
        }

        private void release() {
            if (closed) return;
            closed = true;
            if (livenessCamera == this) livenessCamera = null;
            main.removeCallbacksAndMessages(null);
            if (analysis != null) analysis.clearAnalyzer();
            if (provider != null && preview != null && analysis != null) provider.unbind(preview, analysis);
            analyzer.execute(detector::close);
            analyzer.shutdown();
        }
    }

    @Override
    public void onDestroyView() {
        closeLiveness();
        super.onDestroyView();
        binding = null;
    }
}
