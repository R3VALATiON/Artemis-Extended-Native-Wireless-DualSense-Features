package com.limelight;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.widget.ImageButton;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.limelight.profiles.ProfilesAdapter;
import com.limelight.profiles.ProfilesManager;
import com.limelight.utils.UiHelper;

public class ProfilesActivity extends AppCompatActivity implements ProfilesManager.ProfileChangeListener {
    private ProfilesAdapter adapter;
    private RecyclerView recyclerView;
    private View emptyState;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_profiles);

        View backButton = findViewById(R.id.profilesBackButton);
        if (backButton != null) {
            backButton.setOnClickListener(v -> finish());
        }
        View header = findViewById(R.id.profilesHeader);
        if (header != null) {
            final int baseStart = header.getPaddingStart();
            final int baseTop = header.getPaddingTop();
            final int baseEnd = header.getPaddingEnd();
            final int baseBottom = header.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(header, (v, windowInsets) -> {
                Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPaddingRelative(
                        baseStart + bars.left,
                        baseTop + bars.top,
                        baseEnd + bars.right,
                        baseBottom);
                return windowInsets;
            });
            ViewCompat.requestApplyInsets(header);
        }

        // Setup RecyclerView
        recyclerView = findViewById(R.id.profilesRecyclerView);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));

        adapter = new ProfilesAdapter(this);
        recyclerView.setAdapter(adapter);

        // Setup empty state
        emptyState = findViewById(R.id.emptyState);

        // Setup FloatingActionButton
        FloatingActionButton fab = findViewById(R.id.addProfileFab);
        fab.setOnClickListener(v -> {
            Intent intent = new Intent(this, EditProfileActivity.class);
            startActivity(intent);
        });

        // Register for profile changes
        ProfilesManager.getInstance().addListener(this);

        updateUI();

        UiHelper.notifyNewRootView(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ProfilesManager.getInstance().removeListener(this);
    }

    @Override
    public void onProfilesChanged() {
        runOnUiThread(this::updateUI);
    }

    private void updateUI() {
        int profileCount = ProfilesManager.getInstance().getProfiles().size();
        if (profileCount == 0) {
            recyclerView.setVisibility(View.GONE);
            emptyState.setVisibility(View.VISIBLE);
        } else {
            recyclerView.setVisibility(View.VISIBLE);
            emptyState.setVisibility(View.GONE);
        }
        adapter.notifyDataSetChanged();
    }
}
