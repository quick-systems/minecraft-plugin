package dev.xkotelek.quickshop.delivery;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class FakeHost implements DeliveryEngine.Host {
    final Deque<Runnable> main = new ArrayDeque<>();
    final Deque<Runnable> async = new ArrayDeque<>();
    final List<String> dispatched = Collections.synchronizedList(new ArrayList<String>());
    final List<String> announced = new ArrayList<>();
    final List<String> warnings = Collections.synchronizedList(new ArrayList<String>());
    final List<String> infos = new ArrayList<>();
    final List<String> debugs = Collections.synchronizedList(new ArrayList<String>());
    final Set<String> online = new HashSet<>();
    final Set<String> failing = new HashSet<>();
    final Map<String, String> feedbackFailures = new HashMap<>();
    final Set<String> throwing = new HashSet<>();
    final Set<String> crashing = new HashSet<>();
    // The server dies right after the command took effect, before the plugin could record it.
    final Set<String> crashingAfter = new HashSet<>();
    boolean enabled = true;
    Consumer<String> onAnnounce;

    @Override
    public synchronized void runMain(Runnable task) {
        if (!enabled) throw new IllegalStateException("plugin is disabled");
        main.add(task);
    }

    @Override
    public synchronized void runAsync(Runnable task) {
        if (!enabled) throw new IllegalStateException("plugin is disabled");
        async.add(task);
    }

    synchronized Runnable next(Deque<Runnable> queue) {
        return queue.poll();
    }

    int runMain() {
        int ran = 0;
        Runnable task;
        while ((task = next(main)) != null) {
            task.run();
            ran++;
        }
        return ran;
    }

    int runAsync() {
        int ran = 0;
        Runnable task;
        while ((task = next(async)) != null) {
            task.run();
            ran++;
        }
        return ran;
    }

    void drain() {
        while (runMain() + runAsync() > 0) {
        }
    }

    @Override
    public boolean isOnline(String nickname) {
        return online.contains(nickname);
    }

    @Override
    public String execute(String command) {
        String failure = feedbackFailures.get(command);
        if (failure == null) return DeliveryEngine.Host.super.execute(command);
        dispatched.add(command);
        return failure;
    }

    @Override
    public boolean dispatch(String command) {
        if (crashing.contains(command)) throw new Crash();
        if (throwing.contains(command)) throw new IllegalStateException("boom");
        dispatched.add(command);
        if (crashingAfter.contains(command)) throw new Crash();
        return !failing.contains(command);
    }

    @Override
    public void announce(String nickname, String item, boolean broadcast) {
        if (onAnnounce != null) onAnnounce.accept(nickname);
        announced.add(nickname + ":" + item);
    }

    @Override
    public void info(String message) {
        infos.add(message);
    }

    @Override
    public void warn(String message) {
        warnings.add(message);
    }

    @Override
    public void debug(String message) {
        debugs.add(message);
    }

    static final class Crash extends Error {
    }
}
