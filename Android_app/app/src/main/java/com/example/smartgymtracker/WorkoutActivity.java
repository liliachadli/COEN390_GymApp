package com.example.smartgymtracker;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// 1.1 · Workout page: timer and the list of exercises (APP-1.7)
public class WorkoutActivity extends BluetoothActivity {
    private Toast currentToast;
    public static final String EXTRA_EXERCISE_INDEX = "exerciseIndex";
    public static final String EXTRA_SET_INDEX = "setIndex";
    private TextView nameText;
    private LinearLayout exerciseList;
    private WorkoutRepository workoutRepository;
    private boolean savingWorkout = false;
    private boolean listAnimated = false;
    private static boolean askedNotifications = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_workout);

        if (!WorkoutSession.active) {
            WorkoutSession.start("Workout");
        }

        bleHelp = BluetoothHelper.getInstance(getApplicationContext(), this, "WorkoutActivity");

        nameText = findViewById(R.id.workout_name);
        exerciseList = findViewById(R.id.exercise_list);
        nameText.setText(WorkoutSession.name);

        TextView date = findViewById(R.id.workout_date);
        date.setText(new SimpleDateFormat("EEEE, MMM d", Locale.ENGLISH).format(new Date(WorkoutSession.startTime)));

        // The timer counts from the moment the workout started
        Chronometer timer = findViewById(R.id.workout_timer);
        timer.setBase(WorkoutSession.startElapsed);
        timer.start();

        findViewById(R.id.back_button).setOnClickListener(v -> {
            if(savingWorkout) {
                Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
                return;
            }
            finish();

        });
        findViewById(R.id.edit_name_button).setOnClickListener(v -> editName());
        findViewById(R.id.finish_button).setOnClickListener(v -> askToFinish());
        findViewById(R.id.cancel_workout_button).setOnClickListener(v -> askToCancel());
        findViewById(R.id.add_exercise_button).setOnClickListener(v ->{
            if(savingWorkout) {
                Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!WorkoutUi.tooFast()) {
                startActivity(new Intent(this, ChooseExerciseActivity.class));
            }
        });
        workoutRepository = new WorkoutRepository();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if(savingWorkout) {
                    Toast.makeText(WorkoutActivity.this, "Workout is being saved", Toast.LENGTH_SHORT).show();
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
    }


    @Override
    protected void onResume() {
        super.onResume();
        bleHelp.changeActivity(this, "WorkoutActivity");
        if (WorkoutSession.active) {
            askNotificationPermission();
            WorkoutService.start(this);   // keeps tracking when the phone is locked
        }
        WorkoutUi.showDeviceChips(findViewById(R.id.motion_chip), findViewById(R.id.heart_chip));
        showExercises();
    }

    private void showExercises() {
        exerciseList.removeAllViews();
        findViewById(R.id.empty_text).setVisibility(
                WorkoutSession.exercises.isEmpty() ? View.VISIBLE : View.GONE);

        for (int i = 0; i < WorkoutSession.exercises.size(); i++) {
            ExerciseEntry exercise = WorkoutSession.exercises.get(i);
            View card = LayoutInflater.from(this).inflate(R.layout.item_workout_exercise, exerciseList, false);

            WorkoutUi.showEquipment(card.findViewById(R.id.equipment_tile),
                    (ImageView) card.findViewById(R.id.equipment_icon), exercise.equipment);
            ((TextView) card.findViewById(R.id.exercise_name)).setText(exercise.name);

            int weight = exercise.sets.isEmpty() ? 0 : exercise.sets.get(0).weight;
            String weightText = weight > 0 ? Units.format(weight) : "no weight yet";
            ((TextView) card.findViewById(R.id.exercise_info)).setText(exercise.equipment + " · " + weightText);

            // One small bar per set
            LinearLayout bars = card.findViewById(R.id.progress_bars);
            for (int s = 0; s < exercise.sets.size(); s++) {
                View bar = new View(this);
                bar.setBackgroundResource(R.drawable.bg_pill);
                WorkoutUi.tint(bar, exercise.sets.get(s).done ? R.color.gym_accent : R.color.gym_stroke);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
                if (s > 0) {
                    params.setMarginStart(WorkoutUi.dp(this, 6));
                }
                bars.addView(bar, params);
            }
            ((TextView) card.findViewById(R.id.progress_text)).setText(
                    exercise.getDoneCount() + " / " + exercise.sets.size() + " sets");

            // Only the exercise in progress has a lime button
            MaterialButton select = card.findViewById(R.id.select_button);
            boolean inProgress = exercise.getDoneCount() > 0 && exercise.getCurrentSetIndex() != -1;
            if (!inProgress) {
                select.setBackgroundTintList(ColorStateList.valueOf(
                        WorkoutUi.color(this, R.color.gym_surface_high)));
                select.setTextColor(WorkoutUi.color(this, R.color.gym_text));
            }
            int index = i;
            select.setOnClickListener(v -> openExercise(index));
            card.setOnClickListener(v -> openExercise(index));
            exerciseList.addView(card);
        }
        if (!listAnimated) {
            Effects.cascade(exerciseList);
            listAnimated = true;
        }
    }

    private void openExercise(int index) {
        if (WorkoutUi.tooFast()) {
            return;
        }
        if(savingWorkout) {
            Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(this, ExerciseDetailsActivity.class);
        intent.putExtra(EXTRA_EXERCISE_INDEX, index);
        startActivity(intent);
    }

    private void editName() {
        if(savingWorkout) {
            Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setText(WorkoutSession.name);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("Workout name")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    if(savingWorkout){
                        Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) {
                        WorkoutSession.name = name;
                        nameText.setText(name);
                        WorkoutStore.save();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askToFinish() {
        if (!hasFinishedSet()) {
            new AlertDialog.Builder(this)
                    .setTitle("No finished sets")
                    .setMessage("Finish at least one set, or cancel the workout.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Finish workout?")
                .setMessage("Sets that are not done will not be saved.")
                .setPositiveButton("Finish", (dialog, which) -> finishWorkout())
                .setNegativeButton("Keep going", null)
                .show();
    }

    private boolean hasFinishedSet() {
        for (ExerciseEntry exercise : WorkoutSession.exercises) {
            if (exercise.getDoneCount() > 0) {
                return true;
            }
        }
        return false;
    }

    private void askToCancel() {
        if(savingWorkout){
            Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Cancel this workout?")
                .setMessage("Nothing will be saved.")
                .setPositiveButton("Cancel workout", (dialog, which) -> {
                    if(savingWorkout){
                        Toast.makeText(this, "Workout is being saved", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    WorkoutSession.reset();
                    WorkoutService.stop(this);
                    finish();
                })
                .setNegativeButton("Keep going", null)
                .show();
    }

    // Saves the workout and opens its summary (APP-1.9)
    private void finishWorkout() {
        if(savingWorkout){
            return;
        }
        savingWorkout = true;
        PastWorkout workout = WorkoutHistory.saveCurrentWorkout();
        boolean[] done = {false};   // the save ends only once (success, failure or no internet)

        // No internet: Firestore keeps the workout on the phone and uploads it later,
        // but it never says "success". After 8 s we continue like it was saved.
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(() -> {
            if (!done[0]) {
                done[0] = true;
                Toast.makeText(WorkoutActivity.this, "No internet: the workout will upload when you are back online", Toast.LENGTH_LONG).show();
                closeWorkout(workout);
            }
        }, 8000);

        workoutRepository.saveWorkout(workout, new WorkoutRepository.saveWorkoutCallback() {

            @Override
            public void onSuccess() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                handler.removeCallbacksAndMessages(null);
                closeWorkout(workout);
            }
            @Override
            public void onFailure(Exception e) {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                handler.removeCallbacksAndMessages(null);
                Log.e("WorkoutActivity", "Failed to save workout", e);
                Toast.makeText(WorkoutActivity.this, "Failed to save workout", Toast.LENGTH_LONG).show();
                savingWorkout = false;
                WorkoutHistory.workouts.remove(workout);
            }
        });
    }

    private void closeWorkout(PastWorkout workout) {
        WorkoutSession.reset();
        WorkoutService.stop(WorkoutActivity.this);
        openWorkoutSummary(workout);
    }

    private void openWorkoutSummary(PastWorkout workout){
        Intent intent = new Intent(this, PastWorkoutActivity.class);
        int index = WorkoutHistory.workouts.indexOf(workout);
        if(index == -1){
            Toast.makeText(this, "Workout summary unavailable", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        intent.putExtra(PastWorkoutActivity.EXTRA_WORKOUT_INDEX, index);
        intent.putExtra(PastWorkoutActivity.EXTRA_CELEBRATE, true);
        startActivity(intent);
        finish();
    }

    // Android 13+: the "Workout in progress" notification needs permission (asked once)
    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedNotifications
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true;
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
    }

    @Override
    public void showConnection(int deviceNum, boolean connected){
        super.showConnection(deviceNum, connected);
        if(findViewById(R.id.motion_chip)!=null && findViewById(R.id.heart_chip)!=null)
            WorkoutUi.showDeviceChips(findViewById(R.id.motion_chip), findViewById(R.id.heart_chip));
    }

    @Override
    public void showStatus(String text) {
        Log.i("WorkoutActivity", "BLE status: " + text);
        if(currentToast != null)
            currentToast.cancel();
        currentToast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
        currentToast.show();
    }
}
