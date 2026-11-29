package com.example.monebank.ui;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.example.monebank.R;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import com.example.monebank.MainActivity;
import com.example.monebank.databinding.FragmentMapBinding;
import com.example.monebank.model.Branch;
import com.example.monebank.viewmodel.MapViewModel;
import org.json.JSONArray;
import org.json.JSONObject;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.LineLayer;
import static org.maplibre.android.style.layers.PropertyFactory.*;

public final class MapFragment extends Fragment {
    private FragmentMapBinding binding;
    private MapViewModel model;
    private MapLibreMap map;
    private Style style;
    private JSONObject pendingCameraRoute;
    private LocationManager locations;
    private LocationListener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int viewGeneration, fixGeneration;
    private Boolean precisePermission;
    private static boolean httpConfigured;
    private final ActivityResultLauncher<String[]> permission = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                if (binding != null && isResumed()) locate();
            });
    private final Runnable fixTimeout = () -> {
        cancelFix();
        if (binding != null) binding.tvLocation.setText("Chưa nhận được vị trí sau 15 giây. Kiểm tra GPS/mạng, rồi bấm Lấy vị trí.");
    };
    private final Runnable stale = new Runnable() {
        @Override public void run() {
            if (binding == null || !isResumed()) return;
            inspectLocation(); handler.postDelayed(this, 10000);
        }
    };
    private static synchronized void configureHttp() {
        if (httpConfigured) return;
        org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(tileClient());
        // MapLibre's persistent native resource cache reads Expires/Cache-Control and validators.
        httpConfigured = true;
    }
    private static okhttp3.OkHttpClient tileClient() {
        return new okhttp3.OkHttpClient.Builder()
                .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    okhttp3.Request request = chain.request();
                    if (!request.isHttps() || !"tile.openstreetmap.org".equals(request.url().host()))
                        throw new java.io.IOException("Unexpected tile resource");
                    return chain.proceed(request.newBuilder().header("User-Agent",
                            "MoneBank/1.0 (com.example.monebank; Android native map)").build());
                }).build();
    }
    @Override public View onCreateView(LayoutInflater inflater, ViewGroup parent, Bundle saved) {
        MapLibre.getInstance(requireContext()); configureHttp();
        binding = FragmentMapBinding.inflate(inflater.cloneInContext(MainActivity.screenContext(this)), parent, false);
        binding.mapView.onCreate(saved == null ? null : saved.getBundle("nativeMap"));
        return binding.getRoot();
    }
    @Override public void onViewCreated(View view, Bundle saved) {
        model = new ViewModelProvider(this).get(MapViewModel.class);
        locations = (LocationManager) requireContext().getSystemService(Context.LOCATION_SERVICE);
        int generation = ++viewGeneration;
        FragmentMapBinding current = binding;
        current.mapView.getMapAsync(ready -> {
            if (binding != current || generation != viewGeneration) return;
            map = ready; map.setPrefetchZoomDelta(0);
            if (saved == null) map.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(10.7315658, 106.699992), 12));
            String json = "{\"version\":8,\"sources\":{\"osm\":{\"type\":\"raster\",\"tiles\":[\"https://tile.openstreetmap.org/{z}/{x}/{y}.png\"],\"tileSize\":256,\"maxzoom\":19,\"attribution\":\"© OpenStreetMap contributors\"}},\"layers\":[{\"id\":\"osm\",\"type\":\"raster\",\"source\":\"osm\"}]}";
            map.setMaxZoomPreference(19);
            map.setStyle(new Style.Builder().fromJson(json), loaded -> {
                if (binding != current || generation != viewGeneration) return;
                style = loaded;
                style.addSource(new GeoJsonSource("branches", empty()));
                style.addSource(new GeoJsonSource("user", empty()));
                style.addSource(new GeoJsonSource("route", empty()));
                style.addLayer(new LineLayer("walking", "route").withProperties(lineColor("#2468D6"), lineWidth(5f)));
                style.addLayer(new CircleLayer("branches", "branches").withProperties(circleColor("#C22539"), circleRadius(8f), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2f)));
                style.addLayer(new CircleLayer("user", "user").withProperties(circleColor("#2468D6"), circleRadius(7f), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2f)));
                render();
            });
            map.addOnMapClickListener(point -> {
                if (binding == null || generation != viewGeneration) return false;
                java.util.List<org.maplibre.geojson.Feature> hits = map.queryRenderedFeatures(map.getProjection().toScreenLocation(point), "branches");
                if (!hits.isEmpty() && hits.get(0).hasProperty("name")) {
                    binding.tvStatus.setText(hits.get(0).getStringProperty("name") + " — xem tình trạng cổng trong danh sách."); return true;
                }
                return false;
            });
        });
        current.mapView.addOnDidFailLoadingMapListener(error -> {
            if (binding == current && generation == viewGeneration) current.tvStatus.setText("Không tải được nền bản đồ. Kiểm tra mạng; tuyến không thay thế dữ liệu nền.");
        });
        current.btnLocation.setOnClickListener(v -> {
            if (!hasPermission()) permission.launch(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
            else locate();
        });
        current.btnSettings.setOnClickListener(v -> {
            boolean fine = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (androidx.core.location.LocationManagerCompat.isLocationEnabled(locations) && !fine)
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", requireContext().getPackageName(), null)));
            else startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        });
        current.btnSearch.setOnClickListener(v -> { inspectLocation(); model.search(); });
        current.btnReload.setOnClickListener(v -> model.load(true));
        current.tvCredit.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.openstreetmap.org/copyright"))));
        model.branches.observe(getViewLifecycleOwner(), value -> render());
        model.location.observe(getViewLifecycleOwner(), value -> { describeLocation(); render(); });
        JSONObject restoredRoute = model.route.getValue();
        model.route.observe(getViewLifecycleOwner(), value -> {
            if (value != null && value != restoredRoute) pendingCameraRoute = value;
            if (value == null) pendingCameraRoute = null;
            render();
        });
        model.message.observe(getViewLifecycleOwner(), value -> current.tvStatus.setText(value));
        model.busy.observe(getViewLifecycleOwner(), value -> current.btnSearch.setEnabled(!value));
        model.load(false);
    }
    private boolean hasPermission() {
        return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private void inspectLocation() {
        boolean precise = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (precisePermission != null && precisePermission != precise && model.location.getValue() != null)
            model.invalidateLocation();
        precisePermission = precise;
        if (!hasPermission() || !androidx.core.location.LocationManagerCompat.isLocationEnabled(locations)) {
            if (model.location.getValue() != null) model.invalidateLocation();
        } else if (model.location.getValue() != null && !MapViewModel.fresh(model.location.getValue())) model.invalidateLocation();
        describeLocation();
    }
    private void describeLocation() {
        if (binding == null || model == null) return;
        Location fix = model.location.getValue();
        boolean precise = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        binding.tvLocation.setText(!hasPermission() ? "Chưa cấp quyền vị trí. Bấm Lấy vị trí; vẫn xem được các điểm chi nhánh."
                : !androidx.core.location.LocationManagerCompat.isLocationEnabled(locations) ? "Vị trí hệ thống đang tắt. Mở Cài đặt vị trí rồi lấy lại."
                : fix == null ? "Chưa có vị trí mới (hoặc đã cũ). Bấm Lấy vị trí."
                : (precise ? "Vị trí chính xác" : "Vị trí gần đúng") + " ±" + Math.round(fix.getAccuracy()) + " m"
                + (fix.isFromMockProvider() || "ranchu".equals(android.os.Build.HARDWARE)
                || "goldfish".equals(android.os.Build.HARDWARE) ? " · Vị trí giả lập" : "") + ". Không tự cập nhật tuyến.");
    }
    @SuppressWarnings("MissingPermission")
    private void locate() {
        cancelFix(); inspectLocation();
        if (!hasPermission() || !androidx.core.location.LocationManagerCompat.isLocationEnabled(locations)) return;
        model.invalidateLocation();
        boolean fine = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        String provider = fine && locations.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
        if (!locations.isProviderEnabled(provider)) { binding.tvLocation.setText("Dịch vụ vị trí đang tắt. Kiểm tra GPS và mạng."); return; }
        binding.tvLocation.setText("Đang lấy vị trí mới…");
        int generation = ++fixGeneration;
        listener = new LocationListener() {
            @Override public void onLocationChanged(Location fix) {
                if (binding == null || !isResumed() || generation != fixGeneration || !MapViewModel.fresh(fix)) return;
                if (!hasPermission() || !androidx.core.location.LocationManagerCompat.isLocationEnabled(locations)) {
                    cancelFix(); model.invalidateLocation(); return;
                }
                cancelFix(); model.setLocation(fix);
                if (map != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(fix.getLatitude(), fix.getLongitude()), 15));
            }
            @Override public void onProviderDisabled(String provider) { if (generation == fixGeneration) { cancelFix(); inspectLocation(); } }
        };
        try {
            locations.requestLocationUpdates(provider, 0, 0, listener, Looper.getMainLooper());
            handler.postDelayed(fixTimeout, 15000);
        } catch (SecurityException | IllegalArgumentException error) { cancelFix(); binding.tvLocation.setText("Không lấy được vị trí. Kiểm tra quyền và cài đặt vị trí."); }
    }
    private void cancelFix() {
        fixGeneration++; handler.removeCallbacks(fixTimeout);
        if (listener != null && locations != null) locations.removeUpdates(listener);
        listener = null;
    }
    private static String empty() { return "{\"type\":\"FeatureCollection\",\"features\":[]}"; }
    private static JSONObject point(double longitude, double latitude, String name) throws Exception {
        return new JSONObject().put("type", "Feature").put("properties", new JSONObject().put("name", name))
                .put("geometry", new JSONObject().put("type", "Point").put("coordinates", new JSONArray().put(longitude).put(latitude)));
    }
    private void render() {
        if (binding == null || model == null) return;
        try {
            JSONArray points = new JSONArray();
            binding.branchList.removeAllViews();
            JSONObject result = model.route.getValue();
            JSONArray routes = result == null ? new JSONArray() : result.optJSONArray("routes");
            for (Branch branch : model.branches.getValue()) {
                points.put(point(branch.longitude, branch.latitude, branch.name));
                TextView item = new TextView(binding.getRoot().getContext());
                item.setTextAppearance(R.style.Text_MoneBank_Body);
                int padding = getResources().getDimensionPixelSize(R.dimen.space_12);
                item.setPadding(padding, padding, padding, padding);
                item.setMinHeight(Math.round(48 * getResources().getDisplayMetrics().density));
                android.util.TypedValue highlight = new android.util.TypedValue();
                if (item.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, highlight, true))
                    item.setBackgroundResource(highlight.resourceId);
                item.setFocusable(true);
                String text = branch.name + (branch.entranceVerified ? "\nCổng đã xác minh" : "\nChưa xác minh cổng");
                if (routes != null) for (int i = 0; i < routes.length(); i++) {
                    JSONObject route = routes.getJSONObject(i);
                    if (branch.id.equals(route.optString("branchId"))) text += " · " + Math.round(route.optDouble("distanceMetres")) + " m / " + Math.round(route.optDouble("durationSeconds") / 60) + " phút";
                }
                item.setText(text);
                item.setOnClickListener(v -> {
                    if (map != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(branch.latitude, branch.longitude), 17));
                    binding.tvStatus.setText(branch.name + "\n" + branch.address + (branch.entranceVerified ? "" : "\nChưa xác minh cổng vào/quyền đi bộ thực tế."));
                });
                binding.branchList.addView(item);
            }
            if (style == null) return;
            ((GeoJsonSource) style.getSource("branches")).setGeoJson(new JSONObject().put("type", "FeatureCollection").put("features", points).toString());
            Location fix = model.location.getValue();
            ((GeoJsonSource) style.getSource("user")).setGeoJson(fix == null ? empty() : point(fix.getLongitude(), fix.getLatitude(), "Vị trí của bạn").toString());
            JSONObject first = routes == null || routes.length() == 0 ? null : routes.getJSONObject(0);
            ((GeoJsonSource) style.getSource("route")).setGeoJson(first == null ? empty() : new JSONObject().put("type", "Feature").put("properties", new JSONObject()).put("geometry", first.getJSONObject("geometry")).toString());
            if (pendingCameraRoute != null && first != null && binding.mapView.getWidth() > 0 && binding.mapView.getHeight() > 0) {
                JSONArray coordinates = first.getJSONObject("geometry").getJSONArray("coordinates");
                org.maplibre.android.geometry.LatLngBounds.Builder bounds = new org.maplibre.android.geometry.LatLngBounds.Builder();
                for (int i = 0; i < coordinates.length(); i++) {
                    JSONArray p = coordinates.getJSONArray(i);
                    bounds.include(new LatLng(p.getDouble(1), p.getDouble(0)));
                }
                org.maplibre.android.geometry.LatLngBounds routeBounds = bounds.build();
                JSONObject cameraRoute = pendingCameraRoute;
                int cameraGeneration = viewGeneration;
                binding.mapView.postOnAnimation(() -> {
                    if (binding == null || map == null || cameraGeneration != viewGeneration
                            || model.route.getValue() != cameraRoute) return;
                    binding.mapView.post(() -> {
                        if (binding == null || map == null || cameraGeneration != viewGeneration
                                || model.route.getValue() != cameraRoute) return;
                        map.moveCamera(CameraUpdateFactory.newLatLngBounds(routeBounds,
                                Math.round(24 * getResources().getDisplayMetrics().density)));
                    });
                });
                pendingCameraRoute = null;
            }
        } catch (Exception error) { binding.tvStatus.setText("Chưa hiển thị được dữ liệu bản đồ. Tải lại chi nhánh."); }
    }
    @Override public void onStart() { super.onStart(); binding.mapView.onStart(); }
    @Override public void onResume() { super.onResume(); binding.mapView.onResume(); inspectLocation(); handler.post(stale); }
    @Override public void onPause() { cancelFix(); handler.removeCallbacks(stale); binding.mapView.onPause(); super.onPause(); }
    @Override public void onStop() { binding.mapView.onStop(); super.onStop(); }
    @Override public void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); if (binding != null) { Bundle state = new Bundle(); binding.mapView.onSaveInstanceState(state); out.putBundle("nativeMap", state); } }
    @Override public void onLowMemory() { super.onLowMemory(); if (binding != null) binding.mapView.onLowMemory(); }
    @Override public void onDestroyView() {
        cancelFix(); handler.removeCallbacks(stale); viewGeneration++; style = null; map = null; pendingCameraRoute = null;
        binding.mapView.onDestroy(); binding = null; super.onDestroyView();
    }
}
