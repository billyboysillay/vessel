package com.example.vessel;

import java.util.*;

/** Per-player server-side state for the Vessel moveset. */
public class VesselState {
    public boolean active, awakened;
    public long awakenEnd, iframeUntil, projIframeUntil, manjiUntil, fistWindupUntil, chainExpire;
    public float meter;
    public int chain;
    public String currentMove;
    public final Map<String, Long> cd = new HashMap<>();
    public final Set<String> used = new HashSet<>();

    private final List<Task> tasks = new ArrayList<>();

    private record Task(long at, String tag, Runnable run) {}

    public void after(int delay, String tag, Runnable r) {
        tasks.add(new Task(VesselMod.tick + Math.max(0, delay), tag, r));
    }

    public void cancel(String tag) { tasks.removeIf(t -> t.tag.equals(tag)); }

    public void cancelAll() { tasks.clear(); }

    public void run(long now) {
        List<Task> due = new ArrayList<>();
        for (Task t : tasks) if (t.at <= now) due.add(t);
        tasks.removeAll(due);
        for (Task t : due) t.run.run();
    }

    /** Clears everything transient (used on death / toggle off). */
    public void resetTransient() {
        tasks.clear();
        awakened = false;
        awakenEnd = iframeUntil = projIframeUntil = manjiUntil = fistWindupUntil = chainExpire = 0;
        chain = 0;
        currentMove = null;
        used.clear();
    }
}
