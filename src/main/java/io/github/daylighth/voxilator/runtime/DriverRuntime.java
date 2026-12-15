package io.github.daylighth.voxilator.runtime;

import io.github.daylighth.voxilator.circuit.CircuitInstances;
import java.io.IOException;
import java.nio.file.Path;

/** One runtime per server. Call from the server thread only. */
public final class DriverRuntime {
    public interface Host {
        DriverRuntime voxilator$runtime();
    }

    public static DriverRuntime of(Object server) {
        return ((Host) server).voxilator$runtime();
    }

    private final CircuitInstances instances = new CircuitInstances();

    public CircuitInstances editInstances() throws IOException {
        if (driver != null) throw new IOException("Run /voxilator driver stop before changing bindings");
        return instances;
    }

    private LocalDriver driver;
    private WorldClock cycle;
    private boolean allowTick = true;

    public void start(Path directory) throws IOException {
        if (driver != null) throw new IOException("Driver already started");
        driver = new LocalDriver(directory);
    }

    public void stop() {
        if (driver != null) {
            driver.close();
            driver = null;
        }
        // Do not change the decision midway through a multi-world cycle.
    }

    public void begin(long time) {
        cycle = driver == null ? null : driver.current();
        allowTick = cycle == null || cycle.begin(time, instances);
    }

    public boolean allowTick() {
        return allowTick;
    }

    public void end(long time) {
        if (cycle != null) cycle.end(time);
        cycle = null;
        allowTick = true;
    }
}
