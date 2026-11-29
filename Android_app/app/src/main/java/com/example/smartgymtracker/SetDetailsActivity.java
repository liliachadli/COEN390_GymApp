package com.example.smartgymtracker;

import android.animation.ObjectAnimator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// 1.1.2 · Set details: live reps, ROM, TUT and heart rate during one set (APP-1.8)
public class SetDetailsActivity extends BluetoothActivity implements SensorListener {
    private Toast currentToast;
    private SetEntry set;
    private final List<RepData> reps = new ArrayList<>();
    private final List<Integer> bpms = new ArrayList<>();

    // Rest of the previous set, kept in case this set is cancelled
    private boolean restStopped = false;
    private long savedRestStart;
    private SetEntry savedRestSet;

    private TextView stateChip;
    private TextView repsCount;
    private TextView tutValue;
    private TextView romValue;
    private TextView finishHint;
    private TextView avgBpm;
    private TextView currentBpm;
    private LinearLayout repList;
    private ScrollView repScroll;
    private HeartRateGraphView graph;
    private MaterialButton finishButton;
    private int lastState = SET_WAITING;
    private final List<Float> romCm = new ArrayList<>();   // raw ROM of each rep from the tracker, same order as reps
    private static final float ROM_OUTLIER_FACTOR = 1.75f;   // a rep above median * 1.75 is an outlier
    private int lastGoodBPM = 0;
    private List<Integer> recoveryBPM = new ArrayList<>();

    // Animations
    private View heartIcon;
    private ObjectAnimator chipAnimator;
    private ObjectAnimator finishAnimator;
    private final Handler beatHandler = new Handler(Looper.getMainLooper());
    private int beatBpm = 0;
    private int motionConn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_set_details);

        bleHelp = BluetoothHelper.getInstance(getApplicationContext(), this, "SetDetailsActivity");

        int exerciseIndex = getIntent().getIntExtra(WorkoutActivity.EXTRA_EXERCISE_INDEX, 0);
        int setIndex = getIntent().getIntExtra(WorkoutActivity.EXTRA_SET_INDEX, 0);
        motionConn = getIntent().getIntExtra("ConnectedMotion", 0);
        // The workout can be gone (app restarted, workout cancelled): leave instead of crashing
        if (exerciseIndex < 0 || exerciseIndex >= WorkoutSession.exercises.size()
                || setIndex < 0 || setIndex >= WorkoutSession.exercises.get(exerciseIndex).sets.size()) {
            finish();
            return;
        }
        ExerciseEntry exercise = WorkoutSession.exercises.get(exerciseIndex);
        set = exercise.sets.get(setIndex);

        ((TextView) findViewById(R.id.set_title)).setText(exercise.name);
        ((TextView) findViewById(R.id.set_subtitle)).setText("Set " + (setIndex + 1) + " · " + Units.format(set.weight));

        stateChip = findViewById(R.id.state_chip);
        repsCount = findViewById(R.id.reps_count);
        tutValue = findViewById(R.id.tut_value);
        romValue = findViewById(R.id.rom_value);
        finishHint = findViewById(R.id.finish_hint);
        avgBpm = findViewById(R.id.avg_bpm);
        currentBpm = findViewById(R.id.current_bpm);
        repList = findViewById(R.id.rep_list);
        repScroll = findViewById(R.id.rep_scroll);
        graph = findViewById(R.id.hr_graph);
        finishButton = findViewById(R.id.finish_button);
        heartIcon = findViewById(R.id.heart_icon);

        finishButton.setEnabled(true);
        findViewById(R.id.cancel_button).setOnClickListener(v -> cancelSet());
        finishButton.setOnClickListener(v -> finishSet());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                cancelSet();
            }
        });

        showState(SET_WAITING);

        if(motionConn == 0){
            repScroll.setVisibility(View.GONE);
            LinearLayout repsBox = findViewById(R.id.reps_box);
            LinearLayout tutBox = findViewById(R.id.tut_box);
            LinearLayout romBox = findViewById(R.id.rom_box);
            repsBox.setVisibility(View.GONE);
            tutBox.setVisibility(View.GONE);
            romBox.setVisibility(View.GONE);
            finishHint.setVisibility(View.GONE);
            showState(SET_HR);
            WorkoutSession.stopRest();
        }
    }

    @Override
    protected void onResume(){
        super.onResume();
        bleHelp.changeActivity(this, "SetDetailsActivity");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        beatHandler.removeCallbacksAndMessages(null);
        if (chipAnimator != null) {
            chipAnimator.cancel();
        }
        if (finishAnimator != null) {
            finishAnimator.cancel();
        }
        if(DeviceState.heartConnected)
            bleHelp.turnOffNotifications(0);
        if(DeviceState.motionConnected)
            bleHelp.turnOffNotifications(1);
    }

    @Override
    public void onState(int state) {
        showState(state);

        if (state == SET_MOVING && !restStopped) {
            // The set started: stop the rest timer of the previous set
            savedRestStart = WorkoutSession.restStartElapsed;
            savedRestSet = WorkoutSession.restAfterSet;
            WorkoutSession.stopRest();
            restStopped = true;
        } else if (state==SET_MOVING){
            finishHint.setText("");
        } else if (state == SET_DONE) {
            recoveryBPM.clear();
            WorkoutSession.startRest(set);
            Effects.stop(finishAnimator, finishButton);
            finishAnimator = Effects.breathe(finishButton, 1.06f);   // "tap me"
            Effects.tick(finishButton);
            finishHint.setText("Set over. Tap Finish to save it.");
        } else if (state == SET_CANCELLED) {
            reps.clear();
            romCm.clear();
            repList.removeAllViews();
            updateStats();
            restoreRest();
            finishHint.setText("Not a real set. Start moving again when you are ready.");
        } else if (state == SET_WAITING) {
            finishHint.setText("");
        }
    }

    @Override
    public void onRep(RepData rep) {
        reps.add(rep);
        updateRomPercentages();
        // Redraw every row: the % of the earlier reps can change with each new rep
        repList.removeAllViews();
        for (int i = 0; i < reps.size(); i++) {
            WorkoutUi.addRepRow(repList, i + 1, reps.get(i), R.color.gym_violet);
        }
        Effects.slideIn(repList.getChildAt(repList.getChildCount() - 1));
        repScroll.post(() -> repScroll.fullScroll(ScrollView.FOCUS_DOWN));
        updateStats();
        Effects.bump(repsCount);
        Effects.tick(repsCount);
    }

    @Override
    public void onHeartRate(int bpm) {
        if(bpm>0 || bpms.isEmpty())
            bpms.add(bpm);
        graph.setValues(bpms);
        currentBpm.setText(bpm + " BPM");

        if(lastState == SET_DONE && bpm > 0)
            recoveryBPM.add(bpm);

        int total = 0;
        for (int value : bpms) {
            total += value;
        }
        avgBpm.setText("Avg " + (total / bpms.size()));

        // The little heart beats at the measured rate
        boolean wasBeating = beatBpm > 0;
        beatBpm = bpm;
        if (!wasBeating) {
            beatHandler.post(beat);
        }
    }

    private final Runnable beat = new Runnable() {
        @Override
        public void run() {
            if (beatBpm <= 0 || heartIcon == null) {
                return;
            }
            Effects.heartBeat(heartIcon);
            beatHandler.postDelayed(this, 60000L / Math.max(30, Math.min(220, beatBpm)));
        }
    };

    private void updateStats() {
        long tut = 0;
        int rom = 0;
        for (RepData rep : reps) {
            tut += rep.getTutMs();
            rom += rep.rom;
        }
        repsCount.setText(String.valueOf(reps.size()));
        tutValue.setText(WorkoutUi.formatTut(tut));
        romValue.setText(reps.isEmpty() ? "—" : (rom / reps.size()) + "%");
    }

    private void showState(int state) {
        Effects.stop(chipAnimator, stateChip);
        chipAnimator = null;
        if (state == SET_MOVING) {
            chipAnimator = Effects.breathe(stateChip, 1.08f);
        }
        switch (state) {
            case SET_MOVING:
                setChip("● MOVING", R.color.gym_accent, R.color.gym_accent_tint);
                break;
            case SET_DONE:
                setChip("● SET DONE", R.color.gym_cyan, R.color.gym_cyan_tint);
                break;
            case SET_CANCELLED:
                setChip("● CANCELLED", R.color.gym_coral, R.color.gym_coral_tint);
                break;
            case SET_HR:
                setChip("● MANUAL REPS", R.color.gym_amber, R.color.gym_amber_tint);
                break;
            default:
                setChip("● WAITING", R.color.gym_text_secondary, R.color.gym_surface_high);
        }
    }

    private void setChip(String text, int colorRes, int tintRes) {
        stateChip.setText(text);
        stateChip.setTextColor(WorkoutUi.color(this, colorRes));
        WorkoutUi.tint(stateChip, tintRes);
    }

    // Put the rest timer back like before this set
    private void restoreRest() {
        if (restStopped && savedRestSet != null) {
            savedRestSet.restSec = -1;
            WorkoutSession.restStartElapsed = savedRestStart;
            WorkoutSession.restAfterSet = savedRestSet;
        }
        restStopped = false;
    }

    private void finishSet() {
        if (reps.isEmpty() && motionConn == 1) {
            return;
        }
        if(motionConn == 1) {
            set.repList = new ArrayList<>(reps);
            set.reps = reps.size();
            if (!recoveryBPM.isEmpty())
                WorkoutSession.recoveryBPMs.addAll(recoveryBPM);
        } else if(motionConn == 0) {
            WorkoutSession.startRest(set);
        }

        set.bpmList = new ArrayList<>(bpms);
        set.done = true;
        finish();
    }

    private void cancelSet() {
        if (!reps.isEmpty() && !set.done) {
            // Don't lose the reps by tapping Back by mistake
            new AlertDialog.Builder(this)
                    .setTitle("Discard this set?")
                    .setMessage(reps.size() + (reps.size() == 1 ? " rep" : " reps") + " will not be saved.")
                    .setPositiveButton("Discard", (dialog, which) -> {
                        restoreRest();
                        finish();
                    })
                    .setNegativeButton("Keep going", null)
                    .show();
            return;
        }
        restoreRest();
        finish();
    }

    @Override
    public void onNotifiedHeartRate(byte[] value){
        ByteBuffer wrapped = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);
        if(value.length == 10 && value[1] == 0x02){
            int version = wrapped.get();
            int type = wrapped.get();
            int sequence = wrapped.getShort();
            int timeMs = wrapped.getInt();
            int bpm = wrapped.get() & 0xFF;   // unsigned, or anything over 127 BPM reads negative
            int quality = wrapped.get();
            if(quality == 0 && bpm!=0)
                bpm = lastGoodBPM;

            lastGoodBPM = bpm;
            onHeartRate(bpm);
        }
        else{
            Log.e("SetDetailsActivity", "Bluetooth Notification Error: unknown packet");
        }
    }
    @Override
    public void onNotifiedReps(byte[] value){
        ByteBuffer wrapped = ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);
        if(value.length == 9 && value[1] == 0x04){  // State Packet
            int version = wrapped.get();
            int type = wrapped.get();
            int sequence = wrapped.getShort();
            int timeMs = wrapped.getInt();
            int state = wrapped.get();
            if((state == TRACKER_IDLE || state == TRACKER_START) && lastState == SET_WAITING) {
                onState(SET_WAITING);
            }
            else if((state == TRACKER_IDLE || state == TRACKER_START) && lastState == SET_MOVING && !reps.isEmpty()){
                lastState = SET_DONE;
                onState(SET_DONE);
            }
            else if((state == TRACKER_IDLE || state == TRACKER_START) && lastState == SET_MOVING){
                lastState = SET_CANCELLED;
                onState(SET_CANCELLED);
            }
            else if (state == TRACKER_LIFT || state == TRACKER_LOWER) {
                lastState = SET_MOVING;
                onState(SET_MOVING);
            }
        }
        else if(value.length == 22 && value[1] == 0x03){    // Rep Packet
            int version = wrapped.get();
            int type = wrapped.get();
            int sequence = wrapped.getShort();
            int timeMs = wrapped.getInt();
            int repCount = wrapped.getShort() & 0xFFFF;
            int validRep = wrapped.get();
            int state = wrapped.get();
            float ROM = wrapped.getFloat();
            int liftMs = wrapped.getShort() & 0xFFFF;
            int lowerMs = wrapped.getShort() & 0xFFFF;
            romCm.add(ROM);
            onRep(new RepData(0, liftMs, lowerMs));   // onRep fills in the ROM %
        }
        else{
            Log.e("SetDetailsActivity", "Bluetooth Notification Error: unknown packet");
        }
    }

    // 100% = the biggest rep that is not above median * 1.75. A rep above that limit
    // (often the first one) shows 100% but is not used as the 100% reference.
    private void updateRomPercentages() {
        if (romCm.size() != reps.size()) {
            return;   // reps not from the tracker (FakeSensor) keep their own %
        }
        List<Float> sorted = new ArrayList<>(romCm);
        Collections.sort(sorted);
        int n = sorted.size();
        float median = n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
        float limit = median * ROM_OUTLIER_FACTOR;

        float reference = 0;
        for (float rom : romCm) {
            if (rom <= limit && rom > reference) {
                reference = rom;
            }
        }

        for (int i = 0; i < n; i++) {
            float rom = romCm.get(i);
            int percent;
            if (rom > limit) {
                percent = 100;
            } else {
                percent = reference > 0 ? (int) (100 * rom / reference) : 0;
            }
            reps.get(i).rom = Math.max(0, percent);
        }
    }

    @Override
    public void showStatus(String text){
        Log.i("SetDetailsActivity", "BLE status: " + text);
        if(currentToast != null)
            currentToast.cancel();
        currentToast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
        currentToast.show();
    }
}
