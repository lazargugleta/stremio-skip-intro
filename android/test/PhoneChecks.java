package io.github.osamudazai666.skipintro;

import java.util.HexFormat;
import java.util.List;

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

        // An opening without an end stops at the next chapter. Never guess the end of a lone intro.
        String header = "1a45dfa38018538067ff1043a770ff45b9ff";
        String opening = "b68c91810080878585496e74726f";
        String story = "b687918504a817c800"; // 20 s
        String credits = "b692918510c388d0008089858743726564697473"; // 72 s
        HexFormat hex = HexFormat.of();
        Chapters parsed = Chapters.parse(hex.parseHex(header + opening + story + credits));
        assert parsed.starts().equals(List.of(0.0, 20.0, 72.0));
        List<Lookup.Segment> named = parsed.named(90);
        assert named.size() == 2;
        assert named.get(0).type.equals("intro") && named.get(0).end == 20;
        assert named.get(1).type.equals("outro") && named.get(1).start == 72 && named.get(1).end == 90;
        assert Chapters.parse(hex.parseHex(header + opening)).named(90).isEmpty();
        assert Chapters.parse(hex.parseHex(header + "45b9ff".repeat(10000) + opening)).starts().isEmpty();
        assert Chapters.parse(hex.parseHex(header + "b68c9100")).starts().isEmpty();
    }
}
