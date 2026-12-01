package com.example.smartgymtracker;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.Calendar;
import java.util.List;

// 1 · Dashboard: start a workout, templates, devices (APP-1.3)
public class DashboardActivity extends BluetoothActivity {
    private String shownTemplates = null;   // templates drawn on screen (see templateKey)
    private Toast currentToast;
    private TextView greeting;
    private TextView motionChip;
    private TextView heartChip;
    private TextView startTitle;
    private TextView startSubtitle;
    private TextView weekCount;
    private TextView lastPr;
    private BottomSheetDialog sheet;
    private View view = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dashboard);

        bleHelp = BluetoothHelper.getInstance(getApplicationContext(), this, "DashboardActivity");

        greeting = findViewById(R.id.dash_greeting);
        motionChip = findViewById(R.id.motion_chip);
        heartChip = findViewById(R.id.heart_chip);
        startTitle = findViewById(R.id.start_title);
        startSubtitle = findViewById(R.id.start_subtitle);
        weekCount = findViewById(R.id.week_count);
        lastPr = findViewById(R.id.last_pr);

        findViewById(R.id.start_card).setOnClickListener(v -> startWorkout());
        findViewById(R.id.devices_button).setOnClickListener(v -> {
            sheet = new BottomSheetDialog(this);
            view = LayoutInflater.from(this).inflate(R.layout.sheet_devices, null);
            DeviceSheet.show(this, this::refresh, sheet, view, bleHelp);
        });
        findViewById(R.id.new_template_button).setOnClickListener(v -> {
            if (!WorkoutUi.tooFast()) {
                startActivity(new Intent(this, TemplateEditorActivity.class));
            }
        });

        // Phone copy first, then Firebase
        TemplateStore.load(this, this::addTemplateCards);
        loadProfile();

        if (checkBluetooth(2)) {
            if (!DeviceState.motionConnected) {
                DeviceState.connecting = true;
                bleHelp.connectToESP32(1);
            }
            if (!DeviceState.heartConnected) {
                DeviceState.connecting = true;
                bleHelp.connectToESP32(0);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        bleHelp.changeActivity(this, "DashboardActivity");
        NavBar.setup(this, R.id.nav_workout);
        refresh();

        // Coming back from the template editor: redraw the cards if something changed
        if (!templateKey().equals(shownTemplates)) {
            addTemplateCards();
        }

        // Load workouts from the database
        WorkoutHistory.loadWorkouts(() ->{
            refresh();
        });
    }

    private void refresh() {
        WorkoutUi.showDeviceChips(motionChip, heartChip);

        if (WorkoutSession.active) {
            startTitle.setText("Resume workout");
            startSubtitle.setText(WorkoutSession.name + " is still running");
        } else {
            startTitle.setText("Start a workout");
            startSubtitle.setText("Pick your exercises, then go");
        }

        int count = WorkoutHistory.countThisWeek();
        weekCount.setText(count == 1 ? "1 workout" : count + " workouts");

        lastPr.setText("—");
        for (PastWorkout workout : WorkoutHistory.workouts) {
            if (!workout.prText.isEmpty()) {
                lastPr.setText(Units.convertText(workout.prText));
                break;
            }
        }
    }

    private void startWorkout() {
        if (WorkoutUi.tooFast()) {
            return;
        }
        if (WorkoutSession.active) {
            startActivity(new Intent(this, WorkoutActivity.class));
        } else {
            // Pick the exercises first; the timer starts when the user taps Start
            Intent intent = new Intent(this, ChooseExerciseActivity.class);
            intent.putExtra(ChooseExerciseActivity.EXTRA_PLAN, true);
            startActivity(intent);
        }
    }

    // Short text that changes when any template changes
    private String templateKey() {
        StringBuilder key = new StringBuilder();
        for (Template t : TemplateStore.templates) {
            key.append(t.id).append(t.name).append(t.color).append(t.exercises).append(t.sets).append(';');
        }
        return key.toString();
    }

    // Template cards, 2 per row
    private void addTemplateCards() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        LinearLayout grid = findViewById(R.id.templates_grid);
        grid.removeAllViews();
        LinearLayout row = null;
        List<Template> templates = TemplateStore.templates;
        shownTemplates = templateKey();

        if (templates.isEmpty()) {
            // No template: a dashed card that opens the editor
            TextView create = new TextView(this);
            create.setText("+  Create your first template");
            create.setGravity(android.view.Gravity.CENTER);
            create.setTextColor(WorkoutUi.color(this, R.color.gym_text_secondary));
            create.setBackgroundResource(R.drawable.bg_dashed);
            create.setPadding(0, WorkoutUi.dp(this, 22), 0, WorkoutUi.dp(this, 22));
            create.setOnClickListener(v -> startActivity(new Intent(this, TemplateEditorActivity.class)));
            grid.addView(create);
            return;
        }

        for (int i = 0; i < templates.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                params.bottomMargin = WorkoutUi.dp(this, 12);
                row.setLayoutParams(params);
                grid.addView(row);
            } else {
                row.addView(new Space(this), WorkoutUi.dp(this, 12), 1);
            }

            Template template = templates.get(i);
            View card = LayoutInflater.from(this).inflate(R.layout.item_template_card, row, false);
            TextView name = card.findViewById(R.id.template_name);
            TextView muscles = card.findViewById(R.id.template_muscles);
            TextView count = card.findViewById(R.id.template_count);
            name.setText(template.name);
            muscles.setText(template.getMuscles());
            int exercises = template.exercises.size();
            count.setText(exercises + (exercises == 1 ? " exercise" : " exercises"));
            count.setTextColor(WorkoutUi.color(this, template.getColorRes()));
            WorkoutUi.tint(card.findViewById(R.id.template_color), template.getColorRes());
            card.setOnClickListener(v -> TemplateSheet.show(this, template));
            row.addView(card);
        }

        // Odd number of templates: keep the last card half width
        if (templates.size() % 2 == 1 && row != null) {
            row.addView(new Space(this), WorkoutUi.dp(this, 12), 1);
            View empty = new View(this);
            row.addView(empty, new LinearLayout.LayoutParams(0, 1, 1));
        }
        Effects.cascade(grid);
    }

    // Shows the first name, and opens the profile screen if it was never filled (APP-1.3)
    private void loadProfile() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String hello = hour < 12 ? "Good morning" : (hour < 18 ? "Good afternoon" : "Good evening");
        greeting.setText(hello);

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            return;
        }
        FirebaseFirestore.getInstance().collection("users").document(user.getUid()).get()
                .addOnSuccessListener(doc -> {
                    Units.useKg = "kg".equals(doc.getString("units"));
                    refresh();
                    String firstName = doc.getString("firstName");
                    if (firstName != null && !firstName.isEmpty()) {
                        greeting.setText(hello + ", " + firstName);
                    }
                    // Open the first-time profile page only once (not again when the page is rebuilt,
                    // e.g. after switching light/dark mode)
                    if (!Boolean.TRUE.equals(doc.getBoolean("profileDone"))
                            && !ProfileActivity.firstTimeOpen && !isFinishing() && !isDestroyed()) {
                        Intent intent = new Intent(this, ProfileActivity.class);
                        intent.putExtra(ProfileActivity.EXTRA_FIRST_TIME, true);
                        startActivity(intent);
                    }
                });
    }

    @Override
    public void showStatus(String text) {
        Log.i("DashboardActivity", "BLE status: " + text);
        if(currentToast != null)
            currentToast.cancel();

        currentToast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
        currentToast.show();
    }

    @Override
    public void showConnection(int deviceNum, boolean connected){
        super.showConnection(deviceNum, connected);
        if(view != null)
            DeviceSheet.updateStatus(view);
        if(motionChip!=null && heartChip!=null)
            WorkoutUi.showDeviceChips(motionChip, heartChip);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            DeviceState.connecting = false;
        }, 250);
    }
}
