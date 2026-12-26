package io.github.osamudazai666.skipintro;

/** Run with assertions enabled. No Android device or network is needed. */
public final class PhoneChecks {
    public static void main(String[] args) {
        Lookup.Times times = new Lookup.Times();
        times.durationMs = 200000;
        assert times.targetAt(12000, 200000) == -1;

        times.introStartMs = 10000;
        times.introEndMs = 40000;
        times.outroStartMs = 160000;
        times.outroEndMs = 190000;
        assert times.targetAt(9999, 200000) == -1;
        assert times.targetAt(10000, 200000) == 40000;
        assert times.targetAt(39500, 200000) == -1;
        assert times.targetAt(170000, 200000) == 190000; // Leave the scene after the credits.
        assert times.targetAt(190001, 200000) == -1;
        assert times.targetAt(12000, 0) == -1;
        assert times.targetAt(12000, 204000) == -1;
        times.outroEndMs = 201000;
        assert times.targetAt(170000, 200000) == -1;
    }
}
