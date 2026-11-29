package com.example.monebank.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

public final class KycFragment extends Fragment {
    private FragmentKycBinding binding;
    private KycViewModel model;
    private boolean officer;
    private boolean ready;
    private int pendingCameraKind = KycViewModel.SELFIE;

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
        control(binding.backToQueue, officer && !queueMode, !busy);
        control(binding.assistedUid, queueMode, !busy);
        control(binding.assist, queueMode, !busy);
        control(binding.cases, queueMode, !busy);
        control(binding.pickReference, submitMode, !busy);
        control(binding.pickSelfie, submitMode, !busy);
        control(binding.captureReference, submitMode, !busy);
        control(binding.captureSelfie, submitMode, !busy);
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

    private static int errorMessage(String code) {
        switch (code) {
            case "CAMERA_DENIED": return R.string.kyc_camera_denied;
            case "CAMERA_UNAVAILABLE": return R.string.kyc_camera_unavailable;
            case "KYC_IMAGE_SIZE": return R.string.kyc_image_size;
            case "KYC_IMAGE_TYPE": return R.string.kyc_image_type;
            case "KYC_IMAGE_INVALID": return R.string.kyc_image_invalid;
            case "KYC_NO_FACE": return R.string.kyc_no_face;
            case "KYC_MULTIPLE_FACES": return R.string.kyc_multiple_faces;
            case "KYC_FACE_MISMATCH": return R.string.kyc_mismatch;
            case "KYC_MODEL_UNAVAILABLE": return R.string.kyc_model_unavailable;
            case "KYC_STORAGE_UNAVAILABLE": return R.string.kyc_storage_unavailable;
            case "KYC_PICKER_UNAVAILABLE": return R.string.kyc_picker_unavailable;
            case "KYC_VERSION_CONFLICT":
            case "KYC_ALREADY_SUBMITTED": return R.string.kyc_conflict;
            case "KYC_REASON_REQUIRED": return R.string.kyc_reason_required;
            case "KYC_CUSTOMER_NOT_FOUND": return R.string.kyc_customer_not_found;
            default: return R.string.kyc_retry;
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
